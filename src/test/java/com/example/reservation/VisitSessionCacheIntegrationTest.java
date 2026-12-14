package com.example.reservation;

import com.example.reservation.domain.ReservationConflict;
import com.example.reservation.domain.TimeSlot;
import com.example.reservation.dto.VisitSessionResponse;
import com.example.reservation.service.VisitSessionQueryService;
import com.example.reservation.service.VisitWorkflowService;
import io.lettuce.core.AclSetuserArgs;
import io.lettuce.core.RedisClient;
import io.lettuce.core.protocol.CommandType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.cache.CacheManager;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.ServerSocket;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.example.reservation.P1MySqlIntegrationTest.insert;
import static com.example.reservation.config.VisitCacheConfiguration.DETAIL;
import static com.example.reservation.config.VisitCacheConfiguration.LIST;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "RESERVATION_P1_TEST_PASSWORD", matches = ".+")
@EnabledIfEnvironmentVariable(named = "RESERVATION_REDIS_TEST_PORT", matches = ".+")
class VisitSessionCacheIntegrationTest {
    private static final String PREFIX = "reservation:v3.6:";
    private static final String LIST_KEY = PREFIX + LIST + "::upcoming";

    private static ConfigurableApplicationContext context;
    private static JdbcTemplate db;
    private static StringRedisTemplate redis;
    private static VisitWorkflowService visits;
    private static VisitSessionQueryService queries;
    private static String redisPort;

    @BeforeAll
    static void start() {
        redisPort = System.getenv("RESERVATION_REDIS_TEST_PORT");
        if (!redisPort.matches("[0-9]{4,5}") || Integer.parseInt(redisPort) == 6379) {
            throw new IllegalArgumentException("Use a dedicated local Redis test port");
        }
        context = application(redisUri(redisPort));
        db = context.getBean(JdbcTemplate.class);
        visits = context.getBean(VisitWorkflowService.class);
        queries = context.getBean(VisitSessionQueryService.class);
        redis = context.getBean(StringRedisTemplate.class);
        db.update("""
            INSERT IGNORE INTO time_slot_definitions (slot_code, display_name, start_time, end_time, sort_order)
            VALUES ('MORNING','上午','08:00:00','12:00:00',1),
                   ('AFTERNOON','下午','14:00:00','17:00:00',2),
                   ('EVENING','晚上','19:00:00','22:00:00',3)
            """);
    }

    @AfterAll
    static void stop() {
        if (context != null) {
            context.close();
        }
    }

    @BeforeEach
    void clearTestCache() {
        CacheManager caches = context.getBean(CacheManager.class);
        caches.getCache(LIST).invalidate();
        caches.getCache(DETAIL).invalidate();
    }

