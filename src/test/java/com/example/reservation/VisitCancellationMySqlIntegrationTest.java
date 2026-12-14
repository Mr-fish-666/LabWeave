package com.example.reservation;

import com.example.reservation.domain.TimeSlot;
import com.example.reservation.service.VisitWorkflowService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.sql.Statement;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "RESERVATION_P1_TEST_PASSWORD", matches = ".+")
class VisitCancellationMySqlIntegrationTest {
    @Test
    void cancelsAndRebooksWithoutLosingHistoryOrQueueOrder() throws Exception {
        String databasePort = System.getenv().getOrDefault("RESERVATION_P1_TEST_PORT", "33316");
        if (!databasePort.matches("[0-9]{4,5}") || Integer.parseInt(databasePort) == 3306) {
            throw new IllegalArgumentException("Use a dedicated local MySQL test port");
        }
        try (var context = new SpringApplicationBuilder(ReservationApplication.class)
                .web(WebApplicationType.SERVLET)
                .run("--server.address=127.0.0.1", "--server.port=0",
                        "--spring.datasource.url=jdbc:mysql://127.0.0.1:" + databasePort + "/reservation_p1_test",
                        "--spring.datasource.username=reservation_p1_app",
                        "--spring.datasource.password=${RESERVATION_P1_TEST_PASSWORD}")) {
            var db = context.getBean(JdbcTemplate.class);
            var visits = context.getBean(VisitWorkflowService.class);
            var api = new VisitApi(((WebServerApplicationContext) context).getWebServer().getPort());
            long admin = insertVisitor(db);
            db.update("INSERT INTO user_roles (user_id, role_code) VALUES (?, 'ADMIN')", admin);
            long returning = insertVisitor(db);
            long holder = insertVisitor(db);
            long next = insertVisitor(db);
            for (long user : List.of(returning, holder, next)) {
                var client = new SessionTestClient(api.port());
                client.login(db.queryForObject("SELECT username FROM users WHERE id = ?", String.class, user));
                api.clients().put(user, client);
            }
            LocalDate date = LocalDate.now().plusDays(30);

            long attendanceSession = visits.createSession(admin, date, TimeSlot.MORNING, 1);
            api.register(attendanceSession, returning, 201, false);
            api.register(attendanceSession, returning, 409, false);
            api.cancel(attendanceSession, returning, "attendees", 204);
            api.cancel(attendanceSession, returning, "attendees", 204);
            api.register(attendanceSession, returning, 201, false);
            api.register(attendanceSession, returning, 409, false);
            assertEquals(List.of("CANCELLED", "CONFIRMED"), attendeeHistory(db, attendanceSession, returning));

            long confirmedRegistration = db.queryForObject("""
                SELECT registration_id FROM visit_attendees
                WHERE visit_session_id=? AND attendee_user_id=? AND attendee_status='CONFIRMED'
                """, Long.class, attendanceSession, returning);
            var duplicateAttendance = assertThrows(DuplicateKeyException.class, () -> db.update("""
                INSERT INTO visit_attendees (visit_session_id, registration_id, attendee_user_id, attendee_status)
                VALUES (?, ?, ?, 'CONFIRMED')
                """, attendanceSession, confirmedRegistration, returning));
            assertTrue(duplicateAttendance.getMostSpecificCause().getMessage()
                    .contains("uk_visit_attendees_session_active_user"));

            long queueSession = visits.createSession(admin, date, TimeSlot.AFTERNOON, 1);
            api.register(queueSession, returning, 201, false);
            api.cancel(queueSession, returning, "attendees", 204);
            api.register(queueSession, holder, 201, false);
            api.register(queueSession, returning, 201, true);
            api.register(queueSession, next, 201, true);

            // Cancellation through the general route leaves the occupied seat and other queue entries alone.
            api.cancel(queueSession, returning, "attendees", 204);
            assertEquals(List.of("1:CANCELLED"), queueHistory(db, queueSession, returning));
            assertEquals(List.of("2:WAITING"), queueHistory(db, queueSession, next));
            assertEquals(List.of("CONFIRMED"), attendeeHistory(db, queueSession, holder));

            api.register(queueSession, returning, 201, true);
            assertEquals(List.of("1:CANCELLED", "3:WAITING"), queueHistory(db, queueSession, returning));
            api.register(queueSession, returning, 409, false);
            long queuedRegistration = db.queryForObject("""
                SELECT registration_id FROM visit_waitlist
                WHERE visit_session_id=? AND attendee_user_id=? AND waitlist_status='WAITING'
                """, Long.class, queueSession, returning);
            var duplicateWaitlist = assertThrows(DuplicateKeyException.class, () -> db.update("""
                INSERT INTO visit_waitlist (visit_session_id, registration_id, attendee_user_id, queue_position, waitlist_status)
                VALUES (?, ?, ?, 4, 'WAITING')
                """, queueSession, queuedRegistration, returning));
            assertTrue(duplicateWaitlist.getMostSpecificCause().getMessage()
                    .contains("uk_visit_waitlist_session_active_user"));

            // The dedicated route also works once the user has multiple history rows.
            api.cancel(queueSession, returning, "waitlist", 204);
            api.cancel(queueSession, returning, "waitlist", 204);
            api.register(queueSession, returning, 201, true);
            assertEquals(List.of("1:CANCELLED", "3:CANCELLED", "4:WAITING"),
                    queueHistory(db, queueSession, returning));

            api.cancel(queueSession, holder, "attendees", 204);
            assertEquals(List.of("2:PROMOTED"), queueHistory(db, queueSession, next));
            assertEquals(List.of("CONFIRMED"), attendeeHistory(db, queueSession, next));
            assertEquals(List.of("1:CANCELLED", "3:CANCELLED", "4:WAITING"),
                    queueHistory(db, queueSession, returning));
            api.cancel(queueSession, next, "waitlist", 409);

            api.cancel(queueSession, next, "attendees", 204);
            assertEquals(List.of("CANCELLED", "CONFIRMED"), attendeeHistory(db, queueSession, returning));
            assertEquals(List.of("1:CANCELLED", "3:CANCELLED", "4:PROMOTED"),
                    queueHistory(db, queueSession, returning));
            api.register(queueSession, returning, 409, false);
            assertEquals(1, db.queryForObject("""
                SELECT COUNT(*) FROM visit_attendees WHERE visit_session_id=? AND attendee_status='CONFIRMED'
                """, Integer.class, queueSession));
        }
    }

