package com.rmrx.delvequery.metadata.packet;

import static com.rmrx.delvequery.metadata.catalog.CatalogTables.COLUMN;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.INDEX;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.RELATION;
import static com.rmrx.delvequery.metadata.edges.EdgeStoreQueries.EDGE;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.EVIDENCE;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.FACT;
import static com.rmrx.delvequery.metadata.querymining.QueryMiningTables.REFERENCE;
import static com.rmrx.delvequery.metadata.querymining.QueryMiningTables.STATEMENT;

/**
 * Reads one table's packet from our database, one section per query, each returned as one {@code jsonb} value.
 * Citable ids are prefixed: {@code f} fact, {@code e} evidence, {@code g} edge. A fact is rendered as
 * {@code {"id", "value"}} plus {@code "confidence"} when below 1.
 * Params: {@code :datasource}, {@code :schemaName}, {@code :relationName}, {@code :relationId} and every
 * {@link com.rmrx.delvequery.metadata.knowledge.Vocabulary#PARAMS vocabulary value}.
 */
final class PacketQueries {

    /** One fact row {@code f} as packet JSON. */
    private static final String FACT_JSON = """
            jsonb_build_object('id', 'f' || f.id, 'value', f.value)
            || CASE WHEN f.confidence < 1
                    THEN jsonb_build_object('confidence', round(CAST(f.confidence AS numeric), 2))
                    ELSE CAST('{}' AS jsonb) END""";

    /** Drops the top-level keys of a jsonb object whose value is null (nested nulls stay: they are values). */
    private static String withoutNullKeys(String object) {
        return """
                (SELECT coalesce(jsonb_object_agg(x.k, x.v), CAST('{}' AS jsonb))
                 FROM jsonb_each(%s) x(k, v) WHERE jsonb_typeof(x.v) <> 'null')""".formatted(object);
    }

    /**
     * Query and view joins touching the relation, seen from it: {@code columns} = its side, {@code other} = the
     * other side, {@code left}/{@code right} flipped when it is the second side of the stored join. A self-join
     * appears once. Columns: {@code id, kind (query_join | view_join), columns, other, join_types, join_type,
     * view, statements, calls}.
     */
    private static final String ORIENTED_JOINS = """
            oriented AS (
                SELECT e.id, e.type AS kind, e.result -> 'columns' AS columns, e.result -> 'with' AS other,
                       e.result -> 'join_types' AS join_types, e.result ->> 'join_type' AS join_type,
                       e.result -> 'view' AS view, e.result -> 'statements' AS statements, e.result -> 'calls' AS calls
                FROM %1$s e
                WHERE e.relation_id = :relationId AND e.type IN (:query_join, :view_join)
                UNION ALL
                SELECT e.id, e.type, e.result -> 'with' -> 'columns',
                       jsonb_build_object('schema', e.schema_name, 'relation', e.relation_name,
                                          'columns', e.result -> 'columns'),
                       (SELECT jsonb_object_agg(CASE t.k WHEN 'left' THEN 'right' WHEN 'right' THEN 'left' ELSE t.k END,
                                                t.v)
                        FROM jsonb_each(e.result -> 'join_types') t(k, v)),
                       CASE e.result ->> 'join_type' WHEN 'left' THEN 'right' WHEN 'right' THEN 'left'
                                                     ELSE e.result ->> 'join_type' END,
                       e.result -> 'view', e.result -> 'statements', e.result -> 'calls'
                FROM %1$s e
                WHERE e.datasource = :datasource AND e.type IN (:query_join, :view_join)
                  AND e.relation_id <> :relationId
                  AND e.result -> 'with' ->> 'schema' = :schemaName
                  AND e.result -> 'with' ->> 'relation' = :relationName)""".formatted(EVIDENCE);

    /** The relation's id and structure: schema, relation, kind, partition key, view definition. */
    static final String RELATION_STRUCTURE = """
            SELECT r.id, CAST(%s AS text) AS structure
            FROM %s r
            WHERE r.datasource = :datasource AND r.schema_name = :schemaName AND r.relation_name = :relationName
            """.formatted(withoutNullKeys("""
            jsonb_build_object('schema', r.schema_name, 'relation', r.relation_name, 'kind', r.kind,
                               'partition_key', r.partition_key, 'view_definition', r.view_definition)"""),
            RELATION);

