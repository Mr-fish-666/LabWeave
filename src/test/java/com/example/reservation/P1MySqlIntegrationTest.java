package com.example.reservation;

import com.example.reservation.domain.ReservationConflict;
import com.example.reservation.domain.TimeSlot;
import com.example.reservation.service.ResourceWorkflowService;
import com.example.reservation.service.TeamWorkflowService;
import com.example.reservation.service.VisitWorkflowService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "RESERVATION_P1_TEST_PASSWORD", matches = ".+")
class P1MySqlIntegrationTest {
    private static final LocalDate DATE = LocalDate.now().plusDays(20);
    private static final TimeSlot SLOT = TimeSlot.MORNING;

    @Test
    void workflowOnIsolatedMySql() throws Exception {
        String port = System.getenv().getOrDefault("RESERVATION_P1_TEST_PORT", "33316");
        if (!port.matches("[0-9]{4,5}") || "3306".equals(port)) {
            throw new IllegalArgumentException("Use a dedicated local MySQL test port");
        }
        try (var context = new SpringApplicationBuilder(ReservationApplication.class).web(WebApplicationType.NONE).run(
                "--spring.datasource.url=jdbc:mysql://127.0.0.1:" + port + "/reservation_p1_test",
                "--spring.datasource.username=reservation_p1_app",
                "--spring.datasource.password=${RESERVATION_P1_TEST_PASSWORD}",
                "--reservation.join-lead-time=PT1H", "--reservation.booking-window-days=36500")) {
            JdbcTemplate db = context.getBean(JdbcTemplate.class);
            TeamWorkflowService teams = context.getBean(TeamWorkflowService.class);
            ResourceWorkflowService resources = context.getBean(ResourceWorkflowService.class);
            VisitWorkflowService visits = context.getBean(VisitWorkflowService.class);
            seedSlots(db);
            var invalidSlot = assertThrows(UncategorizedSQLException.class, () -> db.update(
                    "UPDATE time_slot_definitions SET slot_code = 'MORNING ' WHERE slot_code = 'MORNING'"));
            assertEquals(3819, invalidSlot.getSQLException().getErrorCode());
            assertThrows(IllegalArgumentException.class, () -> TimeSlot.valueOf("MORNING "));
            long leader = user(db);
            long first = user(db);
            long second = user(db);
            long third = user(db);
            long admin = user(db);
            db.update("INSERT INTO user_roles (user_id, role_code) VALUES (?, 'ADMIN')", admin);
            long category = insert(db, "INSERT INTO instrument_categories (name) VALUES (?)", UUID.randomUUID().toString());
            long instrument = instrument(db, category, 2);
            long otherInstrument = instrument(db, category, 2);
            long raceInstrument = instrument(db, category, 1);

            for (int offset : List.of(1, 2, 3)) {
                LocalDate raceDate = DATE.plusDays(offset);
                race(() -> teams.create(leader, raceInstrument, raceDate, SLOT), () -> {
                    resources.setInstrumentMaintenance(admin, raceInstrument, raceDate, SLOT, true, "fixture");
                    return null;
                });
                assertEquals(0, count(db, """
                    SELECT COUNT(*) FROM instrument_slot_occupancy WHERE instrument_id=? AND reservation_date=?
                    """, raceInstrument, raceDate));
                assertEquals(1, count(db, """
                    SELECT COUNT(*) FROM instrument_maintenance
                    WHERE instrument_id=? AND reservation_date=? AND time_slot=? AND maintenance_status='SCHEDULED'
                    """, raceInstrument, raceDate, SLOT.name()));

                // The administrator ID makes the date distinct across repeated runs of this test.
                LocalDate dateForClosure = DATE.plusDays(admin + offset + 3);
                race(() -> teams.create(leader, raceInstrument, dateForClosure, SLOT), () -> {
                    resources.setLabClosure(admin, dateForClosure, SLOT, true, "fixture");
                    return null;
                });
                assertEquals(0, count(db, """
                    SELECT COUNT(*) FROM instrument_slot_occupancy WHERE instrument_id=? AND reservation_date=?
                    """, raceInstrument, dateForClosure));
                assertEquals(1, count(db, """
                    SELECT COUNT(*) FROM lab_closures
                    WHERE created_by=? AND reservation_date=? AND time_slot=? AND closure_status='ACTIVE'
                    """, admin, dateForClosure, SLOT.name()));
            }

            long team = teams.create(leader, instrument, DATE, SLOT).teamId();
            assertEquals(1, count(db, "SELECT COUNT(*) FROM team_members WHERE team_booking_id=? AND user_id=? AND member_status='ACTIVE'", team, leader));
            long competitor = teams.create(second, instrument, DATE, SLOT).teamId();
            long otherLeader = user(db);
            long secondTeam = teams.create(otherLeader, otherInstrument, DATE, SLOT).teamId();

            long facilityCategory = insert(db, "INSERT INTO facility_categories (name, sharing_scope) VALUES (?, 'GLOBAL')", UUID.randomUUID().toString());
            long facility = insert(db, "INSERT INTO facilities (facility_category_id, code, name) VALUES (?, ?, 'fixture')",
                    facilityCategory, UUID.randomUUID().toString());
            long request = resources.requestWhileForming(team, leader, facilityCategory, 1);
            long nextRequest = resources.requestWhileForming(secondTeam, otherLeader, facilityCategory, 1);

            assertEquals(1, race(() -> teams.join(team, first), () -> teams.join(team, third)));
            assertEquals(2, count(db, "SELECT current_member_count FROM team_bookings WHERE id=?", team));
            assertEquals("CONFIRMED", value(db, "SELECT booking_status FROM team_bookings WHERE id=?", team));
            assertEquals("LOST", teams.join(competitor, leader).bookingStatus());
            assertEquals(1, count(db, "SELECT COUNT(*) FROM instrument_slot_occupancy WHERE instrument_id=?", instrument));

            teams.leave(team, leader);
            teams.leave(team, leader);
            assertEquals(1, count(db, "SELECT current_member_count FROM team_bookings WHERE id=?", team));
            teams.join(team, leader);
            assertEquals(1, count(db, "SELECT COUNT(*) FROM team_members WHERE team_booking_id=? AND user_id=?", team, leader));
            teams.revokeExperimentPermission(admin, leader);
            assertEquals("PENDING_REVIEW", value(db, "SELECT member_status FROM team_members WHERE team_booking_id=? AND user_id=?", team, leader));
            assertEquals(2, count(db, "SELECT current_member_count FROM team_bookings WHERE id=?", team));
            db.update("UPDATE user_permissions SET permission_status='ACTIVE' WHERE user_id=? AND permission_type='EXPERIMENT'", leader);
            teams.resolveReview(team, admin, leader, true);
            teams.revokeExperimentPermission(admin, otherLeader);
            assertEquals("PENDING_REVIEW", value(db,
                    "SELECT member_status FROM team_members WHERE team_booking_id=? AND user_id=?", secondTeam, otherLeader));
            teams.restoreExperimentPermission(admin, otherLeader);
            teams.resolveReview(secondTeam, admin, otherLeader, true);
            assertEquals(2, count(db, "SELECT current_member_count FROM team_bookings WHERE id=?", team));
            assertEquals("CONFIRMED", teams.join(secondTeam, second).bookingStatus());

            assertEquals("FULFILLED", value(db, "SELECT request_status FROM team_facility_requests WHERE id=?", request));
            assertEquals("UNAVAILABLE", value(db, "SELECT request_status FROM team_facility_requests WHERE id=?", nextRequest));
            long allocation = db.queryForObject(
                    "SELECT id FROM team_facility_allocations WHERE team_facility_request_id=?", Long.class, request);
            assertThrows(ReservationConflict.class, () -> resources.releaseFacility(admin, secondTeam, allocation));
            resources.releaseFacility(admin, team, allocation);
            resources.releaseFacility(admin, team, allocation);
            assertEquals(0, count(db, "SELECT COUNT(*) FROM facility_slot_occupancy WHERE allocation_id=?", allocation));
            assertEquals(0, count(db, "SELECT COUNT(*) FROM team_facility_allocations WHERE team_facility_request_id=?", nextRequest));
            assertEquals(1, count(db, "SELECT COUNT(*) FROM booking_operation_logs WHERE team_booking_id=? AND operation_type='FACILITY_RELEASED'", team));
            resources.cancelTeamAsAdministrator(admin, team);
            resources.cancelTeamAsAdministrator(admin, team);
            assertEquals(0, count(db, "SELECT COUNT(*) FROM instrument_slot_occupancy WHERE team_booking_id=?", team));
            assertEquals(1, count(db, "SELECT COUNT(*) FROM booking_operation_logs WHERE team_booking_id=? AND operation_type='TEAM_CANCELLED'", team));

            long session = visits.createSession(admin, DATE, SLOT, 1);
            assertThrows(ReservationConflict.class, () -> visits.blockInstrument(session, admin, otherInstrument));
            visits.blockInstrument(session, admin, instrument);
            long blockedTeam = teams.create(leader, instrument, DATE, SLOT).teamId();
            assertEquals("FORMING", teams.join(blockedTeam, first).bookingStatus());

            assertFalse(visits.register(session, leader).waitlisted());
            assertTrue(visits.register(session, first).waitlisted());
            assertTrue(visits.register(session, second).waitlisted());
            assertThrows(ReservationConflict.class, () -> visits.register(session, second));
            db.update("UPDATE user_permissions SET permission_status='REVOKED' WHERE user_id=? AND permission_type='VISIT'", first);
            visits.cancelAttendance(session, leader);
            visits.cancelAttendance(session, leader);
            assertEquals("INELIGIBLE", value(db, "SELECT waitlist_status FROM visit_waitlist WHERE visit_session_id=? AND attendee_user_id=?", session, first));
            assertEquals("PROMOTED", value(db, "SELECT waitlist_status FROM visit_waitlist WHERE visit_session_id=? AND attendee_user_id=?", session, second));
            assertEquals(1, count(db, "SELECT COUNT(*) FROM visit_attendees WHERE visit_session_id=? AND attendee_status='CONFIRMED'", session));

            long seatRace = visits.createSession(admin, DATE, TimeSlot.AFTERNOON, 1);
            assertEquals(2, race(() -> visits.register(seatRace, second),
                    () -> visits.register(seatRace, third)));
            assertEquals(1, count(db, "SELECT COUNT(*) FROM visit_attendees WHERE visit_session_id=? AND attendee_status='CONFIRMED'", seatRace));
            assertEquals(1, count(db, "SELECT COUNT(*) FROM visit_waitlist WHERE visit_session_id=? AND waitlist_status='WAITING'", seatRace));
        }
    }

