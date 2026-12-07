package com.rmrx.delvequery.metadata.agent.tool;

/**
 * A tool's answer: {@code text} for the model, plus what the graph tracks.
 *
 * @param question the question raised or found open ({@code escalate_to_human}), else null
 * @param edgeId   the edge written ({@code set_edge}), else null
 */
public record ToolResult(String text, RaisedQuestion question, Long edgeId) {

    public static ToolResult text(String text) {
        return new ToolResult(text, null, null);
    }

    /**
     * A question the agent raised (or an open one returned by the dedupe rule).
     *
     * @param column null = the table
     */
    public record RaisedQuestion(long id, String column, String topic) {

        public String ref() {
            return "q" + id;
        }
    }
}
