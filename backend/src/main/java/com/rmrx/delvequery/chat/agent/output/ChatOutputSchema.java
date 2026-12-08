package com.rmrx.delvequery.chat.agent.output;

/**
 * JSON schema of {@link ChatOutput}, in the strict form OpenAI structured outputs require: every property required,
 * no additional properties, optional values as nullable types.
 */
public final class ChatOutputSchema {

    public static final String JSON = """
            {"type": "object",
             "properties": {
               "answer": {"type": "string",
                          "description": "the answer for the user, in the same language as the user's question: the result with its numbers, or why this database cannot answer the question; states briefly, in business words, the reading of an ambiguous question and what a business term means here"},
               "sql": {"type": ["string", "null"],
                       "description": "the SQL the answer rests on, exactly as you ran it with run_sql; null when no SQL answers the question"},
               "tables": {"type": "array", "items": {"type": "string"},
                          "description": "the tables the answer uses, as schema.relation"},
               "assumptions": {"type": "array", "items": {"type": "string"},
                               "description": "not shown to the user, kept for follow-up questions: what you decided on your own, in the same language as the answer: the reading of an ambiguous question, what a business term means here, filters applied, weak joins"}
             },
             "required": ["answer", "sql", "tables", "assumptions"],
             "additionalProperties": false}""";

    private ChatOutputSchema() {
    }
}
