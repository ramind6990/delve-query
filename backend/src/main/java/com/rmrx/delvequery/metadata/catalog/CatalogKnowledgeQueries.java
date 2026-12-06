package com.rmrx.delvequery.metadata.catalog;

import static com.rmrx.delvequery.metadata.catalog.CatalogTables.COLUMN;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.CONSTRAINT;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.ENUM;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.INDEX;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.RELATION;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.EVIDENCE;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.INSERT_EVIDENCE_ROWS;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.INSERT_FACT;

import java.util.List;

/**
 * Stage 1b: evidence and facts derived from the stored catalog, in our database only (no target read).
 * Evidence is thin: what the catalog states, citable by id. Facts are the few normalized items the agent and the
 * renderer use; structure itself (names, types, nullability) stays in {@code catalog_*}. All facts have confidence
 * 1.0: the database declares them.
 * Params: {@code :datasource}, {@code :stage} and every
 * {@link com.rmrx.delvequery.metadata.knowledge.Vocabulary#PARAMS vocabulary value}.
 */
public final class CatalogKnowledgeQueries {

    /**
     * {@code table_catalog}, one per relation: {@code kind}, {@code partition_key}, {@code comment} and
     * {@code keys}: every PRIMARY KEY and UNIQUE constraint, then every unique index that backs no constraint and
     * has no expression part ({@code origin} index); a partial index keeps its {@code predicate}.
     * Each key: {@code {kind, name, columns, origin, predicate}}; PK first.
     */
    public static final String INSERT_TABLE_EVIDENCE = INSERT_EVIDENCE_ROWS + """
            SELECT r.id, NULL, r.datasource, r.schema_name, r.relation_name, NULL, :stage, :table_catalog, :catalog,
                   jsonb_build_object('kind', r.kind, 'partition_key', r.partition_key, 'comment', r.comment,
                                      'keys', coalesce(k.keys, CAST('[]' AS jsonb)))
            FROM %s r
            LEFT JOIN LATERAL (
                SELECT jsonb_agg(jsonb_build_object('kind', x.kind, 'name', x.name, 'columns', to_jsonb(x.columns),
                                                    'origin', x.origin, 'predicate', x.predicate)
                                 ORDER BY x.ord, x.name) AS keys
                FROM (SELECT c.type AS kind, c.constraint_name AS name, c.columns, CAST(:constraint AS text) AS origin,
                             CAST(NULL AS text) AS predicate, CASE WHEN c.type = :primary_key THEN 0 ELSE 1 END AS ord
                      FROM %s c
                      WHERE c.relation_id = r.id AND c.type IN (:primary_key, :unique)
                      UNION ALL
                      SELECT :unique, i.index_name, i.column_names, :index, i.predicate, 2
                      FROM %s i
                      WHERE i.relation_id = r.id AND i.is_unique AND NOT i.backs_constraint
                        AND array_position(i.column_names, NULL) IS NULL) x) k ON TRUE
            WHERE r.datasource = :datasource
            """.formatted(RELATION, CONSTRAINT, INDEX);

    /**
     * {@code column_catalog}, one per column: the definition as stored ({@code data_type}, {@code is_array},
     * {@code enum {schema, name, labels}}, {@code not_null}, {@code default_expr}, {@code is_identity},
     * {@code generated_expr}, {@code comment}) and {@code indexes}: every index with the column as a plain key part,
     * {@code {name, position, unique, partial, method}}.
     */
    public static final String INSERT_COLUMN_EVIDENCE = INSERT_EVIDENCE_ROWS + """
            SELECT c.relation_id, c.id, c.datasource, c.schema_name, c.relation_name, c.column_name,
                   :stage, :column_catalog, :catalog,
                   jsonb_build_object(
                       'data_type', c.data_type, 'is_array', c.is_array,
                       'enum', CASE WHEN e.id IS NOT NULL THEN jsonb_build_object(
                                   'schema', e.schema_name, 'name', e.enum_name, 'labels', to_jsonb(e.labels)) END,
                       'not_null', c.not_null, 'default_expr', c.default_expr, 'is_identity', c.is_identity,
                       'generated_expr', c.generated_expr, 'comment', c.comment,
                       'indexes', coalesce(ix.indexes, CAST('[]' AS jsonb)))
            FROM %s c
            LEFT JOIN %s e ON e.id = c.enum_id
            LEFT JOIN LATERAL (
                SELECT jsonb_agg(jsonb_build_object('name', i.index_name, 'position', p.pos, 'unique', i.is_unique,
                                                    'partial', i.predicate IS NOT NULL, 'method', i.method)
                                 ORDER BY i.index_name) AS indexes
                FROM %s i
                CROSS JOIN LATERAL (SELECT array_position(i.column_names, c.column_name) AS pos) p
                WHERE i.relation_id = c.relation_id AND p.pos IS NOT NULL) ix ON TRUE
            WHERE c.datasource = :datasource
            """.formatted(COLUMN, ENUM, INDEX);

