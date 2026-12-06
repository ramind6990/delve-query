package com.rmrx.delvequery.metadata.querymining;

import static com.rmrx.delvequery.persistence.Databases.APP_SCHEMA;

/** Qualified names of the Stage 3 tables in our database. */
public final class QueryMiningTables {

    public static final String STATEMENT = APP_SCHEMA + ".query_statement";
    public static final String REFERENCE = APP_SCHEMA + ".query_reference";

    private QueryMiningTables() {
    }
}
