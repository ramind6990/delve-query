package com.rmrx.delvequery.chat.session;

import java.util.List;

/**
 * A message of a session as the UI shows it: a user question, or an agent answer with its SQL, tables and
 * assumptions.
 *
 * @param role      {@code user} or {@code assistant}
 * @param status    the agent run's status for an answer ({@code done}, {@code budget_spent}), null for a question
 * @param createdAt ISO timestamp
 */
public record ChatMessage(long id, String role, String text, String sql, List<String> tables,
                          List<String> assumptions, String status, String createdAt) {

    public static final String USER = "user";
    public static final String ASSISTANT = "assistant";

    public ChatMessage {
        tables = tables == null ? List.of() : List.copyOf(tables);
        assumptions = assumptions == null ? List.of() : List.copyOf(assumptions);
    }
}
