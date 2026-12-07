package com.rmrx.delvequery.metadata.document;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Everything a table's documents are rendered from: its packet with full column blocks (catalog structure,
 * deterministic facts, edges; exposure already enforced) and the agent's active facts, which the packet leaves out.
 *
 * @param labels agent facts by field: {@code table} for the table, {@code columns} by column name
 */
record TableSource(String datasource, String schema, String relation, ObjectNode packet, Labels labels) {

    record Labels(Map<String, JsonNode> table, Map<String, Map<String, JsonNode>> columns) {

        static Labels of(List<Fact> facts, tools.jackson.databind.ObjectMapper json) {
            Map<String, JsonNode> table = new LinkedHashMap<>();
            Map<String, Map<String, JsonNode>> columns = new LinkedHashMap<>();
            for (Fact f : facts) {
                JsonNode value = json.readTree(f.value());
                if (f.columnName() == null) {
                    table.put(f.field(), value);
                } else {
                    columns.computeIfAbsent(f.columnName(), c -> new LinkedHashMap<>()).put(f.field(), value);
                }
            }
            return new Labels(table, columns);
        }

        Map<String, JsonNode> column(String name) {
            return columns.getOrDefault(name, Map.of());
        }
    }

    /** One active agent fact; {@code value} is JSON text. */
    record Fact(String columnName, String field, String value) {
    }

    String kind() {
        return packet.path("table").path("kind").asString("table");
    }
}
