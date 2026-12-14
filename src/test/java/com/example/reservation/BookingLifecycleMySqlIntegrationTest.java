package com.example.reservation;

import com.example.reservation.domain.ReservationConflict;
import com.example.reservation.domain.TimeSlot;
import com.example.reservation.service.ResourceWorkflowService;
import com.example.reservation.service.TeamWorkflowService;
import com.example.reservation.service.VisitWorkflowService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

import static com.example.reservation.P1MySqlIntegrationTest.insert;
import static com.example.reservation.P1MySqlIntegrationTest.instrument;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "RESERVATION_P1_TEST_PASSWORD", matches = ".+")
class BookingLifecycleMySqlIntegrationTest {
    private static final TimeSlot SLOT = TimeSlot.MORNING;
    private static ConfigurableApplicationContext context;
    private static JdbcTemplate db;
    private static TeamWorkflowService teams;
    private static ResourceWorkflowService resources;
    private static VisitWorkflowService visits;
    private static TransactionTemplate tx;

    @BeforeAll
    static void start() {
        context = application("--reservation.booking-window-days=36500");
        db = context.getBean(JdbcTemplate.class);
        db.update("""
            INSERT IGNORE INTO time_slot_definitions (slot_code, display_name, start_time, end_time, sort_order)
            VALUES ('MORNING','上午','08:00:00','12:00:00',1),
                   ('AFTERNOON','下午','14:00:00','17:00:00',2), ('EVENING','晚上','19:00:00','22:00:00',3)
            """);
        teams = context.getBean(TeamWorkflowService.class);
        resources = context.getBean(ResourceWorkflowService.class);
        visits = context.getBean(VisitWorkflowService.class);
        tx = transaction(context);
    }

    @AfterAll
    static void stop() {
        if (context != null) {
            context.close();
        }
    }

    @Test
    void defaultWindowUsesDatabaseDateAndDoesNotLimitVisits() {
        var fixture = new Fixture();
        try (var defaults = application()) {
            var defaultTeams = defaults.getBean(TeamWorkflowService.class);
            var defaultVisits = defaults.getBean(VisitWorkflowService.class);
            var defaultDb = defaults.getBean(JdbcTemplate.class);
            long instrument = fixture.instrument(2);
            transaction(defaults).executeWithoutResult(ignored -> {
                defaultDb.execute("SET timestamp = UNIX_TIMESTAMP(CURRENT_DATE + INTERVAL 1 HOUR)");
                try {
                    LocalDate today = defaultDb.queryForObject("SELECT CURRENT_DATE", LocalDate.class);
                    assertEquals("FORMING", defaultTeams.create(fixture.leader, instrument, today, SLOT).bookingStatus());
                    assertEquals("FORMING", defaultTeams.create(fixture.leader, instrument, today.plusDays(7), SLOT).bookingStatus());
                } finally {
                    defaultDb.execute("SET timestamp = DEFAULT");
                }
            });
            LocalDate today = databaseDate();
            assertThrows(ReservationConflict.class, () -> defaultTeams.create(
                    fixture.leader, instrument, today.minusDays(1), SLOT));
            assertThrows(ReservationConflict.class, () -> defaultTeams.create(
                    fixture.leader, instrument, today.plusDays(8), SLOT));
            assertEquals(2, count("SELECT COUNT(*) FROM team_bookings WHERE instrument_id=?", instrument));
            assertTrue(defaultVisits.createSession(fixture.admin, today.plusDays(8), SLOT, 1) > 0);
        }
    }

    @Test
    void configuredWindowOverridesDefault() {
        var fixture = new Fixture();
        try (var configured = application("--reservation.booking-window-days=10")) {
            var configuredTeams = configured.getBean(TeamWorkflowService.class);
            LocalDate today = databaseDate();
            long instrument = fixture.instrument(2);
            assertEquals("FORMING", configuredTeams.create(fixture.leader, instrument, today.plusDays(10), SLOT).bookingStatus());
            assertThrows(ReservationConflict.class, () -> configuredTeams.create(
                    fixture.leader, instrument, today.plusDays(11), SLOT));
        }
    }