    @Test
    void detailsUseIndependentJsonKeysAndReloadFromMysqlAfterRedisExpiry() throws Exception {
        var fixture = new Fixture();
        long first = fixture.createSession(2);
        long second = fixture.createSession(7);
        assertFalse(redis.hasKey(detailKey(first)));
        assertEquals(2, queries.findSession(first).maxVisitors());
        String firstJson = redis.opsForValue().get(detailKey(first));
        assertNotNull(firstJson);
        assertTrue(firstJson.contains("\"sessionId\":" + first));
        long ttl = redis.getExpire(detailKey(first), TimeUnit.MILLISECONDS);
        assertTrue(ttl > 0 && ttl <= 20_000 && ttl > 15_000);
        assertEquals(7, queries.findSession(second).maxVisitors());
        assertTrue(redis.hasKey(detailKey(second)));

        db.update("UPDATE visit_sessions SET max_visitors=3 WHERE id=?", first);
        assertEquals(2, queries.findSession(first).maxVisitors());
        assertEquals(7, queries.findSession(second).maxVisitors());
        redis.expire(detailKey(first), Duration.ofMillis(70));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (Boolean.TRUE.equals(redis.hasKey(detailKey(first))) && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        assertFalse(redis.hasKey(detailKey(first)));
        assertEquals(3, queries.findSession(first).maxVisitors());
    }

    @Test
    void listSharesUpcomingOpenResultsAndCreationInvalidatesBothRegions() {
        var fixture = new Fixture();
        long visible = fixture.createSession(2);
        long notOpen = fixture.createSession(2);
        long past = visits.createSession(fixture.admin, fixture.today.minusDays(1), TimeSlot.MORNING, 2);
        db.update("UPDATE visit_sessions SET status='CANCELLED' WHERE id=?", notOpen);
        assertFalse(redis.hasKey(LIST_KEY));
        var first = queries.listUpcoming();
        assertTrue(first.sessions().stream().anyMatch(it -> it.sessionId() == visible));
        assertFalse(first.sessions().stream().anyMatch(it -> it.sessionId() == past || it.sessionId() == notOpen));
        queries.findSession(visible);
        assertTrue(redis.hasKey(LIST_KEY));
        assertTrue(redis.hasKey(detailKey(visible)));

        db.update("UPDATE visit_sessions SET max_visitors=4 WHERE id=?", visible);
        assertEquals(first, queries.listUpcoming());
        long created = fixture.createSession(1);
        assertCleared(visible);
        assertTrue(queries.listUpcoming().sessions().stream().anyMatch(it -> it.sessionId() == created));
        assertCounts(queries.findSession(visible), 0, 4, 0);
    }

    @Test
    void registrationWaitlistCancellationAndPromotionEvictAfterCommit() {
        var fixture = new Fixture();
        long session = fixture.createSession(1);
        long holder = user();
        long firstWaiting = user();
        long nextWaiting = user();
        prime(session);
        assertFalse(visits.register(session, holder).waitlisted());
        assertCleared(session);
        assertCounts(prime(session), 1, 0, 0);
        assertTrue(visits.register(session, firstWaiting).waitlisted());
        assertCleared(session);
        assertCounts(prime(session), 1, 0, 1);
        visits.cancelWaitlist(session, firstWaiting);
        assertCleared(session);
        assertCounts(prime(session), 1, 0, 0);
        visits.register(session, firstWaiting);
        visits.register(session, nextWaiting);
        assertCounts(prime(session), 1, 0, 2);
        visits.cancelAttendance(session, holder);
        assertCleared(session);
        assertCounts(queries.findSession(session), 1, 0, 1);
        assertEquals("PROMOTED", db.queryForObject("""
            SELECT waitlist_status FROM visit_waitlist
            WHERE visit_session_id=? AND attendee_user_id=? ORDER BY id DESC LIMIT 1
            """, String.class, session, firstWaiting));
    }

    @Test
    void multiSessionRevocationClearsBothDetailsAndTheList() {
        var fixture = new Fixture();
        long first = fixture.createSession(1);
        long second = fixture.createSession(1);
        long revoked = user();
        long other = user();
        visits.register(first, revoked);
        visits.register(first, other);
        visits.register(second, other);
        visits.register(second, revoked);
        assertCounts(prime(first), 1, 0, 1);
        assertCounts(prime(second), 1, 0, 1);
        visits.revokeVisitPermission(fixture.admin, revoked);
        assertCleared(first);
        assertCleared(second);
        assertCounts(queries.findSession(first), 1, 0, 0);
        assertCounts(queries.findSession(second), 1, 0, 0);
    }

    @Test
    void rollbackPreservesExistingCacheAndCommitClearsOnlyAfterReturningFromDatabaseWork() {
        var fixture = new Fixture();
        long session = fixture.createSession(1);
        long attendee = user();
        prime(session);
        String previous = redis.opsForValue().get(detailKey(session));
        var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        tx.executeWithoutResult(status -> {
            visits.register(session, attendee);
            assertEquals(previous, redis.opsForValue().get(detailKey(session)));
            assertTrue(redis.hasKey(LIST_KEY));
            status.setRollbackOnly();
        });
        assertEquals(previous, redis.opsForValue().get(detailKey(session)));
        assertTrue(redis.hasKey(LIST_KEY));
        assertEquals(0, confirmedInMysql(session));

        tx.executeWithoutResult(status -> {
            visits.register(session, attendee);
            assertEquals(previous, redis.opsForValue().get(detailKey(session)));
            assertTrue(redis.hasKey(LIST_KEY));
        });
        assertCleared(session);
        assertEquals(1, confirmedInMysql(session));
    }

    @Test
    void unavailableRedisFallsBackToMysqlAndDoesNotBreakBookingOrCancellation() throws Exception {
        var fixture = new Fixture();
        long session = fixture.createSession(2);
        int unusedPort;
        try (var probe = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            unusedPort = probe.getLocalPort();
        }
        try (var unavailable = application(redisUri(Integer.toString(unusedPort)))) {
            var fallback = unavailable.getBean(VisitSessionQueryService.class);
            var workflow = unavailable.getBean(VisitWorkflowService.class);
            assertCounts(fallback.findSession(session), 0, 2, 0);
            long attendee = user();
            workflow.register(session, attendee);
            assertCounts(fallback.findSession(session), 1, 1, 0);
            workflow.cancelAttendance(session, attendee);
            assertCounts(fallback.findSession(session), 0, 2, 0);
        }
    }

    @Test
    void redisWriteDeniedStillReturnsMysqlResult() {
        var fixture = new Fixture();
        long session = fixture.createSession(2);
        withDeniedCommand(CommandType.SET, restricted -> {
            assertFalse(redis.hasKey(detailKey(session)));
            assertCounts(restricted.getBean(VisitSessionQueryService.class).findSession(session), 0, 2, 0);
            assertFalse(redis.hasKey(detailKey(session)));
        });
    }

    @Test
    void redisDeleteDeniedDoesNotUndoMysqlAndStaleCacheCannotBypassBookingRules() {
        var fixture = new Fixture();
        long session = fixture.createSession(1);
        long first = user();
        long second = user();
        prime(session);
        withDeniedCommand(CommandType.DEL, restricted -> {
            var workflow = restricted.getBean(VisitWorkflowService.class);
            assertFalse(workflow.register(session, first).waitlisted());
            assertEquals(1, confirmedInMysql(session));
            assertTrue(redis.hasKey(detailKey(session)));
            assertTrue(redis.hasKey(LIST_KEY));
            assertCounts(restricted.getBean(VisitSessionQueryService.class).findSession(session), 0, 1, 0);
            assertThrows(ReservationConflict.class, () -> workflow.register(session, first));
            assertTrue(workflow.register(session, second).waitlisted());
            assertEquals(1, confirmedInMysql(session));
        });
    }

    private static void withDeniedCommand(CommandType command,
                                          java.util.function.Consumer<ConfigurableApplicationContext> test) {
        String account = "reservation_test_" + UUID.randomUUID().toString().replace("-", "");
        String password = UUID.randomUUID().toString();
        try (var client = RedisClient.create(redisUri(redisPort)); var connection = client.connect()) {
            var redisAcl = connection.sync();
            assertEquals("OK", redisAcl.aclSetuser(account,
                    new AclSetuserArgs().on().addPassword(password).allKeys().allCommands().removeCommand(command)));
            try (var restricted = application("redis://" + account + ":" + password + "@127.0.0.1:" + redisPort + "/15")) {
                test.accept(restricted);
            } finally {
                assertEquals(1L, redisAcl.aclDeluser(account));
            }
        }
    }

    private static ConfigurableApplicationContext application(String url) {
        String port = System.getenv().getOrDefault("RESERVATION_P1_TEST_PORT", "33316");
        if (!port.matches("[0-9]{4,5}") || Integer.parseInt(port) == 3306) {
            throw new IllegalArgumentException("Use a dedicated local MySQL test port");
        }
        return new SpringApplicationBuilder(ReservationApplication.class).web(WebApplicationType.NONE).run(
                "--spring.datasource.url=jdbc:mysql://127.0.0.1:" + port + "/reservation_p1_test",
                "--spring.datasource.username=reservation_p1_app",
                "--spring.datasource.password=${RESERVATION_P1_TEST_PASSWORD}",
                "--spring.data.redis.url=" + url,
                "--spring.data.redis.connect-timeout=500ms", "--spring.data.redis.timeout=1s");
    }

    private static String redisUri(String port) {
        return "redis://127.0.0.1:" + port + "/15";
    }

    private static VisitSessionResponse prime(long session) {
        queries.listUpcoming();
        return queries.findSession(session);
    }

    private static String detailKey(long session) {
        return PREFIX + DETAIL + "::" + session;
    }

    private static void assertCleared(long session) {
        assertFalse(redis.hasKey(LIST_KEY));
        assertFalse(redis.hasKey(detailKey(session)));
    }

    private static void assertCounts(VisitSessionResponse response, long confirmed, long remaining, long waiting) {
        assertEquals(confirmed, response.confirmedVisitors());
        assertEquals(remaining, response.remainingSeats());
        assertEquals(waiting, response.waitlistCount());
    }

    private static int confirmedInMysql(long session) {
        return db.queryForObject("""
            SELECT COUNT(*) FROM visit_attendees WHERE visit_session_id=? AND attendee_status='CONFIRMED'
            """, Integer.class, session);
    }

    private static long user() {
        long id = insert(db, "INSERT INTO users (username) VALUES (?)", UUID.randomUUID().toString());
        db.update("INSERT INTO user_permissions (user_id, permission_type) VALUES (?, 'VISIT')", id);
        return id;
    }

    private static final class Fixture {
        final long admin = user();
        final LocalDate today = db.queryForObject("SELECT CURRENT_DATE", LocalDate.class);

        Fixture() {
            db.update("INSERT INTO user_roles (user_id, role_code) VALUES (?, 'ADMIN')", admin);
        }

        long createSession(int capacity) {
            return visits.createSession(admin, today.plusDays(60 + admin), TimeSlot.MORNING, capacity);
        }
    }
}
