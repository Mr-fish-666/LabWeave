package com.example.reservation;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.reservation.domain.TimeSlot;
import com.example.reservation.service.FacilityAllocationService;
import com.example.reservation.service.ResourceWorkflowService;
import com.example.reservation.service.TeamWorkflowService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.LoggerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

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
class FacilityAllocationMySqlIntegrationTest {
    private static final TimeSlot SLOT = TimeSlot.MORNING;

    private static ConfigurableApplicationContext context;
    private static JdbcTemplate db;
    private static TeamWorkflowService teams;
    private static ResourceWorkflowService resources;
    private static FacilityAllocationService allocations;
    private static TransactionTemplate transaction;
    private static int apiPort;

    @BeforeAll
    static void start() {
        String port = System.getenv().getOrDefault("RESERVATION_P1_TEST_PORT", "33316");
        if (!port.matches("[0-9]{4,5}") || Integer.parseInt(port) == 3306) {
            throw new IllegalArgumentException("Use a dedicated local MySQL test port");
        }
        context = new SpringApplicationBuilder(ReservationApplication.class).web(WebApplicationType.SERVLET).run(
                "--server.address=127.0.0.1", "--server.port=0",
                "--spring.datasource.url=jdbc:mysql://127.0.0.1:" + port + "/reservation_p1_test",
                "--spring.datasource.username=reservation_p1_app",
                "--spring.datasource.password=${RESERVATION_P1_TEST_PASSWORD}",
                "--reservation.join-lead-time=PT1H", "--reservation.booking-window-days=36500");
        db = context.getBean(JdbcTemplate.class);
        db.update("""
            INSERT IGNORE INTO time_slot_definitions (slot_code, display_name, start_time, end_time, sort_order)
            VALUES ('MORNING', '上午', '08:00:00', '12:00:00', 1)
            """);
        teams = context.getBean(TeamWorkflowService.class);
        resources = context.getBean(ResourceWorkflowService.class);
        allocations = context.getBean(FacilityAllocationService.class);
        transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        apiPort = ((WebServerApplicationContext) context).getWebServer().getPort();
    }

    @AfterAll
    static void stop() {
        if (context != null) {
            context.close();
        }
    }

    @Test
    void fulfillsEachCategoryIndependentlyAndChoosesLowestFacilityIds() {
        var fixture = new Fixture();
        long team = fixture.formTeam();
        long partialCategory = category(null, "ACTIVE");
        long fullCategory = category(fixture.instrumentCategory, "ACTIVE");
        long emptyCategory = category(null, "ACTIVE");
        long disabledOnlyCategory = category(null, "ACTIVE");
        long firstPartial = facility(partialCategory, "ACTIVE");
        long secondPartial = facility(partialCategory, "ACTIVE");
        long firstFull = facility(fullCategory, "ACTIVE");
        long secondFull = facility(fullCategory, "ACTIVE");
        facility(fullCategory, "ACTIVE");
        facility(disabledOnlyCategory, "DISABLED");

        long partial = fixture.request(team, partialCategory, 3);
        long empty = fixture.request(team, emptyCategory, 1);
        long full = fixture.request(team, fullCategory, 2);
        long disabledOnly = fixture.request(team, disabledOnlyCategory, 1);
        assertEquals(0, count("SELECT COUNT(*) FROM team_facility_allocations WHERE team_booking_id=?", team));
        assertEquals(0, count("SELECT COUNT(*) FROM facility_slot_occupancy WHERE team_booking_id=?", team));

        assertEquals("CONFIRMED", teams.join(team, fixture.joiner).bookingStatus());
        assertRequest(partial, "PARTIALLY_FULFILLED", 3, firstPartial, secondPartial);
        assertRequest(empty, "UNAVAILABLE", 1);
        assertRequest(full, "FULFILLED", 2, firstFull, secondFull);
        assertRequest(disabledOnly, "UNAVAILABLE", 1);
        assertEquals(1, count("SELECT COUNT(*) FROM instrument_slot_occupancy WHERE team_booking_id=?", team));
        assertEquals(4, count("SELECT COUNT(*) FROM facility_slot_occupancy WHERE team_booking_id=?", team));
        assertEquals(4, count("""
            SELECT COUNT(*) FROM booking_operation_logs
            WHERE team_booking_id=? AND operation_type='FACILITY_ALLOCATED'
            """, team));
    }