    @Test
    void competitionClosesEveryCompetitorAndLegacyJoinPersistsLostWithoutAddingMember() {
        var fixture = new Fixture();
        long instrument = fixture.instrument(2);
        long firstLoser = fixture.form(instrument);
        long secondLoser = fixture.form(instrument);
        long winner = fixture.form(instrument);
        long firstRequest = fixture.request(firstLoser, fixture.category(), 1);
        long secondRequest = fixture.request(secondLoser, fixture.category(), 1);
        assertEquals("CONFIRMED", teams.join(winner, fixture.joiner).bookingStatus());
        assertClosed(firstLoser, "LOST");
        assertClosed(secondLoser, "LOST");
        assertEquals("CANCELLED", requestStatus(firstRequest));
        assertEquals("CANCELLED", requestStatus(secondRequest));
        assertEquals(List.of(firstLoser, secondLoser), db.queryForList("""
            SELECT team_booking_id FROM booking_operation_logs
            WHERE team_booking_id IN (?, ?) AND operation_type='INSTRUMENT_LOST' ORDER BY id
            """, Long.class, firstLoser, secondLoser));
        assertEquals("LOST", teams.join(firstLoser, fixture.joiner).bookingStatus());
        assertEquals(1, count("SELECT COUNT(*) FROM team_members WHERE team_booking_id=?", firstLoser));
        assertThrows(ReservationConflict.class, () -> fixture.form(instrument));

        long legacy = fixture.legacyForm(instrument);
        long pending = fixture.request(legacy, fixture.category(), 1);
        assertEquals("LOST", teams.join(legacy, fixture.joiner).bookingStatus());
        assertClosed(legacy, "LOST");
        assertEquals("CANCELLED", requestStatus(pending));
        assertEquals(1, count("SELECT COUNT(*) FROM team_members WHERE team_booking_id=?", legacy));
    }

    @Test
    void instrumentMaintenanceCancelsFormingAndConfirmedTeamsAndBlocksNewMemberships() {
        var fixture = new Fixture();
        long instrument = fixture.instrument(2);
        long confirmed = fixture.form(instrument);
        long category = fixture.category();
        fixture.facility(category);
        long fulfilled = fixture.request(confirmed, category, 1);
        teams.join(confirmed, fixture.joiner);
        long forming = fixture.legacyForm(instrument);
        long pending = fixture.request(forming, category, 1);
        resources.setInstrumentMaintenance(fixture.admin, instrument, fixture.date, SLOT, true, "fixture");

        assertClosed(forming, "CANCELLED");
        assertClosed(confirmed, "CANCELLED");
        assertEquals("CANCELLED", requestStatus(pending));
        assertEquals("FULFILLED", requestStatus(fulfilled));
        assertReleased(confirmed, 1);
        assertEquals(2, count("SELECT COUNT(*) FROM team_members WHERE team_booking_id=?", confirmed));
        assertThrows(ReservationConflict.class, () -> fixture.form(instrument));
        long legacy = fixture.legacyForm(instrument);
        assertThrows(ReservationConflict.class, () -> teams.join(legacy, fixture.joiner));
        assertEquals(1, count("SELECT COUNT(*) FROM team_members WHERE team_booking_id=?", legacy));

        resources.setInstrumentMaintenance(fixture.admin, instrument, fixture.date, SLOT, false, "fixture");
        assertClosed(confirmed, "CANCELLED");
        assertClosed(forming, "CANCELLED");
        assertReleased(confirmed, 1);
        assertEquals("CONFIRMED", teams.join(legacy, fixture.joiner).bookingStatus());
    }

