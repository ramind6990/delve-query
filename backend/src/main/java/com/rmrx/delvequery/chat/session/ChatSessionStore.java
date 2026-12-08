package com.rmrx.delvequery.chat.session;

import static com.rmrx.delvequery.persistence.Databases.APP_SCHEMA;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.chat.agent.output.ChatOutput;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Db;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;

/** A user's chat session ({@code chat_session}) and its messages ({@code chat_message}). */
@Component
public class ChatSessionStore {

    public static final String CHAT_SESSION = APP_SCHEMA + ".chat_session";
    public static final String CHAT_MESSAGE = APP_SCHEMA + ".chat_message";

    private static final String ENSURE = "INSERT INTO " + CHAT_SESSION + """
             (user_id, datasource) VALUES (:userId, :datasource) ON CONFLICT (user_id) DO NOTHING
            """;

    private static final String SESSION = "SELECT id, user_id, datasource FROM " + CHAT_SESSION
                                          + " WHERE user_id = :userId";

    private static final String MESSAGES = """
            SELECT id, role, text, sql, tables, assumptions, status, CAST(created_at AS text) AS created_at
            FROM %s WHERE session_id = :sessionId ORDER BY id
            """.formatted(CHAT_MESSAGE);

    private static final String INSERT_MESSAGE = "INSERT INTO " + CHAT_MESSAGE + """
             (session_id, role, text, sql, tables, assumptions, status)
            VALUES (:sessionId, :role, :text, :sql, :tables, :assumptions, :status)
            RETURNING id, role, text, sql, tables, assumptions, status, CAST(created_at AS text) AS created_at
            """;

    private static final String TOUCH = "UPDATE " + CHAT_SESSION + " SET updated_at = now() WHERE id = :id";

    private static final String DELETE = "DELETE FROM " + CHAT_SESSION + " WHERE user_id = :userId";

    /** A stored question and its answer. */
    public record Turn(ChatMessage question, ChatMessage answer) {
    }

    /** A session row. */
    public record Session(long id, long userId, String datasource) {
    }

    record MessageRow(long id, String role, String text, String sql, String[] tables, String[] assumptions,
                      String status, String createdAt) {

        ChatMessage message() {
            return new ChatMessage(id, role, text, sql, tables == null ? List.of() : Arrays.asList(tables),
                    assumptions == null ? List.of() : Arrays.asList(assumptions), status, createdAt);
        }
    }

    private final Databases databases;

    public ChatSessionStore(Databases databases) {
        this.databases = databases;
    }

    /** The user's session, created (empty, for {@code datasource}) when there is none. */
    public Session getOrCreate(long userId, String datasource) {
        Db app = databases.app();
        app.update(ENSURE, Map.of("userId", userId, "datasource", datasource));
        return app.query(SESSION, Map.of("userId", userId), Rows.of(Session.class)).getFirst();
    }

    public List<ChatMessage> messages(long sessionId) {
        return databases.app().query(MESSAGES, Map.of("sessionId", sessionId), Rows.of(MessageRow.class)).stream()
                .map(MessageRow::message).toList();
    }

    /** Stores a question and its answer in one transaction. */
    public Turn appendTurn(long sessionId, String question, ChatOutput answer, String status) {
        Db app = databases.app();
        ChatMessage[] stored = new ChatMessage[2];
        app.inTransaction(() -> {
            stored[0] = insert(app, sessionId, ChatMessage.USER, question, null, List.of(), List.of(), null);
            stored[1] = insert(app, sessionId, ChatMessage.ASSISTANT, answer.answer(), answer.sql(), answer.tables(),
                    answer.assumptions(), status);
            app.update(TOUCH, Map.of("id", sessionId));
        });
        return new Turn(stored[0], stored[1]);
    }

    /** Deletes the user's session and its messages; true when there was one. */
    public boolean delete(long userId) {
        return databases.app().update(DELETE, Map.of("userId", userId)) > 0;
    }

    private static ChatMessage insert(Db app, long sessionId, String role, String text, String sql,
                                      List<String> tables, List<String> assumptions, String status) {
        Map<String, Object> p = new HashMap<>();
        p.put("sessionId", sessionId);
        p.put("role", role);
        p.put("text", text);
        p.put("sql", sql);
        p.put("tables", tables.toArray(String[]::new));
        p.put("assumptions", assumptions.toArray(String[]::new));
        p.put("status", status);
        return app.query(INSERT_MESSAGE, p, Rows.of(MessageRow.class)).getFirst().message();
    }
}
