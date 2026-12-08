package com.rmrx.delvequery.chat.agent.tool;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.document.DocumentStore;
import com.rmrx.delvequery.metadata.agent.tool.AgentToolQueries;
import com.rmrx.delvequery.metadata.agent.tool.ToolRefusal;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * {@code get_table_queries}: the application's most called mined statements (and view definitions) using a table or
 * one of its columns. Same SQL as the table agent's {@code get_queries}. The prompt makes it a last resort.
 */
@Component
public class GetTableQueriesTool implements ChatTool {

    static final String NAME = "get_table_queries";
    static final int DEFAULT_LIMIT = 5;
    static final int MAX_LIMIT = 20;
    static final int MAX_QUERY_CHARS = 2_000;

    private final Databases databases;
    private final DocumentStore documents;

    public GetTableQueriesTool(Databases databases, DocumentStore documents) {
        this.databases = databases;
        this.documents = documents;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return """
                Last resort. Returns the most called SQL statements of the application (and view definitions) that \
                use a table, or one of its columns, with their call counts; literal values are replaced by $1, \
                $2, … . Use it only when the card and the column blocks leave unclear how the table is usually \
                queried: how it is joined, which filters the application always applies, how an amount is computed \
                (e.g. `amount / 100`, a CASE on a type column, a json path).""";
    }

    @Override
    public String inputSchema() {
        return """
                {"type": "object",
                 "properties": {"schema": {"type": "string"}, "relation": {"type": "string"},
                                "column": {"type": "string", "description": "only statements using this column"},
                                "limit": {"type": "integer", "minimum": 1, "maximum": %d,
                                          "description": "statements to return, default %d"}},
                 "required": ["schema", "relation"], "additionalProperties": false}"""
                .formatted(MAX_LIMIT, DEFAULT_LIMIT);
    }

    @Override
    public String activity(JsonNode args) {
        return "Looking at how " + ChatToolArgs.describe(args) + " is usually queried";
    }

    @Override
    public ChatToolResult execute(JsonNode args) {
        ChatToolArgs.TableRef t = ChatToolArgs.table(args);
        String column = ChatToolArgs.optText(args, "column");
        String datasource = databases.activeName();
        if (documents.card(datasource, t.schema(), t.relation()).isEmpty()) {
            throw new ToolRefusal("No card for " + t.qualified() + ". Find tables with " + SearchTablesTool.NAME
                                  + " and use the names it returns.");
        }
        int limit = Math.max(1, Math.min(MAX_LIMIT, ChatToolArgs.optInt(args, "limit", DEFAULT_LIMIT)));
        Map<String, Object> p = new HashMap<>();
        p.put("datasource", datasource);
        p.put("schemaName", t.schema());
        p.put("relationName", t.relation());
        p.put("columnName", column);
        p.put("limit", limit);
        List<Row> rows = databases.app().query(AgentToolQueries.QUERIES, p, Rows.of(Row.class));
        String subject = t.qualified() + (column == null ? "" : "." + column);
        if (rows.isEmpty()) {
            return ChatToolResult.text("No mined statement uses " + subject + ".");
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
        return ChatToolResult.text(out.toString());
    }

    public record Row(String origin, String viewName, String command, Long calls, String query) {
    }
}
