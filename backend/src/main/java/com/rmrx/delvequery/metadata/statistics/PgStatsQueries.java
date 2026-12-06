package com.rmrx.delvequery.metadata.statistics;

import static com.rmrx.delvequery.metadata.knowledge.FactStore.EVIDENCE_HEADER;

import com.rmrx.delvequery.metadata.knowledge.PiiDetection;

/**
 * Stage 2 reads from a target database's statistics views. Each query returns
 * {@link com.rmrx.delvequery.metadata.knowledge.Evidence} rows for one chunk of relations.
 * Params: the evidence header ({@code :datasource, :stage, :type, :source}), {@code :schemaNames} and
 * {@code :relationNames} (parallel text[], the chunk), {@code :low_max} (column stats only).
 * A partitioned table is measured through its leaf partitions (counters) and inherited stats (columns).
 */
public final class PgStatsQueries {

    /** Applies to namespace alias {@code n} and relation alias {@code c}. */
    private static final String CHUNK = """
            JOIN unnest(CAST(:schemaNames AS text[]), CAST(:relationNames AS text[])) AS chunk(schema_name, relation_name)
              ON chunk.schema_name = n.nspname AND chunk.relation_name = c.relname
            """;

    /**
     * Sums over the relation itself, or over the leaf partitions of a partitioned table.
     * {@code row_estimate} takes {@code reltuples} where analyzed, else {@code n_live_tup}, per member.
     */
    public static final String TABLE_STATS = "SELECT " + EVIDENCE_HEADER + """
                   n.nspname AS schema_name, c.relname AS relation_name, NULL AS column_name,
                   jsonb_build_object(
                       'row_estimate', t.row_estimate, 'analyzed', t.analyzed, 'members', t.members,
                       'n_live_tup', t.n_live_tup, 'n_dead_tup', t.n_dead_tup,
                       'n_tup_ins', t.n_tup_ins, 'n_tup_upd', t.n_tup_upd, 'n_tup_del', t.n_tup_del,
                       'n_mod_since_analyze', t.n_mod_since_analyze,
                       'seq_scan', t.seq_scan, 'idx_scan', t.idx_scan,
                       'last_analyzed', t.last_analyzed, 'total_bytes', t.total_bytes,
                       'stats_reset', d.stats_reset, 'in_recovery', pg_is_in_recovery())::text AS result
            FROM pg_class c
            JOIN pg_namespace n ON n.oid = c.relnamespace
            """ + CHUNK + """
            CROSS JOIN LATERAL (
                SELECT round(sum(CASE WHEN p.reltuples >= 0 THEN p.reltuples ELSE s.n_live_tup END))::bigint
                           AS row_estimate,
                       bool_and(p.reltuples >= 0) AS analyzed, count(*) AS members,
                       sum(s.n_live_tup) AS n_live_tup, sum(s.n_dead_tup) AS n_dead_tup,
                       sum(s.n_tup_ins) AS n_tup_ins, sum(s.n_tup_upd) AS n_tup_upd, sum(s.n_tup_del) AS n_tup_del,
                       sum(s.n_mod_since_analyze) AS n_mod_since_analyze,
                       sum(s.seq_scan) AS seq_scan, sum(s.idx_scan) AS idx_scan,
                       max(greatest(s.last_analyze, s.last_autoanalyze)) AS last_analyzed,
                       sum(pg_total_relation_size(p.oid)) AS total_bytes
                FROM (SELECT relid FROM pg_partition_tree(c.oid) WHERE c.relkind = 'p' AND isleaf
                      UNION ALL
                      SELECT c.oid WHERE c.relkind <> 'p') m
                JOIN pg_class p ON p.oid = m.relid
                LEFT JOIN pg_stat_user_tables s ON s.relid = p.oid) t
            CROSS JOIN (SELECT stats_reset FROM pg_stat_database WHERE datname = current_database()) d
            ORDER BY n.nspname, c.relname
            """;

