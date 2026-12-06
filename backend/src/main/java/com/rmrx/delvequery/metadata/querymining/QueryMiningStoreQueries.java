package com.rmrx.delvequery.metadata.querymining;

import static com.rmrx.delvequery.metadata.catalog.CatalogTables.COLUMN;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.RELATION;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.EVIDENCE;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.INSERT_EVIDENCE_ROWS;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.INSERT_FACT;
import static com.rmrx.delvequery.metadata.querymining.QueryMiningTables.REFERENCE;
import static com.rmrx.delvequery.metadata.querymining.QueryMiningTables.STATEMENT;

import java.util.List;

/**
 * Stage 3 reads and writes in our database. Statements and their parsed references are stored first; evidence is
 * then aggregated from them and facts derived from evidence, all in SQL, so each fact cites exactly the evidence
 * rows it was computed from. Only parsed statements count (a parse failure has no references).
 * Params: {@code :datasource}, {@code :stage}, {@code :min_share}, {@code :few_statements} and every
 * {@link com.rmrx.delvequery.metadata.knowledge.Vocabulary#PARAMS vocabulary value} ({@code :query_join}, …).
 */
public final class QueryMiningStoreQueries {

    /** Removes the datasource's statements; references go by cascade. */
    public static final String DELETE_STATEMENTS = "DELETE FROM " + STATEMENT + " WHERE datasource = :datasource";

    /** Stage 1's relations with their columns in ordinal order (column null for a relation without columns). */
    public static final String CATALOG_COLUMNS = """
            SELECT r.schema_name, r.relation_name, c.column_name
            FROM %s r
            LEFT JOIN %s c ON c.relation_id = r.id
            WHERE r.datasource = :datasource
            ORDER BY r.schema_name, r.relation_name, c.ordinal_position
            """.formatted(RELATION, COLUMN);

    /** Views and materialized views, whose definitions are mined like statements. */
    public static final String VIEWS = """
            SELECT schema_name, relation_name, view_definition FROM %s
            WHERE datasource = :datasource AND view_definition IS NOT NULL
            ORDER BY schema_name, relation_name
            """.formatted(RELATION);

    private static String relationId(String schema, String relation) {
        return "(SELECT id FROM %s WHERE datasource = :datasource AND schema_name = :%s AND relation_name = :%s)"
                .formatted(RELATION, schema, relation);
    }

    private static String columnId(String schema, String relation, String column) {
        return ("(SELECT id FROM %s WHERE datasource = :datasource AND schema_name = :%s"
                + " AND relation_name = :%s AND column_name = :%s)").formatted(COLUMN, schema, relation, column);
    }

    /** Binds a statement row; {@code relation_id} is the view's (null for history). */
    public static final String INSERT_STATEMENT = "INSERT INTO " + STATEMENT + """
             (relation_id, datasource, schema_name, relation_name, origin, queryid, command, query,
              calls, total_exec_ms, rows, parse_error)
            VALUES (%s, :datasource, :schemaName, :relationName, :origin, :queryid, :command, :query,
                    :calls, :totalExecMs, :rows, :parseError)
            RETURNING id
            """.formatted(relationId("schemaName", "relationName"));

    /** Binds a reference row; subject ids are looked up by name. */
    public static final String INSERT_REFERENCE = "INSERT INTO " + REFERENCE + """
             (statement_id, relation_id, column_id, datasource, schema_name, relation_name, column_name, clause,
              access, predicate, top_level, join_type, join_group,
              other_relation_id, other_column_id, other_schema_name, other_relation_name, other_column_name)
            VALUES (:statementId, %s, %s, :datasource, :schemaName, :relationName, :columnName, :clause,
                    :access, :predicate, :topLevel, :joinType, :joinGroup,
                    %s, %s, :otherSchemaName, :otherRelationName, :otherColumnName)
            """.formatted(relationId("schemaName", "relationName"),
            columnId("schemaName", "relationName", "columnName"),
            relationId("otherSchemaName", "otherRelationName"),
            columnId("otherSchemaName", "otherRelationName", "otherColumnName"));

