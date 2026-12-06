package com.rmrx.delvequery.metadata.querymining;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Stage 1's relations and columns of one datasource, held in memory to resolve the names found in SQL. */
final class CatalogIndex {

    /** Schema an unqualified name falls back to when several collected schemas hold it. */
    static final String DEFAULT_SCHEMA = "public";

    /** A collected relation. */
    record RelationRef(String schemaName, String relationName) {
    }

    /** A column of a collected relation. */
    record ColumnRef(RelationRef relation, String column) {
    }

    /** One catalog row; {@code columnName} is null for a relation without columns. */
    record Entry(String schemaName, String relationName, String columnName) {
    }

    private final Map<RelationRef, Set<String>> columns = new LinkedHashMap<>();
    private final Map<String, List<RelationRef>> byName = new HashMap<>();

    CatalogIndex(List<Entry> entries) {
        for (Entry e : entries) {
            RelationRef relation = new RelationRef(e.schemaName(), e.relationName());
            Set<String> names = columns.computeIfAbsent(relation, r -> {
                byName.computeIfAbsent(r.relationName(), n -> new ArrayList<>()).add(r);
                return new LinkedHashSet<>();
            });
            if (e.columnName() != null) {
                names.add(e.columnName());
            }
        }
    }

    /**
     * With a schema: that relation if collected. Without: the only collected relation of that name,
     * else the one in {@value #DEFAULT_SCHEMA} (the usual search path).
     */
    Optional<RelationRef> relation(String schema, String name) {
        if (schema != null) {
            RelationRef r = new RelationRef(schema, name);
            return columns.containsKey(r) ? Optional.of(r) : Optional.empty();
        }
        List<RelationRef> found = byName.getOrDefault(name, List.of());
        if (found.size() == 1) {
            return Optional.of(found.getFirst());
        }
        return found.stream().filter(r -> r.schemaName().equals(DEFAULT_SCHEMA)).findFirst();
    }

    /** Columns in ordinal order. */
    Set<String> columns(RelationRef relation) {
        return columns.getOrDefault(relation, Set.of());
    }
}
