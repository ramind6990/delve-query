package com.rmrx.delvequery.chat.ws;

import static com.rmrx.delvequery.user.UserStore.APP_USER;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.security.TokenService;
import com.rmrx.delvequery.user.UserStore;
import org.junit.jupiter.api.AfterEach;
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
 * One question over the chat WebSocket with the real model, printing every frame with its time. Not part of the
 * build: runs only with {@code DELVEQ_CHAT_LIVE=1} (and the dev databases up); the question comes from
 * {@code DELVEQ_CHAT_QUESTION}. Uses its own staff user ({@value #USERNAME}), deleted afterwards with its session.
 * The model's tokens per step are in the log ("Chat ... step N").
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIf("enabled")
class ChatWebSocketLiveDevTest {

    static final String USERNAME = "chat-ws-live";
    static final String DEFAULT_QUESTION = "how many orders do we have in the database?";
    static final Set<String> LAST_FRAMES = Set.of("error", "session_near_limit", "session_cleared");

    static boolean enabled() {
        if (!"1".equals(System.getenv("DELVEQ_CHAT_LIVE"))) {
            return false;
        }
        try (Connection a = DriverManager.getConnection("jdbc:postgresql://localhost:5440/delveq", "delveq", "delveq");
             Connection t = DriverManager.getConnection("jdbc:postgresql://localhost:5441/delveq-ds", "delveq-ds",
                     "delveq-ds")) {
            return a.isValid(2) && t.isValid(2);
        } catch (Exception e) {
            return false;
        }
    }

    @LocalServerPort int port;
    @Autowired Databases databases;
    @Autowired ObjectMapper json;
    @Autowired TokenService tokens;
    @Autowired UserStore users;

    final BlockingQueue<JsonNode> frames = new LinkedBlockingQueue<>();
    WebSocketSession socket;

    @AfterEach
    void tearDown() throws Exception {
        if (socket != null && socket.isOpen()) {
            socket.close();
        }
        databases.app().update("DELETE FROM " + APP_USER + " WHERE username = :u", Map.of("u", USERNAME));
    }

    @Test
    void askOneQuestion() throws Exception {
        databases.app().update("DELETE FROM " + APP_USER + " WHERE username = :u", Map.of("u", USERNAME));
        databases.app().update("INSERT INTO " + APP_USER + " (username, role) VALUES (:u, 'staff')",
                Map.of("u", USERNAME));
        String token = tokens.issue(users.byUsername(USERNAME).orElseThrow()).token();
        String question = System.getenv().getOrDefault("DELVEQ_CHAT_QUESTION", DEFAULT_QUESTION);

        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.setOrigin("http://localhost:4200");
        socket = new StandardWebSocketClient().execute(new TextWebSocketHandler() {
            @Override
            protected void handleTextMessage(WebSocketSession session, TextMessage message) {
                frames.add(json.readTree(message.getPayload()));
            }
        }, headers, URI.create("ws://localhost:" + port + ChatWebSocketConfig.PATH + "?access_token=" + token))
                .get(10, TimeUnit.SECONDS);

        print(0, frames.poll(10, TimeUnit.SECONDS));
        long start = System.nanoTime();
        socket.sendMessage(new TextMessage(json.writeValueAsString(Map.of("type", "ask", "text", question))));

        JsonNode answer = null;
        while (true) {
            JsonNode frame = frames.poll(answer == null ? 300 : 2, TimeUnit.SECONDS);
            if (frame == null) {
                break;
            }
            print((System.nanoTime() - start) / 1_000_000, frame);
            String type = frame.path("type").asString();
            if ("answer".equals(type)) {
                answer = frame;
            }
            if (LAST_FRAMES.contains(type)) {
                break;
            }
        }
        assertThat(answer).as("an answer frame").isNotNull();
    }

    private void print(long ms, JsonNode frame) {
        System.out.printf("%n=== +%,d ms  %s%n%s%n", ms, frame.path("type").asString(), frame.toPrettyString());
    }
}
