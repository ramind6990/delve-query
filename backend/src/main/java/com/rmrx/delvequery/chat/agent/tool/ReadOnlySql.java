package com.rmrx.delvequery.chat.agent.tool;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.select.Fetch;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.WithItem;

/**
 * Checks SQL the chat agent wants to run on the target: exactly one {@code SELECT} (with {@code WITH} and set
 * operations), no data-modifying CTE, no {@code SELECT INTO}, no row locks, and a top-level {@code LIMIT} (or
 * {@code FETCH FIRST}) of at most {@code maxRows}. Pure: no database. The target connection is read-only as well
 * ({@code default_transaction_read_only}); this check gives the agent a clear reason instead of a database error.
 */
public final class ReadOnlySql {

    /**
     * Functions a SELECT may call that change session or server state, wait, or reach outside the database. The
     * read-only transaction already stops writes; these are refused with a reason. Matched on the raw text, so a
     * string literal holding such a name is refused too (rare, and the agent can rephrase).
     */
    static final Pattern FORBIDDEN_FUNCTIONS = Pattern.compile(
            "(?i)\\b(set_config|pg_sleep\\w*|pg_terminate_backend|pg_cancel_backend|pg_reload_conf|pg_rotate_logfile"
            + "|pg_advisory\\w*|pg_try_advisory\\w*|pg_notify|pg_read_\\w+|pg_ls_\\w+|pg_stat_file|lo_\\w+|dblink\\w*"
            + "|query_to_xml\\w*|pg_create_\\w+|pg_drop_\\w+|pg_switch_wal|pg_promote)\\s*\\(");

    private ReadOnlySql() {
    }

    /** Why the SQL may not run; empty when it may. */
    public static List<String> problems(String sql, int maxRows) {
        Statements statements;
        try {
            statements = CCJSqlParserUtil.parseStatements(sql);
        } catch (JSQLParserException e) {
            String cause = e.getCause() == null ? e.getMessage() : e.getCause().getMessage();
            return List.of("The SQL does not parse: " + firstLine(cause));
        }
        if (statements == null || statements.isEmpty()) {
            return List.of("No SQL statement given.");
        }
        if (statements.size() > 1) {
            return List.of("Exactly one statement is allowed, got " + statements.size() + ".");
        }
        Statement st = statements.getFirst();
        if (!(st instanceof Select select)) {
            return List.of("Only a SELECT query is allowed (read-only), not " + kind(st) + ".");
        }
        if (select.getWithItemsList() != null) {
            for (WithItem<?> w : select.getWithItemsList()) {
                if (!(w.getParenthesedStatement() instanceof ParenthesedSelect)) {
                    return List.of("The WITH query '" + w.getAliasName() + "' modifies data; only SELECT is allowed.");
                }
            }
        }
        if (select instanceof PlainSelect p && (p.getIntoTables() != null && !p.getIntoTables().isEmpty()
                                                 || p.getIntoTempTable() != null)) {
            return List.of("SELECT INTO creates a table; only a plain SELECT is allowed.");
        }
        if (select.getForMode() != null || select.getForUpdate() != null) {
            return List.of("Row locks (FOR UPDATE / FOR SHARE) are not allowed.");
        }
        Matcher fn = FORBIDDEN_FUNCTIONS.matcher(sql);
        if (fn.find()) {
            return List.of("The function " + fn.group(1) + "() is not allowed: only reading data is.");
        }
        Long rows = topLevelRows(select);
        if (rows == null) {
            return List.of("Add a top-level LIMIT of at most " + maxRows + " (e.g. LIMIT " + maxRows + ").");
        }
        if (rows > maxRows) {
            return List.of("LIMIT " + rows + " is above the maximum of " + maxRows + " rows; aggregate in SQL or "
                           + "lower the LIMIT.");
        }
        return List.of();
    }

    /**
     * The top-level row limit as a literal number, null when missing, {@code ALL} or not a literal. In
     * {@code SELECT … UNION SELECT … LIMIT n} PostgreSQL applies the trailing LIMIT to the whole set operation, but
     * JSqlParser attaches it to the last branch when that branch is not in parentheses: it is read from there.
     */
    private static Long topLevelRows(Select select) {
        Long rows = rows(select);
        if (rows == null && select instanceof SetOperationList set && select.getLimit() == null
            && select.getFetch() == null && set.getSelects().getLast() instanceof PlainSelect last) {
            rows = rows(last);
        }
        return rows;
    }

    private static Long rows(Select select) {
        Limit limit = select.getLimit();
        if (limit != null && !limit.isLimitAll() && !limit.isLimitNull()) {
            Expression rowCount = limit.getRowCount();
            if (rowCount instanceof LongValue v) {
                return v.getValue();
            }
        }
        Fetch fetch = select.getFetch();
        if (fetch != null && fetch.getExpression() instanceof LongValue v) {
            return v.getValue();
        }
        return null;
    }

    private static String kind(Statement st) {
        return st.getClass().getSimpleName().toUpperCase(Locale.ROOT);
    }

    private static String firstLine(String s) {
        if (s == null) {
            return "";
        }
        int nl = s.indexOf('\n');
        return (nl < 0 ? s : s.substring(0, nl)).strip();
    }

    /** Whitespace-normalized SQL, to compare the final SQL with the ones that ran. */
    public static String normalize(String sql) {
        String s = sql == null ? "" : sql.strip();
        while (s.endsWith(";")) {
            s = s.substring(0, s.length() - 1).strip();
        }
        return s.replaceAll("\\s+", " ");
    }
}
