package com.rmrx.delvequery.metadata.agent.tool;

import java.util.NoSuchElementException;

import com.rmrx.delvequery.metadata.packet.PacketBuilder;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** {@code get_column}: the full column block of any relation, in the packet's notation. */
@Component
public class GetColumnTool implements AgentTool {

    private final PacketBuilder packets;

    public GetColumnTool(PacketBuilder packets) {
        this.packets = packets;
    }

    @Override
    public String name() {
        return "get_column";
    }

    @Override
    public String description() {
        return """
                Returns the full block of one column of any table or view, in the same notation as the packet: \
                definition, keys, indexes, allowed values, values or examples (privacy permitting), statistics, \
                usage, formats, masks, lengths, numbers, json keys, privacy and links. Use it for the columns of a \
                wide table (its packet has one-line columns only) and to inspect a candidate parent's key column \
                (range, values, formats).""";
    }

    @Override
    public String inputSchema() {
        return """
                {"type": "object",
                 "properties": {"schema": {"type": "string"}, "relation": {"type": "string"},
                                "column": {"type": "string"}},
                 "required": ["schema", "relation", "column"], "additionalProperties": false}""";
    }

    @Override
    public ToolResult execute(JsonNode args, ToolContext ctx) {
        String schema = ToolArgs.text(args, "schema");
        String relation = ToolArgs.text(args, "relation");
        String column = ToolArgs.text(args, "column");
        try {
            return ToolResult.text(schema + "." + relation + "\n"
                                   + packets.columnText(ctx.run().datasource(), schema, relation, column));
        } catch (NoSuchElementException e) {
            throw new ToolRefusal(e.getMessage() + ". Use list_tables / get_table to see the names.");
        }
    }
}
