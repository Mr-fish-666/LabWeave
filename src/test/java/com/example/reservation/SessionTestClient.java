package com.example.reservation;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class SessionTestClient {
    private static final JsonMapper JSON = new JsonMapper();
    static final String PASSWORD = "Test-password-42";

    private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    private final HttpClient client = HttpClient.newBuilder()
            .cookieHandler(cookies).connectTimeout(Duration.ofSeconds(5)).build();
    private final String baseUrl;
    private String csrf;

    SessionTestClient(int port) {
        baseUrl = "http://127.0.0.1:" + port;
    }

    String refreshCsrf() throws Exception {
        csrf = send("GET", "/auth/csrf", null, Map.of(), 200).path("token").asString();
        return csrf;
    }

    void login(String username) throws Exception {
        refreshCsrf();
        request("POST", "/auth/login", credentials(username, PASSWORD), 200);
        refreshCsrf();
    }

    static String credentials(String username, String password) {
        return JSON.writeValueAsString(Map.of("username", username, "password", password));
    }

    String sessionId() {
        return cookies.getCookieStore().getCookies().stream()
                .filter(cookie -> "JSESSIONID".equals(cookie.getName())).findFirst().orElseThrow().getValue();
    }

    JsonNode request(String method, String path, String body, int status) throws Exception {
        return send(method, path, body, csrf == null ? Map.of() : Map.of("X-CSRF-TOKEN", csrf), status);
    }

    JsonNode send(String method, String path, String body, Map<String, String> headers, int status) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofSeconds(15));
        headers.forEach(request::header);
        var publisher = HttpRequest.BodyPublishers.noBody();
        if (body != null) {
            request.header("Content-Type", "application/json");
            publisher = HttpRequest.BodyPublishers.ofString(body);
        }
        var response = client.send(request.method(method, publisher).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), method + " " + path + ": " + response.body());
        return response.body().isBlank() ? JSON.missingNode() : JSON.readTree(response.body());
    }
}
