package com.rmrx.delvequery.metadata.catalog;

/**
 * Stage 1 reads from a target database's {@code pg_catalog}.
 * Params: {@code :datasource} (echoed into every row), {@code :schemas} (text[]; empty = all non-system schemas).
 * Skips system schemas, partition children and objects owned by extensions.
 */
public final class PgCatalogQueries {

    /** Applies to namespace alias {@code n}. */
    private static final String SCHEMA_FILTER = """
            n.nspname !~ '^pg_' AND n.nspname <> 'information_schema'
            AND (cardinality(CAST(:schemas AS text[])) = 0 OR n.nspname = ANY (CAST(:schemas AS text[])))
            """;

    /** Applies to relation alias {@code c}. */
    private static final String RELATION_FILTER = """
            NOT c.relispartition
            AND NOT EXISTS (SELECT 1 FROM pg_depend d
                            WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid AND d.deptype = 'e')
            AND
            """ + SCHEMA_FILTER;

    public static final String SCHEMAS = """
            SELECT CAST(:datasource AS text) AS datasource, n.nspname AS schema_name
            FROM pg_namespace n
            WHERE
            """ + SCHEMA_FILTER + """
            ORDER BY n.nspname
            """;

    public static final String ENUMS = """
            SELECT CAST(:datasource AS text) AS datasource, n.nspname AS schema_name, t.typname AS enum_name,
                   array_agg(e.enumlabel::text ORDER BY e.enumsortorder) AS labels
            FROM pg_type t
            JOIN pg_namespace n ON n.oid = t.typnamespace
            JOIN pg_enum e ON e.enumtypid = t.oid
            WHERE NOT EXISTS (SELECT 1 FROM pg_depend d
                              WHERE d.classid = 'pg_type'::regclass AND d.objid = t.oid AND d.deptype = 'e')
            AND
            """ + SCHEMA_FILTER + """
            GROUP BY n.nspname, t.typname
            ORDER BY n.nspname, t.typname
            """;

    public static final String RELATIONS = """
            SELECT CAST(:datasource AS text) AS datasource, n.nspname AS schema_name, c.relname AS relation_name,
                   CASE c.relkind WHEN 'r' THEN 'table' WHEN 'p' THEN 'partitioned_table'
                                  WHEN 'v' THEN 'view' ELSE 'materialized_view' END AS kind,
                   CASE WHEN c.relkind = 'p' THEN pg_get_partkeydef(c.oid) END AS partition_key,
                   obj_description(c.oid, 'pg_class') AS comment,
                   CASE WHEN c.relkind IN ('v', 'm') THEN pg_get_viewdef(c.oid, true) END AS view_definition
            FROM pg_class c
            JOIN pg_namespace n ON n.oid = c.relnamespace
            WHERE c.relkind IN ('r', 'p', 'v', 'm') AND
            """ + RELATION_FILTER + """
            ORDER BY n.nspname, c.relname
            """;

    /** Enum columns (and arrays of enums) report the enum's schema and name. */
    public static final String COLUMNS = """
            SELECT CAST(:datasource AS text) AS datasource, n.nspname AS schema_name, c.relname AS relation_name,
                   a.attname AS column_name, a.attnum AS ordinal_position,
                   format_type(a.atttypid, a.atttypmod) AS data_type,
                   t.typcategory = 'A' AS is_array,
                   CASE WHEN et.typtype = 'e' THEN etn.nspname END AS enum_schema_name,
                   CASE WHEN et.typtype = 'e' THEN et.typname END AS enum_name,
                   a.attnotnull AS not_null,
                   CASE WHEN a.attgenerated = '' THEN pg_get_expr(ad.adbin, ad.adrelid) END AS default_expr,
                   a.attidentity <> '' AS is_identity,
                   CASE WHEN a.attgenerated <> '' THEN pg_get_expr(ad.adbin, ad.adrelid) END AS generated_expr,
                   col_description(c.oid, a.attnum) AS comment
            FROM pg_attribute a
            JOIN pg_class c ON c.oid = a.attrelid
            JOIN pg_namespace n ON n.oid = c.relnamespace
            JOIN pg_type t ON t.oid = a.atttypid
            JOIN pg_type et ON et.oid = CASE WHEN t.typcategory = 'A' THEN t.typelem ELSE t.oid END
            JOIN pg_namespace etn ON etn.oid = et.typnamespace
            LEFT JOIN pg_attrdef ad ON ad.adrelid = a.attrelid AND ad.adnum = a.attnum
            WHERE a.attnum > 0 AND NOT a.attisdropped AND c.relkind IN ('r', 'p', 'v', 'm') AND
            """ + RELATION_FILTER + """
            ORDER BY n.nspname, c.relname, a.attnum
            """;

