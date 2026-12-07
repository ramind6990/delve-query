package com.rmrx.delvequery.metadata.agent.store;

import static com.rmrx.delvequery.persistence.Databases.APP_SCHEMA;

/** Qualified names of the table agent's own tables. */
public final class AgentTables {

    public static final String RUN = APP_SCHEMA + ".agent_run";
    public static final String QUESTION = APP_SCHEMA + ".escalated_question";

    private AgentTables() {
    }
}