    @Test
    void processesSameCategoryInRequestIdOrderAndRepeatingAllocationDoesNotRefill() {
        var fixture = new Fixture();
        long team = fixture.formTeam();
        long category = category(null, "ACTIVE");
        long first = facility(category, "ACTIVE");
        long second = facility(category, "ACTIVE");
        long older = fixture.request(team, category, 1);
        long newer = fixture.request(team, category, 2);
        assertEquals("CONFIRMED", teams.join(team, fixture.joiner).bookingStatus());
        assertRequest(older, "FULFILLED", 1, first);
        assertRequest(newer, "PARTIALLY_FULFILLED", 2, second);

        facility(category, "ACTIVE");
        assertTrue(transaction.execute(ignored -> allocations.allocateForConfirmedTeam(team, fixture.admin)).isEmpty());
        assertEquals("CONFIRMED", teams.retryCompetitionAsAdministrator(team, fixture.admin).bookingStatus());
        assertRequest(older, "FULFILLED", 1, first);
        assertRequest(newer, "PARTIALLY_FULFILLED", 2, second);
        assertEquals(2, count("SELECT COUNT(*) FROM facility_slot_occupancy WHERE team_booking_id=?", team));
    }

    @Test
    void losingInstrumentCompetitionAndCancellingFormingTeamClosePendingRequests() {
        var fixture = new Fixture();
        long instrument = instrument(db, fixture.instrumentCategory, 2);
        long winner = fixture.formTeam(instrument);
        long loser = fixture.formTeam(instrument);
        long cancelledTeam = fixture.formTeam();
        long category = category(null, "ACTIVE");
        facility(category, "ACTIVE");
        long losingRequest = fixture.request(loser, category, 1);
        long cancelledRequest = fixture.request(cancelledTeam, category, 1);

        assertEquals("CONFIRMED", teams.join(winner, fixture.joiner).bookingStatus());
        assertEquals("LOST", teams.join(loser, fixture.joiner).bookingStatus());
        resources.cancelTeamAsAdministrator(fixture.admin, cancelledTeam);
        assertRequest(losingRequest, "CANCELLED", 1);
        assertRequest(cancelledRequest, "CANCELLED", 1);
        assertEquals(0, count("SELECT COUNT(*) FROM facility_slot_occupancy WHERE team_booking_id IN (?,?)",
                loser, cancelledTeam));
    }