    /**
     * {@code declared_fk}, one per FOREIGN KEY (subject: the child relation; composite keys stay together):
     * {@code constraint}, {@code columns}, {@code ref {schema, relation, columns}} (lined up with {@code columns}),
     * {@code ref_collected} (false when the parent lies outside the collected schemas), {@code on_delete},
     * {@code validated} (false for NOT VALID). Harvest Stage 5 turns it into an edge.
     */
    public static final String INSERT_FK_EVIDENCE = INSERT_EVIDENCE_ROWS + """
            SELECT c.relation_id, NULL, c.datasource, c.schema_name, c.relation_name, NULL,
                   :stage, :declared_fk, :catalog,
                   jsonb_build_object(
                       'constraint', c.constraint_name, 'columns', to_jsonb(c.columns),
                       'ref', jsonb_build_object('schema', c.fk_ref_schema_name, 'relation', c.fk_ref_relation_name,
                                                 'columns', to_jsonb(c.fk_ref_columns)),
                       'ref_collected', c.fk_ref_relation_id IS NOT NULL, 'on_delete', c.fk_on_delete,
                       'validated', c.validated)
            FROM %s c
            WHERE c.datasource = :datasource AND c.type = 'foreign_key'
            """.formatted(CONSTRAINT);

    /**
     * {@code check_constraint}, one per CHECK, bound per row ({@link CatalogStage.CheckRow}): subject the column
     * when the CHECK references exactly one, else the relation. {@code constraint}, {@code definition},
     * {@code columns}, {@code validated}, {@code values} (parsed by {@link CheckValues}, null when not a list).
     */
    public static final String INSERT_CHECK_EVIDENCE = INSERT_EVIDENCE_ROWS + """
            SELECT c.relation_id, col.id, c.datasource, c.schema_name, c.relation_name, col.column_name,
                   :stage, :type, :source,
                   jsonb_build_object('constraint', c.constraint_name, 'definition', c.definition,
                                      'columns', to_jsonb(c.columns), 'validated', c.validated,
                                      'values', to_jsonb(CAST(:values AS text[])))
            FROM %s c
            LEFT JOIN %s col ON col.relation_id = c.relation_id AND cardinality(c.columns) = 1
                            AND col.column_name = c.columns[1]
            WHERE c.datasource = :datasource AND c.schema_name = :schemaName AND c.relation_name = :relationName
              AND c.constraint_name = :constraintName
            """.formatted(CONSTRAINT, COLUMN);

    /** {@code table_keys} on every relation but plain views: {@code {"keys": [...]}} as in {@code table_catalog}. */
    public static final String DERIVE_TABLE_KEYS = INSERT_FACT + """
            SELECT e.relation_id, NULL, e.datasource, e.schema_name, e.relation_name, NULL, e.stage, :table_keys,
                   jsonb_build_object('keys', e.result -> 'keys'), 1.0, :active, ARRAY[e.id]
            FROM %s e
            WHERE e.datasource = :datasource AND e.stage = :stage AND e.type = :table_catalog
              AND e.result ->> 'kind' <> 'view'
            """.formatted(EVIDENCE);

    /**
     * {@code key_membership} only on columns in at least one key: the keys holding the column, each as in
     * {@code table_catalog} plus its 1-based {@code position}. Absent = in no key (the relation's
     * {@code table_keys} lists every key). Cites the relation's {@code table_catalog}.
     */
    public static final String DERIVE_KEY_MEMBERSHIP = INSERT_FACT + """
            SELECT c.relation_id, c.column_id, c.datasource, c.schema_name, c.relation_name, c.column_name,
                   c.stage, :key_membership, jsonb_build_object('keys', m.keys), 1.0, :active, ARRAY[t.id]
            FROM %s c
            JOIN %s t ON t.relation_id = c.relation_id AND t.datasource = c.datasource AND t.stage = c.stage
                     AND t.type = :table_catalog
            CROSS JOIN LATERAL (
                SELECT jsonb_agg(k.key || jsonb_build_object('position', p.pos) ORDER BY k.ord) AS keys
                FROM jsonb_array_elements(t.result -> 'keys') WITH ORDINALITY k(key, ord)
                CROSS JOIN LATERAL (
                    SELECT min(x.ord) AS pos
                    FROM jsonb_array_elements_text(k.key -> 'columns') WITH ORDINALITY x(name, ord)
                    WHERE x.name = c.column_name) p
                WHERE p.pos IS NOT NULL) m
            WHERE c.datasource = :datasource AND c.stage = :stage AND c.type = :column_catalog
              AND t.result ->> 'kind' <> 'view' AND m.keys IS NOT NULL
            """.formatted(EVIDENCE, EVIDENCE);