    /**
     * {@code query_snapshot} (datasource-level): what was read and kept. Counters come from the stage
     * ({@code :statementsRead}, {@code :utility}, {@code :tooLong}, {@code :noReference}, {@code :parseFailed});
     * {@code statements_kept} and {@code total_calls} cover the parsed history statements only.
     */
    public static final String INSERT_SNAPSHOT = INSERT_EVIDENCE_ROWS + """
            SELECT NULL, NULL, :datasource, NULL, NULL, NULL, :stage, :query_snapshot, :history_query,
                   jsonb_build_object(
                       'server_version', CAST(:serverVersion AS text), 'stats_reset', CAST(:statsReset AS text),
                       'dealloc', CAST(:dealloc AS bigint), 'max_statements', CAST(:maxStatements AS int),
                       'statements_read', CAST(:statementsRead AS int), 'utility', CAST(:utility AS int),
                       'too_long', CAST(:tooLong AS int), 'no_reference', CAST(:noReference AS int),
                       'parse_failed', CAST(:parseFailed AS int),
                       'statements_kept', count(*), 'total_calls', coalesce(sum(calls), 0))
            FROM %s
            WHERE datasource = :datasource AND origin = :history AND parse_error IS NULL
            """.formatted(STATEMENT);

    /** References of parsed statements of one origin ({@code %s} = {@code :history} or {@code :view}). */
    private static String refs(String origin) {
        return """
                %s r JOIN %s s ON s.id = r.statement_id
                WHERE s.datasource = :datasource AND s.origin = %s AND s.parse_error IS NULL
                """.formatted(REFERENCE, STATEMENT, origin);
    }

    /**
     * {@code query_table_usage}, per relation over the statements using it: {@code statements}, {@code calls},
     * {@code read_calls} / {@code write_calls} (statements reading / writing it), {@code calls_by_command},
     * {@code total_exec_ms}, and {@code filterable_statements} / {@code filterable_calls}: the statements whose
     * rows of this relation a WHERE or ON can restrict (it is read, or is an UPDATE/DELETE/MERGE target, or is
     * filtered at all), the denominator of every filter share.
     */
    public static final String DERIVE_TABLE_USAGE = INSERT_EVIDENCE_ROWS + """
            WITH per_statement AS (
                SELECT r.relation_id, r.schema_name, r.relation_name, s.id, s.command, s.calls, s.total_exec_ms,
                       bool_or(r.clause = :relation AND r.access = :read) AS reads,
                       bool_or(r.clause = :relation AND r.access = :write) AS writes,
                       bool_or(r.clause = :filter) AS filtered
                FROM %s
                GROUP BY r.relation_id, r.schema_name, r.relation_name, s.id, s.command, s.calls, s.total_exec_ms
                HAVING bool_or(r.clause = :relation)),
            by_command AS (
                SELECT relation_id, jsonb_object_agg(command, calls) AS calls_by_command
                FROM (SELECT relation_id, command, sum(calls) AS calls
                      FROM per_statement GROUP BY relation_id, command) c
                GROUP BY relation_id)
            SELECT p.relation_id, NULL, :datasource, p.schema_name, p.relation_name, NULL,
                   :stage, :query_table_usage, :history_query,
                   jsonb_build_object(
                       'statements', count(*), 'calls', sum(p.calls),
                       'read_calls', coalesce(sum(p.calls) FILTER (WHERE p.reads), 0),
                       'write_calls', coalesce(sum(p.calls) FILTER (WHERE p.writes), 0),
                       'filterable_statements',
                           count(*) FILTER (WHERE p.reads OR p.filtered OR (p.writes AND p.command <> :insert)),
                       'filterable_calls', coalesce(sum(p.calls) FILTER (
                           WHERE p.reads OR p.filtered OR (p.writes AND p.command <> :insert)), 0),
                       'calls_by_command', b.calls_by_command,
                       'total_exec_ms', round(CAST(sum(p.total_exec_ms) AS numeric), 3))
            FROM per_statement p
            JOIN by_command b ON b.relation_id = p.relation_id
            GROUP BY p.relation_id, p.schema_name, p.relation_name, b.calls_by_command
            """.formatted(refs(":history"));

