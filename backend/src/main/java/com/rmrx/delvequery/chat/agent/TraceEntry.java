package com.rmrx.delvequery.chat.agent;

/**
 * One tool call of a run, kept to see which tools the agent uses and how (which to improve or add).
 *
 * @param step        the model call that asked for it (1-based)
 * @param tool        the tool's name as the model gave it
 * @param arguments   the raw JSON arguments
 * @param outcome     {@code ok}, {@code refused} (bad input or SQL error, sent back to the model), {@code error}
 *                    (a bug or an outage), {@code not_run} (budget spent) or {@code unknown_tool}
 * @param resultChars length of the answer the model read
 * @param millis      time spent in the tool
 * @param summary     the answer's first line
 */
public record TraceEntry(int step, String tool, String arguments, String outcome, int resultChars, long millis,
                         String summary) {

    public static final String OK = "ok";
    public static final String REFUSED = "refused";
    public static final String ERROR = "error";
    public static final String NOT_RUN = "not_run";
    public static final String UNKNOWN_TOOL = "unknown_tool";
}
