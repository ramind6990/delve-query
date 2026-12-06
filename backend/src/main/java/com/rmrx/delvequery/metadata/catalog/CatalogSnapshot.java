package com.rmrx.delvequery.metadata.catalog;

import java.util.List;

/**
 * Everything Stage 1 reads from one target database. Each nested record mirrors one {@code catalog_*} table;
 * parent ids are resolved by name when written ({@link CatalogStoreQueries}).
 */
public record CatalogSnapshot(
        List<Schema> schemas,
        List<EnumType> enums,
        List<Relation> relations,
        List<Column> columns,
        List<Constraint> constraints,
        List<Index> indexes) {

    public record Schema(String datasource, String schemaName) {
    }

    public record EnumType(String datasource, String schemaName, String enumName, String[] labels) {
    }

    public record Relation(String datasource, String schemaName, String relationName, String kind,
                           String partitionKey, String comment, String viewDefinition) {
    }

    /** {@code enumSchemaName}/{@code enumName} are only used to resolve {@code enum_id}. */
    public record Column(String datasource, String schemaName, String relationName, String columnName,
                         int ordinalPosition, String dataType, boolean isArray,
                         String enumSchemaName, String enumName, boolean notNull, String defaultExpr,
                         boolean isIdentity, String generatedExpr, String comment) {
    }

    public record Constraint(String datasource, String schemaName, String relationName, String constraintName,
                             String type, String[] columns, String definition,
                             String fkRefSchemaName, String fkRefRelationName, String[] fkRefColumns,
                             String fkOnDelete, boolean validated) {
    }

    public record Index(String datasource, String schemaName, String relationName, String indexName,
                        String method, boolean isUnique, boolean isPrimary, String[] columns,
                        String[] columnNames, boolean backsConstraint, String predicate, String definition) {
    }
}