    @Test
    void sameSlotCompetitorsUseSeparateTransactionsAndReleaseDoesNotRefill() throws Exception {
        var fixture = new Fixture();
        long firstTeam = fixture.formTeam();
        long nextTeam = fixture.formTeam();
        long nextJoiner = user(UUID.randomUUID().toString());
        long category = category(null, "ACTIVE");
        long firstFacility = facility(category, "ACTIVE");
        long nextFacility = facility(category, "ACTIVE");
        long firstRequest = fixture.request(firstTeam, category, 1);
        long nextRequest = fixture.request(nextTeam, category, 2);
        var firstAllocated = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        var allowFirstCommit = new CountDownLatch(1);
        var firstConnection = new AtomicLong();
        var secondConnection = new AtomicLong();

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> transaction.execute(ignored -> {
                firstConnection.set(db.queryForObject("SELECT CONNECTION_ID()", Long.class));
                var result = teams.join(firstTeam, fixture.joiner);
                firstAllocated.countDown();
                await(allowFirstCommit);
                return result;
            }));
            try {
                await(firstAllocated);
                var second = executor.submit(() -> transaction.execute(ignored -> {
                    secondConnection.set(db.queryForObject("SELECT CONNECTION_ID()", Long.class));
                    secondStarted.countDown();
                    return teams.join(nextTeam, nextJoiner);
                }));
                await(secondStarted);
                assertNotEquals(firstConnection.get(), secondConnection.get());
                assertThrows(TimeoutException.class, () -> second.get(400, TimeUnit.MILLISECONDS));
                allowFirstCommit.countDown();
                assertEquals("CONFIRMED", first.get(10, TimeUnit.SECONDS).bookingStatus());
                assertEquals("CONFIRMED", second.get(10, TimeUnit.SECONDS).bookingStatus());
            } finally {
                allowFirstCommit.countDown();
            }
        }
        assertRequest(firstRequest, "FULFILLED", 1, firstFacility);
        assertRequest(nextRequest, "PARTIALLY_FULFILLED", 2, nextFacility);
        long allocation = db.queryForObject("""
            SELECT id FROM team_facility_allocations WHERE team_facility_request_id=?
            """, Long.class, firstRequest);
        resources.releaseFacility(fixture.admin, firstTeam, allocation);
        assertRequest(nextRequest, "PARTIALLY_FULFILLED", 2, nextFacility);

        long newTeam = fixture.formTeam();
        long newRequest = fixture.request(newTeam, category, 1);
        assertEquals("CONFIRMED", teams.join(newTeam, user(UUID.randomUUID().toString())).bookingStatus());
        assertRequest(newRequest, "FULFILLED", 1, firstFacility);
    }

    @Test
    void cancellationReleasesAllOccupanciesAndKeepsProcessedResults() {
        var fixture = new Fixture();
        long team = fixture.formTeam();
        long category = category(null, "ACTIVE");
        long first = facility(category, "ACTIVE");
        long second = facility(category, "ACTIVE");
        long empty = category(null, "ACTIVE");
        long request = fixture.request(team, category, 2);
        long unavailable = fixture.request(team, empty, 1);

        assertEquals("CONFIRMED", teams.join(team, fixture.joiner).bookingStatus());
        resources.cancelTeamAsAdministrator(fixture.admin, team);
        assertRequest(request, "FULFILLED", 2, first, second);
        assertRequest(unavailable, "UNAVAILABLE", 1);
        assertEquals(2, count("""
            SELECT COUNT(*) FROM team_facility_allocations
            WHERE team_booking_id=? AND allocation_status='RELEASED' AND released_at IS NOT NULL
            """, team));
        assertEquals(0, count("SELECT COUNT(*) FROM facility_slot_occupancy WHERE team_booking_id=?", team));
        assertEquals(0, count("SELECT COUNT(*) FROM instrument_slot_occupancy WHERE team_booking_id=?", team));
    }

    @Test
    void excludesMaintenanceAndDefersConfirmationAndAllocationDuringLabClosure() {
        var fixture = new Fixture();
        resources.setLabClosure(fixture.admin, fixture.date, SLOT, true, "fixture");
        long team = fixture.formTeam();
        long category = category(null, "ACTIVE");
        long maintained = facility(category, "ACTIVE");
        long available = facility(category, "ACTIVE");
        long request = fixture.request(team, category, 2);
        resources.setFacilityMaintenance(fixture.admin, maintained, fixture.date, SLOT, true, "fixture");

        assertEquals("FORMING", teams.join(team, fixture.joiner).bookingStatus());
        assertRequest(request, "PENDING", 2);
        assertEquals(0, count("SELECT COUNT(*) FROM instrument_slot_occupancy WHERE team_booking_id=?", team));
        assertEquals(0, count("SELECT COUNT(*) FROM facility_slot_occupancy WHERE team_booking_id=?", team));

        resources.setLabClosure(fixture.admin, fixture.date, SLOT, false, "fixture");
        assertEquals("CONFIRMED", teams.retryCompetitionAsAdministrator(team, fixture.admin).bookingStatus());
        assertRequest(request, "PARTIALLY_FULFILLED", 2, available);
    }

    @Test
    void databaseErrorRollsBackMembershipInstrumentAndAllNewFacilityWrites() {
        var fixture = new Fixture();
        long team = fixture.formTeam();
        long firstCategory = category(null, "ACTIVE");
        long failingCategory = category(null, "ACTIVE");
        facility(firstCategory, "ACTIVE");
        long duplicate = facility(failingCategory, "ACTIVE");
        long firstRequest = fixture.request(team, firstCategory, 1);
        long failingRequest = fixture.request(team, failingCategory, 1);
        long competitor = fixture.formTeam(db.queryForObject(
                "SELECT instrument_id FROM team_bookings WHERE id=?", Long.class, team));
        long competingRequest = fixture.request(competitor, firstCategory, 1);
        // A deliberately inconsistent fixture makes the second INSERT fail with the real unique key.
        db.update("""
            INSERT INTO team_facility_allocations
                (team_facility_request_id, team_booking_id, facility_id, allocation_status, released_at)
            VALUES (?, ?, ?, 'RELEASED', CURRENT_TIMESTAMP)
            """, failingRequest, team, duplicate);

        var error = assertThrows(DuplicateKeyException.class, () -> teams.join(team, fixture.joiner));
        assertTrue(error.getMostSpecificCause().getMessage().contains("uk_team_facility_request_facility"));
        assertEquals("FORMING", db.queryForObject("SELECT booking_status FROM team_bookings WHERE id=?", String.class, team));
        assertEquals(1, count("SELECT current_member_count FROM team_bookings WHERE id=?", team));
        assertEquals(0, count("SELECT COUNT(*) FROM team_members WHERE team_booking_id=? AND user_id=?", team, fixture.joiner));
        assertEquals(0, count("SELECT COUNT(*) FROM instrument_slot_occupancy WHERE team_booking_id=?", team));
        assertEquals(0, count("SELECT COUNT(*) FROM facility_slot_occupancy WHERE team_booking_id=?", team));
        assertRequest(firstRequest, "PENDING", 1);
        assertRequest(failingRequest, "PENDING", 1, duplicate);
        assertEquals("FORMING", db.queryForObject(
                "SELECT booking_status FROM team_bookings WHERE id=?", String.class, competitor));
        assertRequest(competingRequest, "PENDING", 1);
        assertEquals(0, count("""
            SELECT COUNT(*) FROM booking_operation_logs WHERE team_booking_id=? AND operation_type='INSTRUMENT_LOST'
            """, competitor));
        assertEquals(0, count("""
            SELECT COUNT(*) FROM booking_operation_logs WHERE team_booking_id=?
              AND operation_type IN ('MEMBER_JOINED', 'INSTRUMENT_CONFIRMED', 'FACILITY_ALLOCATED')
            """, team));
    }

    @Test
    void reportsAllocationOnlyAfterTheEnclosingTransactionCommits() {
        var fixture = new Fixture();
        long team = fixture.formTeam();
        long category = category(null, "ACTIVE");
        long facility = facility(category, "ACTIVE");
        long request = fixture.request(team, category, 1);
        var logger = (Logger) LoggerFactory.getLogger(FacilityAllocationService.class);
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try {
            transaction.executeWithoutResult(status -> {
                assertEquals("CONFIRMED", teams.join(team, fixture.joiner).bookingStatus());
                assertRequest(request, "FULFILLED", 1, facility);
                assertTrue(events.list.isEmpty());
                status.setRollbackOnly();
            });
            assertRequest(request, "PENDING", 1);
            assertTrue(events.list.isEmpty());

            assertEquals("CONFIRMED", teams.join(team, fixture.joiner).bookingStatus());
            assertEquals(1, events.list.size());
            String notification = events.list.getFirst().getFormattedMessage();
            assertTrue(notification.contains("teamId=" + team + ","));
            assertTrue(notification.contains("requested=1, allocated=1, unmet=0, status=FULFILLED, facilityIds=["
                    + facility + "]"));
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }

    @Test
    void facilityRequestUsesSessionAndRejectsInvalidCategoriesAndApplicants() throws Exception {
        var fixture = new Fixture();
        long team = fixture.formTeam();
        long eligible = category(fixture.instrumentCategory, "ACTIVE");
        long disabled = category(null, "DISABLED");
        long foreignInstrumentCategory = insert(db, "INSERT INTO instrument_categories (name) VALUES (?)", UUID.randomUUID().toString());
        long unrelated = category(foreignInstrumentCategory, "ACTIVE");
        long absent = Long.MAX_VALUE;
        String path = "/teams/" + team + "/facility-requests";
        var leader = new SessionTestClient(apiPort);
        var nonMember = new SessionTestClient(apiPort);
        addCredentials(fixture.leader);
        addCredentials(fixture.joiner);

        var anonymous = new SessionTestClient(apiPort);
        anonymous.refreshCsrf();
        anonymous.request("POST", path, requestBody(eligible, 2), 401);
        leader.login(fixture.leaderName);
        leader.send("POST", path, requestBody(eligible, 2), Map.of(), 403);
        leader.request("POST", path, requestBody(eligible, 0), 400);
        leader.request("POST", path, "{\"quantity\":2}", 400);
        for (long invalid : List.of(disabled, unrelated, absent)) {
            leader.request("POST", path, requestBody(invalid, 1), 409);
        }
        nonMember.login(db.queryForObject("SELECT username FROM users WHERE id=?", String.class, fixture.joiner));
        nonMember.request("POST", path, """
            {"facilityCategoryId":%d,"quantity":2,"userId":%d}
            """.formatted(eligible, fixture.leader), 409);
        db.update("UPDATE user_permissions SET permission_status='REVOKED' WHERE user_id=?", fixture.leader);
        leader.request("POST", path, requestBody(eligible, 1), 403);
        db.update("UPDATE user_permissions SET permission_status='ACTIVE' WHERE user_id=?", fixture.leader);

        var result = leader.request("POST", path, requestBody(eligible, 2), 201);
        long id = result.path("requestId").asLong();
        assertEquals("PENDING", result.path("requestStatus").asString());
        assertEquals(fixture.leader, db.queryForObject("SELECT requested_by FROM team_facility_requests WHERE id=?", Long.class, id));
        assertRequest(id, "PENDING", 2);
        assertEquals(1, count("SELECT COUNT(*) FROM team_facility_requests WHERE team_booking_id=?", team));
        assertEquals(0, count("SELECT COUNT(*) FROM facility_slot_occupancy WHERE team_booking_id=?", team));

        assertEquals("CONFIRMED", teams.join(team, fixture.joiner).bookingStatus());
        assertRequest(id, "UNAVAILABLE", 2);
        leader.request("POST", path, requestBody(eligible, 1), 409);
    }

    private static void assertRequest(long id, String status, int quantity, Long... facilityIds) {
        assertEquals(status, db.queryForObject(
                "SELECT request_status FROM team_facility_requests WHERE id=?", String.class, id));
        assertEquals(quantity, count("SELECT quantity FROM team_facility_requests WHERE id=?", id));
        assertEquals(List.of(facilityIds), db.queryForList("""
            SELECT facility_id FROM team_facility_allocations WHERE team_facility_request_id=? ORDER BY facility_id
            """, Long.class, id));
    }

    private static String requestBody(long category, int quantity) {
        return """
            {"facilityCategoryId":%d,"quantity":%d}
            """.formatted(category, quantity);
    }

    private static void addCredentials(long user) {
        db.update("INSERT INTO user_credentials (user_id, password_hash) VALUES (?, ?)",
                user, new BCryptPasswordEncoder(4).encode(SessionTestClient.PASSWORD));
    }

    private static long user(String name) {
        long id = insert(db, "INSERT INTO users (username) VALUES (?)", name);
        db.update("INSERT INTO user_permissions (user_id, permission_type) VALUES (?, 'EXPERIMENT')", id);
        return id;
    }

    private static long category(Long instrumentCategory, String status) {
        return insert(db, """
            INSERT INTO facility_categories (name, sharing_scope, instrument_category_id, status) VALUES (?, ?, ?, ?)
            """, UUID.randomUUID().toString(),
                instrumentCategory == null ? "GLOBAL" : "SAME_INSTRUMENT_CATEGORY", instrumentCategory, status);
    }

    private static long facility(long category, String status) {
        return insert(db, "INSERT INTO facilities (facility_category_id, code, name, status) VALUES (?, ?, 'fixture', ?)",
                category, UUID.randomUUID().toString(), status);
    }

    private static int count(String sql, Object... args) {
        return db.queryForObject(sql, Integer.class, args);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS), "Timed out waiting for concurrent transaction");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting for concurrent transaction", e);
        }
    }

    private static final class Fixture {
        final long admin = user(UUID.randomUUID().toString());
        final String leaderName = UUID.randomUUID().toString();
        final long leader = user(leaderName);
        final long joiner = user(UUID.randomUUID().toString());
        final LocalDate date = LocalDate.now().plusDays(200 + admin);
        final long instrumentCategory = insert(db, "INSERT INTO instrument_categories (name) VALUES (?)", UUID.randomUUID().toString());

        final Map<Long, Long> creators = new HashMap<>();

        Fixture() {
            db.update("INSERT INTO user_roles (user_id, role_code) VALUES (?, 'ADMIN')", admin);
        }

        long formTeam() {
            return formTeam(instrument(db, instrumentCategory, 2));
        }

        long formTeam(long instrument) {
            long creator = creators.isEmpty() ? leader : user(UUID.randomUUID().toString());
            long team = teams.create(creator, instrument, date, SLOT).teamId();
            creators.put(team, creator);
            return team;
        }

        long request(long team, long category, int quantity) {
            return resources.requestWhileForming(team, creators.get(team), category, quantity);
        }
    }
}
