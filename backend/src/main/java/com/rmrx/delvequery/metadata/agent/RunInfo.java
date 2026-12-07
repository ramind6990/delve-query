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
 * @param resolve    the resolve run's scope; null for a harvest run
 */
public record RunInfo(long runId, String datasource, String schema, String relation, long relationId, String kind,
                      RunMode mode, List<String> columns, AgentProperties.Limits limits, ResolveScope resolve) {

    public RunInfo {
        columns = List.copyOf(columns);
    }

    public RunInfo(long runId, String datasource, String schema, String relation, long relationId, String kind,
                   RunMode mode, List<String> columns, AgentProperties.Limits limits) {
        this(runId, datasource, schema, relation, relationId, kind, mode, columns, limits, null);
    }

    public String qualified() {
        return schema + "." + relation;
    }

    /** The columns the output must cover: all, or a resolve run's scoped columns. */
    public List<String> outputColumns() {
        return resolve == null || resolve.wholeTable() ? columns : resolve.columns();
    }

    /** A resolve run that covers only some columns. */
    public boolean scoped() {
        return resolve != null && !resolve.wholeTable();
    }
}
