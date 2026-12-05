package com.rmrx.delvequery.metadata.knowledge;

/**
 * One {@code evidence} row as read from a target. {@code columnName} is null for table-level evidence;
 * {@code result} is jsonb text. Subject ids are resolved by name when written ({@link FactStore#INSERT_EVIDENCE}).
 */
public record Evidence(String datasource, String stage, String type, String source,
                       String schemaName, String relationName, String columnName, String result) {
}
