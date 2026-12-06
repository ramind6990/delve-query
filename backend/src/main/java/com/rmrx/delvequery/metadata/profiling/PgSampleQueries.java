package com.rmrx.delvequery.metadata.profiling;

import static com.rmrx.delvequery.metadata.knowledge.FactStore.EVIDENCE_HEADER;

import java.util.List;
import java.util.stream.Collectors;

import com.rmrx.delvequery.metadata.knowledge.PiiDetection;
import com.rmrx.delvequery.persistence.Databases;

/**
 * Stage 4 reads one sample per relation from a target database and profiles it there: raw values never leave the
 * target, only aggregates do, and values only behind the gate described on {@link #profile}.
 */
public final class PgSampleQueries {

    /**
     * Profiles every column of the sample {@code s} (built by {@link #profile}) in one pass: each row becomes JSON
     * ({@code to_jsonb}), each non-null cell an <em>item</em>, and so do array elements and JSON values at the first
     * two key levels. Items are classified (format family, mask, length, words, PII patterns), grouped per column and
     * level ({@code cell}, {@code element}, {@code key} + path), and returned as one {@code column_profile} evidence row
     * per column.
     * <p>
     * The <b>gate</b> of a column is open when nothing hints at PII (name hint, type, JSON key hint, any value matching
     * a PII pattern, even once) and its strings are not free text. Only an open column returns values (low-cardinality
     * groups, strings cut to 100 chars), examples (5, cut to 200), number ranges and prefixes.
     * Params: the evidence header, {@code :schema_name}, {@code :relation_name}, {@code :names} / {@code :kinds} /
     * {@code :hints} (parallel text[] in column order), {@code :row_limit}, {@code :full}, {@code :low_max}
     * and the vocabulary.
     */
    private static final String BODY = """
            , col AS (
                SELECT c.name, c.kind, c.hint, c.ord
                FROM unnest(CAST(:names AS text[]), CAST(:kinds AS text[]), CAST(:hints AS text[]))
                     WITH ORDINALITY AS c(name, kind, hint, ord)),
            n AS (SELECT count(*) AS rows FROM s),
            cell AS MATERIALIZED (
                SELECT e.key AS name, e.value AS v
                FROM s CROSS JOIN LATERAL jsonb_each(to_jsonb(s.*)) AS e  -- s.*: a column may be named s
                WHERE jsonb_typeof(e.value) <> 'null'),
            item AS (
                SELECT c.name, col.kind, 'cell' AS level, '' AS path, c.v FROM cell c JOIN col USING (name)
                UNION ALL
                SELECT c.name, col.kind, 'element', '', x.v
                FROM cell c JOIN col USING (name)
                CROSS JOIN LATERAL jsonb_array_elements(CASE WHEN jsonb_typeof(c.v) = 'array' THEN c.v ELSE '[]' END) AS x(v)
                WHERE col.kind IN (:array, :json)
                UNION ALL
                SELECT c.name, col.kind, 'key', k.path, k.v
                FROM cell c JOIN col USING (name)
                CROSS JOIN LATERAL (
                    SELECT t.key AS path, t.value AS v
                    FROM jsonb_each(CASE WHEN jsonb_typeof(c.v) = 'object' THEN c.v ELSE '{}' END) AS t
                    UNION ALL
                    SELECT t.key || '.' || u.key, u.value
                    FROM jsonb_each(CASE WHEN jsonb_typeof(c.v) = 'object' THEN c.v ELSE '{}' END) AS t
                    CROSS JOIN LATERAL jsonb_each(CASE WHEN jsonb_typeof(t.value) = 'object' THEN t.value ELSE '{}' END) AS u
                ) AS k
                WHERE col.kind = :json),
            val AS MATERIALIZED (
                SELECT name, kind, level, path, v, count(*) AS c FROM item GROUP BY 1, 2, 3, 4, 5),
            cls AS MATERIALIZED (
                SELECT i.name, i.level, i.path, i.v, i.c, jsonb_typeof(i.v) AS type, t.str, t.len, f.family,
                       CASE WHEN jsonb_typeof(i.v) = 'number' THEN (i.v #>> '{}')::numeric END AS num,
                       CASE WHEN t.len <= 40 THEN
                           regexp_replace(regexp_replace(regexp_replace(regexp_replace(regexp_replace(t.str,
                               '[[:digit:]]', '9', 'g'), '[[:upper:]]', 'A', 'g'), '[[:lower:]]', 'a', 'g'),
                               '(?![Aa])[[:alpha:]]', 'a', 'g'), '[^ -/:-@[-`{-~Aa9]', '*', 'g') END AS mask,
                       CASE WHEN t.str IS NOT NULL THEN cardinality(regexp_split_to_array(btrim(t.str), '\\s+')) END AS words,
                       CASE WHEN f.family = :prefixed_id THEN substring(t.str FROM '^([A-Za-z]{2,10}[_-])') END AS prefix,
                       coalesce(f.family = :email OR i.path ~ '@' OR\s""" + PiiDetection.containsEmail("t.str") + """
                           , false) AS hit_email,
                       coalesce(f.family = :phone OR\s""" + PiiDetection.containsPhone("t.str") + """
                           , false) AS hit_phone,
                       coalesce(f.family = :ip_address OR\s""" + PiiDetection.containsIpv4("t.str") + """
                           , false) AS hit_ip,
                       coalesce(f.family = :mac_address, false) AS hit_mac,
                       coalesce(f.family = :payment_card, false) AS hit_card,
                       coalesce(f.family = :iban, false) AS hit_iban
                FROM val i
                CROSS JOIN LATERAL (
                    SELECT CASE WHEN jsonb_typeof(i.v) = 'string' AND i.kind IN (:text, :net, :array, :json)
                                THEN left(i.v #>> '{}', 1000) END AS str,
                           CASE WHEN jsonb_typeof(i.v) = 'string' AND i.kind IN (:text, :net, :array, :json)
                                THEN char_length(i.v #>> '{}') END AS len) t
                CROSS JOIN LATERAL (
                    SELECT CASE
                        WHEN t.str IS NULL THEN NULL
                        WHEN t.str ~ '^\\s*$' THEN :blank
                        WHEN t.str ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' THEN :uuid
                        WHEN\s""" + PiiDetection.isEmail("t.str") + """
                             THEN :email
                        WHEN t.str ~* '^(https?|ftp)://\\S+$' THEN :url
                        WHEN t.str ~ '^\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2}' THEN :iso_timestamp
                        WHEN t.str ~ '^\\d{4}-\\d{2}-\\d{2}$' THEN :iso_date
                        WHEN t.str ~ '^\\d{2}:\\d{2}(:\\d{2}(\\.\\d+)?)?([+-]\\d{2}(:\\d{2})?)?$' THEN :iso_time
                        WHEN\s""" + PiiDetection.isMac("t.str") + """
                             THEN :mac_address
                        WHEN\s""" + PiiDetection.isIp("t.str") + """
                             THEN :ip_address
                        WHEN\s""" + PiiDetection.isCard("t.str") + """
                             THEN :payment_card
                        WHEN\s""" + PiiDetection.isPhone("t.str") + """
                             THEN :phone
                        WHEN t.str ~ '^[+-]?\\d+([.,]\\d+)?$' THEN :numeric_text
                        WHEN\s""" + PiiDetection.isIban("t.str") + """
                             THEN :iban
                        WHEN t.str ~ '^\\s*[\\[{]' AND t.str IS JSON THEN :json
                        WHEN t.str ~ '^[A-Za-z]{2,10}[_-][A-Za-z0-9_-]*\\d[A-Za-z0-9_-]*$' THEN :prefixed_id
                    END AS family) f),
            agg AS (
                SELECT c.name, c.level, c.path, sum(c.c) AS cnt, count(*) AS dist,
                       coalesce(sum(c.c) FILTER (WHERE c.str IS NOT NULL), 0) AS n_str,
                       coalesce(sum(c.c) FILTER (WHERE c.num IS NOT NULL), 0) AS n_num,
                       coalesce(sum(c.c) FILTER (WHERE c.hit_email), 0) AS hit_email,
                       coalesce(sum(c.c) FILTER (WHERE c.hit_phone), 0) AS hit_phone,
                       coalesce(sum(c.c) FILTER (WHERE c.hit_ip), 0) AS hit_ip,
                       coalesce(sum(c.c) FILTER (WHERE c.hit_mac), 0) AS hit_mac,
                       coalesce(sum(c.c) FILTER (WHERE c.hit_card), 0) AS hit_card,
                       coalesce(sum(c.c) FILTER (WHERE c.hit_iban), 0) AS hit_iban,
                       min(c.len) AS len_min, max(c.len) AS len_max, max(c.words) AS words_max,
                       count(DISTINCT c.mask) AS masks,
                       coalesce(sum(c.c) FILTER (WHERE c.num = trunc(c.num)), 0) AS n_int,
                       max(scale(trim_scale(c.num))) AS decimals,
                       coalesce(sum(c.c) FILTER (WHERE c.num = trunc(c.num) AND c.num <> 0 AND c.num % 100 = 0), 0) AS n_x100,
                       coalesce(sum(c.c) FILTER (WHERE c.num < 0), 0) AS n_neg,
                       coalesce(sum(c.c) FILTER (WHERE c.num = 0), 0) AS n_zero,
                       min(c.num) AS num_min, max(c.num) AS num_max,
                       coalesce(bool_or(c.str IS NULL AND length(c.v::text) > 100), false) AS long_values
                FROM cls c
                GROUP BY c.name, c.level, c.path),
            med AS (
                -- percentile_disc over distinct values weighted by their counts: first value reaching the share
                SELECT y.name, y.level, y.path,
                       min(y.x) FILTER (WHERE y.metric = 'len' AND y.cum >= 0.5 * y.tot) AS len_median,
                       min(y.x) FILTER (WHERE y.metric = 'words' AND y.cum >= 0.5 * y.tot) AS words_median,
                       min(y.x) FILTER (WHERE y.metric = 'num' AND y.cum >= 0.5 * y.tot) AS num_median,
                       min(y.x) FILTER (WHERE y.metric = 'num' AND y.cum >= 0.95 * y.tot) AS num_p95
                FROM (SELECT c.name, c.level, c.path, m.metric, m.x,
                             sum(c.c) OVER (PARTITION BY c.name, c.level, c.path, m.metric ORDER BY m.x) AS cum,
                             sum(c.c) OVER (PARTITION BY c.name, c.level, c.path, m.metric) AS tot
                      FROM cls c
                      CROSS JOIN LATERAL (VALUES ('len', c.len::numeric), ('words', c.words::numeric), ('num', c.num))
                          AS m(metric, x)
                      WHERE m.x IS NOT NULL) y
                GROUP BY 1, 2, 3),
            grp AS (
                SELECT a.*, m.len_median, m.words_median, m.num_median, m.num_p95
                FROM agg a LEFT JOIN med m USING (name, level, path)),
            hint AS (
                SELECT g.name, g.path,
                       """ + PiiDetection.hint("g.path") + """
                           AS hint,
                       g.path ~ '@' OR g.path ~ '(^|\\.)\\d+($|\\.)'
                           OR g.path ~* '[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}' AS hidden
                FROM grp g
                WHERE g.level = 'key'),
            gate AS (
                SELECT col.name, col.kind, col.hint, col.ord, a.value_items, a.free_text, a.hits,
                       a.hit_email, a.hit_phone, a.hit_ip, a.hit_mac, a.hit_card, a.hit_iban, p.path_hints,
                       col.hint IS NULL AND p.path_hints IS NULL AND coalesce(a.hits, 0) = 0
                           AND NOT coalesce(a.free_text, false) AND col.kind <> :opaque AS open
                FROM col
                LEFT JOIN LATERAL (
                    SELECT sum(g.cnt) AS value_items,
                           sum(g.hit_email) AS hit_email, sum(g.hit_phone) AS hit_phone, sum(g.hit_ip) AS hit_ip,
                           sum(g.hit_mac) AS hit_mac, sum(g.hit_card) AS hit_card, sum(g.hit_iban) AS hit_iban,
                           sum(g.hit_email + g.hit_phone + g.hit_ip + g.hit_mac + g.hit_card + g.hit_iban) AS hits,
                           bool_or(g.n_str > 0 AND (g.words_median >= 5 OR g.len_median >= 60)) AS free_text
                    FROM grp g
                    WHERE g.name = col.name AND (g.level <> 'cell' OR col.kind NOT IN (:array, :json))) a ON true
                LEFT JOIN LATERAL (
                    SELECT jsonb_agg(DISTINCT h.hint ORDER BY h.hint) AS path_hints
                    FROM hint h WHERE h.name = col.name AND h.hint IS NOT NULL) p ON true),
            typ AS (
                SELECT x.name, x.level, x.path, jsonb_object_agg(x.type, round(x.c::numeric / g.cnt, 4)) AS types
                FROM (SELECT name, level, path, type, sum(c) AS c FROM cls GROUP BY 1, 2, 3, 4) x
                JOIN grp g USING (name, level, path)
                GROUP BY 1, 2, 3),
            fam AS (
                SELECT x.name, x.level, x.path, jsonb_object_agg(x.family, round(x.c::numeric / g.n_str, 4)) AS formats
                FROM (SELECT name, level, path, family, sum(c) AS c FROM cls WHERE family IS NOT NULL GROUP BY 1, 2, 3, 4) x
                JOIN grp g USING (name, level, path)
                GROUP BY 1, 2, 3),
            msk AS (
                SELECT x.name, x.level, x.path,
                       jsonb_agg(jsonb_build_array(x.mask, round(x.c::numeric / x.n_str, 4)) ORDER BY x.c DESC, x.mask) AS masks
                FROM (SELECT m.*, g.n_str,
                             row_number() OVER (PARTITION BY m.name, m.level, m.path ORDER BY m.c DESC, m.mask) AS rn
                      FROM (SELECT name, level, path, mask, sum(c) AS c FROM cls WHERE mask IS NOT NULL GROUP BY 1, 2, 3, 4) m
                      JOIN grp g USING (name, level, path)) x
                WHERE x.rn <= 5
                GROUP BY 1, 2, 3),
            pre AS (
                SELECT DISTINCT ON (x.name, x.level, x.path) x.name, x.level, x.path,
                       jsonb_build_object('value', x.prefix, 'share', round(x.c::numeric / g.n_str, 4)) AS prefix
                FROM (SELECT name, level, path, prefix, sum(c) AS c FROM cls WHERE prefix IS NOT NULL GROUP BY 1, 2, 3, 4) x
                JOIN grp g USING (name, level, path)
                ORDER BY x.name, x.level, x.path, x.c DESC, x.prefix),
            vals AS (
                SELECT x.name, x.level, x.path,
                       jsonb_agg(jsonb_build_array(
                                     CASE WHEN jsonb_typeof(x.v) = 'string' THEN to_jsonb(left(x.v #>> '{}', 100)) ELSE x.v END,
                                     round(x.c::numeric / g.cnt, 4)) ORDER BY x.c DESC, x.v) AS vals
                FROM cls x
                JOIN grp g USING (name, level, path)
                WHERE g.dist <= :low_max AND NOT g.long_values
                GROUP BY 1, 2, 3),
            exs AS (
                SELECT e.name, jsonb_agg(e.ex ORDER BY e.rn) AS examples
                FROM (SELECT x.name,
                             CASE WHEN jsonb_typeof(x.v) = 'string' THEN to_jsonb(left(x.v #>> '{}', 200))
                                  WHEN length(x.v::text) <= 200 THEN x.v
                                  ELSE to_jsonb(left(x.v::text, 200)) END AS ex,
                             row_number() OVER (PARTITION BY x.name ORDER BY x.c DESC, md5(x.v::text)) AS rn
                      FROM cls x WHERE x.level = 'cell') e
                WHERE e.rn <= 5
                GROUP BY e.name),
            gp AS (
                SELECT g.name, g.level, g.path, g.cnt, h.hidden,
                       jsonb_strip_nulls(jsonb_build_object(
                           'count', g.cnt, 'distinct', g.dist,
                           'types', CASE WHEN g.level <> 'cell' OR k.kind IN (:array, :json) THEN t.types END,
                           'hint', h.hint,
                           'strings', CASE WHEN g.n_str > 0 THEN jsonb_build_object(
                               'count', g.n_str, 'formats', fm.formats, 'masks', m.masks, 'distinct_masks', g.masks,
                               'length', jsonb_build_object('min', g.len_min, 'median', g.len_median, 'max', g.len_max),
                               'words', jsonb_build_object('median', g.words_median, 'max', g.words_max),
                               'prefix', CASE WHEN k.open THEN pr.prefix END,
                               'free_text', g.words_median >= 5 OR g.len_median >= 60) END,
                           'numbers', CASE WHEN g.n_num > 0 THEN jsonb_build_object(
                               'count', g.n_num, 'integer_share', round(g.n_int::numeric / g.n_num, 4),
                               'max_decimals', g.decimals,
                               'multiple_of_100_share', round(g.n_x100::numeric / g.n_num, 4),
                               'negative_share', round(g.n_neg::numeric / g.n_num, 4),
                               'zero_share', round(g.n_zero::numeric / g.n_num, 4),
                               'min', CASE WHEN k.open THEN g.num_min END,
                               'median', CASE WHEN k.open THEN g.num_median END,
                               'p95', CASE WHEN k.open THEN g.num_p95 END,
                               'max', CASE WHEN k.open THEN g.num_max END) END))
                       -- sampled values are appended after stripping: jsonb_strip_nulls would alter JSON values
                       || CASE WHEN k.open AND vs.vals IS NOT NULL THEN jsonb_build_object('values', vs.vals) ELSE '{}' END
                           AS profile
                FROM grp g
                JOIN gate k USING (name)
                LEFT JOIN typ t USING (name, level, path)
                LEFT JOIN fam fm USING (name, level, path)
                LEFT JOIN msk m USING (name, level, path)
                LEFT JOIN pre pr USING (name, level, path)
                LEFT JOIN vals vs USING (name, level, path)
                LEFT JOIN hint h ON h.name = g.name AND h.path = g.path AND g.level = 'key'),
            alen AS (
                SELECT name, jsonb_build_object('min', min(l), 'median', percentile_disc(0.5) WITHIN GROUP (ORDER BY l),
                                                'max', max(l)) AS per_row
                FROM (SELECT name, jsonb_array_length(v) AS l FROM cell WHERE jsonb_typeof(v) = 'array') x
                GROUP BY name)
            SELECT\s""" + EVIDENCE_HEADER + """
                   CAST(:schema_name AS text) AS schema_name, CAST(:relation_name AS text) AS relation_name,
                   k.name AS column_name,
                   (jsonb_strip_nulls(jsonb_build_object(
                       'kind', k.kind, 'rows', n.rows, 'full_scan', CAST(:full AS boolean) AND n.rows < :row_limit,
                       'non_null', coalesce(cg.cnt, 0),
                       'null_share', CASE WHEN n.rows > 0 THEN round(1 - coalesce(cg.cnt, 0)::numeric / n.rows, 4) END,
                       'hint', k.hint, 'path_hints', k.path_hints,
                       'signals', nullif(jsonb_strip_nulls(jsonb_build_object(
                           :email, CASE WHEN k.hit_email > 0 THEN round(k.hit_email::numeric / k.value_items, 4) END,
                           :phone, CASE WHEN k.hit_phone > 0 THEN round(k.hit_phone::numeric / k.value_items, 4) END,
                           :ip_address, CASE WHEN k.hit_ip > 0 THEN round(k.hit_ip::numeric / k.value_items, 4) END,
                           :device_id, CASE WHEN k.hit_mac > 0 THEN round(k.hit_mac::numeric / k.value_items, 4) END,
                           :payment_card, CASE WHEN k.hit_card > 0 THEN round(k.hit_card::numeric / k.value_items, 4) END,
                           :bank_account, CASE WHEN k.hit_iban > 0 THEN round(k.hit_iban::numeric / k.value_items, 4) END)),
                           '{}'),
                       'free_text', k.free_text, 'values_withheld', NOT k.open,
                       'distinct_paths', CASE WHEN k.kind = :json THEN
                           (SELECT count(*) FROM gp WHERE gp.name = k.name AND gp.level = 'key') END,
                       'hidden_paths', CASE WHEN k.kind = :json THEN
                           (SELECT count(*) FROM gp WHERE gp.name = k.name AND gp.level = 'key' AND gp.hidden) END))
                    || CASE WHEN cg.profile IS NOT NULL THEN jsonb_build_object('cell', cg.profile) ELSE '{}' END
                    || CASE WHEN eg.profile IS NOT NULL
                            THEN jsonb_build_object('elements', eg.profile || jsonb_build_object('per_row', al.per_row))
                            ELSE '{}' END
                    || coalesce((SELECT jsonb_build_object('paths', jsonb_agg(x.profile || jsonb_build_object(
                                                               'path', x.path, 'share', round(x.cnt::numeric / cg.cnt, 4))
                                                           ORDER BY x.cnt DESC, x.path))
                                 FROM (SELECT * FROM gp WHERE gp.name = k.name AND gp.level = 'key' AND NOT gp.hidden
                                       ORDER BY gp.cnt DESC, gp.path LIMIT 30) x
                                 HAVING count(*) > 0), '{}')
                    || CASE WHEN k.open AND ex.examples IS NOT NULL THEN jsonb_build_object('examples', ex.examples)
                            ELSE '{}' END
                   )::text AS result
            FROM gate k
            CROSS JOIN n
            LEFT JOIN gp cg ON cg.name = k.name AND cg.level = 'cell'
            LEFT JOIN gp eg ON eg.name = k.name AND eg.level = 'element'
            LEFT JOIN alen al ON al.name = k.name
            LEFT JOIN exs ex ON ex.name = k.name
            ORDER BY k.ord
            """;

    private PgSampleQueries() {
    }

    /**
     * The profile query of one relation: a sample CTE {@code s} with the profiled columns (opaque ones reduced to
     * presence), then {@link #BODY}. Identifiers come from Stage 1 and are quoted here; everything else is a parameter.
     * {@code system}: {@code TABLESAMPLE SYSTEM (:percent) REPEATABLE (:seed)}; otherwise the first {@code :row_limit} rows.
     */
    static String profile(String schema, String relation, List<ProfilingStage.ColumnRef> columns, boolean system) {
        String select = columns.stream()
                .map(c -> c.opaque() ? "(" + quote(c.columnName()) + " IS NOT NULL OR NULL) AS " + quote(c.columnName())
                                     : quote(c.columnName()))
                .collect(Collectors.joining(", "));
        return Databases.HARVEST_TAG + "\nWITH s AS MATERIALIZED (SELECT " + select + " FROM " + quote(schema) + "." + quote(relation)
                + (system ? " TABLESAMPLE SYSTEM (:percent) REPEATABLE (:seed)" : "") + " LIMIT :row_limit)\n" + BODY;
    }

    static String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }
}