    /** Skips constraints cloned onto partitions ({@code conparentid <> 0}). */
    public static final String CONSTRAINTS = """
            SELECT CAST(:datasource AS text) AS datasource, n.nspname AS schema_name, c.relname AS relation_name,
                   con.conname AS constraint_name,
                   CASE con.contype WHEN 'p' THEN 'primary_key' WHEN 'u' THEN 'unique'
                                    WHEN 'f' THEN 'foreign_key' ELSE 'check' END AS type,
                   ARRAY(SELECT a.attname::text
                         FROM unnest(con.conkey) WITH ORDINALITY k(attnum, ord)
                         JOIN pg_attribute a ON a.attrelid = con.conrelid AND a.attnum = k.attnum
                         ORDER BY k.ord) AS columns,
                   pg_get_constraintdef(con.oid, true) AS definition,
                   rn.nspname AS fk_ref_schema_name,
                   rc.relname AS fk_ref_relation_name,
                   CASE WHEN con.contype = 'f' THEN
                       ARRAY(SELECT a.attname::text
                             FROM unnest(con.confkey) WITH ORDINALITY k(attnum, ord)
                             JOIN pg_attribute a ON a.attrelid = con.confrelid AND a.attnum = k.attnum
                             ORDER BY k.ord) END AS fk_ref_columns,
                   CASE WHEN con.contype = 'f' THEN
                       CASE con.confdeltype WHEN 'a' THEN 'no_action' WHEN 'r' THEN 'restrict'
                                            WHEN 'c' THEN 'cascade' WHEN 'n' THEN 'set_null'
                                            ELSE 'set_default' END END AS fk_on_delete,
                   con.convalidated AS validated
            FROM pg_constraint con
            JOIN pg_class c ON c.oid = con.conrelid
            JOIN pg_namespace n ON n.oid = c.relnamespace
            LEFT JOIN pg_class rc ON rc.oid = con.confrelid
            LEFT JOIN pg_namespace rn ON rn.oid = rc.relnamespace
            WHERE con.contype IN ('p', 'u', 'f', 'c') AND con.conparentid = 0 AND
            """ + RELATION_FILTER + """
            ORDER BY n.nspname, c.relname, con.conname
            """;

    /**
     * {@code columns} holds key columns in order; expression parts appear as their text.
     * Non-default ordering is appended ({@code indoption} bit 1 = DESC, bit 2 = NULLS FIRST),
     * e.g. {@code price_cents DESC}, {@code created_at DESC NULLS LAST}. {@code column_names} holds the plain
     * column name per key part (null for an expression part); {@code backs_constraint} marks the index of a
     * PRIMARY KEY or UNIQUE constraint.
     */
    public static final String INDEXES = """
            SELECT CAST(:datasource AS text) AS datasource, n.nspname AS schema_name, c.relname AS relation_name,
                   ic.relname AS index_name, am.amname AS method,
                   i.indisunique AS is_unique, i.indisprimary AS is_primary,
                   ARRAY(SELECT pg_get_indexdef(i.indexrelid, k.ord, true)
                                || CASE WHEN o.descending THEN ' DESC' ELSE '' END
                                || CASE WHEN o.nulls_first = o.descending THEN ''
                                        WHEN o.nulls_first THEN ' NULLS FIRST' ELSE ' NULLS LAST' END
                         FROM generate_series(1, i.indnkeyatts) k(ord),
                              LATERAL (SELECT i.indoption[k.ord - 1] & 1 = 1 AS descending,
                                              i.indoption[k.ord - 1] & 2 = 2 AS nulls_first) o
                         ORDER BY k.ord) AS columns,
                   ARRAY(SELECT a.attname::text
                         FROM generate_series(1, i.indnkeyatts) k(ord)
                         LEFT JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = i.indkey[k.ord - 1]
                                                 AND i.indkey[k.ord - 1] <> 0
                         ORDER BY k.ord) AS column_names,
                   EXISTS (SELECT 1 FROM pg_constraint pc
                           WHERE pc.conindid = i.indexrelid AND pc.conrelid = i.indrelid
                             AND pc.contype IN ('p', 'u')) AS backs_constraint,
                   pg_get_expr(i.indpred, i.indrelid, true) AS predicate,
                   pg_get_indexdef(i.indexrelid) AS definition
            FROM pg_index i
            JOIN pg_class ic ON ic.oid = i.indexrelid
            JOIN pg_class c ON c.oid = i.indrelid
            JOIN pg_namespace n ON n.oid = c.relnamespace
            JOIN pg_am am ON am.oid = ic.relam
            WHERE c.relkind IN ('r', 'p', 'm') AND
            """ + RELATION_FILTER + """
            ORDER BY n.nspname, c.relname, ic.relname
            """;

    private PgCatalogQueries() {
    }
}
