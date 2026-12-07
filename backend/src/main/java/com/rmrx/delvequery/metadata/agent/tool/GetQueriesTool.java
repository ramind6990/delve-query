package com.rmrx.delvequery.metadata.agent.tool;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** {@code get_queries}: the most called mined statements using a relation or one of its columns. */
@Component
public class GetQueriesTool implements AgentTool {

    static final int DEFAULT_LIMIT = 5;
    static final int MAX_LIMIT = 20;
    static final int MAX_QUERY_CHARS = 2_000;

    private final Databases databases;
    private final CatalogLookup catalog;

    public GetQueriesTool(Databases databases, CatalogLookup catalog) {
        this.databases = databases;
        this.catalog = catalog;
    }

    @Override
    public String name() {
        return "get_queries";
    }

    @Override
    public String description() {
        return """
                Returns the most called SQL statements of the application (and view definitions) that use a table, \
                or one of its columns (on either side of a join), with their call counts. Literal values are \
                replaced by $1, $2, … . Use it when the meaning of a column is still unclear after the packet: \
                it shows what aggregates lose, such as `amount / 100`, a CASE on a type column, `->>` json paths, \
                or `SUM(amount) … GROUP BY currency`.""";
    }

    @Override
    public String inputSchema() {
        return """
                {"type": "object",
                 "properties": {"schema": {"type": "string"}, "relation": {"type": "string"},
                                "column": {"type": "string", "description": "only statements using this column"},
                                "limit": {"type": "integer", "minimum": 1, "maximum": 20,
                                          "description": "statements to return, default 5"}},
                 "required": ["schema", "relation"], "additionalProperties": false}""";
    }

    @Override
    public ToolResult execute(JsonNode args, ToolContext ctx) {
        String schema = ToolArgs.text(args, "schema");
        String relation = ToolArgs.text(args, "relation");
        String column = ToolArgs.optText(args, "column");
        CatalogLookup.Relation r = catalog.require(ctx.run().datasource(), schema, relation);
        if (column != null) {
            r.require(column);
        }
        int limit = Math.max(1, Math.min(MAX_LIMIT, ToolArgs.optInt(args, "limit", DEFAULT_LIMIT)));
        Map<String, Object> p = new HashMap<>(Vocabulary.PARAMS);
        p.put("datasource", ctx.run().datasource());
        p.put("schemaName", schema);
        p.put("relationName", relation);
        p.put("columnName", column);
        p.put("limit", limit);
        List<Row> rows = databases.app().query(AgentToolQueries.QUERIES, p, Rows.of(Row.class));
        String subject = schema + "." + relation + (column == null ? "" : "." + column);
        if (rows.isEmpty()) {
            return ToolResult.text("No mined statement uses " + subject + ".");
        }
        StringBuilder out = new StringBuilder("Statements using " + subject + " (most called first):\n");
        int i = 1;
        for (Row s : rows) {
            String head = "view".equals(s.origin()) ? "view " + s.viewName()
                    : s.command() + ", " + (s.calls() == null ? "?" : s.calls()) + " calls";
            String q = s.query().strip().replaceAll("\\s+", " ");
            if (q.length() > MAX_QUERY_CHARS) {
                q = q.substring(0, MAX_QUERY_CHARS) + " …(cut)";
            }
            out.append(i++).append(". [").append(head).append("] ").append(q).append('\n');
        }
        return ToolResult.text(out.toString());
    }

    record Row(String origin, String viewName, String command, Long calls, String query) {
    }
}
