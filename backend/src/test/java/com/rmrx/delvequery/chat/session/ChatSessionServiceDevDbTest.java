package com.rmrx.delvequery.chat.session;

import static com.rmrx.delvequery.chat.session.ChatSessionStore.CHAT_SESSION;
import static com.rmrx.delvequery.user.UserStore.APP_USER;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.rmrx.delvequery.chat.ChatDatasources;
import com.rmrx.delvequery.chat.agent.ChatListener;
import com.rmrx.delvequery.chat.session.ChatSessionService.Answered;
import com.rmrx.delvequery.chat.session.ChatSessionService.ClearReason;
import com.rmrx.delvequery.chat.session.ChatSessionService.ContextState;
import com.rmrx.delvequery.chat.session.ChatSessionService.Refused;
import com.rmrx.delvequery.chat.session.ChatSessionService.TurnResult;
import com.rmrx.delvequery.config.DelveqProperties;
import com.rmrx.delvequery.metadata.agent.ScriptedLlm;
import com.rmrx.delvequery.metadata.agent.llm.LlmClient;
import com.rmrx.delvequery.metadata.batch.DocumentRunStore;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.user.AppUser;
import com.rmrx.delvequery.user.UserStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * The chat session on the dev application database with a scripted model: turns stored and given back as context,
 * the question limit (near, then cleared), failed runs, one question at a time, datasource change and readiness, user
 * clear. Readiness is stubbed (no harvest needed). Uses
 * its own user ({@value #USERNAME}), deleted afterwards with its session.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "delveq.agent.llm-retry.attempts=1",
        "delveq.chat.session.max-questions=3", "delveq.chat.session.warn-before=1"})
@EnabledIf("devDatabasesUp")
class ChatSessionServiceDevDbTest {

    static final String USERNAME = "chat-session-test";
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

    @Autowired ChatSessionService service;
    @Autowired ScriptedLlm llm;
    @Autowired Databases databases;
    @Autowired UserStore users;

    AppUser user;

    @BeforeEach
    void setUp() {
        llm.reset();
        databases.app().update("DELETE FROM " + APP_USER + " WHERE username = :u", Map.of("u", USERNAME));
        databases.app().update("INSERT INTO " + APP_USER + " (username, role) VALUES (:u, 'staff')",
                Map.of("u", USERNAME));
        user = users.byUsername(USERNAME).orElseThrow();
    }

    @AfterEach
    void tearDown() {
        databases.app().update("DELETE FROM " + APP_USER + " WHERE username = :u", Map.of("u", USERNAME));
    }

    /** A final answer. */
    private void answer(String text) {
        llm.then(m -> new LlmClient.Reply(AssistantMessage.builder().content("""
                {"answer": "%s", "sql": null, "tables": [], "assumptions": ["a reading"]}""".formatted(text))
                .build(), 100, 10, 0));
    }

    @Test
    void storesTurnsAndGivesThemBackAsContext() {
        answer("There are 1000 orders.");
        answer("There are 500 per year.");

        TurnResult first = service.ask(user, DS, "how many orders?", ChatListener.NONE);
        TurnResult second = service.ask(user, DS, "and per year?", ChatListener.NONE);

        assertThat(first).isInstanceOfSatisfying(Answered.class, a -> {
            assertThat(a.state()).isEqualTo(ContextState.OK);
            assertThat(a.question().text()).isEqualTo("how many orders?");
            assertThat(a.answer().text()).isEqualTo("There are 1000 orders.");
            assertThat(a.answer().assumptions()).containsExactly("a reading");
            assertThat(a.questions()).isEqualTo(1);
            assertThat(a.maxQuestions()).isEqualTo(3);
        });
        assertThat(second).isInstanceOf(Answered.class);
        List<Message> sent = llm.calls().get(1).messages();
        assertThat(sent).hasSize(4);
        assertThat(sent.get(1)).isInstanceOf(UserMessage.class);
        assertThat(sent.get(1).getText()).isEqualTo("how many orders?");
        assertThat(sent.get(2)).isInstanceOf(AssistantMessage.class);
        assertThat(sent.get(2).getText()).startsWith("There are 1000 orders.").contains("- a reading");
        assertThat(sent.get(3).getText()).isEqualTo("and per year?");

        ChatSessionService.SessionView view = service.open(user, DS);
        assertThat(view.messages()).extracting(ChatMessage::role)
                .containsExactly("user", "assistant", "user", "assistant");
        assertThat(view.cleared()).isNull();
        assertThat(view.questions()).isEqualTo(2);
    }

