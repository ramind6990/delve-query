package com.rmrx.delvequery.metadata.agent.tool;

import static com.rmrx.delvequery.metadata.catalog.CatalogTables.COLUMN;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.RELATION;
import static com.rmrx.delvequery.metadata.edges.EdgeStoreQueries.EDGE;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.EVIDENCE;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.FACT;
import static com.rmrx.delvequery.metadata.querymining.QueryMiningTables.REFERENCE;
import static com.rmrx.delvequery.metadata.querymining.QueryMiningTables.STATEMENT;

/**
 * SQL of the agent's tools on our database. Params: {@code :datasource} and every
 * {@link com.rmrx.delvequery.metadata.knowledge.Vocabulary#PARAMS vocabulary value}, plus those named per query.
 */
public final class AgentToolQueries {

    /**
     * One row per relation ({@code :schemaName} null = all): kind, comment, estimated rows, column count, keys with
     * column types ({@code PK (id bigint) · UNIQUE (code text)}, null when it has none) and the agent's description
     * once the table is processed.
     */
    static final String LIST_TABLES = """
            SELECT r.schema_name, r.relation_name, r.kind, r.comment,
                   (SELECT f.value #>> '{}' FROM %1$s f
                    WHERE f.relation_id = r.id AND f.column_id IS NULL AND f.field = :row_count AND f.status = :active
                    LIMIT 1) AS row_estimate,
                   (SELECT count(*) FROM %2$s c WHERE c.relation_id = r.id) AS column_count,
                   (SELECT string_agg(CASE k.v ->> 'kind' WHEN 'primary_key' THEN 'PK' ELSE 'UNIQUE' END || ' ('
                                      || (SELECT string_agg(t.col || ' ' || coalesce(c.data_type, '?'), ', '
                                                            ORDER BY t.ord)
                                          FROM jsonb_array_elements_text(k.v -> 'columns') WITH ORDINALITY t(col, ord)
                                          LEFT JOIN %2$s c ON c.relation_id = r.id AND c.column_name = t.col)
                                      || ')'
                                      || CASE WHEN jsonb_typeof(k.v -> 'predicate') = 'string'
                                              THEN ' WHERE ' || (k.v ->> 'predicate') ELSE '' END,
                                      ' · ' ORDER BY k.ord)
                    FROM %1$s f CROSS JOIN LATERAL jsonb_array_elements(f.value -> 'keys') WITH ORDINALITY k(v, ord)
                    WHERE f.relation_id = r.id AND f.column_id IS NULL AND f.field = :table_keys
                      AND f.status = :active) AS keys,
                   (SELECT f.value #>> '{}' FROM %1$s f
                    WHERE f.relation_id = r.id AND f.column_id IS NULL AND f.field = :description AND f.stage = :agent
                      AND f.status = :active
                    LIMIT 1) AS description
            FROM %3$s r
            WHERE r.datasource = :datasource AND (CAST(:schemaName AS text) IS NULL OR r.schema_name = :schemaName)
            ORDER BY r.schema_name, r.relation_name
            """.formatted(FACT, COLUMN, RELATION);

    /** The agent's facts on a relation (its "card" so far), table level first, then columns in order. */
    static final String AGENT_FACTS = """
            SELECT f.column_name, f.field, CAST(f.value AS text) AS value, f.status, f.confidence
            FROM %s f
            LEFT JOIN %s c ON c.id = f.column_id
            WHERE f.relation_id = :relationId AND f.stage = :agent AND f.status IN (:active, :pending)
            ORDER BY c.ordinal_position NULLS FIRST, f.field
            """.formatted(FACT, COLUMN);

    /**
     * The most called mined statements using a relation ({@code :columnName} null) or one of its columns, on either
     * side of a join. Statements are normalized ({@code $n} instead of values); view definitions included.
     */
    public static final String QUERIES = """
            SELECT s.origin, s.relation_name AS view_name, s.command, s.calls, s.query
            FROM %s s
            WHERE s.datasource = :datasource AND s.parse_error IS NULL
              AND EXISTS (SELECT 1 FROM %s q
                          WHERE q.statement_id = s.id
                            AND ((q.schema_name = :schemaName AND q.relation_name = :relationName
                                  AND (CAST(:columnName AS text) IS NULL OR q.column_name = :columnName))
                              OR (q.other_schema_name = :schemaName AND q.other_relation_name = :relationName
                                  AND (CAST(:columnName AS text) IS NULL OR q.other_column_name = :columnName))))
            ORDER BY s.calls DESC NULLS LAST, s.id
            LIMIT :limit
            """.formatted(STATEMENT, REFERENCE);

    /** Edges already on these exact child columns of the relation: who wrote them and their condition. */
    static final String EDGES_ON_COLUMNS = """
            SELECT g.id, g.stage, g.kind, g.status, g.condition,
                   EXISTS (SELECT 1 FROM %s e WHERE e.id = ANY (g.evidence_ids) AND e.type = :human_statement) AS human
            FROM %s g
            WHERE g.child_relation_id = :relationId AND g.child_columns = CAST(:childColumns AS text[])
            """.formatted(EVIDENCE, EDGE);

    /** Active or unresolved edges whose child columns include a column of the relation (any writer). */
    static final String EDGES_OF_RELATION = """
            SELECT g.id, g.stage, g.kind, g.status, g.child_columns
            FROM %s g
            WHERE g.child_relation_id = :relationId
            """.formatted(EDGE);

    static final String DELETE_EDGE = "DELETE FROM " + EDGE + " WHERE id = :id";

    static final String INSERT_EDGE = "INSERT INTO " + EDGE + """
             (child_relation_id, datasource, stage, schema_name, relation_name, child_columns,
              parent_relation_id, parent_schema_name, parent_relation_name, parent_columns,
              kind, cardinality, condition, path, status, confidence, evidence_ids, note, rationale)
            VALUES (:childRelationId, :datasource, :agent, :schemaName, :relationName, :childColumns,
                    :parentRelationId, :parentSchemaName, :parentRelationName, :parentColumns,
                    :kind, :cardinality, :condition, :path, :status, :confidence, :evidenceIds, :note, :rationale)
            RETURNING id
            """;

    /** One {@code inclusion} evidence on a child column (stage agent, source sample). */
    static final String INSERT_INCLUSION = "INSERT INTO " + EVIDENCE + """
             (relation_id, column_id, datasource, schema_name, relation_name, column_name, stage, type, source, result)
            VALUES (:relationId,
                    (SELECT id FROM %s WHERE relation_id = :relationId AND column_name = :columnName),
                    :datasource, :schemaName, :relationName, :columnName, :agent, :inclusion, :sample,
                    CAST(:result AS jsonb))
            RETURNING id
            """.formatted(COLUMN);

    private AgentToolQueries() {
    }
}
