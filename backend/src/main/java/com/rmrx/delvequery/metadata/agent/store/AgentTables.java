package com.rmrx.delvequery.metadata.agent.store;

import static com.rmrx.delvequery.persistence.Databases.APP_SCHEMA;

/** Qualified names of the table agent's own tables. Questions live in {@code metadata.question}. */
public final class AgentTables {

    public static final String RUN = APP_SCHEMA + ".agent_run";

    private AgentTables() {
    }
}
