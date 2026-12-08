package com.rmrx.delvequery.chat.agent;

import java.util.List;

/**
 * One earlier message of the session, given to the agent as context: a user question, or an answer with what a
 * follow-up needs (its SQL, tables and assumptions; not the tool calls).
 */
public record ChatTurn(Role role, String text, String sql, List<String> tables, List<String> assumptions) {

    public enum Role { USER, ASSISTANT }

    public ChatTurn {
        tables = tables == null ? List.of() : List.copyOf(tables);
        assumptions = assumptions == null ? List.of() : List.copyOf(assumptions);
    }

    public static ChatTurn user(String text) {
        return new ChatTurn(Role.USER, text, null, List.of(), List.of());
    }

    /** The text the agent reads for this turn: the answer, then its SQL, tables and assumptions. */
    public String render() {
        if (role == Role.USER) {
            return text;
        }
        StringBuilder s = new StringBuilder(text);
        if (sql != null && !sql.isBlank()) {
            s.append("\n\nSQL:\n").append(sql.strip());
        }
        if (!tables.isEmpty()) {
            s.append("\n\nTables: ").append(String.join(", ", tables));
        }
        if (!assumptions.isEmpty()) {
            s.append("\n\nAssumptions:");
            assumptions.forEach(a -> s.append("\n- ").append(a));
        }
        return s.toString();
    }
}
