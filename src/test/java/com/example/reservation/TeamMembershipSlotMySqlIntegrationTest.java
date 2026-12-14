package com.example.reservation;

import com.example.reservation.domain.ReservationConflict;
import com.example.reservation.domain.TimeSlot;
import com.example.reservation.service.ResourceWorkflowService;
import com.example.reservation.service.TeamWorkflowService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

import static com.example.reservation.P1MySqlIntegrationTest.insert;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "RESERVATION_P1_TEST_PASSWORD", matches = ".+")
class TeamMembershipSlotMySqlIntegrationTest {
    private static final TimeSlot SLOT = TimeSlot.MORNING;

    private static ConfigurableApplicationContext context;
    private static JdbcTemplate db;
    private static TeamWorkflowService teams;
    private static ResourceWorkflowService resources;
    private static TransactionTemplate transaction;

    @BeforeAll
    static void start() {
        String port = System.getenv().getOrDefault("RESERVATION_P1_TEST_PORT", "33316");
        if (!port.matches("[0-9]{4,5}") || Integer.parseInt(port) == 3306) {
            throw new IllegalArgumentException("Use a dedicated local MySQL test port");
        }
        context = new SpringApplicationBuilder(ReservationApplication.class).web(WebApplicationType.NONE).run(
                "--spring.datasource.url=jdbc:mysql://127.0.0.1:" + port + "/reservation_p1_test",
                "--spring.datasource.username=reservation_p1_app",
                "--spring.datasource.password=${RESERVATION_P1_TEST_PASSWORD}");
        db = context.getBean(JdbcTemplate.class);
        db.update("""
            INSERT IGNORE INTO time_slot_definitions (slot_code, display_name, start_time, end_time, sort_order)
            VALUES ('MORNING','上午','08:00:00','12:00:00',1),
                   ('AFTERNOON','下午','14:00:00','17:00:00',2), ('EVENING','晚上','19:00:00','22:00:00',3)
            """);
        teams = context.getBean(TeamWorkflowService.class);
        resources = context.getBean(ResourceWorkflowService.class);
        transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @AfterAll
    static void stop() {
        if (context != null) {
            context.close();
        }
    }

    @Test
    void creatorCannotCreateOrJoinAnotherTeamAtTheSameSlotOnDifferentInstruments() {
        var fixture = new Fixture();
        long creator = user();
        long first = teams.create(creator, fixture.instrument(3), fixture.date, SLOT).teamId();
        long otherInstrument = fixture.instrument(3);

        assertThrows(ReservationConflict.class, () -> teams.create(creator, otherInstrument, fixture.date, SLOT));
        assertEquals(0, count("SELECT COUNT(*) FROM team_bookings WHERE instrument_id=?", otherInstrument));
        long second = teams.create(user(), otherInstrument, fixture.date, SLOT).teamId();
        assertThrows(ReservationConflict.class, () -> teams.join(second, creator));
        assertEquals("ACTIVE", memberStatus(first, creator));
        assertNull(memberStatus(second, creator));
        assertEquals(1, teamCount(second));
    }

    @Test
    void confirmedTeamBlocksAnotherJoinButSameTeamJoinRemainsIdempotent() {
        var fixture = new Fixture();
        long first = fixture.form(2);
        long second = fixture.form(3);
        long attendee = user();
        var joined = teams.join(first, attendee);

        assertEquals("CONFIRMED", joined.bookingStatus());
        assertEquals(joined, teams.join(first, attendee));
        assertThrows(ReservationConflict.class, () -> teams.join(second, attendee));
        assertEquals(2, teamCount(first));
        assertEquals(1, teamCount(second));
        assertEquals(1, count("""
            SELECT COUNT(*) FROM booking_operation_logs
            WHERE team_booking_id=? AND operator_user_id=? AND operation_type='MEMBER_JOINED'
            """, first, attendee));
    }

    @Test
    void differentDatesAndDifferentSlotsAreIndependent() {
        var fixture = new Fixture();
        long attendee = user();
        long first = fixture.form(3);
        long differentSlot = teams.create(user(), fixture.instrument(3), fixture.date, TimeSlot.AFTERNOON).teamId();
        long differentDate = teams.create(user(), fixture.instrument(3), fixture.date.plusDays(1), SLOT).teamId();

        for (long team : List.of(first, differentSlot, differentDate)) {
            teams.join(team, attendee);
            assertEquals("ACTIVE", memberStatus(team, attendee));
        }
    }

    @Test
    void leavingFreesTheSlotAndRejoiningUsesTheSameRuleAndHistoryRow() {
        var fixture = new Fixture();
        long first = fixture.form(3);
        long second = fixture.form(3);
        long attendee = user();
        teams.join(first, attendee);
        long originalRow = db.queryForObject("""
            SELECT id FROM team_members WHERE team_booking_id=? AND user_id=?
            """, Long.class, first, attendee);

        teams.leave(first, attendee);
        teams.join(second, attendee);
        assertThrows(ReservationConflict.class, () -> teams.join(first, attendee));
        assertEquals("LEFT", memberStatus(first, attendee));
        teams.leave(second, attendee);
        teams.join(first, attendee);
        assertEquals("ACTIVE", memberStatus(first, attendee));
        assertEquals(originalRow, db.queryForObject("""
            SELECT id FROM team_members WHERE team_booking_id=? AND user_id=?
            """, Long.class, first, attendee));
    }

    @Test
    void lostAndCancelledTeamsNoLongerOccupyTheSlot() {
        var fixture = new Fixture();
        long instrument = fixture.instrument(2);
        long attendee = user();
        long loser = teams.create(attendee, instrument, fixture.date, SLOT).teamId();
        long winner = teams.create(user(), instrument, fixture.date, SLOT).teamId();
        teams.join(winner, user());

        assertEquals("LOST", bookingStatus(loser));
        assertEquals("ACTIVE", memberStatus(loser, attendee));
        long cancelled = fixture.form(2);
        teams.join(cancelled, attendee);
        resources.cancelTeamAsAdministrator(fixture.admin, cancelled);
        assertEquals("CANCELLED", bookingStatus(cancelled));
        assertEquals("ACTIVE", memberStatus(cancelled, attendee));

        long next = fixture.form(3);
        teams.join(next, attendee);
        assertEquals("ACTIVE", memberStatus(next, attendee));
    }

    @Test
    void expiredAndCompletedTeamHistoryDoesNotBlockNewMembership() {
        var fixture = new Fixture();
        long attendee = user();
        long expired = fixture.form(3);
        teams.join(expired, attendee);
        db.update("UPDATE team_bookings SET booking_status='EXPIRED', join_status='CLOSED' WHERE id=?", expired);
        long completed = fixture.form(3);
        teams.join(completed, attendee);
        db.update("UPDATE team_bookings SET booking_status='COMPLETED', join_status='CLOSED' WHERE id=?", completed);

        long next = fixture.form(3);
        teams.join(next, attendee);
        assertEquals("ACTIVE", memberStatus(next, attendee));
    }

    @Test
    void pendingReviewRetainsSlotUntilAnAdministratorRemovesMembership() {
        var fixture = new Fixture();
        long first = fixture.form(3);
        long second = fixture.form(3);
        long attendee = user();
        teams.join(first, attendee);
        teams.revokeExperimentPermission(fixture.admin, attendee);
        assertEquals("PENDING_REVIEW", memberStatus(first, attendee));
        teams.restoreExperimentPermission(fixture.admin, attendee);
        assertEquals("PENDING_REVIEW", memberStatus(first, attendee));
        assertThrows(ReservationConflict.class, () -> teams.join(first, attendee));
        assertThrows(ReservationConflict.class, () -> teams.join(second, attendee));
        assertThrows(ReservationConflict.class,
                () -> teams.create(attendee, fixture.instrument(3), fixture.date, SLOT));
        assertEquals(2, teamCount(first));

        teams.resolveReview(first, fixture.admin, attendee, false);
        assertEquals("LEFT", memberStatus(first, attendee));
        assertEquals(1, teamCount(first));
        teams.join(second, attendee);
        assertEquals("ACTIVE", memberStatus(second, attendee));
    }

    @Test
    void administratorCannotRestoreHistoricalDuplicateUntilOtherMembershipIsReleased() {
        var fixture = new Fixture();
        long first = fixture.form(3);
        long second = fixture.form(3);
        long attendee = user();
        teams.join(first, attendee);
        // Reproduce data that could have existed before the rule was enforced.
        db.update("""
            INSERT INTO team_members (team_booking_id, user_id, member_status, joined_at)
            VALUES (?, ?, 'PENDING_REVIEW', CURRENT_TIMESTAMP)
            """, second, attendee);
        db.update("UPDATE team_bookings SET current_member_count=2 WHERE id=?", second);
        assertThrows(ReservationConflict.class, () -> teams.resolveReview(second, fixture.admin, attendee, true));
        assertEquals("PENDING_REVIEW", memberStatus(second, attendee));
        assertEquals(2, teamCount(second));

        teams.leave(first, attendee);
        teams.resolveReview(second, fixture.admin, attendee, true);
        assertEquals("ACTIVE", memberStatus(second, attendee));
        assertEquals(2, teamCount(second));
    }

    @Test
    void concurrentJoinsWithSeparateConnectionsAllowOnlyOneMembership() throws Exception {
        var fixture = new Fixture();
        long first = fixture.form(3);
        long second = fixture.form(3);
        long attendee = user();
        var firstInserted = new CountDownLatch(1);
        var secondHasPermissionLock = new CountDownLatch(1);
        var allowCommit = new CountDownLatch(1);
        var firstConnection = new AtomicLong();
        var secondConnection = new AtomicLong();

        try (var executor = Executors.newFixedThreadPool(2)) {
            var winner = executor.submit(() -> transaction.execute(ignored -> {
                firstConnection.set(connectionId());
                var result = teams.join(first, attendee);
                firstInserted.countDown();
                await(allowCommit);
                return result;
            }));
            try {
                await(firstInserted);
                var contender = executor.submit(() -> transaction.execute(ignored -> {
                    secondConnection.set(connectionId());
                    db.queryForObject("""
                        SELECT id FROM user_permissions
                        WHERE user_id=? AND permission_type='EXPERIMENT' FOR SHARE
                        """, Long.class, attendee);
                    secondHasPermissionLock.countDown();
                    return teams.join(second, attendee);
                }));
                await(secondHasPermissionLock);
                assertNotEquals(firstConnection.get(), secondConnection.get());
                assertThrows(TimeoutException.class, () -> contender.get(300, TimeUnit.MILLISECONDS));
                allowCommit.countDown();
                assertEquals(first, winner.get(10, TimeUnit.SECONDS).teamId());
                var failure = assertThrows(ExecutionException.class, () -> contender.get(10, TimeUnit.SECONDS));
                assertInstanceOf(ReservationConflict.class, failure.getCause());
            } finally {
                allowCommit.countDown();
            }
        }
        assertEquals("ACTIVE", memberStatus(first, attendee));
        assertNull(memberStatus(second, attendee));
        assertEquals(2, teamCount(first));
        assertEquals(1, teamCount(second));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static long connectionId() {
        return db.queryForObject("SELECT CONNECTION_ID()", Long.class);
    }

    private static String memberStatus(long team, long user) {
        return db.queryForList("SELECT member_status FROM team_members WHERE team_booking_id=? AND user_id=?",
                String.class, team, user).stream().findFirst().orElse(null);
    }

    private static String bookingStatus(long team) {
        return db.queryForObject("SELECT booking_status FROM team_bookings WHERE id=?", String.class, team);
    }

    private static int teamCount(long team) {
        return count("SELECT current_member_count FROM team_bookings WHERE id=?", team);
    }

    private static int count(String sql, Object... args) {
        return db.queryForObject(sql, Integer.class, args);
    }

    private static long user() {
        long id = insert(db, "INSERT INTO users (username) VALUES (?)", UUID.randomUUID().toString());
        db.update("INSERT INTO user_permissions (user_id, permission_type) VALUES (?, 'EXPERIMENT')", id);
        return id;
    }

    private static final class Fixture {
        final long admin = user();
        final LocalDate date = db.queryForObject("SELECT CURRENT_DATE", LocalDate.class).plusDays(3);
        final long category = insert(db, "INSERT INTO instrument_categories (name) VALUES (?)", UUID.randomUUID().toString());

        Fixture() {
            db.update("INSERT INTO user_roles (user_id, role_code) VALUES (?, 'ADMIN')", admin);
        }

        long instrument(int capacity) {
            return P1MySqlIntegrationTest.instrument(db, category, capacity);
        }

        long form(int capacity) {
            return teams.create(user(), instrument(capacity), date, SLOT).teamId();
        }
    }
}
