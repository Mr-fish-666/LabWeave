package com.example.reservation;

import com.example.reservation.domain.TimeSlot;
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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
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
class VisitPermissionMySqlIntegrationTest {
    private static ConfigurableApplicationContext context;
    private static JdbcTemplate db;
    private static VisitWorkflowService visits;
    private static TransactionTemplate tx;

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
        visits = context.getBean(VisitWorkflowService.class);
        tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        db.update("""
            INSERT IGNORE INTO time_slot_definitions (slot_code, display_name, start_time, end_time, sort_order)
            VALUES ('MORNING','上午','08:00:00','12:00:00',1),
                   ('AFTERNOON','下午','14:00:00','17:00:00',2), ('EVENING','晚上','19:00:00','22:00:00',3)
            """);
    }

    @AfterAll
    static void stop() {
        if (context != null) {
            context.close();
        }
    }

    @Test
    void revokingWaitingPreservesQueuePositionAndGrantAllowsOnlyANewEntry() {
        var fixture = new Fixture();
        long session = fixture.session();
        long holder = user();
        long first = user();
        long next = user();
        assertFalse(visits.register(session, holder).waitlisted());
        assertTrue(visits.register(session, first).waitlisted());
        assertTrue(visits.register(session, next).waitlisted());

        visits.revokeVisitPermission(fixture.admin, first);
        assertEquals(List.of("1:INELIGIBLE"), queue(session, first));
        assertEquals(List.of("2:WAITING"), queue(session, next));
        assertEquals(List.of("CONFIRMED"), attendance(session, holder));
        assertEquals("REVOKED", permission(first));
        LocalDateTime revokedAt = db.queryForObject("""
            SELECT revoked_at FROM user_permissions WHERE user_id=? AND permission_type='VISIT'
            """, LocalDateTime.class, first);
        assertNotNull(revokedAt);
        long anotherAdmin = administrator();
        visits.revokeVisitPermission(anotherAdmin, first);
        assertEquals(fixture.admin, db.queryForObject("""
            SELECT revoked_by FROM user_permissions WHERE user_id=? AND permission_type='VISIT'
            """, Long.class, first));
        assertEquals(revokedAt, db.queryForObject("""
            SELECT revoked_at FROM user_permissions WHERE user_id=? AND permission_type='VISIT'
            """, LocalDateTime.class, first));
        assertThrows(AccessDeniedException.class, () -> visits.register(session, first));

        visits.grantVisitPermission(fixture.admin, first);
        assertEquals("ACTIVE", permission(first));
        assertEquals(List.of("1:INELIGIBLE"), queue(session, first));
        assertTrue(visits.register(session, first).waitlisted());
        assertEquals(List.of("1:INELIGIBLE", "3:WAITING"), queue(session, first));
        visits.cancelAttendance(session, holder);
        assertEquals(List.of("2:PROMOTED"), queue(session, next));
        assertEquals(List.of("1:INELIGIBLE", "3:WAITING"), queue(session, first));
    }

    @Test
    void revokingConfirmedSkipsIneligibleCandidatesAndLeavesStartedVisitsAlone() {
        var fixture = new Fixture();
        long holder = user();
        long expired = user();
        long eligible = user();
        long later = user();
        long future = fixture.session();
        long past = visits.createSession(fixture.admin, databaseDate().minusDays(1), TimeSlot.MORNING, 1);
        long pastWaitlist = visits.createSession(fixture.admin, databaseDate().minusDays(1), TimeSlot.AFTERNOON, 1);
        visits.register(past, holder);
        visits.register(pastWaitlist, eligible);
        visits.register(pastWaitlist, holder);
        visits.register(future, holder);
        visits.register(future, expired);
        visits.register(future, eligible);
        visits.register(future, later);
        db.update("""
            UPDATE user_permissions SET valid_from=CURRENT_DATE - INTERVAL 2 DAY, valid_until=CURRENT_DATE - INTERVAL 1 DAY
            WHERE user_id=? AND permission_type='VISIT'
            """, expired);

        visits.revokeVisitPermission(fixture.admin, holder);
        assertEquals(List.of("CANCELLED"), attendance(future, holder));
        assertEquals(List.of("1:INELIGIBLE"), queue(future, expired));
        assertEquals(List.of("2:PROMOTED"), queue(future, eligible));
        assertEquals(List.of("CONFIRMED"), attendance(future, eligible));
        assertEquals(List.of("3:WAITING"), queue(future, later));
        assertEquals(List.of("CONFIRMED"), attendance(past, holder));
        assertEquals(List.of("1:WAITING"), queue(pastWaitlist, holder));

        visits.grantVisitPermission(fixture.admin, holder);
        assertEquals(List.of("CANCELLED"), attendance(future, holder));
        assertTrue(visits.register(future, holder).waitlisted());
        assertEquals(List.of("4:WAITING"), queue(future, holder));
    }

    @Test
    void registrationAndRevocationSerializeInBothOrders() throws Exception {
        var fixture = new Fixture();
        long session = fixture.session();
        long registering = user();
        long revoking = user();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var held = new CountDownLatch(1);
            var started = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var firstConnection = new AtomicLong();
            var secondConnection = new AtomicLong();
            var registration = executor.submit(() -> tx.execute(ignored -> {
                firstConnection.set(connectionId());
                var result = visits.register(session, registering);
                held.countDown();
                await(release);
                return result;
            }));
            try {
                await(held);
                var revocation = executor.submit(() -> tx.executeWithoutResult(ignored -> {
                    secondConnection.set(connectionId());
                    started.countDown();
                    visits.revokeVisitPermission(fixture.admin, registering);
                }));
                await(started);
                assertNotEquals(firstConnection.get(), secondConnection.get());
                assertThrows(TimeoutException.class, () -> revocation.get(300, TimeUnit.MILLISECONDS));
                release.countDown();
                assertFalse(registration.get(10, TimeUnit.SECONDS).waitlisted());
                revocation.get(10, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
            assertEquals(List.of("CANCELLED"), attendance(session, registering));

            var revoked = new CountDownLatch(1);
            var commit = new CountDownLatch(1);
            var revocation = executor.submit(() -> tx.executeWithoutResult(ignored -> {
                visits.revokeVisitPermission(fixture.admin, revoking);
                revoked.countDown();
                await(commit);
            }));
            try {
                await(revoked);
                var lateRegistration = executor.submit(() -> visits.register(session, revoking));
                assertThrows(TimeoutException.class, () -> lateRegistration.get(300, TimeUnit.MILLISECONDS));
                commit.countDown();
                revocation.get(10, TimeUnit.SECONDS);
                assertInstanceOf(AccessDeniedException.class, assertThrows(ExecutionException.class,
                        () -> lateRegistration.get(10, TimeUnit.SECONDS)).getCause());
            } finally {
                commit.countDown();
            }
        }
        assertTrue(attendance(session, revoking).isEmpty());
        assertTrue(queue(session, revoking).isEmpty());
    }

    @Test
    void overlappingRevocationsCanPromoteWithoutTakingCandidatePermissionLock() throws Exception {
        var fixture = new Fixture();
        long laterSession = fixture.session();
        long earlierSession = visits.createSession(fixture.admin, fixture.date.minusDays(1), TimeSlot.EVENING, 1);
        long first = user();
        long second = user();
        long finalCandidate = user();
        visits.register(laterSession, first);
        visits.register(laterSession, second);
        visits.register(laterSession, finalCandidate);
        visits.register(earlierSession, second);
        visits.register(earlierSession, first);
        visits.register(earlierSession, finalCandidate);

        var secondPermissionHeld = new CountDownLatch(1);
        var firstProcessed = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        var firstCommit = new CountDownLatch(1);
        var firstConnection = new AtomicLong();
        var secondConnection = new AtomicLong();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var revokeSecond = executor.submit(() -> tx.executeWithoutResult(ignored -> {
                secondConnection.set(connectionId());
                db.queryForObject("""
                    SELECT id FROM user_permissions WHERE user_id=? AND permission_type='VISIT' FOR UPDATE
                    """, Long.class, second);
                secondPermissionHeld.countDown();
                await(firstProcessed);
                secondStarted.countDown();
                visits.revokeVisitPermission(fixture.admin, second);
            }));
            try {
                await(secondPermissionHeld);
                var revokeFirst = executor.submit(() -> tx.executeWithoutResult(ignored -> {
                    firstConnection.set(connectionId());
                    visits.revokeVisitPermission(fixture.admin, first);
                    assertEquals(List.of("1:PROMOTED"), queue(laterSession, second));
                    firstProcessed.countDown();
                    await(firstCommit);
                }));
                await(firstProcessed);
                await(secondStarted);
                assertNotEquals(firstConnection.get(), secondConnection.get());
                assertThrows(TimeoutException.class, () -> revokeSecond.get(300, TimeUnit.MILLISECONDS));
                firstCommit.countDown();
                revokeFirst.get(10, TimeUnit.SECONDS);
                revokeSecond.get(10, TimeUnit.SECONDS);
            } finally {
                firstProcessed.countDown();
                firstCommit.countDown();
            }
        }
        assertEquals(List.of("CANCELLED"), attendance(laterSession, first));
        assertEquals(List.of("CANCELLED"), attendance(laterSession, second));
        assertEquals(List.of("CANCELLED"), attendance(earlierSession, second));
        assertEquals(List.of("1:INELIGIBLE"), queue(earlierSession, first));
        assertEquals(List.of("CONFIRMED"), attendance(laterSession, finalCandidate));
        assertEquals(List.of("CONFIRMED"), attendance(earlierSession, finalCandidate));
    }

    @Test
    void databaseTimeoutAfterEarlierSessionCleanupRollsBackPermissionAndPromotion() throws Exception {
        var fixture = new Fixture();
        long first = fixture.session();
        long second = visits.createSession(fixture.admin, fixture.date, TimeSlot.AFTERNOON, 1);
        long holder = user();
        long waiting = user();
        visits.register(first, holder);
        visits.register(second, holder);
        visits.register(first, waiting);
        long blockedRow = db.queryForObject("""
            SELECT id FROM visit_attendees WHERE visit_session_id=? AND attendee_user_id=?
            """, Long.class, second, holder);
        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        try (var executor = Executors.newSingleThreadExecutor()) {
            var rowLock = executor.submit(() -> tx.executeWithoutResult(ignored -> {
                db.queryForObject("SELECT id FROM visit_attendees WHERE id=? FOR UPDATE", Long.class, blockedRow);
                held.countDown();
                await(release);
            }));
            try {
                await(held);
                var failure = assertThrows(DataAccessException.class, () -> tx.executeWithoutResult(ignored -> {
                    int originalTimeout = db.queryForObject("SELECT @@innodb_lock_wait_timeout", Integer.class);
                    db.execute("SET SESSION innodb_lock_wait_timeout=1");
                    try {
                        visits.revokeVisitPermission(fixture.admin, holder);
                    } finally {
                        db.execute("SET SESSION innodb_lock_wait_timeout=" + originalTimeout);
                    }
                }));
                assertEquals(1205, assertInstanceOf(SQLException.class, failure.getMostSpecificCause()).getErrorCode());
            } finally {
                release.countDown();
            }
            rowLock.get(10, TimeUnit.SECONDS);
        }
        assertEquals("ACTIVE", permission(holder));
        assertEquals(List.of("CONFIRMED"), attendance(first, holder));
        assertEquals(List.of("CONFIRMED"), attendance(second, holder));
        assertEquals(List.of("1:WAITING"), queue(first, waiting));
        assertTrue(attendance(first, waiting).isEmpty());
    }

    private static List<String> attendance(long session, long user) {
        return db.queryForList("""
            SELECT attendee_status FROM visit_attendees
            WHERE visit_session_id=? AND attendee_user_id=? ORDER BY id
            """, String.class, session, user);
    }

    private static List<String> queue(long session, long user) {
        return db.queryForList("""
            SELECT CONCAT(queue_position, ':', waitlist_status) FROM visit_waitlist
            WHERE visit_session_id=? AND attendee_user_id=? ORDER BY queue_position
            """, String.class, session, user);
    }

    private static String permission(long user) {
        return db.queryForObject("SELECT permission_status FROM user_permissions WHERE user_id=? AND permission_type='VISIT'",
                String.class, user);
    }

    private static long user() {
        long id = insert(db, "INSERT INTO users (username) VALUES (?)", UUID.randomUUID().toString());
        db.update("INSERT INTO user_permissions (user_id, permission_type) VALUES (?, 'VISIT')", id);
        return id;
    }

    private static long administrator() {
        long id = user();
        db.update("INSERT INTO user_roles (user_id, role_code) VALUES (?, 'ADMIN')", id);
        return id;
    }

    private static LocalDate databaseDate() {
        return db.queryForObject("SELECT CURRENT_DATE", LocalDate.class);
    }

    private static long connectionId() {
        return db.queryForObject("SELECT CONNECTION_ID()", Long.class);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS), "Timed out waiting for concurrent transaction");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static final class Fixture {
        final long admin = administrator();
        final LocalDate date = databaseDate().plusDays(300 + admin * 2);

        long session() {
            return visits.createSession(admin, date, TimeSlot.MORNING, 1);
        }
    }
}