    @Test
    void facilityMaintenanceReleasesOnlyItsAllocationAndDoesNotRefillOldRequests() {
        var fixture = new Fixture();
        long team = fixture.form(fixture.instrument(2));
        long otherTeam = fixture.form(fixture.instrument(2));
        long category = fixture.category();
        long maintained = fixture.facility(category);
        long otherFacility = fixture.facility(category);
        long fulfilled = fixture.request(team, category, 2);
        long unavailable = fixture.request(otherTeam, category, 1);
        teams.join(team, fixture.joiner);
        teams.join(otherTeam, user());

        resources.setFacilityMaintenance(fixture.admin, maintained, fixture.date, SLOT, true, "fixture");
        assertEquals("CONFIRMED", status(team));
        assertEquals("CONFIRMED", status(otherTeam));
        assertEquals(List.of(otherFacility), db.queryForList("""
            SELECT facility_id FROM facility_slot_occupancy WHERE team_booking_id=?
            """, Long.class, team));
        assertEquals(1, count("""
            SELECT COUNT(*) FROM team_facility_allocations
            WHERE team_booking_id=? AND facility_id=? AND allocation_status='RELEASED' AND released_at IS NOT NULL
            """, team, maintained));
        assertEquals("FULFILLED", requestStatus(fulfilled));
        resources.setFacilityMaintenance(fixture.admin, maintained, fixture.date, SLOT, false, "fixture");
        assertEquals(0, count("SELECT COUNT(*) FROM facility_slot_occupancy WHERE facility_id=?", maintained));
        assertEquals(0, count("SELECT COUNT(*) FROM team_facility_allocations WHERE team_facility_request_id=?", unavailable));
        assertEquals("UNAVAILABLE", requestStatus(unavailable));

        long newTeam = fixture.form(fixture.instrument(2));
        long newRequest = fixture.request(newTeam, category, 1);
        teams.join(newTeam, user());
        assertEquals("FULFILLED", requestStatus(newRequest));
        assertEquals(1, count("SELECT COUNT(*) FROM facility_slot_occupancy WHERE team_booking_id=? AND facility_id=?",
                newTeam, maintained));
    }

    @Test
    void closingLabCancelsOnlyExperimentTeamsAtTheTargetSlotAndKeepsVisitHistory() {
        var fixture = new Fixture();
        long first = fixture.form(fixture.instrument(2));
        long second = fixture.form(fixture.instrument(2));
        long forming = fixture.form(fixture.instrument(2));
        long otherSlot = teams.create(fixture.leader, fixture.instrument(2), fixture.date, TimeSlot.AFTERNOON).teamId();
        long category = fixture.category();
        fixture.facility(category);
        fixture.facility(category);
        fixture.request(first, category, 1);
        fixture.request(second, category, 1);
        long pending = fixture.request(forming, category, 1);
        teams.join(first, fixture.joiner);
        teams.join(second, user());
        long session = visits.createSession(fixture.admin, fixture.date, SLOT, 1);
        assertFalse(visits.register(session, fixture.leader).waitlisted());
        assertTrue(visits.register(session, fixture.joiner).waitlisted());

        resources.setLabClosure(fixture.admin, fixture.date, SLOT, true, "fixture");
        for (long id : List.of(first, second, forming)) {
            assertClosed(id, "CANCELLED");
        }
        assertEquals("CANCELLED", requestStatus(pending));
        assertEquals("FORMING", status(otherSlot));
        assertReleased(first, 1);
        assertReleased(second, 1);
        assertEquals("OPEN", db.queryForObject("SELECT status FROM visit_sessions WHERE id=?", String.class, session));
        assertEquals(2, count("SELECT COUNT(*) FROM visit_registrations WHERE visit_session_id=?", session));
        assertEquals(1, count("""
            SELECT COUNT(*) FROM visit_attendees WHERE visit_session_id=? AND attendee_status='CONFIRMED'
            """, session));
        assertEquals(1, count("SELECT COUNT(*) FROM visit_waitlist WHERE visit_session_id=? AND waitlist_status='WAITING'",
                session));
        resources.setLabClosure(fixture.admin, fixture.date, SLOT, false, "fixture");
        assertClosed(first, "CANCELLED");
        assertClosed(second, "CANCELLED");
        assertClosed(forming, "CANCELLED");
    }

