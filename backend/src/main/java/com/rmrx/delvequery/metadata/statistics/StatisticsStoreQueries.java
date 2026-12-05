package com.rmrx.delvequery.metadata.statistics;

import static com.rmrx.delvequery.metadata.catalog.CatalogTables.RELATION;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.EVIDENCE;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.FACT;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.INSERT_FACT;

/**
 * Stage 2 reads and writes in our database. Facts are derived in SQL from this stage's evidence,
 * so each fact cites exactly the evidence rows it was computed from.
 * Params: {@code :datasource}, {@code :stage}, {@code :low_max} and every
 * {@link com.rmrx.delvequery.metadata.knowledge.Vocabulary#PARAMS vocabulary value} ({@code :row_count}, …).
 */
public final class StatisticsStoreQueries {

    /** Relations that have statistics: everything Stage 1 collected except plain views. */
    public static final String RELATIONS = """
            SELECT schema_name, relation_name FROM %s
            WHERE datasource = :datasource AND kind <> 'view'
            ORDER BY schema_name, relation_name
            """.formatted(RELATION);

    /**
     * From {@code table_stats}:
     * <ul>
     *   <li>{@code row_count}: {@code row_estimate}; confidence 0.8, or 0.6 when some member was never analyzed
     *       (then {@code n_live_tup} stood in).</li>
     *   <li>{@code write_pattern} since {@code stats_reset}: {@code unknown} on a replica (counters stay 0 there)
     *       or without counters; {@code no_writes}; {@code append_only} (inserts only); else {@code updated}.</li>
     * </ul>
     */
    public static final String DERIVE_TABLE_FACTS = INSERT_FACT + """
            SELECT e.relation_id, NULL, e.datasource, e.schema_name, e.relation_name, NULL,
                   e.stage, f.field, f.value, f.confidence, :active, ARRAY[e.id]
            FROM %s e
            CROSS JOIN LATERAL jsonb_to_record(e.result) AS r(row_estimate bigint, analyzed boolean, in_recovery boolean,
                                                           n_tup_ins bigint, n_tup_upd bigint, n_tup_del bigint)
            CROSS JOIN LATERAL (VALUES
                (:row_count, to_jsonb(r.row_estimate), CASE WHEN r.analyzed THEN 0.8 ELSE 0.6 END),
                (:write_pattern, to_jsonb(CASE WHEN r.in_recovery OR r.n_tup_ins IS NULL THEN :unknown
                                               WHEN r.n_tup_ins + r.n_tup_upd + r.n_tup_del = 0 THEN :no_writes
                                               WHEN r.n_tup_upd + r.n_tup_del = 0 THEN :append_only
                                               ELSE :updated END), 0.8)
            ) AS f(field, value, confidence)
            WHERE e.datasource = :datasource AND e.stage = :stage AND e.type = :table_stats
              AND f.value IS NOT NULL
            """.formatted(EVIDENCE);

    /**
     * From {@code column_stats}, plus the table's {@code row_count} fact where {@code n_distinct} is a fraction
     * (then the fact also cites the row count's evidence). Runs after {@link #DERIVE_TABLE_FACTS}.
     * <ul>
     *   <li>{@code null_fraction}: {@code null_frac}.</li>
     *   <li>{@code distinct_count}: {@code n_distinct} if positive, {@code -n_distinct × rows} if negative,
     *       0 if all null; none when unknown.</li>
     *   <li>{@code cardinality_class}, first match: {@code unique} (distinct ≥ 99 % of non-null rows),
     *       {@code low} (≤ {@code :low_max}), {@code high} (≥ 10 % of non-null rows), else {@code medium};
     *       none when all null or rows unknown.</li>
     *   <li>{@code common_values}: {@code {"values": [[value, freq], …], "complete": bool}}; complete when the
     *       list holds every distinct value. Only where the MCVs were kept (low cardinality, no PII hint).</li>
     *   <li>{@code value_range}: {@code {"min", "max"}} for number and time columns.</li>
     * </ul>
     */
    public static final String DERIVE_COLUMN_FACTS = INSERT_FACT + """
            SELECT e.relation_id, e.column_id, e.datasource, e.schema_name, e.relation_name, e.column_name,
                   e.stage, f.field, f.value, f.confidence, :active, f.evidence_ids
            FROM %s e
            CROSS JOIN LATERAL jsonb_to_record(e.result) AS s(null_frac float8, n_distinct float8, mcv jsonb,
                                                           mcv_freqs jsonb, min jsonb, max jsonb)
            LEFT JOIN %s rc ON rc.relation_id = e.relation_id AND rc.column_id IS NULL
                           AND rc.stage = e.stage AND rc.field = :row_count
            CROSS JOIN LATERAL (
                SELECT CASE WHEN s.n_distinct > 0 THEN s.n_distinct
                            WHEN s.n_distinct < 0 THEN round(-s.n_distinct * rc.value::float8)
                            WHEN s.null_frac = 1 THEN 0 END AS n,
                       rc.value::float8 * (1 - s.null_frac) AS non_null_rows,
                       CASE WHEN s.n_distinct < 0 THEN ARRAY[e.id] || rc.evidence_ids ELSE ARRAY[e.id] END AS ids) d
            CROSS JOIN LATERAL (VALUES
                (:null_fraction, to_jsonb(s.null_frac), 0.9, ARRAY[e.id]),
                (:distinct_count, to_jsonb(d.n::bigint), 0.7, d.ids),
                (:cardinality_class, to_jsonb(CASE WHEN d.n IS NULL OR d.n = 0 THEN NULL
                                                   WHEN d.n >= 0.99 * d.non_null_rows THEN :unique
                                                   WHEN d.n <= :low_max THEN :low
                                                   WHEN d.non_null_rows IS NULL THEN NULL
                                                   WHEN d.n >= 0.1 * d.non_null_rows THEN :high
                                                   ELSE :medium END), 0.8, d.ids),
                (:common_values, CASE WHEN s.mcv IS NOT NULL THEN (
                    SELECT jsonb_build_object(
                               'values', jsonb_agg(jsonb_build_array(v.val, q.freq) ORDER BY v.ord),
                               'complete', d.n > 0 AND count(*) >= d.n)
                    FROM jsonb_array_elements(s.mcv) WITH ORDINALITY AS v(val, ord)
                    JOIN jsonb_array_elements(s.mcv_freqs) WITH ORDINALITY AS q(freq, ord) ON q.ord = v.ord) END,
                 0.9, ARRAY[e.id]),
                (:value_range, CASE WHEN s.min IS NOT NULL THEN jsonb_build_object('min', s.min, 'max', s.max) END,
                 0.7, ARRAY[e.id])
            ) AS f(field, value, confidence, evidence_ids)
            WHERE e.datasource = :datasource AND e.stage = :stage AND e.type = :column_stats
              AND f.value IS NOT NULL
            """.formatted(EVIDENCE, FACT);

    private StatisticsStoreQueries() {
    }
}