    /**
     * {@code query_column_usage}, per column: {@code {clause: {statements, calls}}} for each of filter (any, top
     * level or not), join (either side), group_by and order_by it appears in.
     */
    public static final String DERIVE_COLUMN_USAGE = INSERT_EVIDENCE_ROWS + """
            WITH uses AS (
                SELECT DISTINCT s.id, s.calls, r.clause,
                       u.relation_id, u.column_id, u.schema_name, u.relation_name, u.column_name
                FROM %s r
                JOIN %s s ON s.id = r.statement_id
                CROSS JOIN LATERAL (VALUES
                    (r.relation_id, r.column_id, r.schema_name, r.relation_name, r.column_name),
                    (r.other_relation_id, r.other_column_id, r.other_schema_name, r.other_relation_name,
                     r.other_column_name)
                ) AS u(relation_id, column_id, schema_name, relation_name, column_name)
                WHERE s.datasource = :datasource AND s.origin = :history AND s.parse_error IS NULL
                  AND r.clause IN (:filter, :join, :group_by, :order_by) AND u.column_name IS NOT NULL),
            per_clause AS (
                SELECT relation_id, column_id, schema_name, relation_name, column_name, clause,
                       count(*) AS statements, sum(calls) AS calls
                FROM uses
                GROUP BY relation_id, column_id, schema_name, relation_name, column_name, clause)
            SELECT relation_id, column_id, :datasource, schema_name, relation_name, column_name,
                   :stage, :query_column_usage, :history_query,
                   jsonb_object_agg(clause, jsonb_build_object('statements', statements, 'calls', calls))
            FROM per_clause
            GROUP BY relation_id, column_id, schema_name, relation_name, column_name
            """.formatted(REFERENCE, STATEMENT);

    /**
     * {@code query_filter}, per column and predicate, top-level filters only: {@code predicate}, {@code statements},
     * {@code calls}, {@code queryids} (the 5 most called, as text).
     */
    public static final String DERIVE_FILTERS = INSERT_EVIDENCE_ROWS + """
            SELECT r.relation_id, r.column_id, :datasource, r.schema_name, r.relation_name, r.column_name,
                   :stage, :query_filter, :history_query,
                   jsonb_build_object(
                       'predicate', r.predicate, 'statements', count(DISTINCT s.id), 'calls', sum(s.calls),
                       'queryids', to_jsonb(trim_array(
                           array_agg(CAST(s.queryid AS text) ORDER BY s.calls DESC, s.queryid),
                           CAST(greatest(count(*) - 5, 0) AS int))))
            FROM %s
              AND r.clause = :filter AND r.top_level
            GROUP BY r.relation_id, r.column_id, r.schema_name, r.relation_name, r.column_name, r.predicate
            """.formatted(refs(":history"));

    /** One join per statement: its column pairs, first side's columns in the order the parser sorted them. */
    private static String joinGroups(String origin) {
        return """
                SELECT s.id, s.calls, s.queryid, s.relation_id AS view_id, s.schema_name AS view_schema,
                       s.relation_name AS view_name, r.join_type,
                       r.relation_id, r.schema_name, r.relation_name,
                       r.other_relation_id, r.other_schema_name, r.other_relation_name,
                       array_agg(r.column_name ORDER BY r.column_name, r.other_column_name) AS columns,
                       array_agg(r.other_column_name ORDER BY r.column_name, r.other_column_name) AS other_columns
                FROM %s
                  AND r.clause = :join
                GROUP BY s.id, r.join_group, r.join_type, r.relation_id, r.schema_name, r.relation_name,
                         r.other_relation_id, r.other_schema_name, r.other_relation_name
                """.formatted(refs(origin));
    }

