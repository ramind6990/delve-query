package com.rmrx.delvequery.document;

import static com.rmrx.delvequery.document.Documents.COLUMN_CARD;
import static com.rmrx.delvequery.document.Documents.SEARCH_DOCUMENT;
import static com.rmrx.delvequery.document.Documents.TABLE_CARD;
import static com.rmrx.delvequery.document.Documents.VECTOR;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.rmrx.delvequery.document.Documents.ColumnCard;
import com.rmrx.delvequery.document.Documents.SearchDocument;
import com.rmrx.delvequery.document.Documents.TableCard;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Db;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;

/**
 * Cards and search documents of a datasource. Document Generation {@link #replace replaces} them all at once (one
 * transaction), so a reader never sees half a generation. Reads return the stored text as is.
 */
@Component
public class DocumentStore {

    private static final String DELETE_DOCUMENTS = "DELETE FROM " + SEARCH_DOCUMENT + " WHERE datasource = :datasource";
    private static final String DELETE_COLUMNS = "DELETE FROM " + COLUMN_CARD + " WHERE datasource = :datasource";
    private static final String DELETE_TABLES = "DELETE FROM " + TABLE_CARD + " WHERE datasource = :datasource";

    private static final String INSERT_TABLE = "INSERT INTO " + TABLE_CARD + """
             (datasource, schema_name, relation_name, document_run_id, card)
            VALUES (:datasource, :schemaName, :relationName, :runId, :card)
            """;

    private static final String INSERT_COLUMN = "INSERT INTO " + COLUMN_CARD + """
             (datasource, schema_name, relation_name, column_name, ordinal_position, document_run_id, block)
            VALUES (:datasource, :schemaName, :relationName, :columnName, :ordinalPosition, :runId, :block)
            """;

    private static final String INSERT_DOCUMENT = "INSERT INTO " + SEARCH_DOCUMENT + """
             (datasource, doc_type, schema_name, relation_name, column_name, document_run_id, embedding_text, metadata,
              model, embedding)
            VALUES (:datasource, :docType, :schemaName, :relationName, :columnName, :runId, :embeddingText,
                    CAST(:metadata AS jsonb), :model, CAST(:embedding AS %s))
            """.formatted(VECTOR);

    private static final String CARD = "SELECT datasource, schema_name, relation_name, card FROM " + TABLE_CARD + """
             WHERE datasource = :datasource AND schema_name = :schemaName AND relation_name = :relationName
            """;

    private static final String COLUMNS = """
            SELECT datasource, schema_name, relation_name, column_name, ordinal_position, block FROM %s
            WHERE datasource = :datasource AND schema_name = :schemaName AND relation_name = :relationName
              AND (CAST(:columns AS text[]) IS NULL OR column_name = ANY (:columns))
            ORDER BY ordinal_position
            """.formatted(COLUMN_CARD);

    private final Databases databases;

    public DocumentStore(Databases databases) {
        this.databases = databases;
    }

    /** Replaces every card and document of {@code datasource} with the given ones, written by run {@code runId}. */
    public void replace(String datasource, long runId, List<TableCard> tables, List<ColumnCard> columns,
                        List<SearchDocument> documents) {
        Db app = databases.app();
        app.inTransaction(() -> {
            Map<String, Object> p = Map.of("datasource", datasource);
            app.update(DELETE_DOCUMENTS, p);
            app.update(DELETE_COLUMNS, p);
            app.update(DELETE_TABLES, p);
            app.batch(INSERT_TABLE, tables.stream()
                    .map(t -> new TableRow(t.datasource(), t.schemaName(), t.relationName(), runId, t.card()))
                    .toList());
            app.batch(INSERT_COLUMN, columns.stream()
                    .map(c -> new ColumnRow(c.datasource(), c.schemaName(), c.relationName(), c.columnName(),
                            c.ordinalPosition(), runId, c.block()))
                    .toList());
            app.batch(INSERT_DOCUMENT, documents.stream()
                    .map(d -> new DocumentRow(d.datasource(), d.docType().key(), d.schemaName(), d.relationName(),
                            d.columnName(), runId, d.embeddingText(), d.metadata(), d.model(),
                            Embedder.literal(d.embedding())))
                    .toList());
        });
    }

    public Optional<TableCard> card(String datasource, String schema, String relation) {
        return databases.app().query(CARD, Map.of("datasource", datasource, "schemaName", schema,
                "relationName", relation), Rows.of(TableCard.class)).stream().findFirst();
    }

    /** Column blocks in ordinal order; {@code columns} null = all. */
    public List<ColumnCard> columns(String datasource, String schema, String relation, List<String> columns) {
        Map<String, Object> p = new HashMap<>();
        p.put("datasource", datasource);
        p.put("schemaName", schema);
        p.put("relationName", relation);
        p.put("columns", columns == null ? null : columns.toArray(String[]::new));
        return databases.app().query(COLUMNS, p, Rows.of(ColumnCard.class));
    }

    record TableRow(String datasource, String schemaName, String relationName, long runId, String card) {
    }

    record ColumnRow(String datasource, String schemaName, String relationName, String columnName,
                     int ordinalPosition, long runId, String block) {
    }

    record DocumentRow(String datasource, String docType, String schemaName, String relationName, String columnName,
                       long runId, String embeddingText, String metadata, String model, String embedding) {
    }
}
