package com.rmrx.delvequery.chat.agent.tool;

/**
 * A tool's answer to the model.
 *
 * @param text   what the model reads
 * @param ranSql the SQL {@code run_sql} ran successfully (as given by the model), else null; the output validator
 *               accepts only a final SQL that ran
 */
public record ChatToolResult(String text, String ranSql) {

    public static ChatToolResult text(String text) {
        return new ChatToolResult(text, null);
    }
}