    /**
     * Table section beyond structure: {@code facts} (every active table-level fact but the agent's own, by field;
     * the agent's output is shown apart by {@code get_table} and the resolve packet), {@code indexes}
     * (all, with expressions and predicates), {@code checks} (CHECKs over several columns) and {@code sample}
     * (how profiling sampled it).
     */
    static final String TABLE = """
            SELECT CAST(%s AS text)
            """.formatted(withoutNullKeys("""
            jsonb_build_object(
                'facts', (SELECT coalesce(jsonb_object_agg(f.field, %s ORDER BY f.field), CAST('{}' AS jsonb))
                          FROM %s f
                          WHERE f.relation_id = :relationId AND f.column_id IS NULL AND f.status = :active
                            AND f.stage <> :agent),
                'indexes', (SELECT jsonb_agg(%s ORDER BY i.index_name)
                            FROM %s i WHERE i.relation_id = :relationId),
                'checks', (SELECT jsonb_agg(jsonb_build_object('id', 'e' || e.id,
                                                               'constraint', e.result -> 'constraint',
                                                               'definition', e.result -> 'definition',
                                                               'validated', e.result -> 'validated') ORDER BY e.id)
                           FROM %s e
                           WHERE e.relation_id = :relationId AND e.column_id IS NULL AND e.type = :check_constraint),
                'sample', (SELECT jsonb_build_object('id', 'e' || e.id) || (e.result - 'seed' - 'percent'
                                  - 'row_limit' - 'columns' - 'duration_ms')
                           FROM %s e WHERE e.relation_id = :relationId AND e.type = :table_sample))"""
            .formatted(FACT_JSON, FACT,
                    withoutNullKeys("""
                            jsonb_build_object('name', i.index_name, 'method', i.method, 'unique', i.is_unique,
                                               'columns', to_jsonb(i.columns), 'predicate', i.predicate)"""),
                    INDEX, EVIDENCE, EVIDENCE)));

    /**
     * Relationships: declared edges {@code outgoing} (this table is the child) and {@code incoming} (the parent),
     * {@code query_joins} and {@code view_joins} seen from this table, and {@code views} reading it.
     */
    static final String RELATIONSHIPS = """
            WITH %s
            SELECT CAST(%s AS text)
            """.formatted(ORIENTED_JOINS, withoutNullKeys("""
            jsonb_build_object(
                'outgoing', (SELECT jsonb_agg(%s ORDER BY g.id) FROM %s g WHERE g.child_relation_id = :relationId),
                'incoming', (SELECT jsonb_agg(%s ORDER BY g.id) FROM %s g WHERE g.parent_relation_id = :relationId),
                'query_joins', (SELECT jsonb_agg(jsonb_build_object(
                                           'id', 'e' || o.id, 'columns', o.columns, 'other', o.other,
                                           'join_types', o.join_types, 'statements', o.statements,
                                           'calls', o.calls) ORDER BY o.calls DESC, o.id)
                                FROM oriented o WHERE o.kind = :query_join),
                'view_joins', (SELECT jsonb_agg(jsonb_build_object(
                                          'id', 'e' || o.id, 'columns', o.columns, 'other', o.other,
                                          'join_type', o.join_type, 'view', o.view) ORDER BY o.id)
                               FROM oriented o WHERE o.kind = :view_join),
                'views', (SELECT jsonb_agg(DISTINCT jsonb_build_object('schema', s.schema_name,
                                                                       'relation', s.relation_name))
                          FROM %s s JOIN %s rf ON rf.statement_id = s.id
                          WHERE s.origin = :view AND rf.relation_id = :relationId AND rf.clause = :relation))"""
            .formatted(
                    withoutNullKeys("""
                            jsonb_build_object('id', 'g' || g.id, 'columns', to_jsonb(g.child_columns),
                                               'parent', jsonb_build_object('schema', g.parent_schema_name,
                                                                            'relation', g.parent_relation_name,
                                                                            'columns', to_jsonb(g.parent_columns)),
                                               'kind', g.kind, 'cardinality', g.cardinality, 'status', g.status,
                                               'confidence', g.confidence, 'note', g.note)"""),
                    EDGE,
                    withoutNullKeys("""
                            jsonb_build_object('id', 'g' || g.id, 'columns', to_jsonb(g.parent_columns),
                                               'child', jsonb_build_object('schema', g.schema_name,
                                                                           'relation', g.relation_name,
                                                                           'columns', to_jsonb(g.child_columns)),
                                               'kind', g.kind, 'cardinality', g.cardinality, 'status', g.status,
                                               'confidence', g.confidence, 'note', g.note)"""),
                    EDGE, STATEMENT, REFERENCE)));

