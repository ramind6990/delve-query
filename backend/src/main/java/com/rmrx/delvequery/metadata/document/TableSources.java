package com.rmrx.delvequery.metadata.document;

import static com.rmrx.delvequery.metadata.knowledge.FactStore.FACT;

import java.util.HashMap;
import java.util.Map;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.metadata.packet.PacketBuilder;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Loads a {@link TableSource}: the full packet plus the agent's active facts. Read-only. */
@Component
class TableSources {

    private static final String AGENT_FACTS = """
            SELECT column_name, field, CAST(value AS text) AS value FROM %s
            WHERE datasource = :datasource AND schema_name = :schemaName AND relation_name = :relationName
              AND stage = :agent AND status = :active
            ORDER BY column_name NULLS FIRST, field
            """.formatted(FACT);

    private final PacketBuilder packets;
    private final Databases databases;
    private final ObjectMapper json;

    TableSources(PacketBuilder packets, Databases databases, ObjectMapper json) {
        this.packets = packets;
        this.databases = databases;
        this.json = json;
    }

    TableSource load(String datasource, String schema, String relation) {
        Map<String, Object> p = new HashMap<>(Vocabulary.PARAMS);
        p.put("datasource", datasource);
        p.put("schemaName", schema);
        p.put("relationName", relation);
        var facts = databases.app().query(AGENT_FACTS, p, Rows.of(TableSource.Fact.class));
        return new TableSource(datasource, schema, relation, packets.buildFull(datasource, schema, relation),
                TableSource.Labels.of(facts, json));
    }
}
