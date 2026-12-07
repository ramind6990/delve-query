package com.rmrx.delvequery.metadata.agent.tool;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.metadata.packet.PacketBuilder;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * {@code get_table}: another relation as the agent needs it to judge a candidate: the agent's summary of it once
 * processed, then its packet with one-line columns (table section, relationships, columns).
 */
@Component
public class GetTableTool implements AgentTool {

    private final PacketBuilder packets;
    private final CatalogLookup catalog;
    private final Databases databases;

    public GetTableTool(PacketBuilder packets, CatalogLookup catalog, Databases databases) {
        this.packets = packets;
        this.catalog = catalog;
        this.databases = databases;
    }

    @Override
    public String name() {
        return "get_table";
    }

    @Override
    public String description() {
        return """
                Returns another table or view in the packet notation: its table section (keys, size, activity, \
                filters, indexes), its relationships (declared edges, query and view joins) and one short line per \
                column (call get_column for a column's full block). A view also shows its SQL definition. When the \
                table was already processed, its agent summary (type, grain, description, column roles) comes first. \
                Use it to inspect a candidate parent or a view that reads the table.""";
    }

    @Override
    public String inputSchema() {
        return """
                {"type": "object",
                 "properties": {"schema": {"type": "string"}, "relation": {"type": "string"}},
                 "required": ["schema", "relation"], "additionalProperties": false}""";
    }

    @Override
    public ToolResult execute(JsonNode args, ToolContext ctx) {
        String schema = ToolArgs.text(args, "schema");
        String relation = ToolArgs.text(args, "relation");
        String datasource = ctx.run().datasource();
        CatalogLookup.Relation r = catalog.require(datasource, schema, relation);
        StringBuilder out = new StringBuilder();
        String summary = agentSummary(r.id());
        if (!summary.isEmpty()) {
            out.append("# AGENT SUMMARY (from an earlier run)\n").append(summary).append('\n');
        }
        try {
            out.append(packets.compactText(datasource, schema, relation));
        } catch (NoSuchElementException e) {
            throw new ToolRefusal(e.getMessage());
        }
        return ToolResult.text(out.toString());
    }

    private String agentSummary(long relationId) {
        Map<String, Object> p = new HashMap<>(Vocabulary.PARAMS);
        p.put("relationId", relationId);
        List<Row> rows = databases.app().query(AgentToolQueries.AGENT_FACTS, p, Rows.of(Row.class));
        StringBuilder out = new StringBuilder();
        for (Row f : rows) {
            out.append(f.columnName() == null ? "table" : f.columnName()).append(' ')
                    .append(f.field().replace('_', ' ')).append(": ")
                    .append(f.status().equals(Vocabulary.FactStatus.PENDING.key()) ? "pending (asked a human)"
                            : f.value())
                    .append('\n');
        }
        return out.toString();
    }

    record Row(String columnName, String field, String value, String status, double confidence) {
    }
}