    @Test
    void databaseFailureOnFinalClosureWriteRollsBackEveryTeamAndRelease() {
        var fixture = new Fixture();
        long first = fixture.form(fixture.instrument(2));
        long second = fixture.form(fixture.instrument(2));
        long forming = fixture.form(fixture.instrument(2));
        long category = fixture.category();
        fixture.facility(category);
        fixture.facility(category);
        long firstRequest = fixture.request(first, category, 1);
        long secondRequest = fixture.request(second, category, 1);
        long pending = fixture.request(forming, category, 1);
        teams.join(first, fixture.joiner);
        teams.join(second, user());

        var error = assertThrows(DataAccessException.class,
                () -> resources.setLabClosure(fixture.admin, fixture.date, SLOT, true, "x".repeat(501)));
        var sqlError = assertInstanceOf(SQLException.class, error.getMostSpecificCause());
        assertEquals(1406, sqlError.getErrorCode());
        for (long team : List.of(first, second)) {
            assertEquals("CONFIRMED", status(team));
            assertEquals(1, count("SELECT COUNT(*) FROM instrument_slot_occupancy WHERE team_booking_id=?", team));
            assertEquals(1, count("SELECT COUNT(*) FROM facility_slot_occupancy WHERE team_booking_id=?", team));
            assertEquals(1, count("""
                SELECT COUNT(*) FROM team_facility_allocations WHERE team_booking_id=? AND allocation_status='ALLOCATED'
                """, team));
        }
        assertEquals("FORMING", status(forming));
        assertEquals("PENDING", requestStatus(pending));
        assertEquals("FULFILLED", requestStatus(firstRequest));
        assertEquals("FULFILLED", requestStatus(secondRequest));
        assertEquals(0, count("""
            SELECT COUNT(*) FROM booking_operation_logs
            WHERE team_booking_id IN (?, ?, ?) AND operation_type IN ('FACILITY_RELEASED','INSTRUMENT_RELEASED','TEAM_CANCELLED')
            """, first, second, forming));
        assertEquals(0, count("SELECT COUNT(*) FROM lab_closures WHERE reservation_date=? AND time_slot=?", fixture.date, SLOT.name()));
    }

