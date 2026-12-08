package com.rmrx.delvequery.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.rmrx.delvequery.chat.ws.ChatWebSocketConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Login and role checks over HTTP on a random port, with the users seeded by the migrations (admin/admin,
 * staff/staff): tokens, {@code /me}, 401 without a token, 403 for STAFF on the admin API, and the chat socket's
 * handshake (token as {@code access_token}).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIf("devDatabasesUp")
class AuthDevDbTest {

    static boolean devDatabasesUp() {
        try (Connection a = DriverManager.getConnection("jdbc:postgresql://localhost:5440/delveq", "delveq", "delveq");
             Connection t = DriverManager.getConnection("jdbc:postgresql://localhost:5441/delveq-ds", "delveq-ds",
                     "delveq-ds")) {
            return a.isValid(2) && t.isValid(2);
        } catch (Exception e) {
            return false;
        }
    }

    @LocalServerPort int port;
    @Autowired ObjectMapper json;

    final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> login(String username, String password) throws Exception {
        String body = json.writeValueAsString(Map.of("username", username, "password", password));
        return http.send(HttpRequest.newBuilder(uri("/api/auth/login")).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private String token(String username, String password) throws Exception {
        HttpResponse<String> response = login(username, password);
        assertThat(response.statusCode()).isEqualTo(200);
        return json.readTree(response.body()).path("token").asString();
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).GET();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    @Test
    void seededUsersLogInWithTheirRole() throws Exception {
        HttpResponse<String> admin = login("admin", "admin");
        assertThat(admin.statusCode()).isEqualTo(200);
        JsonNode body = json.readTree(admin.body());
        assertThat(body.path("token").asString()).isNotBlank();
        assertThat(body.path("expiresAt").asString()).isNotBlank();
        assertThat(body.path("user").path("username").asString()).isEqualTo("admin");
        assertThat(body.path("user").path("role").asString()).isEqualTo("ADMIN");

        HttpResponse<String> staff = login("staff", "staff");
        assertThat(staff.statusCode()).isEqualTo(200);
        assertThat(json.readTree(staff.body()).path("user").path("role").asString()).isEqualTo("STAFF");
    }

    @Test
    void wrongPasswordOrUnknownUserIs401() throws Exception {
        HttpResponse<String> wrong = login("admin", "nope");
        assertThat(wrong.statusCode()).isEqualTo(401);
        assertThat(wrong.body()).isEqualTo(AuthService.WRONG_CREDENTIALS);
        assertThat(login("nobody-here", "admin").statusCode()).isEqualTo(401);
    }

    @Test
    void meNeedsAToken() throws Exception {
        assertThat(get("/api/auth/me", null).statusCode()).isEqualTo(401);
        assertThat(get("/api/auth/me", "not-a-jwt").statusCode()).isEqualTo(401);

        HttpResponse<String> me = get("/api/auth/me", token("staff", "staff"));
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(json.readTree(me.body()).path("username").asString()).isEqualTo("staff");
        assertThat(json.readTree(me.body()).path("role").asString()).isEqualTo("STAFF");
    }

    @Test
    void adminApiIsAdminOnly() throws Exception {
        assertThat(get("/api/harvest/runs/latest", null).statusCode()).isEqualTo(401);
        assertThat(get("/api/harvest/runs/latest", token("staff", "staff")).statusCode()).isEqualTo(403);
        assertThat(get("/api/knowledge/tables", token("staff", "staff")).statusCode()).isEqualTo(403);
        int admin = get("/api/harvest/runs/latest", token("admin", "admin")).statusCode();
        assertThat(admin).isIn(200, 404);
    }

    @Test
    void chatSocketNeedsAToken() throws Exception {
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.setOrigin("http://localhost:4200");
        BlockingQueue<JsonNode> frames = new LinkedBlockingQueue<>();
        TextWebSocketHandler handler = new TextWebSocketHandler() {
            @Override
            protected void handleTextMessage(WebSocketSession session, TextMessage message) {
                frames.add(json.readTree(message.getPayload()));
            }
        };
        URI ws = URI.create("ws://localhost:" + port + ChatWebSocketConfig.PATH);

        assertThatThrownBy(() -> new StandardWebSocketClient().execute(handler, headers, ws).get(10, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class);

        URI withToken = URI.create(ws + "?access_token=" + token("staff", "staff"));
        WebSocketSession socket = new StandardWebSocketClient().execute(handler, headers, withToken)
                .get(10, TimeUnit.SECONDS);
        try {
            socket.sendMessage(new TextMessage("{\"type\": \"open\", \"datasource\": \"no-such-datasource\"}"));
            JsonNode frame = frames.poll(10, TimeUnit.SECONDS);
            assertThat(frame).isNotNull();
            assertThat(frame.path("code").asString()).isEqualTo("no_harvest");
        } finally {
            socket.close();
        }
    }
}
