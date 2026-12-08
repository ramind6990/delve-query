package com.rmrx.delvequery.chat.session;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.rmrx.delvequery.chat.ChatDatasources;
import com.rmrx.delvequery.chat.agent.ChatAgent;
import com.rmrx.delvequery.chat.agent.ChatListener;
import com.rmrx.delvequery.chat.agent.ChatResult;
import com.rmrx.delvequery.chat.agent.ChatRunStatus;
import com.rmrx.delvequery.chat.agent.ChatTurn;
import com.rmrx.delvequery.chat.session.ChatSessionStore.Session;
import com.rmrx.delvequery.user.AppUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * One chat session per user: the questions and answers the agent gets as context for follow-ups. Not a history:
 * the session is cleared by the user, or by code once it holds {@code delveq.chat.session.max-questions} questions
 * (right after the answer to the last one, so the user still sees it). When only {@code warn-before} questions are
 * left, the user is told the session is nearly full. One question at a time per user. A session is about one
 * datasource, which must have a finished harvest; asking about another one clears it. Independent of the transport.
 */
@Service
public class ChatSessionService {

    private static final Logger log = LoggerFactory.getLogger(ChatSessionService.class);

    /** Where a session stands. */
    public enum ContextState {
        OK, NEAR_LIMIT, CLEARED;

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** Why a session was emptied. */
    public enum ClearReason {
        /** The session reached its number of questions. */
        LIMIT,
        /** The user asked. */
        USER,
        /** The user switched datasource: the earlier answers are about another database. */
        DATASOURCE;

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * The session as the UI opens it.
     *
     * @param datasource the database the session is about
     * @param cleared    set when opening it cleared it (datasource changed), else null
     */
    public record SessionView(String datasource, List<ChatMessage> messages, int questions, int maxQuestions,
                              ContextState state, ClearReason cleared) {
    }

    /** The outcome of a question. */
    public sealed interface TurnResult {
    }

    /**
     * The question and its answer, stored; {@code questions}: the session's questions with this one. {@code state}
     * CLEARED means the session was emptied right after.
     */
    public record Answered(ChatMessage question, ChatMessage answer, int questions, int maxQuestions,
                           ContextState state)
            implements TurnResult {
    }

    /**
     * No answer: nothing was stored.
     *
     * @param code {@code empty}, {@code busy}, {@code no_harvest} (the datasource has no finished harvest),
     *             {@code no_answer} (the agent gave none), {@code failed}
     */
    public record Refused(String code, String message) implements TurnResult {
    }

    private final ChatAgent agent;
    private final ChatSessionStore store;
    private final ChatDatasources datasources;
    private final ChatSessionProperties props;
    private final Map<Long, Boolean> inFlight = new ConcurrentHashMap<>();

    public ChatSessionService(ChatAgent agent, ChatSessionStore store, ChatDatasources datasources,
                              ChatSessionProperties props) {
        this.agent = agent;
        this.store = store;
        this.datasources = datasources;
        this.props = props;
    }

    /** True when the chat can answer about {@code datasource}: it is configured and its harvest is finished. */
    public boolean ready(String datasource) {
        return datasources.isReady(datasource);
    }

    /**
     * The user's session about {@code datasource} (created empty when there is none; cleared when it is about
     * another datasource). Callers check {@link #ready} first.
     */
    public SessionView open(AppUser user, String datasource) {
        Session s = current(user, datasource);
        ClearReason cleared = null;
        if (!s.datasource().equals(datasource)) {
            store.delete(user.id());
            log.info("Chat session of {} cleared: datasource changed from {} to {}", user.username(),
                    s.datasource(), datasource);
            s = current(user, datasource);
            cleared = ClearReason.DATASOURCE;
        }
        List<ChatMessage> messages = store.messages(s.id());
        int questions = questions(messages);
        return new SessionView(datasource, messages, questions, props.maxQuestions(), state(questions), cleared);
    }

    /** True while a question of the user is being answered. */
    public boolean busy(AppUser user) {
        return inFlight.containsKey(user.id());
    }

    /**
     * Answers {@code question} about {@code datasource} with the session's messages as context and stores both.
     * Synchronous (seconds); the listener hears each tool call. A session about another datasource is cleared first.
     */
    public TurnResult ask(AppUser user, String datasource, String question, ChatListener listener) {
        if (question == null || question.isBlank()) {
            return new Refused("empty", "The question is empty.");
        }
        if (!ready(datasource)) {
            return new Refused("no_harvest", noHarvest(datasource));
        }
        if (inFlight.putIfAbsent(user.id(), Boolean.TRUE) != null) {
            return new Refused("busy", "The previous question is still being answered.");
        }
        try {
            SessionView view = open(user, datasource);
            List<ChatTurn> history = view.messages().stream().map(ChatSessionService::turn).toList();
            ChatResult result = agent.ask(datasource, history, question.strip(), listener);
            if (result.output() == null) {
                log.info("Chat session of {}: no answer ({}): {}", user.username(), result.status().key(),
                        result.error());
                return result.status() == ChatRunStatus.FAILED
                        ? new Refused("failed", "The assistant failed: " + result.error())
                        : new Refused("no_answer", "The assistant could not answer ("
                                                   + result.status().key().replace('_', ' ') + "). Try rephrasing.");
            }
            Session s = current(user, datasource);
            ChatSessionStore.Turn stored = store.appendTurn(s.id(), question.strip(), result.output(),
                    result.status().key());
            int questions = view.questions() + 1;
            ContextState state = state(questions);
            if (state == ContextState.CLEARED) {
                store.delete(user.id());
            }
            log.info("Chat session of {}: answered question {} of {} ({}; the run started from {} prompt tokens)",
                    user.username(), questions, props.maxQuestions(), state.key(), result.firstPromptTokens());
            return new Answered(stored.question(), stored.answer(), questions, props.maxQuestions(), state);
        } catch (RuntimeException e) {
            log.error("Chat session of {} failed", user.username(), e);
            return new Refused("failed", "The assistant failed: " + e.getMessage());
        } finally {
            inFlight.remove(user.id());
        }
    }

    /** Empties the user's session; refused (false) while a question is being answered. */
    public boolean clear(AppUser user) {
        if (busy(user)) {
            return false;
        }
        store.delete(user.id());
        log.info("Chat session of {} cleared by the user", user.username());
        return true;
    }

    /** Why the chat cannot answer about {@code datasource}. */
    public static String noHarvest(String datasource) {
        return datasource == null || datasource.isBlank() ? "Choose a datasource to ask about."
                : "There is no finished harvest on '" + datasource + "', so the assistant cannot answer about it yet.";
    }

    private Session current(AppUser user, String datasource) {
        return store.getOrCreate(user.id(), datasource);
    }

    /** {@code questions}: the session's questions so far (with the one just answered). */
    private ContextState state(int questions) {
        if (questions >= props.maxQuestions()) {
            return ContextState.CLEARED;
        }
        return questions >= props.maxQuestions() - props.warnBefore() ? ContextState.NEAR_LIMIT : ContextState.OK;
    }

    private static int questions(List<ChatMessage> messages) {
        return (int) messages.stream().filter(m -> ChatMessage.USER.equals(m.role())).count();
    }

    private static ChatTurn turn(ChatMessage m) {
        return new ChatTurn(ChatMessage.USER.equals(m.role()) ? ChatTurn.Role.USER : ChatTurn.Role.ASSISTANT,
                m.text(), m.sql(), m.tables(), m.assumptions());
    }
}