    public static void main(String[] args) throws Exception {
        if (System.getenv("RESERVATION_P1_TEST_PASSWORD") == null) {
            throw new IllegalStateException("Test credentials are required");
        }
        new P1MySqlIntegrationTest().workflowOnIsolatedMySql();
    }

    private static int race(Callable<?> first, Callable<?> second) throws Exception {
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var threads = Executors.newFixedThreadPool(2)) {
            var tasks = List.of(first, second).stream().map(action -> threads.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    action.call();
                    return 1;
                } catch (ReservationConflict expected) {
                    return 0;
                }
            })).toList();
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            return tasks.get(0).get(15, TimeUnit.SECONDS) + tasks.get(1).get(15, TimeUnit.SECONDS);
        }
    }

    private static void seedSlots(JdbcTemplate db) {
        if (count(db, "SELECT COUNT(*) FROM time_slot_definitions") == 0) {
            db.update("""
                INSERT INTO time_slot_definitions (slot_code, display_name, start_time, end_time, sort_order)
                VALUES ('MORNING','上午','08:00:00','12:00:00',1), ('AFTERNOON','下午','14:00:00','17:00:00',2),
                       ('EVENING','晚上','19:00:00','22:00:00',3)
                """);
        }
    }

    private static long user(JdbcTemplate db) {
        long id = insert(db, "INSERT INTO users (username) VALUES (?)", UUID.randomUUID().toString());
        db.update("INSERT INTO user_permissions (user_id, permission_type) VALUES (?, 'VISIT'), (?, 'EXPERIMENT')", id, id);
        return id;
    }

    static long instrument(JdbcTemplate db, long category, int capacity) {
        return insert(db, "INSERT INTO instruments (category_id, code, name, max_capacity) VALUES (?, ?, 'fixture', ?)",
                category, UUID.randomUUID().toString(), capacity);
    }

    static long insert(JdbcTemplate db, String sql, Object... args) {
        var keys = new org.springframework.jdbc.support.GeneratedKeyHolder();
        db.update(connection -> {
            var statement = connection.prepareStatement(sql, java.sql.Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
            }
            return statement;
        }, keys);
        return java.util.Objects.requireNonNull(keys.getKey()).longValue();
    }

    private static int count(JdbcTemplate db, String sql, Object... arguments) {
        return java.util.Objects.requireNonNull(db.queryForObject(sql, Integer.class, arguments));
    }

    private static String value(JdbcTemplate db, String sql, Object... arguments) {
        return db.queryForObject(sql, String.class, arguments);
    }
}
