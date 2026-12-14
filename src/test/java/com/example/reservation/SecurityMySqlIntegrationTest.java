package com.example.reservation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.example.reservation.SessionTestClient.PASSWORD;
import static com.example.reservation.SessionTestClient.credentials;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "RESERVATION_P1_TEST_PASSWORD", matches = ".+")
class SecurityMySqlIntegrationTest {
    @Test
    void sessionAuthorizationAndStrictSlotsWorkThroughHttp() throws Exception {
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
            int port = ((WebServerApplicationContext) context).getWebServer().getPort();
            var db = context.getBean(JdbcTemplate.class);
            var guest = new SessionTestClient(port);
            var admin = new SessionTestClient(port);
            String guestName = UUID.randomUUID().toString();
            String adminName = UUID.randomUUID().toString();

            guest.request("GET", "/auth/me", null, 401);
            guest.request("POST", "/users", credentials(guestName, PASSWORD), 403);
            String preLoginCsrf = guest.refreshCsrf();
            String preLoginSession = guest.sessionId();
            long guestId = guest.request("POST", "/users", credentials(guestName, PASSWORD), 201).path("id").asLong();
            guest.request("POST", "/users", credentials(guestName, PASSWORD), 409);
            assertEquals(List.of("VISIT"), db.queryForList(
                    "SELECT permission_type FROM user_permissions WHERE user_id=? AND permission_status='ACTIVE'",
                    String.class, guestId));
            assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM user_roles WHERE user_id=?", Integer.class, guestId));
            String hash = db.queryForObject("SELECT password_hash FROM user_credentials WHERE user_id=?", String.class, guestId);
            assertTrue(hash.matches("\\$2[aby]\\$12\\$.*") && new BCryptPasswordEncoder().matches(PASSWORD, hash));
            guest.request("POST", "/auth/login", credentials(guestName, "incorrect-password"), 401);
            var principal = guest.request("POST", "/auth/login", credentials(guestName, PASSWORD), 200);
            assertEquals(guestId, principal.path("userId").asLong());
            assertTrue(principal.path("roles").isEmpty());
            assertNotEquals(preLoginSession, guest.sessionId());
            guest.send("POST", "/auth/logout", null, Map.of("X-CSRF-TOKEN", preLoginCsrf), 403);
            guest.refreshCsrf();
            guest.request("GET", "/users/" + guestId, null, 200);

            admin.refreshCsrf();
            long adminId = admin.request("POST", "/users", credentials(adminName, PASSWORD), 201).path("id").asLong();
            db.update("INSERT INTO user_roles (user_id, role_code) VALUES (?, 'ADMIN')", adminId);
            db.update("UPDATE user_permissions SET permission_status='REVOKED' WHERE user_id=?", adminId);
            admin.login(adminName);
            assertEquals("ADMIN", admin.request("GET", "/auth/me", null, 200).path("roles").get(0).asString());
            admin.request("GET", "/users/" + guestId, null, 200);
            guest.request("GET", "/users/" + adminId, null, 403);
            new SessionTestClient(port).send("GET", "/auth/me", null, Map.of("X-User-Id", Long.toString(adminId)), 401);
            String grant = "/admin/users/" + guestId + "/experiment-permission/grant";
            guest.send("POST", grant, null, Map.of("X-CSRF-TOKEN", guest.refreshCsrf(),
                    "X-User-Id", Long.toString(adminId)), 403);

            long category = P1MySqlIntegrationTest.insert(db, "INSERT INTO instrument_categories (name) VALUES (?)",
                    UUID.randomUUID().toString());
            long instrumentId = P1MySqlIntegrationTest.instrument(db, category, 1);
            LocalDate date = db.queryForObject("SELECT CURRENT_DATE", LocalDate.class).plusDays(2);
            String team = "{\"instrumentId\":%d,\"reservationDate\":\"%s\",\"timeSlot\":%s}";
            String maintenance = "{\"reservationDate\":\"%s\",\"timeSlot\":%s,\"scheduled\":true}";
            String closure = "{\"reservationDate\":\"%s\",\"timeSlot\":%s,\"closed\":true}";
            String visit = "{\"visitDate\":\"%s\",\"timeSlot\":%s,\"maxVisitors\":1}";
            guest.request("POST", "/teams", team.formatted(instrumentId, date, "\"MORNING\""), 403);
            admin.request("POST", grant, null, 204);
            admin.request("POST", grant, null, 204);
            assertEquals(adminId, db.queryForObject("""
                    SELECT granted_by FROM user_permissions WHERE user_id=? AND permission_type='EXPERIMENT'
                    """, Long.class, guestId));
            admin.request("POST", "/admin/users/" + guestId + "/experiment-permission/revoke", null, 204);
            guest.request("POST", "/teams", team.formatted(instrumentId, date, "\"MORNING\""), 403);
            admin.request("POST", grant, null, 204);

            for (String invalid : List.of("\"MORNING \"", "0", "\"0\"", "null")) {
                guest.request("POST", "/teams", team.formatted(instrumentId, date, invalid), 400);
                admin.request("POST", "/admin/visit-sessions", visit.formatted(date, invalid), 400);
                admin.request("PUT", "/admin/instruments/" + instrumentId + "/maintenance", maintenance.formatted(date, invalid), 400);
                admin.request("PUT", "/admin/facilities/1/maintenance", maintenance.formatted(date, invalid), 400);
                admin.request("PUT", "/admin/lab-closures", closure.formatted(date, invalid), 400);
            }
            assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM team_bookings WHERE instrument_id=?",
                    Integer.class, instrumentId));
            long teamId = guest.request("POST", "/teams", team.formatted(instrumentId, date, "\"MORNING\""), 201)
                    .path("teamId").asLong();
            assertEquals(date.atTime(7, 0), db.queryForObject("SELECT join_deadline FROM team_bookings WHERE id=?",
                    LocalDateTime.class, teamId));

            long visitId = admin.request("POST", "/admin/visit-sessions", visit.formatted(date, "\"AFTERNOON\""), 201)
                    .path("sessionId").asLong();
            String visitPath = "/visit-sessions/" + visitId;
            new SessionTestClient(port).request("GET", visitPath, null, 401);
            var summary = guest.request("GET", visitPath, null, 200);
            assertEquals(visitId, summary.path("sessionId").asLong());
            assertEquals(0, summary.path("confirmedVisitors").asInt());
            assertFalse(summary.has("attendees"));
            assertFalse(summary.has("queuePosition"));
            assertTrue(guest.request("GET", "/visit-sessions", null, 200).path("sessions").isArray());
            guest.request("GET", "/visit-sessions/" + Long.MAX_VALUE, null, 404);

            String registrations = visitPath + "/registrations";
            guest.request("POST", registrations, "{\"userId\":" + adminId + "}", 400);
            admin.request("POST", registrations, "{\"attendees\":[" + guestId + "]}", 400);
            admin.request("POST", registrations, null, 403);
            guest.request("POST", registrations, "{}", 201);
            assertEquals(guestId, db.queryForObject("""
                SELECT operator_user_id FROM visit_registrations WHERE visit_session_id=?
                """, Long.class, visitId));
            assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM visit_attendees WHERE visit_session_id=? AND attendee_user_id=?",
                    Integer.class, visitId, guestId));
            String visitPermission = "/admin/users/" + guestId + "/visit-permission";
            guest.request("POST", visitPermission + "/revoke", null, 403);
            admin.request("POST", visitPermission + "/revoke", null, 204);
            guest.request("POST", registrations, null, 403);
            admin.request("POST", visitPermission + "/grant", null, 204);
            guest.request("POST", registrations, null, 201);

            guest.send("POST", "/auth/logout", null, Map.of(), 403);
            guest.request("POST", "/auth/logout", null, 204);
            guest.request("GET", "/auth/me", null, 401);
            db.update("UPDATE user_credentials SET account_status='DISABLED' WHERE user_id=?", guestId);
            guest.refreshCsrf();
            guest.request("POST", "/auth/login", credentials(guestName, PASSWORD), 401);
        }
    }
}
