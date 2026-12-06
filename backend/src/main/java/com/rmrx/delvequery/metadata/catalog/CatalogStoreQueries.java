package com.rmrx.delvequery.metadata.catalog;

import static com.rmrx.delvequery.metadata.catalog.CatalogTables.COLUMN;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.CONSTRAINT;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.ENUM;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.INDEX;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.RELATION;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.SCHEMA;

/**
 * Stage 1 writes to our database. Params bind by name from {@link CatalogSnapshot} records.
 * Parent ids are looked up by name inside each insert, so rows can be written in batches.
 */
public final class CatalogStoreQueries {

    /** Removes a datasource's whole catalog; children go by cascade. */
    public static final String DELETE_DATASOURCE =
            "DELETE FROM " + SCHEMA + " WHERE datasource = :datasource";

    public static final String INSERT_SCHEMA =
            "INSERT INTO " + SCHEMA + " (datasource, schema_name) VALUES (:datasource, :schemaName)";

    private static final String SCHEMA_ID = "(SELECT id FROM " + SCHEMA
            + " WHERE datasource = :datasource AND schema_name = :schemaName)";

    private static final String RELATION_ID = "(SELECT id FROM " + RELATION
            + " WHERE datasource = :datasource AND schema_name = :schemaName AND relation_name = :relationName)";

    public static final String INSERT_ENUM = "INSERT INTO " + ENUM + """
             (schema_id, datasource, schema_name, enum_name, labels)
            VALUES (%s, :datasource, :schemaName, :enumName, :labels)
            """.formatted(SCHEMA_ID);

    public static final String INSERT_RELATION = "INSERT INTO " + RELATION + """
             (schema_id, datasource, schema_name, relation_name, kind, partition_key, comment, view_definition)
            VALUES (%s, :datasource, :schemaName, :relationName, :kind, :partitionKey, :comment, :viewDefinition)
            """.formatted(SCHEMA_ID);

    public static final String INSERT_COLUMN = "INSERT INTO " + COLUMN + """
             (relation_id, enum_id, datasource, schema_name, relation_name, column_name, ordinal_position,
              data_type, is_array, not_null, default_expr, is_identity, generated_expr, comment)
            VALUES (%s,
                    (SELECT id FROM %s WHERE datasource = :datasource
                                         AND schema_name = :enumSchemaName AND enum_name = :enumName),
                    :datasource, :schemaName, :relationName, :columnName, :ordinalPosition,
                    :dataType, :isArray, :notNull, :defaultExpr, :isIdentity, :generatedExpr, :comment)
            """.formatted(RELATION_ID, ENUM);

    /** {@code fk_ref_relation_id} stays null when the referenced table is outside the collected schemas. */
    public static final String INSERT_CONSTRAINT = "INSERT INTO " + CONSTRAINT + """
             (relation_id, datasource, schema_name, relation_name, constraint_name, type, columns, definition,
              fk_ref_relation_id, fk_ref_schema_name, fk_ref_relation_name, fk_ref_columns, fk_on_delete, validated)
            VALUES (%s, :datasource, :schemaName, :relationName, :constraintName, :type, :columns, :definition,
                    (SELECT id FROM %s WHERE datasource = :datasource
                                         AND schema_name = :fkRefSchemaName AND relation_name = :fkRefRelationName),
                    :fkRefSchemaName, :fkRefRelationName, :fkRefColumns, :fkOnDelete, :validated)
            """.formatted(RELATION_ID, RELATION);

    public static final String INSERT_INDEX = "INSERT INTO " + INDEX + """
             (relation_id, datasource, schema_name, relation_name, index_name, method, is_unique, is_primary,
              columns, column_names, backs_constraint, predicate, definition)
            VALUES (%s, :datasource, :schemaName, :relationName, :indexName, :method, :isUnique, :isPrimary,
                    :columns, :columnNames, :backsConstraint, :predicate, :definition)
            """.formatted(RELATION_ID);

    private CatalogStoreQueries() {
    }
}
