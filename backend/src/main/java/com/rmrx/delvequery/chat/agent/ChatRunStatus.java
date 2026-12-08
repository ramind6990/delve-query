package com.rmrx.delvequery.chat.agent;

import java.util.Locale;

/** How a chat agent run ended. */
public enum ChatRunStatus {
    /** Still in the graph (never the outcome of a finished run). */
    RUNNING,
    /** A valid answer within the budget. */
    DONE,
    /**
     * The budget ran out: the model was made to answer without tools (the output may be there, from what it had
     * found), or no valid answer came before the model calls were spent (no output).
     */
    BUDGET_SPENT,
    /** The answer was still rejected after every correction. */
    INVALID_OUTPUT,
    /** A model call failed for good, or the graph broke. */
    FAILED;

    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }
}