    /**
     * {@code allowed_values} on a column with enum labels and/or a validated CHECK with a parsed value list
     * (NOT VALID checks are left out: old rows may break them). Sources: the enum (labels in declared order) and
     * each such CHECK; values are those of the first source (the enum when there is one) found in every source.
     * {@code {"values": [...], "source": enum | check | enum_check, "complete": true}}, plus
     * {@code "elements": true} on an array column (the values are allowed per element). Cites every source.
     */
    public static final String DERIVE_ALLOWED_VALUES = INSERT_FACT + """
            WITH sources AS (
                SELECT e.relation_id, e.column_id, e.datasource, e.schema_name, e.relation_name, e.column_name,
                       e.stage, e.id, 0 AS rank, CAST(:enum AS text) AS kind,
                       ARRAY(SELECT jsonb_array_elements_text(e.result -> 'enum' -> 'labels')) AS vals,
                       CAST(e.result ->> 'is_array' AS boolean) AS is_array
                FROM %s e
                WHERE e.datasource = :datasource AND e.stage = :stage AND e.type = :column_catalog
                  AND jsonb_typeof(e.result -> 'enum') = 'object'
                UNION ALL
                SELECT e.relation_id, e.column_id, e.datasource, e.schema_name, e.relation_name, e.column_name,
                       e.stage, e.id, 1, :check,
                       ARRAY(SELECT jsonb_array_elements_text(e.result -> 'values')),
                       CAST(c.result ->> 'is_array' AS boolean)
                FROM %s e
                JOIN %s c ON c.column_id = e.column_id AND c.stage = e.stage AND c.type = :column_catalog
                WHERE e.datasource = :datasource AND e.stage = :stage AND e.type = :check_constraint
                  AND e.column_id IS NOT NULL AND jsonb_typeof(e.result -> 'values') = 'array'
                  AND CAST(e.result ->> 'validated' AS boolean)),
            firsts AS (
                SELECT DISTINCT ON (column_id) * FROM sources ORDER BY column_id, rank, id),
            facts AS (
                SELECT f.relation_id, f.column_id, f.datasource, f.schema_name, f.relation_name, f.column_name,
                       f.stage, f.is_array,
                       (SELECT jsonb_agg(u.v ORDER BY u.o)
                        FROM unnest(f.vals) WITH ORDINALITY u(v, o)
                        WHERE NOT EXISTS (SELECT 1 FROM sources s
                                          WHERE s.column_id = f.column_id AND NOT u.v = ANY (s.vals))) AS vals,
                       (SELECT CASE WHEN bool_or(s.kind = :enum) AND bool_or(s.kind = :check) THEN :enum_check
                                    WHEN bool_or(s.kind = :enum) THEN :enum ELSE :check END
                        FROM sources s WHERE s.column_id = f.column_id) AS source,
                       (SELECT array_agg(s.id ORDER BY s.id) FROM sources s WHERE s.column_id = f.column_id) AS ids
                FROM firsts f)
            SELECT relation_id, column_id, datasource, schema_name, relation_name, column_name, stage, :allowed_values,
                   jsonb_build_object('values', vals, 'source', source, 'complete', true)
                       || CASE WHEN is_array THEN jsonb_build_object('elements', true) ELSE CAST('{}' AS jsonb) END,
                   1.0, :active, ids
            FROM facts
            WHERE vals IS NOT NULL
            """.formatted(EVIDENCE, EVIDENCE, EVIDENCE);

    /** {@code comment} on every relation and column with a {@code COMMENT ON}: the text. */
    public static final String DERIVE_COMMENTS = INSERT_FACT + """
            SELECT e.relation_id, e.column_id, e.datasource, e.schema_name, e.relation_name, e.column_name,
                   e.stage, :comment, e.result -> 'comment', 1.0, :active, ARRAY[e.id]
            FROM %s e
            WHERE e.datasource = :datasource AND e.stage = :stage AND e.type IN (:table_catalog, :column_catalog)
              AND jsonb_typeof(e.result -> 'comment') = 'string'
            """.formatted(EVIDENCE);

    /** Evidence written in SQL, in order (CHECK evidence is batch-inserted by the stage after these). */
    public static final List<String> INSERT_EVIDENCE = List.of(INSERT_TABLE_EVIDENCE, INSERT_COLUMN_EVIDENCE,
            INSERT_FK_EVIDENCE);

    public static final List<String> DERIVE_FACTS = List.of(DERIVE_TABLE_KEYS, DERIVE_KEY_MEMBERSHIP,
            DERIVE_ALLOWED_VALUES, DERIVE_COMMENTS);

    private CatalogKnowledgeQueries() {
    }
}
