package com.example.reservation;

import com.example.reservation.domain.ReservationSlot;
import com.example.reservation.domain.TimeSlot;
import com.example.reservation.service.ResourceWorkflowService;
import com.example.reservation.service.TeamWorkflowService;
import com.example.reservation.service.VisitWorkflowService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import static com.example.reservation.P1MySqlIntegrationTest.insert;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "RESERVATION_P1_TEST_PASSWORD", matches = ".+")
class ReservationSlotLockMySqlIntegrationTest {
    private static ConfigurableApplicationContext context;
    private static JdbcTemplate db;
    private static TransactionTemplate transaction;
    private static TeamWorkflowService teams;
    private static ResourceWorkflowService resources;
    private static VisitWorkflowService visits;

    private final ExecutorService workers = Executors.newFixedThreadPool(4);

    @BeforeAll
    static void startApplication() {
        String port = System.getenv().getOrDefault("RESERVATION_P1_TEST_PORT", "33316");
        if (!port.matches("[0-9]{4,5}") || Integer.parseInt(port) == 3306) {
            throw new IllegalArgumentException("Use a dedicated local MySQL test port");
        }
        context = new SpringApplicationBuilder(ReservationApplication.class).web(WebApplicationType.NONE).run(
                "--spring.datasource.url=jdbc:mysql://127.0.0.1:" + port + "/reservation_p1_test",
                "--spring.datasource.username=reservation_p1_app",
                "--spring.datasource.password=${RESERVATION_P1_TEST_PASSWORD}",
                "--reservation.booking-window-days=36500");
        db = context.getBean(JdbcTemplate.class);
        teams = context.getBean(TeamWorkflowService.class);
        resources = context.getBean(ResourceWorkflowService.class);
        visits = context.getBean(VisitWorkflowService.class);
        transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @AfterEach
    void stopWorkers() {
        workers.shutdownNow();
    }

    @AfterAll
    static void stopApplication() {
        if (context != null) {
            context.close();
        }
    }

    @Test
    void sameKeyWaitsWhileOtherDatesAndSlotsCommit() throws Exception {
        long admin = administrator();
        LocalDate date = testDate(admin);
        visits.createSession(admin, date, TimeSlot.MORNING, 1);

        try (var held = hold(() -> visits.createSession(admin, date, TimeSlot.MORNING, 1))) {
            held.awaitAcquired();
            var same = start(() -> visits.createSession(admin, date, TimeSlot.MORNING, 1));
            same.assertBlockedBy(held.transaction());

            var otherDate = start(() -> visits.createSession(admin, date.plusDays(1), TimeSlot.MORNING, 1));
            assertNotEquals(held.transaction().connectionId(), otherDate.connectionId());
            assertTrue(otherDate.await() > 0);

            var otherSlot = start(() -> visits.createSession(admin, date, TimeSlot.AFTERNOON, 1));
            assertNotEquals(held.transaction().connectionId(), otherSlot.connectionId());
            assertTrue(otherSlot.await() > 0);
            assertFalse(same.result().isDone(), "The same date and slot must still be locked");
            held.close();
            assertTrue(same.await() > 0);
            held.transaction().await();
        }
    }

    @Test
    void concurrentFirstWritersCreateOneLockRow() throws Exception {
        long admin = administrator();
        LocalDate date = testDate(admin);
        assertEquals(0, lockRowCount(date, TimeSlot.EVENING));
        try (var held = hold(() -> visits.createSession(admin, date, TimeSlot.EVENING, 1))) {
            held.awaitAcquired();
            assertEquals(0, lockRowCount(date, TimeSlot.EVENING), "Uncommitted lock row must be invisible");
            var same = start(() -> visits.createSession(admin, date, TimeSlot.EVENING, 1));
            same.assertBlockedBy(held.transaction());
            held.close();
            assertNotEquals(held.transaction().await(), same.await());
        }
        assertEquals(1, lockRowCount(date, TimeSlot.EVENING));
    }

    @Test
    void permissionRevocationSeesTeamCreatedByEarlierTransaction() throws Exception {
        long admin = administrator();
        long creator = user(true);
        long instrument = instrument(2);
        LocalDate date = testDate(admin);
        try (var held = hold(() -> teams.create(creator, instrument, date, TimeSlot.MORNING))) {
            held.awaitAcquired();
            var revoke = start(() -> {
                teams.revokeExperimentPermission(admin, creator);
                return null;
            });
            revoke.assertBlockedBy(held.transaction());
            held.close();
            long team = held.transaction().await().teamId();
            revoke.await();
            assertEquals("PENDING_REVIEW", memberStatus(team, creator));
            assertEquals(1, db.queryForObject("SELECT current_member_count FROM team_bookings WHERE id=?",
                    Integer.class, team));
        }
        assertEquals("REVOKED", experimentStatus(creator));
    }

    @Test
    void revokedUserCannotJoinEvenWhenUpcomingTeamHasADifferentSlotKey() throws Exception {
        long admin = administrator();
        long joining = user(true);
        long instrument = instrument(2);
        LocalDate date = testDate(admin);
        long prior = teams.create(joining, instrument, date, TimeSlot.MORNING).teamId();
        long next = teams.create(user(true), instrument, date.plusDays(1), TimeSlot.MORNING).teamId();
        try (var held = hold(() -> {
            teams.revokeExperimentPermission(admin, joining);
            return null;
        })) {
            held.awaitAcquired();
            var join = start(() -> teams.join(next, joining));
            join.assertBlockedBy(held.transaction());
            held.close();
            assertInstanceOf(AccessDeniedException.class, assertThrows(ExecutionException.class, join::await).getCause());
            held.transaction().await();
        }
        assertEquals("PENDING_REVIEW", memberStatus(prior, joining));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM team_members WHERE team_booking_id=? AND user_id=?",
                Integer.class, next, joining));
    }

    @Test
    void firstGrantsSerializeForTheSameUserWithoutTakingSlotLocks() throws Exception {
        long admin = administrator();
        long secondAdmin = administrator();
        long recipient = user(false);
        LocalDate date = testDate(admin);
        try (var heldSlot = hold(() -> visits.createSession(admin, date, TimeSlot.AFTERNOON, 1))) {
            heldSlot.awaitAcquired();
            try (var grant = hold(() -> {
                teams.grantExperimentPermission(admin, recipient);
                return null;
            })) {
                grant.awaitAcquired();
                assertNotEquals(heldSlot.transaction().connectionId(), grant.transaction().connectionId());
                var duplicate = start(() -> {
                    teams.grantExperimentPermission(secondAdmin, recipient);
                    return null;
                });
                duplicate.assertBlockedBy(grant.transaction());
                grant.close();
                duplicate.await();
            }
            heldSlot.close();
            heldSlot.transaction().await();
        }
        assertEquals(admin, db.queryForObject("""
            SELECT granted_by FROM user_permissions WHERE user_id=? AND permission_type='EXPERIMENT'
            """, Long.class, recipient));
    }

    @Test
    void maintenanceWaitsForCompetingBookingAndCancelsTheCommittedTeam() throws Exception {
        long admin = administrator();
        long creator = user(true);
        long instrument = instrument(1);
        LocalDate date = testDate(admin);
        try (var held = hold(() -> teams.create(creator, instrument, date, TimeSlot.MORNING))) {
            held.awaitAcquired();
            var maintenance = start(() -> {
                resources.setInstrumentMaintenance(admin, instrument, date, TimeSlot.MORNING, true, "fixture");
                return null;
            });
            maintenance.assertBlockedBy(held.transaction());
            held.close();
            var booking = held.transaction().await();
            assertEquals("CONFIRMED", booking.bookingStatus());
            maintenance.await();
            assertEquals("CANCELLED", db.queryForObject(
                    "SELECT booking_status FROM team_bookings WHERE id=?", String.class, booking.teamId()));
        }
        assertEquals(1, db.queryForObject("""
            SELECT COUNT(*) FROM instrument_maintenance WHERE instrument_id=? AND reservation_date=?
            """, Integer.class, instrument, date));
    }

    @Test
    void closingLabBeforeCompetingBookingKeepsTeamForming() throws Exception {
        long admin = administrator();
        long creator = user(true);
        long instrument = instrument(1);
        LocalDate date = testDate(admin);
        try (var held = hold(() -> {
            resources.setLabClosure(admin, date, TimeSlot.EVENING, true, "fixture");
            return null;
        })) {
            held.awaitAcquired();
            var booking = start(() -> teams.create(creator, instrument, date, TimeSlot.EVENING));
            booking.assertBlockedBy(held.transaction());
            held.close();
            assertEquals("FORMING", booking.await().bookingStatus());
            held.transaction().await();
        }
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM instrument_slot_occupancy WHERE instrument_id=?",
                Integer.class, instrument));
    }

    @Test
    void revocationsOfMultipleSlotsCompleteWithDifferentDiscoveryOrders() throws Exception {
        long admin = administrator();
        long first = user(true);
        long second = user(true);
        long instrument = instrument(3);
        LocalDate date = testDate(admin);
        var slots = List.of(new ReservationSlot(date.plusDays(1), TimeSlot.MORNING),
                new ReservationSlot(date, TimeSlot.EVENING), new ReservationSlot(date, TimeSlot.MORNING));
        for (ReservationSlot slot : slots) {
            teams.create(first, instrument, slot.date(), slot.timeSlot());
        }
        for (ReservationSlot slot : slots.reversed()) {
            teams.create(second, instrument, slot.date(), slot.timeSlot());
        }
        try (var earliest = hold(() -> visits.createSession(admin, date, TimeSlot.MORNING, 1))) {
            earliest.awaitAcquired();
            var revokeFirst = start(() -> {
                teams.revokeExperimentPermission(admin, first);
                return null;
            });
            var revokeSecond = start(() -> {
                teams.revokeExperimentPermission(admin, second);
                return null;
            });
            revokeFirst.assertBlockedBy(earliest.transaction());
            revokeSecond.assertBlockedBy(earliest.transaction());
            assertNotEquals(revokeFirst.connectionId(), revokeSecond.connectionId());

            // Both revocations must wait for the earliest slot before taking a later lock.
            var laterDate = start(() -> visits.createSession(admin, date.plusDays(1), TimeSlot.MORNING, 1));
            assertTrue(laterDate.await() > 0);
            var laterSlot = start(() -> visits.createSession(admin, date, TimeSlot.EVENING, 1));
            assertTrue(laterSlot.await() > 0);
            earliest.close();
            earliest.transaction().await();
            revokeFirst.await();
            revokeSecond.await();
        }
        for (long user : List.of(first, second)) {
            assertEquals("REVOKED", experimentStatus(user));
            assertEquals(3, db.queryForObject("""
                SELECT COUNT(*) FROM team_members WHERE user_id=? AND member_status='PENDING_REVIEW'
                """, Integer.class, user));
        }
    }

    private <T> Running<T> start(Supplier<T> action) {
        var connection = new CompletableFuture<Long>();
        Future<T> result = workers.submit(() -> transaction.execute(status -> {
            connection.complete(db.queryForObject("SELECT CONNECTION_ID()", Long.class));
            return action.get();
        }));
        return new Running<>(connection, result);
    }

    private <T> Held<T> hold(Supplier<T> action) {
        var acquired = new CompletableFuture<Void>();
        var release = new CountDownLatch(1);
        var work = start(() -> {
            try {
                T result = action.get();
                acquired.complete(null);
                await(release);
                return result;
            } catch (RuntimeException | Error failure) {
                acquired.completeExceptionally(failure);
                throw failure;
            }
        });
        return new Held<>(work, acquired, release);
    }

    private record Running<T>(CompletableFuture<Long> connection, Future<T> result) {
        long connectionId() throws Exception {
            return connection.get(5, TimeUnit.SECONDS);
        }

        T await() throws Exception {
            return result.get(8, TimeUnit.SECONDS);
        }

        void assertBlockedBy(Running<?> holder) throws Exception {
            assertNotEquals(holder.connectionId(), connectionId());
            assertThrows(TimeoutException.class, () -> result.get(300, TimeUnit.MILLISECONDS));
        }
    }

    private record Held<T>(Running<T> transaction, CompletableFuture<Void> acquired, CountDownLatch release)
            implements AutoCloseable {
        void awaitAcquired() throws Exception {
            acquired.get(8, TimeUnit.SECONDS);
        }

        @Override
        public void close() {
            release.countDown();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(15, TimeUnit.SECONDS), "Test coordination timed out");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    private static long administrator() {
        long id = user(false);
        db.update("INSERT INTO user_roles (user_id, role_code) VALUES (?, 'ADMIN')", id);
        return id;
    }

    private static long user(boolean experiment) {
        long id = insert(db, "INSERT INTO users (username) VALUES (?)", UUID.randomUUID().toString());
        if (experiment) {
            db.update("INSERT INTO user_permissions (user_id, permission_type) VALUES (?, 'EXPERIMENT')", id);
        }
        return id;
    }

    private static long instrument(int capacity) {
        long category = insert(db, "INSERT INTO instrument_categories (name) VALUES (?)", UUID.randomUUID().toString());
        return P1MySqlIntegrationTest.instrument(db, category, capacity);
    }

    private static LocalDate testDate(long admin) {
        return LocalDate.now().plusDays(60 + admin * 3);
    }

    private static int lockRowCount(LocalDate date, TimeSlot slot) {
        return db.queryForObject("SELECT COUNT(*) FROM reservation_slot_locks WHERE reservation_date=? AND time_slot=?",
                Integer.class, date, slot.name());
    }

    private static String memberStatus(long team, long user) {
        return db.queryForObject("SELECT member_status FROM team_members WHERE team_booking_id=? AND user_id=?",
                String.class, team, user);
    }

    private static String experimentStatus(long user) {
        return db.queryForObject("SELECT permission_status FROM user_permissions WHERE user_id=? AND permission_type='EXPERIMENT'",
                String.class, user);
    }
}
