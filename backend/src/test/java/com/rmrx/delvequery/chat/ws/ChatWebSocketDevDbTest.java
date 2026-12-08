package com.rmrx.delvequery.chat.ws;

import static com.rmrx.delvequery.user.UserStore.APP_USER;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.rmrx.delvequery.chat.ChatDatasources;
import com.rmrx.delvequery.config.DelveqProperties;
import com.rmrx.delvequery.metadata.agent.ScriptedLlm;
import com.rmrx.delvequery.metadata.batch.DocumentRunStore;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.security.TokenService;
import com.rmrx.delvequery.user.UserStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The chat WebSocket end to end on a random port, with a scripted model and its own staff user
 * ({@value #USERNAME}, deleted afterwards): session on connect, question → progress → answer, clear.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "delveq.agent.llm-retry.attempts=1"})
@EnabledIf("devDatabasesUp")
class ChatWebSocketDevDbTest {

    static final String USERNAME = "chat-ws-test";
    /** A datasource the test declares harvested (no real harvest needed: the model is scripted). */
    static final String DS = "chat-test-ds";

    static boolean devDatabasesUp() {
        try (Connection a = DriverManager.getConnection("jdbc:postgresql://localhost:5440/delveq", "delveq", "delveq");
             Connection t = DriverManager.getConnection("jdbc:postgresql://localhost:5441/delveq-ds", "delveq-ds",
                     "delveq-ds")) {
            return a.isValid(2) && t.isValid(2);
        } catch (Exception e) {
            return false;
        }
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        ScriptedLlm scriptedLlm() {
            return new ScriptedLlm();
        }

        @Bean
        @Primary
        ChatDatasources chatDatasources(DelveqProperties props, DocumentRunStore runs) {
            return new ChatDatasources(props, runs) {
                @Override
                public boolean isReady(String datasource) {
                    return DS.equals(datasource);
                }
            };
        }
    }

    @LocalServerPort int port;
    @Autowired ScriptedLlm llm;
    @Autowired Databases databases;
    @Autowired ObjectMapper json;
    @Autowired TokenService tokens;
    @Autowired UserStore users;

    final BlockingQueue<JsonNode> frames = new LinkedBlockingQueue<>();
    WebSocketSession socket;

    @BeforeEach
    void setUp() throws Exception {
        llm.reset();
        databases.app().update("DELETE FROM " + APP_USER + " WHERE username = :u", Map.of("u", USERNAME));
        databases.app().update("INSERT INTO " + APP_USER + " (username, role) VALUES (:u, 'staff')",
                Map.of("u", USERNAME));
        String token = tokens.issue(users.byUsername(USERNAME).orElseThrow()).token();
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.setOrigin("http://localhost:4200");
        socket = new StandardWebSocketClient().execute(new TextWebSocketHandler() {
            @Override
            protected void handleTextMessage(WebSocketSession session, TextMessage message) {
                frames.add(json.readTree(message.getPayload()));
            }
        }, headers, java.net.URI.create("ws://localhost:" + port + ChatWebSocketConfig.PATH + "?access_token=" + token))
                .get(10, TimeUnit.SECONDS);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (socket != null && socket.isOpen()) {
            socket.close();
        }
        databases.app().update("DELETE FROM " + APP_USER + " WHERE username = :u", Map.of("u", USERNAME));
    }

    private JsonNode next() throws InterruptedException {
        JsonNode frame = frames.poll(10, TimeUnit.SECONDS);
        assertThat(frame).as("a frame within 10 s").isNotNull();
        return frame;
    }

    private void send(String frame) throws Exception {
        socket.sendMessage(new TextMessage(frame));
    }

    @Test
    void sessionQuestionProgressAnswerAndClear() throws Exception {
        send("{\"type\": \"open\", \"datasource\": \"" + DS + "\"}");
        JsonNode session = next();
        assertThat(session.path("type").asString()).isEqualTo("session");
        assertThat(session.path("datasource").asString()).isEqualTo(DS);
        assertThat(session.path("messages").size()).isZero();
        assertThat(session.path("maxQuestions").asInt()).isPositive();

        llm.thenTools("get_table_card", "{\"schema\": \"public\", \"relation\": \"no_such_table\"}")
                .thenAnswer("{\"answer\": \"No such data.\", \"sql\": null, \"tables\": [], \"assumptions\": []}");
        send("{\"type\": \"ask\", \"text\": \"how many unicorns?\", \"datasource\": \"" + DS + "\"}");

        List<JsonNode> got = new ArrayList<>();
        JsonNode f;
        do {
            f = next();
            got.add(f);
        } while (!f.path("type").asString().equals("answer") && !f.path("type").asString().equals("error"));

        assertThat(got).extracting(n -> n.path("type").asString())
                .containsExactly("question", "progress", "progress", "answer");
        assertThat(got.get(0).path("text").asString()).isEqualTo("how many unicorns?");
        assertThat(got.get(1).path("text").asString()).isEqualTo("Thinking");
        assertThat(got.get(2).path("tool").asString()).isEqualTo("get_table_card");
        assertThat(got.get(2).path("text").asString()).isEqualTo("Reading the card of public.no_such_table");
        JsonNode answer = got.get(3);
        assertThat(answer.path("message").path("role").asString()).isEqualTo("assistant");
        assertThat(answer.path("message").path("text").asString()).isEqualTo("No such data.");
        assertThat(answer.path("question").path("text").asString()).isEqualTo("how many unicorns?");
        assertThat(answer.path("state").asString()).isEqualTo("ok");

        send("{\"type\": \"clear\"}");
        JsonNode cleared = next();
        assertThat(cleared.path("type").asString()).isEqualTo("session_cleared");
        assertThat(cleared.path("reason").asString()).isEqualTo("user");
    }

    @Test
    void badFramesGetAnError() throws Exception {
        send("not json");
        assertThat(next().path("code").asString()).isEqualTo("bad_request");
        send("{\"type\": \"ask\", \"text\": \"  \"}");
        assertThat(next().path("code").asString()).isEqualTo("empty");
        send("{\"type\": \"dance\"}");
        assertThat(next().path("code").asString()).isEqualTo("bad_request");
    }

    @Test
    void datasourceWithoutFinishedHarvestIsRefused() throws Exception {
        send("{\"type\": \"open\", \"datasource\": \"not-harvested\"}");
        assertThat(next().path("code").asString()).isEqualTo("no_harvest");
        send("{\"type\": \"ask\", \"text\": \"hi\", \"datasource\": \"not-harvested\"}");
        assertThat(next().path("code").asString()).isEqualTo("no_harvest");
        send("{\"type\": \"ask\", \"text\": \"hi\"}");
        assertThat(next().path("code").asString()).isEqualTo("no_harvest");
        assertThat(llm.calls()).isEmpty();
    }
}
