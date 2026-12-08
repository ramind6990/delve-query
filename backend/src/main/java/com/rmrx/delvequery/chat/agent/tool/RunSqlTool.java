package com.rmrx.delvequery.chat.agent.tool;

import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.chat.agent.ChatAgentProperties;
import com.rmrx.delvequery.metadata.agent.tool.ToolRefusal;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Db;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * {@code run_sql}: the only chat tool that touches the target database. The SQL is checked first
 * ({@link ReadOnlySql}: one SELECT, top-level LIMIT ≤ {@code delveq.chat.agent.max-rows}), then run on the active
 * datasource's read-only pool, in a transaction with its own statement timeout, tagged {@link Databases#CHAT_TAG}.
 * The result goes back as a compact text table. A database error goes back as a refusal so the agent can fix its SQL.
 * <p>
 * Not done yet: values of columns whose exposure is withheld (PII) are not hidden from the result.
 */
@Component
public class RunSqlTool implements ChatTool {

    static final String NAME = "run_sql";

    private final Databases databases;
    private final ChatAgentProperties props;

    public RunSqlTool(Databases databases, ChatAgentProperties props) {
        this.databases = databases;
        this.props = props;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return """
                Runs one read-only PostgreSQL SELECT on the database and returns the rows (at most %1$d). The query \
                must end with a top-level LIMIT of at most %1$d; aggregate in SQL (COUNT, SUM, GROUP BY) rather than \
                reading rows. Write it only after reading the cards and column blocks of the tables it uses. On an \
                error, read the message, fix the SQL and run it again.""".formatted(props.maxRows());
    }

    @Override
    public String inputSchema() {
        return """
                {"type": "object",
                 "properties": {"sql": {"type": "string", "description": "one SELECT with a top-level LIMIT, schema-qualified table names"}},
                 "required": ["sql"], "additionalProperties": false}""";
    }

    @Override
    public String activity(JsonNode args) {
        return "Running query";
    }

    @Override
    public ChatToolResult execute(JsonNode args, String datasource) {
        String sql = ChatToolArgs.text(args, "sql");
        List<String> problems = ReadOnlySql.problems(sql, props.maxRows());
        if (!problems.isEmpty()) {
            throw new ToolRefusal(String.join(" ", problems));
        }
        String tagged = Databases.CHAT_TAG + "\n" + stripSemicolons(sql);
        Db target = databases.target(datasource);
        long started = System.nanoTime();
        Table[] result = new Table[1];
        try {
            target.inTransaction(() -> {
                target.update("SET LOCAL statement_timeout = " + props.sqlTimeout().toMillis(), Map.of());
                result[0] = target.queryRaw(tagged, rs -> {
                    ResultSetMetaData meta = rs.getMetaData();
                    List<String> header = new ArrayList<>();
                    for (int i = 1; i <= meta.getColumnCount(); i++) {
                        header.add(meta.getColumnLabel(i));
                    }
                    List<List<String>> rows = new ArrayList<>();
                    boolean more = false;
                    while (rs.next()) {
                        if (rows.size() >= props.maxRows()) {
                            more = true;
                            break;
                        }
                        List<String> row = new ArrayList<>(header.size());
                        for (int i = 1; i <= header.size(); i++) {
                            row.add(cell(rs.getString(i)));
                        }
                        rows.add(row);
                    }
                    return new Table(header, rows, more);
                });
            });
        } catch (DataAccessException e) {
            throw new ToolRefusal("The database refused the query: " + message(e));
        }
        long ms = (System.nanoTime() - started) / 1_000_000;
        return new ChatToolResult(render(result[0], ms), sql);
    }

    private String render(Table t, long ms) {
        StringBuilder out = new StringBuilder();
        out.append(t.rows().size()).append(t.rows().size() == 1 ? " row" : " rows")
                .append(t.more() ? " (cut at " + props.maxRows() + ")" : "").append(", ").append(ms).append(" ms\n");
        out.append(String.join(" | ", t.header())).append('\n');
        t.rows().forEach(r -> out.append(String.join(" | ", r)).append('\n'));
        return out.toString();
    }

    private String cell(String value) {
        if (value == null) {
            return "NULL";
        }
        String flat = value.replaceAll("\\s+", " ");
        return flat.length() <= props.maxCellChars() ? flat : flat.substring(0, props.maxCellChars()) + "…";
    }

    private static String stripSemicolons(String sql) {
        String s = sql.strip();
        while (s.endsWith(";")) {
            s = s.substring(0, s.length() - 1).strip();
        }
        return s;
    }

    /** The database's own message (with its hint), without Spring's wrapper text. */
    private static String message(DataAccessException e) {
        Throwable root = e.getMostSpecificCause();
        String m = root.getMessage() == null ? root.toString() : root.getMessage();
        return m.strip();
    }

    record Table(List<String> header, List<List<String>> rows, boolean more) {
    }
}
