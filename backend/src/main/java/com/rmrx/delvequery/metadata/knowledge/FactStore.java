package com.rmrx.delvequery.metadata.knowledge;

import static com.rmrx.delvequery.metadata.catalog.CatalogTables.COLUMN;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.RELATION;
import static com.rmrx.delvequery.persistence.Databases.APP_SCHEMA;

/** Evidence and fact tables, and the SQL every stage shares to write them. */
public final class FactStore {

    public static final String EVIDENCE = APP_SCHEMA + ".evidence";
    public static final String FACT = APP_SCHEMA + ".fact";

    /**
     * Leading select list of a target query returning {@link Evidence} rows.
     * Params: {@code :datasource}, {@code :stage}, {@code :type}, {@code :source}.
     */
    public static final String EVIDENCE_HEADER = """
            CAST(:datasource AS text) AS datasource, CAST(:stage AS text) AS stage,
            CAST(:type AS text) AS type, CAST(:source AS text) AS source,
            """;

    /** Removes what one stage wrote for a datasource: facts and evidence. */
    public static final String DELETE_STAGE = """
            WITH f AS (DELETE FROM %s WHERE datasource = :datasource AND stage = :stage)
            DELETE FROM %s WHERE datasource = :datasource AND stage = :stage
            """.formatted(FACT, EVIDENCE);

    /** Subject ids are looked up by name; both stay null for datasource-level evidence. */
    public static final String INSERT_EVIDENCE = "INSERT INTO " + EVIDENCE + """
             (relation_id, column_id, datasource, schema_name, relation_name, column_name, stage, type, source, result)
            VALUES ((SELECT id FROM %s WHERE datasource = :datasource
                                       AND schema_name = :schemaName AND relation_name = :relationName),
                    (SELECT id FROM %s WHERE datasource = :datasource AND schema_name = :schemaName
                                       AND relation_name = :relationName AND column_name = :columnName),
                    :datasource, :schemaName, :relationName, :columnName, :stage, :type, :source,
                    CAST(:result AS jsonb))
            """.formatted(RELATION, COLUMN);

    /** Head of an {@code INSERT … SELECT} into {@code evidence}; the select supplies these columns in order. */
    public static final String INSERT_EVIDENCE_ROWS = "INSERT INTO " + EVIDENCE + """
             (relation_id, column_id, datasource, schema_name, relation_name, column_name, stage, type, source, result)
            """;

    /** Head of an {@code INSERT … SELECT} into {@code fact}; the select supplies these columns in order. */
    public static final String INSERT_FACT = "INSERT INTO " + FACT + """
             (relation_id, column_id, datasource, schema_name, relation_name, column_name,
              stage, field, value, confidence, status, evidence_ids)
            """;

    private FactStore() {
    }
}