    private static final String JOIN_SIDES = """
            'columns', to_jsonb(g.columns),
            'with', jsonb_build_object('schema', g.other_schema_name, 'relation', g.other_relation_name,
                                       'columns', to_jsonb(g.other_columns))""";

    /**
     * {@code query_join}, per join (subject: its first side's relation; sides ordered by name):
     * {@code columns}, {@code with {schema, relation, columns}}, {@code join_types} (statements per type),
     * {@code statements}, {@code calls}, {@code queryids}. A statement holding the same join twice counts once.
     */
    public static final String DERIVE_JOINS = INSERT_EVIDENCE_ROWS + """
            WITH g AS (%s),
            per_statement AS (
                SELECT g.relation_id, g.schema_name, g.relation_name, g.other_relation_id, g.other_schema_name,
                       g.other_relation_name, g.columns, g.other_columns, g.id, g.calls, g.queryid,
                       bool_or(g.join_type = :inner) AS t_inner, bool_or(g.join_type = :left) AS t_left,
                       bool_or(g.join_type = :right) AS t_right, bool_or(g.join_type = :full) AS t_full,
                       bool_or(g.join_type = :semi) AS t_semi, bool_or(g.join_type = :anti) AS t_anti
                FROM g
                GROUP BY g.relation_id, g.schema_name, g.relation_name, g.other_relation_id, g.other_schema_name,
                         g.other_relation_name, g.columns, g.other_columns, g.id, g.calls, g.queryid)
            SELECT g.relation_id, NULL, :datasource, g.schema_name, g.relation_name, NULL,
                   :stage, :query_join, :history_query,
                   jsonb_build_object(%s,
                       'join_types', jsonb_strip_nulls(jsonb_build_object(
                           CAST(:inner AS text), nullif(count(*) FILTER (WHERE g.t_inner), 0),
                           CAST(:left AS text), nullif(count(*) FILTER (WHERE g.t_left), 0),
                           CAST(:right AS text), nullif(count(*) FILTER (WHERE g.t_right), 0),
                           CAST(:full AS text), nullif(count(*) FILTER (WHERE g.t_full), 0),
                           CAST(:semi AS text), nullif(count(*) FILTER (WHERE g.t_semi), 0),
                           CAST(:anti AS text), nullif(count(*) FILTER (WHERE g.t_anti), 0))),
                       'statements', count(*), 'calls', sum(g.calls),
                       'queryids', to_jsonb(trim_array(
                           array_agg(CAST(g.queryid AS text) ORDER BY g.calls DESC, g.queryid),
                           CAST(greatest(count(*) - 5, 0) AS int))))
            FROM per_statement g
            GROUP BY g.relation_id, g.schema_name, g.relation_name, g.other_relation_id, g.other_schema_name,
                     g.other_relation_name, g.columns, g.other_columns
            """.formatted(joinGroups(":history"), JOIN_SIDES);

    /** {@code view_join}, one per join of a view: as {@code query_join} plus {@code join_type} and {@code view}. */
    public static final String DERIVE_VIEW_JOINS = INSERT_EVIDENCE_ROWS + """
            SELECT g.relation_id, NULL, :datasource, g.schema_name, g.relation_name, NULL,
                   :stage, :view_join, :catalog,
                   jsonb_build_object(%s,
                       'join_type', g.join_type,
                       'view', jsonb_build_object('schema', g.view_schema, 'relation', g.view_name))
            FROM (%s) g
            """.formatted(JOIN_SIDES, joinGroups(":view"));