    @Test
    void warnsNearTheLimitThenClearsAtIt() {
        answer("first");
        answer("second");
        answer("third");

        TurnResult ok = service.ask(user, DS, "q1", ChatListener.NONE);
        TurnResult near = service.ask(user, DS, "q2", ChatListener.NONE);
        assertThat(service.open(user, DS).state()).isEqualTo(ContextState.NEAR_LIMIT);
        TurnResult full = service.ask(user, DS, "q3", ChatListener.NONE);

        assertThat(ok).isInstanceOfSatisfying(Answered.class,
                a -> assertThat(a.state()).isEqualTo(ContextState.OK));
        assertThat(near).isInstanceOfSatisfying(Answered.class,
                a -> assertThat(a.state()).isEqualTo(ContextState.NEAR_LIMIT));
        assertThat(full).isInstanceOfSatisfying(Answered.class, a -> {
            assertThat(a.state()).isEqualTo(ContextState.CLEARED);
            assertThat(a.questions()).isEqualTo(3);
            assertThat(a.answer().text()).isEqualTo("third");
        });
        assertThat(service.open(user, DS).messages()).isEmpty();
    }

    @Test
    void failedRunStoresNothing() {
        llm.thenThrow(new IllegalArgumentException("bad request"));

        TurnResult result = service.ask(user, DS, "anything", ChatListener.NONE);

        assertThat(result).isInstanceOfSatisfying(Refused.class, r -> assertThat(r.code()).isEqualTo("failed"));
        assertThat(service.open(user, DS).messages()).isEmpty();
    }

    @Test
    void oneQuestionAtATime() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        llm.then(m -> {
            started.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new LlmClient.Reply(AssistantMessage.builder().content(
                    "{\"answer\": \"done\", \"sql\": null, \"tables\": [], \"assumptions\": []}").build(), 100, 10, 0);
        });
        CompletableFuture<TurnResult> first = CompletableFuture.supplyAsync(
                () -> service.ask(user, DS, "slow question", ChatListener.NONE));
        assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();

        assertThat(service.busy(user)).isTrue();
        assertThat(service.ask(user, DS, "second", ChatListener.NONE))
                .isInstanceOfSatisfying(Refused.class, r -> assertThat(r.code()).isEqualTo("busy"));
        assertThat(service.clear(user)).isFalse();

        release.countDown();
        assertThat(first.get(10, TimeUnit.SECONDS)).isInstanceOf(Answered.class);
        assertThat(service.busy(user)).isFalse();
        assertThat(service.clear(user)).isTrue();
        assertThat(service.open(user, DS).messages()).isEmpty();
    }

    @Test
    void emptyQuestionIsRefused() {
        assertThat(service.ask(user, DS, "  ", ChatListener.NONE))
                .isInstanceOfSatisfying(Refused.class, r -> assertThat(r.code()).isEqualTo("empty"));
        assertThat(llm.calls()).isEmpty();
    }

    @Test
    void datasourceWithoutFinishedHarvestIsRefused() {
        assertThat(service.ask(user, "not-harvested", "anything", ChatListener.NONE))
                .isInstanceOfSatisfying(Refused.class, r -> {
                    assertThat(r.code()).isEqualTo("no_harvest");
                    assertThat(r.message()).contains("not-harvested");
                });
        assertThat(llm.calls()).isEmpty();
    }

    @Test
    void theModelIsToldTheDatasource() {
        answer("answer");
        service.ask(user, DS, "q", ChatListener.NONE);
        assertThat(llm.calls().getFirst().messages().getFirst().getText()).endsWith("Database: " + DS);
    }

    @Test
    void sessionOfAnotherDatasourceIsCleared() {
        answer("answer");
        service.ask(user, DS, "q", ChatListener.NONE);
        databases.app().update("UPDATE " + CHAT_SESSION + " SET datasource = 'another' WHERE user_id = :id",
                Map.of("id", user.id()));

        ChatSessionService.SessionView view = service.open(user, DS);

        assertThat(view.cleared()).isEqualTo(ClearReason.DATASOURCE);
        assertThat(view.messages()).isEmpty();
        assertThat(service.open(user, DS).cleared()).isNull();
    }
}
