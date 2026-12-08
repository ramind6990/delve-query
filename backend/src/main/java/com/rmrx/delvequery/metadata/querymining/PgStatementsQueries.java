package com.rmrx.delvequery.metadata.querymining;

import com.rmrx.delvequery.persistence.Databases;

/**
 * Stage 3 reads from a target's {@code pg_stat_statements}. The view's schema is formatted into the SQL ({@code %s},
 * already quoted by {@link #EXTENSION_SCHEMA}). Only this database's statements that completed at least once count:
 * {@code calls} grows only when a statement finishes, so failed executions are never counted, and entries that were
 * only planned have {@code calls = 0}. The same {@code queryid} repeats per user and top-level flag: rows are summed.
 */
public final class PgStatementsQueries {

    /** Quoted schema holding the extension's views. */
    public static final String EXTENSION_SCHEMA = """
            SELECT quote_ident(n.nspname) FROM pg_extension e JOIN pg_namespace n ON n.oid = e.extnamespace
            WHERE e.extname = 'pg_stat_statements'
            """;

    /** Window of the counters: since {@code stats_reset}; {@code dealloc} = entries evicted since then. */
    public static final String INFO = """
            SELECT current_setting('server_version') AS server_version, i.stats_reset::text AS stats_reset, i.dealloc
            FROM %s.pg_stat_statements_info i
            """;

    /**
     * Also leaves out the harvest's own statements ({@link Databases#HARVEST_TAG}) and the chat agent's
     * ({@link Databases#CHAT_TAG}).
     */
    private static final String COUNTED = """
            dbid = (SELECT oid FROM pg_database WHERE datname = current_database())
              AND queryid IS NOT NULL AND calls > 0 AND query <> '<insufficient privilege>'
              AND NOT starts_with(query, '%s') AND NOT starts_with(query, '%s')
            """.formatted(Databases.HARVEST_TAG, Databases.CHAT_TAG);

    /** The {@code :maxStatements} most called statements. */
    public static final String TOP_QUERYIDS = "SELECT queryid FROM %s.pg_stat_statements WHERE " + COUNTED + """
            GROUP BY queryid
            ORDER BY sum(calls) DESC, queryid
            LIMIT :maxStatements
            """;

    /** Text and counters of one chunk of statements ({@code :queryids}, bigint[]). */
    public static final String STATEMENTS = """
            SELECT queryid, min(query) AS query, sum(calls)::bigint AS calls,
                   sum(total_exec_time) AS total_exec_ms, sum(rows)::bigint AS rows
            FROM %s.pg_stat_statements
            WHERE queryid = ANY(CAST(:queryids AS bigint[]))
            """ + "  AND " + COUNTED + """
            GROUP BY queryid
            ORDER BY sum(calls) DESC, queryid
            """;

    private PgStatementsQueries() {
    }
}