    /**
     * Full column blocks, in ordinal order (optionally one column, {@code :columnName}; null = all). Per column:
     * definition (cited by its {@code column_catalog} evidence {@code id}), {@code indexes}, {@code facts}
     * (every active column fact, by field), {@code checks} (CHECKs on it that gave no {@code allowed_values}),
     * and the ids of the {@code edges} and {@code joins} it takes part in (details in the relationships section).
     * <p>
     * <b>Exposure is enforced here</b>, whatever stage wrote the values: {@code common_values} only at exposure
     * {@code values}, {@code example_values} only at {@code values} or {@code examples}; a column without an
     * exposure fact (e.g. a view's) shows neither.
     */
    static final String COLUMNS = """
            WITH %s,
            exposure AS (
                SELECT f.column_id, f.value #>> '{}' AS level
                FROM %s f WHERE f.relation_id = :relationId AND f.field = :exposure AND f.status = :active),
            facts AS (
                SELECT f.column_id, jsonb_object_agg(f.field, %s ORDER BY f.field) AS facts
                FROM %s f
                LEFT JOIN exposure x ON x.column_id = f.column_id
                WHERE f.relation_id = :relationId AND f.column_id IS NOT NULL AND f.status = :active
                  AND f.stage <> :agent
                  AND NOT (f.field = :common_values AND x.level IS DISTINCT FROM :values)
                  AND NOT (f.field = :example_values AND x.level IS DISTINCT FROM :values
                           AND x.level IS DISTINCT FROM :examples)
                GROUP BY f.column_id),
            checks AS (
                SELECT e.column_id,
                       jsonb_agg(jsonb_build_object('id', 'e' || e.id, 'constraint', e.result -> 'constraint',
                                                    'definition', e.result -> 'definition',
                                                    'validated', e.result -> 'validated') ORDER BY e.id) AS checks
                FROM %s e
                WHERE e.relation_id = :relationId AND e.column_id IS NOT NULL AND e.type = :check_constraint
                  AND NOT (jsonb_typeof(e.result -> 'values') = 'array'
                           AND CAST(e.result ->> 'validated' AS boolean))
                GROUP BY e.column_id),
            definition AS (
                SELECT e.column_id, e.id, e.result
                FROM %s e WHERE e.relation_id = :relationId AND e.type = :column_catalog)
            SELECT CAST(coalesce(jsonb_agg(%s ORDER BY c.ordinal_position), CAST('[]' AS jsonb)) AS text)
            FROM %s c
            LEFT JOIN definition d ON d.column_id = c.id
            LEFT JOIN facts fa ON fa.column_id = c.id
            LEFT JOIN checks ch ON ch.column_id = c.id
            WHERE c.relation_id = :relationId
              AND (CAST(:columnName AS text) IS NULL OR c.column_name = :columnName)
            """.formatted(ORIENTED_JOINS, FACT, FACT_JSON, FACT, EVIDENCE, EVIDENCE, withoutNullKeys("""
            jsonb_build_object(
                'name', c.column_name, 'position', c.ordinal_position, 'id', 'e' || d.id, 'type', c.data_type,
                'not_null', c.not_null,
                'array', CASE WHEN c.is_array THEN true END,
                'enum', d.result -> 'enum' -> 'name',
                'default', c.default_expr,
                'identity', CASE WHEN c.is_identity THEN true END,
                'generated', c.generated_expr,
                'indexes', CASE WHEN jsonb_array_length(d.result -> 'indexes') > 0 THEN d.result -> 'indexes' END,
                'facts', fa.facts,
                'checks', ch.checks,
                'edges', (SELECT jsonb_agg('g' || g.id ORDER BY g.id) FROM %s g
                          WHERE (g.child_relation_id = :relationId AND c.column_name = ANY (g.child_columns))
                             OR (g.parent_relation_id = :relationId AND c.column_name = ANY (g.parent_columns))),
                'joins', (SELECT jsonb_agg('e' || o.id ORDER BY o.id) FROM oriented o
                          WHERE o.columns ?? c.column_name))""".formatted(EDGE)), COLUMN);

    private PacketQueries() {
    }
}
