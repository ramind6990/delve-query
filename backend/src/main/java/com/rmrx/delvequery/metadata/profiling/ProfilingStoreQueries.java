package com.rmrx.delvequery.metadata.profiling;

import static com.rmrx.delvequery.metadata.catalog.CatalogTables.COLUMN;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.RELATION;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.EVIDENCE;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.FACT;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.INSERT_EVIDENCE_ROWS;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.INSERT_FACT;

import com.rmrx.delvequery.metadata.knowledge.PiiDetection;

/**
 * Stage 4 reads and writes in our database. Params: {@code :datasource}, {@code :stage}, the thresholds of
 * {@link ProfilingStage} ({@code :pii_min_share}, {@code :strong_share}, {@code :format_min_share}) and every
 * {@link com.rmrx.delvequery.metadata.knowledge.Vocabulary#PARAMS vocabulary value}.
 */
public final class ProfilingStoreQueries {

    /** Relations to sample (as Stage 2: all but plain views), with Stage 2's row estimate when there is one. */
    public static final String RELATIONS = """
            SELECT r.schema_name, r.relation_name, (rc.value #>> '{}')::bigint AS row_estimate
            FROM %s r
            LEFT JOIN %s rc ON rc.relation_id = r.id AND rc.column_id IS NULL
                           AND rc.stage = :statistics AND rc.field = :row_count
            WHERE r.datasource = :datasource AND r.kind <> 'view'
            ORDER BY r.schema_name, r.relation_name
            """.formatted(RELATION, FACT);

    /**
     * Every column with its {@code value_kind} (from the type) and its PII hint: from the name, else the comment,
     * else the type ({@code inet}/{@code cidr} → {@code ip_address}, {@code macaddr} → {@code device_id}).
     */
    public static final String COLUMNS = """
            SELECT c.schema_name, c.relation_name, c.column_name,
                   CASE WHEN c.is_array THEN :array
                        WHEN c.enum_id IS NOT NULL THEN :text
                        WHEN c.data_type IN ('smallint', 'integer', 'bigint', 'real', 'double precision', 'oid')
                             OR c.data_type LIKE 'numeric%%' THEN :number
                        WHEN c.data_type = 'boolean' THEN :bool
                        WHEN c.data_type = 'uuid' THEN :uuid
                        WHEN c.data_type IN ('json', 'jsonb') THEN :json
                        WHEN c.data_type IN ('inet', 'cidr') OR c.data_type LIKE 'macaddr%%' THEN :net
                        WHEN c.data_type IN ('date', 'interval') OR c.data_type LIKE 'time%%' THEN :time
                        WHEN c.data_type IN ('bytea', 'tsvector', 'tsquery', 'xml') THEN :opaque
                        ELSE :text END AS kind,
                   coalesce(%s, %s,
                            CASE WHEN c.data_type IN ('inet', 'cidr') THEN :ip_address
                                 WHEN c.data_type LIKE 'macaddr%%' THEN :device_id END) AS hint
            FROM %s c
            WHERE c.datasource = :datasource
            ORDER BY c.schema_name, c.relation_name, c.ordinal_position
            """.formatted(PiiDetection.hint("c.column_name"), PiiDetection.hint("c.comment"), COLUMN);

    /** One {@code table_sample} per relation, after its column profiles (or its error). */
    public static final String INSERT_TABLE_SAMPLE = INSERT_EVIDENCE_ROWS + """
            SELECT r.id, NULL, r.datasource, r.schema_name, r.relation_name, NULL, :stage, :table_sample, :sample,
                   jsonb_strip_nulls(jsonb_build_object(
                       'method', CAST(:method AS text), 'percent', CAST(:percent AS float8), 'seed', CAST(:seed AS int),
                       'row_limit', CAST(:row_limit AS int), 'row_estimate', CAST(:row_estimate AS bigint),
                       'columns', CAST(:column_count AS int),
                       'rows_sampled', (SELECT max((e.result ->> 'rows')::bigint) FROM %s e
                                        WHERE e.relation_id = r.id AND e.stage = :stage AND e.type = :column_profile),
                       'duration_ms', CAST(:duration_ms AS bigint), 'error', CAST(:error AS text)))
            FROM %s r
            WHERE r.datasource = :datasource AND r.schema_name = :schema_name AND r.relation_name = :relation_name
            """.formatted(EVIDENCE, RELATION);