    /** {@code view_filter}, on the view: one per top-level filter of its definition, on a base column. */
    public static final String DERIVE_VIEW_FILTERS = INSERT_EVIDENCE_ROWS + """
            SELECT s.relation_id, NULL, :datasource, s.schema_name, s.relation_name, NULL,
                   :stage, :view_filter, :catalog,
                   jsonb_build_object('schema', r.schema_name, 'relation', r.relation_name,
                                      'column', r.column_name, 'predicate', r.predicate)
            FROM %s
              AND r.clause = :filter AND r.top_level
            """.formatted(refs(":view"));

    /** In order: table usage first (later steps read it). */
    public static final List<String> DERIVE_EVIDENCE = List.of(DERIVE_TABLE_USAGE, DERIVE_COLUMN_USAGE,
            DERIVE_FILTERS, DERIVE_JOINS, DERIVE_VIEW_JOINS, DERIVE_VIEW_FILTERS);

    /**
     * {@code query_activity} per relation used by a statement: {@code statements}, {@code calls},
     * {@code read_calls}, {@code write_calls}, {@code call_share} (its calls over all parsed statements' calls;
     * shares add up to more than 1 because a statement uses several relations). Confidence 0.9.
     * Cites the relation's {@code query_table_usage} and the {@code query_snapshot}.
     */
    public static final String DERIVE_QUERY_ACTIVITY = INSERT_FACT + """
            SELECT e.relation_id, NULL, e.datasource, e.schema_name, e.relation_name, NULL, e.stage, :query_activity,
                   jsonb_build_object(
                       'statements', e.result -> 'statements', 'calls', e.result -> 'calls',
                       'read_calls', e.result -> 'read_calls', 'write_calls', e.result -> 'write_calls',
                       'call_share', round(CAST(e.result ->> 'calls' AS numeric)
                                           / NULLIF(CAST(n.result ->> 'total_calls' AS numeric), 0), 4)),
                   0.9, :active, ARRAY[e.id, n.id]
            FROM %s e
            JOIN %s n ON n.datasource = e.datasource AND n.stage = e.stage AND n.type = :query_snapshot
            WHERE e.datasource = :datasource AND e.stage = :stage AND e.type = :query_table_usage
            """.formatted(EVIDENCE, EVIDENCE);

    /**
     * {@code usual_filters} per relation with filterable statements:
     * {@code {"statements", "calls", "filters": [{column, predicate, statements, calls, share_statements,
     * share_calls}]}}, shares over the relation's filterable statements / calls, rounded to 4 places.
     * Keeps a filter when either share reaches {@code :min_share}; sorted by statement share, then call share.
     * Confidence 0.8, or 0.5 under {@code :few_statements} statements. Cites the relation's
     * {@code query_table_usage} and every kept {@code query_filter}.
     */
    public static final String DERIVE_USUAL_FILTERS = INSERT_FACT + """
            SELECT u.relation_id, NULL, u.datasource, u.schema_name, u.relation_name, NULL, u.stage, :usual_filters,
                   jsonb_build_object('statements', d.statements, 'calls', d.calls,
                                      'filters', coalesce(k.filters, CAST('[]' AS jsonb))),
                   CASE WHEN d.statements < :few_statements THEN 0.5 ELSE 0.8 END, :active,
                   ARRAY[u.id] || coalesce(k.ids, CAST(ARRAY[] AS bigint[]))
            FROM %s u
            CROSS JOIN LATERAL (SELECT CAST(u.result ->> 'filterable_statements' AS bigint) AS statements,
                                       CAST(u.result ->> 'filterable_calls' AS bigint) AS calls) d
            LEFT JOIN LATERAL (
                SELECT jsonb_agg(jsonb_build_object(
                           'column', x.column_name, 'predicate', x.predicate,
                           'statements', x.statements, 'calls', x.calls,
                           'share_statements', x.share_statements, 'share_calls', x.share_calls)
                       ORDER BY x.share_statements DESC, x.share_calls DESC, x.column_name, x.predicate) AS filters,
                       array_agg(x.id ORDER BY x.id) AS ids
                FROM (SELECT f.id, f.column_name, r.predicate, r.statements, r.calls,
                             round(CAST(r.statements AS numeric) / NULLIF(d.statements, 0), 4) AS share_statements,
                             round(CAST(r.calls AS numeric) / NULLIF(d.calls, 0), 4) AS share_calls
                      FROM %s f
                      CROSS JOIN LATERAL jsonb_to_record(f.result) AS r(predicate text, statements bigint, calls bigint)
                      WHERE f.relation_id = u.relation_id AND f.datasource = u.datasource AND f.stage = u.stage
                        AND f.type = :query_filter) x
                WHERE greatest(x.share_statements, x.share_calls) >= :min_share) k ON TRUE
            WHERE u.datasource = :datasource AND u.stage = :stage AND u.type = :query_table_usage
              AND d.statements > 0
            """.formatted(EVIDENCE, EVIDENCE);

