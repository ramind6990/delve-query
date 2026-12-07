package com.rmrx.delvequery.metadata.document;

import java.util.ArrayList;
import java.util.List;

import com.rmrx.delvequery.document.DocumentStore;
import com.rmrx.delvequery.document.Documents.ColumnCard;
import com.rmrx.delvequery.document.Documents.DocType;
import com.rmrx.delvequery.document.Documents.SearchDocument;
import com.rmrx.delvequery.document.Documents.TableCard;
import com.rmrx.delvequery.document.Embedder;
import com.rmrx.delvequery.document.Embedder.Embedded;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Document Generation: for each given table, renders its card and column blocks and the embedding texts of the table
 * and every column, embeds the texts, then replaces the datasource's documents in one transaction. Deterministic but
 * for the embedding model. The caller picks the tables (the batch flow: those the agent is done with).
 */
@Service
public class DocumentGenerator {

    private static final Logger log = LoggerFactory.getLogger(DocumentGenerator.class);

    /** A table to generate documents for. */
    public record TableRef(String schema, String relation) {
    }

    /** What a generation wrote. */
    public record Generated(int tables, int columns, String model, long promptTokens) {
    }

    private final TableSources sources;
    private final Embedder embedder;
    private final DocumentStore store;
    private final ObjectMapper json;

    public DocumentGenerator(TableSources sources, Embedder embedder, DocumentStore store, ObjectMapper json) {
        this.sources = sources;
        this.embedder = embedder;
        this.store = store;
        this.json = json;
    }

    public Generated generate(String datasource, long runId, List<TableRef> tables) {
        List<TableCard> cards = new ArrayList<>();
        List<ColumnCard> blocks = new ArrayList<>();
        List<Pending> pending = new ArrayList<>();
        for (TableRef t : tables) {
            TableSource source = sources.load(datasource, t.schema(), t.relation());
            cards.add(new TableCard(datasource, t.schema(), t.relation(), CardRenderer.table(source)));
            pending.add(new Pending(DocType.TABLE, source, null, EmbeddingTexts.table(source), tableMetadata(source)));
            for (JsonNode c : source.packet().path("columns")) {
                String name = c.path("name").asString();
                blocks.add(new ColumnCard(datasource, t.schema(), t.relation(), name, c.path("position").asInt(),
                        CardRenderer.column(source, c)));
                pending.add(new Pending(DocType.COLUMN, source, name, EmbeddingTexts.column(source, name),
                        columnMetadata(source, c)));
            }
        }
        Embedded embedded = embedder.embed(pending.stream().map(Pending::text).toList());
        List<SearchDocument> documents = new ArrayList<>(pending.size());
        for (int i = 0; i < pending.size(); i++) {
            Pending p = pending.get(i);
            documents.add(new SearchDocument(datasource, p.type(), p.source().schema(), p.source().relation(),
                    p.column(), p.text(), p.metadata(), embedded.model(), embedded.vectors().get(i)));
        }
        store.replace(datasource, runId, cards, blocks, documents);
        int columns = blocks.size();
        log.info("Document generation run {} of '{}': {} tables, {} columns embedded with {} ({} tokens)", runId,
                datasource, cards.size(), columns, embedded.model(), embedded.promptTokens());
        return new Generated(cards.size(), columns, embedded.model(), embedded.promptTokens());
    }

    private String tableMetadata(TableSource source) {
        ObjectNode m = json.createObjectNode();
        m.put("kind", source.kind());
        putText(m, "table_type", source.labels().table().get("table_type"));
        JsonNode rows = source.packet().path("table").path("facts").path("row_count").path("value");
        if (rows.isNumber()) {
            m.put("rows", rows.asLong());
        }
        return m.toString();
    }

    private String columnMetadata(TableSource source, JsonNode column) {
        ObjectNode m = json.createObjectNode();
        m.put("type", column.path("type").asString());
        var labels = source.labels().column(column.path("name").asString());
        putText(m, "role", labels.get("role"));
        putText(m, "timestamp_role", labels.get("timestamp_role"));
        return m.toString();
    }

    private static void putText(ObjectNode m, String field, JsonNode v) {
        if (v != null && v.isString()) {
            m.put(field, v.asString());
        }
    }

    private record Pending(DocType type, TableSource source, String column, String text, String metadata) {
    }
}