    /**
     * From each {@code column_profile} (plus Stage 2's {@code cardinality_class} / {@code common_values} of the column):
     * <ul>
     *   <li>{@code pii}: {@code {"pii", "kinds"}}; kinds from the name/type hint, JSON key hints and value patterns
     *       matching at least {@code :pii_min_share} of the values. Confidence 0.9 when a pattern matches at least
     *       {@code :strong_share}, 0.6 on hints alone, 0.7 when nothing was found (names and addresses in plain text
     *       are not detected).</li>
     *   <li>{@code exposure}, first match: {@code shape_only} if PII, if the gate withheld values (a stray PII match,
     *       free text, opaque type) or if no value was seen; {@code values} if Stage 2 says low cardinality, or, without
     *       Stage 2, the sample returned values; else {@code examples}. Cites Stage 2's evidence when used.</li>
     *   <li>{@code value_formats}, {@code shape_masks}, {@code text_length} for text columns (masks not for free
     *       text), {@code numeric_shape} for number columns.</li>
     *   <li>{@code json_keys}, {@code array_elements}: per path / per element, with gated values.</li>
     *   <li>{@code common_values} only where Stage 2 wrote none and exposure is {@code values}: frequencies over all
     *       sampled rows (as {@code pg_stats}); complete only when the whole relation was read.</li>
     *   <li>{@code example_values} only when exposure is {@code examples}.</li>
     * </ul>
     */
    public static final String DERIVE_FACTS = INSERT_FACT + """
            SELECT e.relation_id, e.column_id, e.datasource, e.schema_name, e.relation_name, e.column_name,
                   e.stage, f.field, f.value, f.confidence, :active, f.evidence_ids
            FROM %1$s e
            LEFT JOIN %2$s card ON card.column_id = e.column_id AND card.stage = :statistics
                               AND card.field = :cardinality_class
            LEFT JOIN %2$s cv ON cv.column_id = e.column_id AND cv.stage = :statistics AND cv.field = :common_values
            CROSS JOIN LATERAL (
                SELECT e.result ->> 'kind' AS kind, (e.result ->> 'rows')::numeric AS rows,
                       (e.result ->> 'non_null')::numeric AS non_null,
                       ARRAY(SELECT DISTINCT k.k FROM (
                                 SELECT e.result ->> 'hint' AS k
                                 UNION ALL
                                 SELECT jsonb_array_elements_text(e.result -> 'path_hints')
                                 UNION ALL
                                 SELECT s.key FROM jsonb_each(e.result -> 'signals') s
                                 WHERE s.value::numeric >= :pii_min_share) k
                             WHERE k.k IS NOT NULL ORDER BY k.k) AS kinds,
                       EXISTS (SELECT 1 FROM jsonb_each(e.result -> 'signals') s
                               WHERE s.value::numeric >= :strong_share) AS strong) p
            CROSS JOIN LATERAL (
                SELECT CASE WHEN cardinality(p.kinds) > 0 THEN :shape_only
                            WHEN (e.result ->> 'values_withheld')::boolean THEN :shape_only
                            WHEN p.non_null = 0 THEN :shape_only
                            WHEN card.value #>> '{}' = :low THEN :values
                            WHEN card.id IS NULL AND e.result #> '{cell,values}' IS NOT NULL THEN :values
                            ELSE :examples END AS exposure,
                       CASE WHEN p.strong THEN 0.9 WHEN cardinality(p.kinds) > 0 THEN 0.6 ELSE 0.7 END AS pii_confidence,
                       CASE WHEN card.id IS NULL THEN ARRAY[e.id] ELSE ARRAY[e.id] || card.evidence_ids END AS ids) x
            CROSS JOIN LATERAL (VALUES
                (:pii, jsonb_build_object('pii', cardinality(p.kinds) > 0, 'kinds', to_jsonb(p.kinds)),
                 x.pii_confidence, ARRAY[e.id]),
                (:exposure, to_jsonb(x.exposure), x.pii_confidence, x.ids),
                (:value_formats, CASE WHEN p.kind = :text THEN (
                    SELECT CASE WHEN count(*) > 0 THEN jsonb_build_object('formats', jsonb_agg(
                               jsonb_build_object('format', fm.key, 'share', fm.value)
                               ORDER BY fm.value::numeric DESC, fm.key)) END
                    FROM jsonb_each(e.result #> '{cell,strings,formats}') fm
                    WHERE fm.value::numeric >= :format_min_share) END,
                 0.8, ARRAY[e.id]),
                (:shape_masks, CASE WHEN p.kind = :text AND e.result #> '{cell,strings,masks}' IS NOT NULL
                                         AND NOT (e.result #>> '{cell,strings,free_text}')::boolean THEN
                    jsonb_build_object('masks', (SELECT jsonb_agg(jsonb_build_object('mask', m.m -> 0, 'share', m.m -> 1)
                                                                  ORDER BY m.ord)
                                                 FROM jsonb_array_elements(e.result #> '{cell,strings,masks}')
                                                      WITH ORDINALITY AS m(m, ord)),
                                       'distinct', e.result #> '{cell,strings,distinct_masks}') END,
                 0.8, ARRAY[e.id]),
                (:text_length, CASE WHEN p.kind = :text AND e.result #> '{cell,strings}' IS NOT NULL THEN
                    jsonb_build_object('min', e.result #> '{cell,strings,length,min}',
                                       'median', e.result #> '{cell,strings,length,median}',
                                       'max', e.result #> '{cell,strings,length,max}',
                                       'median_words', e.result #> '{cell,strings,words,median}',
                                       'max_words', e.result #> '{cell,strings,words,max}',
                                       'free_text', e.result #> '{cell,strings,free_text}') END,
                 0.8, ARRAY[e.id]),
                (:numeric_shape, CASE WHEN p.kind = :number THEN (e.result #> '{cell,numbers}') - 'count' END,
                 0.8, ARRAY[e.id]),
                (:json_keys, CASE WHEN p.kind = :json AND p.non_null > 0 THEN
                    jsonb_build_object('distinct_paths', e.result -> 'distinct_paths',
                                       'hidden_paths', e.result -> 'hidden_paths',
                                       'paths', coalesce((
                        SELECT jsonb_agg(jsonb_strip_nulls(jsonb_build_object(
                                             'path', q.q -> 'path', 'share', q.q -> 'share', 'types', q.q -> 'types',
                                             'formats', q.q #> '{strings,formats}', 'pii', q.q -> 'hint'))
                                         || CASE WHEN q.q -> 'values' IS NOT NULL
                                                 THEN jsonb_build_object('values', q.q -> 'values') ELSE '{}' END
                                         ORDER BY q.ord)
                        FROM jsonb_array_elements(e.result -> 'paths') WITH ORDINALITY AS q(q, ord)), '[]')) END,
                 0.8, ARRAY[e.id]),
                (:array_elements, CASE WHEN p.kind = :array AND e.result -> 'elements' IS NOT NULL THEN
                    jsonb_strip_nulls(jsonb_build_object(
                        'per_row', e.result #> '{elements,per_row}', 'count', e.result #> '{elements,count}',
                        'distinct', e.result #> '{elements,distinct}', 'types', e.result #> '{elements,types}',
                        'formats', e.result #> '{elements,strings,formats}'))
                    || CASE WHEN e.result #> '{elements,values}' IS NOT NULL
                            THEN jsonb_build_object('values', e.result #> '{elements,values}') ELSE '{}' END END,
                 0.8, ARRAY[e.id]),
                (:common_values, CASE WHEN x.exposure = :values AND cv.id IS NULL
                                           AND e.result #> '{cell,values}' IS NOT NULL THEN
                    jsonb_build_object(
                        'values', (SELECT jsonb_agg(jsonb_build_array(v.v -> 0,
                                                                      round((v.v ->> 1)::numeric * p.non_null / p.rows, 4))
                                                    ORDER BY v.ord)
                                   FROM jsonb_array_elements(e.result #> '{cell,values}') WITH ORDINALITY AS v(v, ord)),
                        'complete', coalesce((e.result ->> 'full_scan')::boolean, false)) END,
                 0.6, ARRAY[e.id]),
                (:example_values, CASE WHEN x.exposure = :examples AND e.result -> 'examples' IS NOT NULL THEN
                    jsonb_build_object('examples', e.result -> 'examples') END,
                 0.8, ARRAY[e.id])
            ) AS f(field, value, confidence, evidence_ids)
            WHERE e.datasource = :datasource AND e.stage = :stage AND e.type = :column_profile
              AND f.value IS NOT NULL
            """.formatted(EVIDENCE, FACT);

    private ProfilingStoreQueries() {
    }
}
