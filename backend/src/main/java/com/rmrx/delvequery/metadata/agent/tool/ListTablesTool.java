package com.rmrx.delvequery.metadata.agent.tool;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** {@code list_tables}: every relation with its keys and key types, to pick candidate parents from. */
@Component
public class ListTablesTool implements AgentTool {

    private final Databases databases;

    public ListTablesTool(Databases databases) {
        this.databases = databases;
    }

    @Override
    public String name() {
        return "list_tables";
    }

    @Override
    public String description() {
        return """
                Lists every table and view of the database (optionally of one schema), one line each: name, kind, \
                estimated rows, column count, declared keys with their column types (PK / UNIQUE; "keys: none" when \
                it has none), the owners' comment, and the agent's description once that table has been processed. \
                Use it to find candidate parent tables for a column that looks like a reference.""";
    }

    @Override
    public String inputSchema() {
        return """
                {"type": "object",
                 "properties": {"schema": {"type": "string", "description": "only this schema; omit for all"}},
                 "additionalProperties": false}""";
    }

    @Override
    public ToolResult execute(JsonNode args, ToolContext ctx) {
        Map<String, Object> p = new HashMap<>(Vocabulary.PARAMS);
        p.put("datasource", ctx.run().datasource());
        p.put("schemaName", ToolArgs.optText(args, "schema"));
        List<Row> rows = databases.app().query(AgentToolQueries.LIST_TABLES, p, Rows.of(Row.class));
        if (rows.isEmpty()) {
            return ToolResult.text("No relations" + (p.get("schemaName") == null ? "." : " in schema "
                                                                                      + p.get("schemaName") + "."));
        }
        StringBuilder out = new StringBuilder(rows.size() + " relations:\n");
        for (Row r : rows) {
            List<String> parts = new ArrayList<>();
            parts.add(r.kind());
            if (r.rowEstimate() != null) {
                parts.add("~" + r.rowEstimate() + " rows");
            }
            parts.add(r.columnCount() + " columns");
            if (!r.kind().equals("view")) {
                parts.add(r.keys() == null ? "keys: none" : r.keys());
            }
            out.append("- ").append(r.schemaName()).append('.').append(r.relationName()).append(": ")
                    .append(String.join(" · ", parts));
            if (r.comment() != null) {
                out.append(" — comment: ").append(oneLine(r.comment()));
            }
            if (r.description() != null) {
                out.append(" — agent: ").append(oneLine(r.description()));
            }
            out.append('\n');
        }
        return ToolResult.text(out.toString());
    }

    private static String oneLine(String s) {
        return s.strip().replaceAll("\\s+", " ");
    }

    record Row(String schemaName, String relationName, String kind, String comment, String rowEstimate,
               long columnCount, String keys, String description) {
    }
}
