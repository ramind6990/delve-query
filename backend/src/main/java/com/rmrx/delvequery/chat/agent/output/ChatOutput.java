package com.rmrx.delvequery.chat.agent.output;

import java.util.List;

/**
 * The chat agent's final answer (structured output, {@link ChatOutputSchema}).
 *
 * @param answer      the answer for the user, in their language: the result, or why the question cannot be answered
 *                    from this database; it states the business assumptions (the reading of the question, what a
 *                    business term means here) briefly, since the user sees only the answer and the SQL
 * @param sql         the SQL the answer rests on, exactly as run with {@code run_sql}; null when no SQL answers it
 * @param tables      the tables used, {@code schema.relation}
 * @param assumptions what the agent decided on its own: the reading of an ambiguous question, a definition (what
 *                    "revenue" or "active" means here), filters applied by default (soft delete, current rows).
 *                    Not shown to the user; kept with the answer for follow-ups
 */
public record ChatOutput(String answer, String sql, List<String> tables, List<String> assumptions) {

    public ChatOutput {
        tables = tables == null ? List.of() : List.copyOf(tables);
        assumptions = assumptions == null ? List.of() : List.copyOf(assumptions);
    }
}