    @Test
    void multiTeamCompetitionAndMaintenanceSerializeOnSeparateConnections() throws Exception {
        var fixture = new Fixture();
        long instrument = fixture.instrument(2);
        long winner = fixture.form(instrument);
        long competitor = fixture.form(instrument);
        long competitorJoiner = user();
        long pending = fixture.request(competitor, fixture.category(), 1);
        var holding = new CountDownLatch(1);
        var contendersReady = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var winnerConnection = new AtomicLong();
        var competitorConnection = new AtomicLong();
        var maintenanceConnection = new AtomicLong();

        try (var executor = Executors.newFixedThreadPool(3)) {
            var booking = executor.submit(() -> tx.execute(ignored -> {
                winnerConnection.set(connectionId());
                var result = teams.join(winner, fixture.joiner);
                holding.countDown();
                await(release);
                return result;
            }));
            try {
                await(holding);
                var join = executor.submit(() -> tx.execute(ignored -> {
                    competitorConnection.set(connectionId());
                    contendersReady.countDown();
                    return teams.join(competitor, competitorJoiner);
                }));
                var maintenance = executor.submit(() -> tx.executeWithoutResult(ignored -> {
                    maintenanceConnection.set(connectionId());
                    contendersReady.countDown();
                    resources.setInstrumentMaintenance(fixture.admin, instrument, fixture.date, SLOT, true, "fixture");
                }));
                await(contendersReady);
                assertEquals(3, List.of(winnerConnection.get(), competitorConnection.get(), maintenanceConnection.get())
                        .stream().distinct().count());
                assertThrows(TimeoutException.class, () -> join.get(300, TimeUnit.MILLISECONDS));
                assertFalse(maintenance.isDone());
                release.countDown();
                assertEquals("CONFIRMED", booking.get(10, TimeUnit.SECONDS).bookingStatus());
                assertEquals("LOST", join.get(10, TimeUnit.SECONDS).bookingStatus());
                maintenance.get(10, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
        }
        assertClosed(winner, "CANCELLED");
        assertClosed(competitor, "LOST");
        assertEquals("CANCELLED", requestStatus(pending));
        assertReleased(winner, 0);
    }

    private static ConfigurableApplicationContext application(String... overrides) {
        String port = System.getenv().getOrDefault("RESERVATION_P1_TEST_PORT", "33316");
        if (!port.matches("[0-9]{4,5}") || Integer.parseInt(port) == 3306) {
            throw new IllegalArgumentException("Use a dedicated local MySQL test port");
        }
        var args = new java.util.ArrayList<>(List.of(
                "--spring.datasource.url=jdbc:mysql://127.0.0.1:" + port + "/reservation_p1_test",
                "--spring.datasource.username=reservation_p1_app",
                "--spring.datasource.password=${RESERVATION_P1_TEST_PASSWORD}"));
        args.addAll(List.of(overrides));
        return new SpringApplicationBuilder(ReservationApplication.class).web(WebApplicationType.NONE)
                .run(args.toArray(String[]::new));
    }

    private static TransactionTemplate transaction(ConfigurableApplicationContext app) {
        var transaction = new TransactionTemplate(app.getBean(PlatformTransactionManager.class));
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return transaction;
    }

    private static LocalDate databaseDate() {
        return db.queryForObject("SELECT CURRENT_DATE", LocalDate.class);
    }

    private static long user() {
        long id = insert(db, "INSERT INTO users (username) VALUES (?)", UUID.randomUUID().toString());
        db.update("""
            INSERT INTO user_permissions (user_id, permission_type, valid_from)
            VALUES (?, 'EXPERIMENT', CURRENT_DATE - INTERVAL 1 DAY), (?, 'VISIT', CURRENT_DATE - INTERVAL 1 DAY)
            """, id, id);
        return id;
    }

    private static int count(String sql, Object... args) {
        return db.queryForObject(sql, Integer.class, args);
    }

    private static String status(long team) {
        return db.queryForObject("SELECT booking_status FROM team_bookings WHERE id=?", String.class, team);
    }

    private static String requestStatus(long request) {
        return db.queryForObject("SELECT request_status FROM team_facility_requests WHERE id=?", String.class, request);
    }

    private static void assertClosed(long team, String status) {
        assertEquals(status, status(team));
        assertEquals("CLOSED", db.queryForObject("SELECT join_status FROM team_bookings WHERE id=?", String.class, team));
    }

    private static void assertReleased(long team, int historicalAllocations) {
        assertEquals(0, count("SELECT COUNT(*) FROM facility_slot_occupancy WHERE team_booking_id=?", team));
        assertEquals(0, count("SELECT COUNT(*) FROM instrument_slot_occupancy WHERE team_booking_id=?", team));
        assertEquals(historicalAllocations, count("""
            SELECT COUNT(*) FROM team_facility_allocations
            WHERE team_booking_id=? AND allocation_status='RELEASED' AND released_at IS NOT NULL
            """, team));
    }

    private static long connectionId() {
        return db.queryForObject("SELECT CONNECTION_ID()", Long.class);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static final class Fixture {
        final long admin = user();
        final long leader = user();
        final long joiner = user();
        final LocalDate date = databaseDate().plusDays(1000 + admin * 2);
        final long instrumentCategory = insert(db, "INSERT INTO instrument_categories (name) VALUES (?)",
                UUID.randomUUID().toString());

        final Map<Long, Long> creators = new HashMap<>();

        Fixture() {
            db.update("INSERT INTO user_roles (user_id, role_code) VALUES (?, 'ADMIN')", admin);
        }

        long instrument(int capacity) {
            return P1MySqlIntegrationTest.instrument(db, instrumentCategory, capacity);
        }

        long form(long instrument) {
            long creator = user();
            long team = teams.create(creator, instrument, date, SLOT).teamId();
            creators.put(team, creator);
            return team;
        }

        long legacyForm(long instrument) {
            long team = form(instrument(2));
            db.update("UPDATE team_bookings SET instrument_id=? WHERE id=?", instrument, team);
            return team;
        }

        long category() {
            return insert(db, "INSERT INTO facility_categories (name, sharing_scope) VALUES (?, 'GLOBAL')",
                    UUID.randomUUID().toString());
        }

        long facility(long category) {
            return insert(db, "INSERT INTO facilities (facility_category_id, code, name) VALUES (?, ?, 'fixture')",
                    category, UUID.randomUUID().toString());
        }

        long request(long team, long category, int amount) {
            return resources.requestWhileForming(team, creators.get(team), category, amount);
        }
    }
}
