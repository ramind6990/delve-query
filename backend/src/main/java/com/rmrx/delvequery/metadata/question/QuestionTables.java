package com.rmrx.delvequery.metadata.question;

import static com.rmrx.delvequery.persistence.Databases.APP_SCHEMA;

/** Qualified name of the escalated question table. */
public final class QuestionTables {

    public static final String QUESTION = APP_SCHEMA + ".escalated_question";

    private QuestionTables() {
    }
}