    /**
     * {@code column_usage} per used column: {@code {statements, calls}} for each of filter, join, group_by and
     * order_by (zeros when unused that way), and {@code filter_share}: filter statements over the relation's
     * filterable statements. Confidence 0.9. Cites the column's {@code query_column_usage} and the relation's
     * {@code query_table_usage}.
     */
    public static final String DERIVE_COLUMN_USAGE_FACTS = INSERT_FACT + """
            SELECT e.relation_id, e.column_id, e.datasource, e.schema_name, e.relation_name, e.column_name,
                   e.stage, :column_usage,
                   jsonb_build_object(
                       CAST(:filter AS text), coalesce(e.result -> CAST(:filter AS text), z.zero),
                       CAST(:join AS text), coalesce(e.result -> CAST(:join AS text), z.zero),
                       CAST(:group_by AS text), coalesce(e.result -> CAST(:group_by AS text), z.zero),
                       CAST(:order_by AS text), coalesce(e.result -> CAST(:order_by AS text), z.zero),
                       'filter_share', round(
                           CAST(coalesce(e.result -> CAST(:filter AS text) ->> 'statements', '0') AS numeric)
                           / NULLIF(CAST(u.result ->> 'filterable_statements' AS numeric), 0), 4)),
                   0.9, :active, ARRAY[e.id, u.id]
            FROM %s e
            JOIN %s u ON u.relation_id = e.relation_id AND u.datasource = e.datasource AND u.stage = e.stage
                     AND u.type = :query_table_usage
            CROSS JOIN (SELECT jsonb_build_object('statements', 0, 'calls', 0) AS zero) z
            WHERE e.datasource = :datasource AND e.stage = :stage AND e.type = :query_column_usage
            """.formatted(EVIDENCE, EVIDENCE);

    /**
     * {@code view_filters} per view with top-level filters: {@code {"filters": [{schema, relation, column,
     * predicate}]}} on base columns, sorted. Confidence 1.0 (declared by the database). Cites every
     * {@code view_filter} of the view.
     */
    public static final String DERIVE_VIEW_FILTER_FACTS = INSERT_FACT + """
            SELECT e.relation_id, NULL, e.datasource, e.schema_name, e.relation_name, NULL, e.stage, :view_filters,
                   jsonb_build_object('filters', jsonb_agg(e.result ORDER BY e.result ->> 'schema',
                                      e.result ->> 'relation', e.result ->> 'column', e.result ->> 'predicate')),
                   1.0, :active, array_agg(e.id ORDER BY e.id)
            FROM %s e
            WHERE e.datasource = :datasource AND e.stage = :stage AND e.type = :view_filter
            GROUP BY e.relation_id, e.datasource, e.schema_name, e.relation_name, e.stage
            """.formatted(EVIDENCE);

    public static final List<String> DERIVE_FACTS = List.of(DERIVE_QUERY_ACTIVITY, DERIVE_USUAL_FILTERS,
            DERIVE_COLUMN_USAGE_FACTS, DERIVE_VIEW_FILTER_FACTS);

    private QueryMiningStoreQueries() {
    }
}
