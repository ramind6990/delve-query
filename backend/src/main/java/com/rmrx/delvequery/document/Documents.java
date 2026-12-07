package com.rmrx.delvequery.document;

import static com.rmrx.delvequery.persistence.Databases.APP_SCHEMA;

import java.util.Locale;

/**
 * What Document Generation writes and the assistant agent reads: table cards, column cards and search documents.
 * Rendered from facts by harvest ({@code metadata.document}); never edited.
 */
public final class Documents {

    public static final String DOCUMENT_RUN = APP_SCHEMA + ".document_run";
    public static final String TABLE_CARD = APP_SCHEMA + ".table_card";
    public static final String COLUMN_CARD = APP_SCHEMA + ".column_card";
    public static final String SEARCH_DOCUMENT = APP_SCHEMA + ".search_document";

    /** pgvector's type, created in our schema. */
    public static final String VECTOR = APP_SCHEMA + ".vector";

    private Documents() {
    }

    /** What a search document stands for: a table (or view) or one of its columns. */
    public enum DocType {
        TABLE, COLUMN;

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** The full card of a table: everything SQL needs about it, one column per line. */
    public record TableCard(String datasource, String schemaName, String relationName, String card) {
    }

    /** One column's full block. */
    public record ColumnCard(String datasource, String schemaName, String relationName, String columnName,
                             int ordinalPosition, String block) {
    }

    /**
     * One embedded document. {@code columnName} null for a table; {@code metadata} is a JSON object (not embedded);
     * {@code embeddingText} is exactly what was sent to the model.
     */
    public record SearchDocument(String datasource, DocType docType, String schemaName, String relationName,
                                 String columnName, String embeddingText, String metadata, String model,
                                 float[] embedding) {
    }
}
