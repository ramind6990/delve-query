package com.rmrx.delvequery.metadata.agent;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code delveq.agent.*}: the table agent's model settings and budgets. {@code temperature} null = the model's
 * default (reasoning models accept no other). {@code reasoningEffort} blank = the model's default ({@code low},
 * {@code medium}, {@code high}, … as the model accepts). Budgets scale with the table's column count
 * ({@link Budget#forColumns}), so a wide table is not starved; the defaults are generous starting points.
 * {@code escalateBelow}: the prompt's rule of thumb, ask a human when the agent's confidence in something that matters
 * for SQL stays below it after exploring. {@code resolveRounds}: resolve runs per table after a harvest run; the last
 * one may not ask again.
 */
@ConfigurationProperties("delveq.agent")
public record AgentProperties(
        Double temperature,
        String reasoningEffort,
        @DefaultValue("0.8") double escalateBelow,
        @DefaultValue("2") int resolveRounds,
        @DefaultValue Budget budget,
        @DefaultValue LlmRetry llmRetry,
        @DefaultValue Compare compare) {

    /**
     * Agent budget: successful steps only (transport retries are not counted).
     *
     * @param validationRetries times a rejected final output (or a malformed response) is sent back for a fix
     * @param questions         questions to a human per run ({@code run_limit} not counted)
     */
    public record Budget(
            @DefaultValue("30") int llmCallsBase,
            @DefaultValue("1") int llmCallsPerColumn,
            @DefaultValue("150") int llmCallsMax,
            @DefaultValue("40") int toolCallsBase,
            @DefaultValue("3") int toolCallsPerColumn,
            @DefaultValue("400") int toolCallsMax,
            @DefaultValue("2") int validationRetries,
            @DefaultValue("10") int questions) {

        public Limits forColumns(int columns) {
            return new Limits(
                    Math.min(llmCallsMax, llmCallsBase + llmCallsPerColumn * columns),
                    Math.min(toolCallsMax, toolCallsBase + toolCallsPerColumn * columns),
                    validationRetries, questions);
        }
    }

    /** The budget of one run, fixed when it starts. */
    public record Limits(int llmCalls, int toolCalls, int validationRetries, int questions) {
    }

    /** Retry of a failed model call (timeout, rate limit, server error); not counted in the budget. */
    public record LlmRetry(
            @DefaultValue("3") int attempts,
            @DefaultValue("2s") Duration initialBackoff,
            @DefaultValue("30s") Duration maxBackoff) {
    }

    /**
     * {@code compare_columns} on the target.
     *
     * @param sampleValues distinct child values tested for inclusion at most
     * @param timeout      statement timeout of the test
     */
    public record Compare(
            @DefaultValue("5000") int sampleValues,
            @DefaultValue("20s") Duration timeout) {
    }
}