    /**
     * One row per analyzed column ({@code inherited} stats for partitioned tables).
     * {@code value_kind}: {@code number} (int/numeric/float), {@code time} (date/time types), {@code text}
     * (string/enum/boolean); other types (arrays, json, ranges, …) get no values at all.
     * {@code mcv}/{@code mcv_freqs} only for low-cardinality columns (at most {@code :low_max} distinct values),
     * values cut to 100 chars, and dropped ({@code mcv_withheld}) when the column's name or comment hints at PII or
     * any value matches a PII pattern ({@link PiiDetection}).
     * {@code min}/{@code max} over histogram bounds and MCVs (the histogram excludes MCVs), number and time only, and
     * not for PII-hinted columns ({@code birth_date}); time values compare as text, which orders correctly because
     * target sessions use ISO dates in UTC. Needs the vocabulary parameters (PII kinds).
     */
    public static final String COLUMN_STATS = "SELECT " + EVIDENCE_HEADER + """
                   s.schemaname AS schema_name, s.tablename AS relation_name, s.attname AS column_name,
                   jsonb_build_object(
                       'null_frac', s.null_frac, 'n_distinct', s.n_distinct,
                       'avg_width', s.avg_width, 'correlation', s.correlation, 'value_kind', k.kind,
                       'mcv', CASE WHEN m.keep THEN to_jsonb(ARRAY(SELECT left(u.x, 100)
                                                                   FROM unnest(v.vals) WITH ORDINALITY AS u(x, ord)
                                                                   ORDER BY u.ord)) END,
                       'mcv_freqs', CASE WHEN m.keep THEN to_jsonb(s.most_common_freqs) END,
                       'mcv_withheld', m.low AND v.vals IS NOT NULL AND NOT m.keep, 'pii_hint', h.hint,
                       'min', r.min_value, 'max', r.max_value)::text AS result
            FROM pg_stats s
            JOIN pg_namespace n ON n.nspname = s.schemaname
            JOIN pg_class c ON c.relnamespace = n.oid AND c.relname = s.tablename
            """ + CHUNK + """
            JOIN pg_attribute a ON a.attrelid = c.oid AND a.attname = s.attname
            JOIN pg_type y ON y.oid = a.atttypid
            CROSS JOIN LATERAL (
                SELECT CASE WHEN y.typname IN ('int2', 'int4', 'int8', 'numeric', 'float4', 'float8') THEN 'number'
                            WHEN y.typcategory = 'D' THEN 'time'
                            WHEN y.typcategory IN ('S', 'E', 'B') THEN 'text' END AS kind) k
            CROSS JOIN LATERAL (
                SELECT CASE WHEN k.kind IS NOT NULL THEN s.most_common_vals::text::text[] END AS vals,
                       CASE WHEN k.kind IN ('number', 'time') THEN s.histogram_bounds::text::text[] END AS bounds) v
            CROSS JOIN LATERAL (
                SELECT coalesce(""" + PiiDetection.hint("a.attname::text") + ", "
            + PiiDetection.hint("col_description(c.oid, a.attnum)") + """
                       ) AS hint) h
            CROSS JOIN LATERAL (
                SELECT l.low, l.low AND v.vals IS NOT NULL AND h.hint IS NULL
                       AND NOT EXISTS (SELECT 1 FROM unnest(v.vals) AS x WHERE\s""" + PiiDetection.anyPattern("x") + """
                       ) AS keep
                FROM (SELECT CASE WHEN s.n_distinct >= 0 THEN s.n_distinct ELSE -s.n_distinct * c.reltuples END
                                 BETWEEN 1 AND :low_max AS low) l) m
            CROSS JOIN LATERAL (
                SELECT CASE k.kind WHEN 'number' THEN to_jsonb(min(CASE WHEN k.kind = 'number' THEN x::numeric END))
                                   WHEN 'time' THEN to_jsonb(min(x)) END AS min_value,
                       CASE k.kind WHEN 'number' THEN to_jsonb(max(CASE WHEN k.kind = 'number' THEN x::numeric END))
                                   WHEN 'time' THEN to_jsonb(max(x)) END AS max_value
                FROM unnest(v.bounds || v.vals) AS x
                WHERE k.kind IN ('number', 'time') AND h.hint IS NULL) r
            WHERE s.inherited = (c.relkind = 'p')
            ORDER BY s.schemaname, s.tablename, a.attnum
            """;

    private PgStatsQueries() {
    }
}
