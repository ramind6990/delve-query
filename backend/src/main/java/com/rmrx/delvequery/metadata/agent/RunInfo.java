package com.rmrx.delvequery.metadata.agent;

import java.util.List;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunMode;

/**
 * What one agent run works on, fixed when it starts.
 *
 * @param runId      the {@code agent_run} row
 * @param relationId the table's {@code catalog_relation} id
 * @param columns    the table's columns, in ordinal order
 * @param limits     the run's budget
 */
public record RunInfo(long runId, String datasource, String schema, String relation, long relationId, String kind,
                      RunMode mode, List<String> columns, AgentProperties.Limits limits) {

    public RunInfo {
        columns = List.copyOf(columns);
    }

    public String qualified() {
        return schema + "." + relation;
    }
}
