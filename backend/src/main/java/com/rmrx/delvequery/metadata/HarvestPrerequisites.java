package com.rmrx.delvequery.metadata;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.persistence.Db;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * What a target must offer before any stage runs: Postgres 16+, {@code pg_stat_statements} installed and loaded,
 * and a role that may read every user's statements ({@code pg_read_all_stats}). A harvest stops if one is missing.
 */
@Component
public class HarvestPrerequisites {

    static final int MIN_SERVER_VERSION_NUM = 160000;

    /** {@code pgss_schema} is already quoted ({@code quote_ident}); null when the extension is not installed. */
    static final String CHECK = """
            SELECT current_setting('server_version') AS server_version,
                   current_setting('server_version_num')::int AS server_version_num,
                   (SELECT quote_ident(n.nspname) FROM pg_extension e JOIN pg_namespace n ON n.oid = e.extnamespace
                    WHERE e.extname = 'pg_stat_statements') AS pgss_schema,
                   pg_has_role(current_user, 'pg_read_all_stats', 'member') AS read_all_stats
            """;

    /** Fails unless the library is in {@code shared_preload_libraries}. */
    static final String PROBE_PGSS = "SELECT count(*) FROM %s.pg_stat_statements_info";

    public void check(Db target) {
        Check c = target.query(CHECK, Map.of(), Rows.of(Check.class)).getFirst();
        List<String> missing = new ArrayList<>();
        if (c.serverVersionNum() < MIN_SERVER_VERSION_NUM) {
            missing.add("Postgres 16 or later (found " + c.serverVersion() + ")");
        }
        if (c.pgssSchema() == null) {
            missing.add("extension pg_stat_statements (CREATE EXTENSION pg_stat_statements)");
        } else if (!loaded(target, c.pgssSchema())) {
            missing.add("pg_stat_statements in shared_preload_libraries (needs a server restart)");
        }
        if (!c.readAllStats()) {
            missing.add("role membership in pg_read_all_stats (GRANT pg_read_all_stats TO <harvest role>)");
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Target '" + target.name() + "' is missing: " + String.join("; ", missing));
        }
    }

    private static boolean loaded(Db target, String pgssSchema) {
        try {
            target.query(PROBE_PGSS.formatted(pgssSchema), Map.of(), (rs, n) -> rs.getLong(1));
            return true;
        } catch (DataAccessException e) {
            return false;
        }
    }

    record Check(String serverVersion, int serverVersionNum, String pgssSchema, boolean readAllStats) {
    }
}
