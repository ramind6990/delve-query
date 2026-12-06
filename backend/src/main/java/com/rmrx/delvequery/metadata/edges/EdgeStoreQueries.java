package com.rmrx.delvequery.metadata.edges;

import static com.rmrx.delvequery.metadata.catalog.CatalogTables.RELATION;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.EVIDENCE;
import static com.rmrx.delvequery.persistence.Databases.APP_SCHEMA;

/**
 * Harvest Stage 5 in our database. Only declared FKs become edges here; observed query and view joins stay
 * evidence for the agent. Params: {@code :datasource}, {@code :stage} and every
 * {@link com.rmrx.delvequery.metadata.knowledge.Vocabulary#PARAMS vocabulary value}.
 */
public final class EdgeStoreQueries {

    public static final String EDGE = APP_SCHEMA + ".edge";

    /** Removes the edges this stage wrote for a datasource (edges by other writers stay). */
    public static final String DELETE_STAGE =
            "DELETE FROM " + EDGE + " WHERE datasource = :datasource AND stage = :stage";

    static final String NOTE_PARENT_NOT_COLLECTED = "parent outside the collected schemas";

    /**
     * One edge per {@code declared_fk} evidence: kind {@code declared}, status {@code active}, confidence 1.0
     * (the FK is assumed valid; {@code validated} stays on the evidence for a later check).
     * The parent is resolved by name; when it lies outside the collected schemas its id is null, its names are
     * kept and a note says so. Cardinality {@code one_to_one} when the child columns contain a full key of the
     * child (a key without predicate in its {@code table_catalog}), which the edge then also cites; else
     * {@code many_to_one}.
     */
    public static final String DECLARED_EDGES = "INSERT INTO " + EDGE + """
             (child_relation_id, datasource, stage, schema_name, relation_name, child_columns,
              parent_relation_id, parent_schema_name, parent_relation_name, parent_columns,
              kind, cardinality, status, confidence, evidence_ids, note)
            SELECT e.relation_id, e.datasource, :stage, e.schema_name, e.relation_name,
                   ARRAY(SELECT jsonb_array_elements_text(e.result -> 'columns')),
                   p.id, e.result -> 'ref' ->> 'schema', e.result -> 'ref' ->> 'relation',
                   ARRAY(SELECT jsonb_array_elements_text(e.result -> 'ref' -> 'columns')),
                   :declared, CASE WHEN k.id IS NULL THEN :many_to_one ELSE :one_to_one END, :active, 1.0,
                   CASE WHEN k.id IS NULL THEN ARRAY[e.id] ELSE ARRAY[e.id, k.id] END,
                   CASE WHEN p.id IS NULL THEN CAST(:noteParentNotCollected AS text) END
            FROM %s e
            LEFT JOIN %s p ON p.datasource = e.datasource AND p.schema_name = e.result -> 'ref' ->> 'schema'
                          AND p.relation_name = e.result -> 'ref' ->> 'relation'
            LEFT JOIN LATERAL (
                SELECT t.id
                FROM %s t
                WHERE t.relation_id = e.relation_id AND t.datasource = e.datasource AND t.stage = :catalog
                  AND t.type = :table_catalog
                  AND EXISTS (SELECT 1 FROM jsonb_array_elements(t.result -> 'keys') x(k)
                              WHERE jsonb_typeof(x.k -> 'predicate') = 'null'
                                AND (x.k -> 'columns') <@ (e.result -> 'columns'))) k ON TRUE
            WHERE e.datasource = :datasource AND e.stage = :catalog AND e.type = :declared_fk
            """.formatted(EVIDENCE, RELATION, EVIDENCE);

    private EdgeStoreQueries() {
    }
}