    private static List<String> attendeeHistory(JdbcTemplate db, long session, long user) {
        return db.queryForList("""
            SELECT attendee_status FROM visit_attendees
            WHERE visit_session_id=? AND attendee_user_id=? ORDER BY id
            """, String.class, session, user);
    }

    private static List<String> queueHistory(JdbcTemplate db, long session, long user) {
        return db.queryForList("""
            SELECT CONCAT(queue_position, ':', waitlist_status) FROM visit_waitlist
            WHERE visit_session_id=? AND attendee_user_id=? ORDER BY queue_position
            """, String.class, session, user);
    }

    private static long insertVisitor(JdbcTemplate db) {
        var keys = new GeneratedKeyHolder();
        db.update(connection -> {
            var statement = connection.prepareStatement(
                    "INSERT INTO users (username) VALUES (?)", Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, UUID.randomUUID().toString());
            return statement;
        }, keys);
        long user = java.util.Objects.requireNonNull(keys.getKey()).longValue();
        db.update("INSERT INTO user_credentials (user_id, password_hash) VALUES (?, ?)", user,
                new BCryptPasswordEncoder(4).encode(SessionTestClient.PASSWORD));
        db.update("INSERT INTO user_permissions (user_id, permission_type) VALUES (?, 'VISIT')", user);
        return user;
    }

    private record VisitApi(int port, Map<Long, SessionTestClient> clients) {
        VisitApi(int port) {
            this(port, new HashMap<>());
        }

        void register(long session, long user, int expectedStatus, boolean waitlisted) throws Exception {
            var response = clients.get(user).request("POST", "/visit-sessions/" + session + "/registrations",
                    null, expectedStatus);
            if (expectedStatus == 201) {
                assertEquals(waitlisted, response.path("waitlisted").asBoolean(), response.toString());
            }
        }

        void cancel(long session, long user, String route, int expectedStatus) throws Exception {
            clients.get(user).request("DELETE", "/visit-sessions/" + session + "/" + route + "/me", null, expectedStatus);
        }
    }
}