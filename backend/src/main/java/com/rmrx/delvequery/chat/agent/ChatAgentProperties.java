package com.rmrx.delvequery.chat.agent;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code delveq.chat.agent.*}: the chat agent's budget and tool limits, separate from the harvest table agent's
 * ({@code delveq.agent.*}). The model settings (model, temperature, reasoning effort, transport retries) are shared
 * with the table agent.
 *
 * @param maxRows      the highest top-level {@code LIMIT} {@code run_sql} accepts, and the most rows it returns
 * @param sqlTimeout   statement timeout of one {@code run_sql}
 * @param maxCellChars a cell of a {@code run_sql} result is cut after this many characters
 */
@ConfigurationProperties("delveq.chat.agent")
public record ChatAgentProperties(
        @DefaultValue Budget budget,
        @DefaultValue("50") int maxRows,
        @DefaultValue("15s") Duration sqlTimeout,
        @DefaultValue("200") int maxCellChars,
        @DefaultValue Search search) {

    /**
     * The budget of one run, fixed (not scaled like the table agent's).
     *
     * @param llmCalls          model calls at most; the last one is offered no tools, so the model must answer
     * @param toolCalls         tool calls at most (refused ones count); once spent, the model must answer
     * @param validationRetries times a rejected final output is sent back for a fix
     */
    public record Budget(
            @DefaultValue("20") int llmCalls,
            @DefaultValue("40") int toolCalls,
            @DefaultValue("2") int validationRetries) {
    }

    /**
     * {@code search_tables}.
     *
     * @param defaultK  tables returned when the model gives no {@code k}
     * @param maxK      tables returned at most
     * @param documents nearest documents (tables and columns) read before rolling them up to tables
     */
    public record Search(
            @DefaultValue("5") int defaultK,
            @DefaultValue("10") int maxK,
            @DefaultValue("40") int documents) {
    }
}
