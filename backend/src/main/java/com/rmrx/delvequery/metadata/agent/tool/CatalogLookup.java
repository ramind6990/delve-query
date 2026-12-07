package com.rmrx.delvequery.metadata.agent.tool;

import static com.rmrx.delvequery.metadata.catalog.CatalogTables.COLUMN;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.RELATION;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.FACT;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * What the write and test tools need to know about a relation from our database: its columns with types and their
 * active facts (values only where the column's exposure is {@code values}), and its keys.
 */
@Component
public class CatalogLookup {

    private static final String RELATION_ROW = """
            SELECT r.id, r.schema_name, r.relation_name, r.kind,
                   (SELECT CAST(f.value -> 'keys' AS text) FROM %s f
                    WHERE f.relation_id = r.id AND f.column_id IS NULL AND f.field = :table_keys AND f.status = :active
                    ORDER BY f.id LIMIT 1) AS keys
            FROM %s r
            WHERE r.datasource = :datasource AND r.schema_name = :schemaName AND r.relation_name = :relationName
            """.formatted(FACT, RELATION);

    /** Columns with their active facts by field; common/example values dropped unless exposure allows them. */
    private static final String COLUMNS = """
            SELECT c.column_name, c.data_type, c.is_array,
                   CAST(coalesce((SELECT jsonb_object_agg(f.field, f.value)
                                  FROM %s f
                                  WHERE f.column_id = c.id AND f.status = :active
                                    AND NOT (f.field = :common_values AND x.level IS DISTINCT FROM :values)
                                    AND NOT (f.field = :example_values AND x.level IS DISTINCT FROM :values
                                             AND x.level IS DISTINCT FROM :examples)),
                                 CAST('{}' AS jsonb)) AS text) AS facts
            FROM %s c
            LEFT JOIN LATERAL (SELECT f.value #>> '{}' AS level FROM %s f
                               WHERE f.column_id = c.id AND f.field = :exposure AND f.status = :active
                               LIMIT 1) x ON TRUE
            WHERE c.relation_id = :relationId
            ORDER BY c.ordinal_position
            """.formatted(FACT, COLUMN, FACT);

    private final Databases databases;
    private final ObjectMapper json;

    public CatalogLookup(Databases databases, ObjectMapper json) {
        this.databases = databases;
        this.json = json;
    }

    /** A declared key: PK, UNIQUE constraint or unique index; {@code predicate} set for a partial one. */
    public record Key(String kind, List<String> columns, String predicate) {
    }

    public record ColumnInfo(String name, String type, boolean array, JsonNode facts) {

        public JsonNode fact(String field) {
            return facts.path(field);
        }
    }

    public record Relation(long id, String schema, String name, String kind, List<Key> keys,
                           Map<String, ColumnInfo> columns) {

        public String qualified() {
            return schema + "." + name;
        }

        public Optional<ColumnInfo> column(String name) {
            return Optional.ofNullable(columns.get(name));
        }

        /** The column, or a refusal naming the relation's columns. */
        public ColumnInfo require(String column) {
            ColumnInfo c = columns.get(column);
            if (c == null) {
                throw new ToolRefusal("No column '" + column + "' in " + qualified() + ". Columns: "
                        + String.join(", ", columns.keySet()) + ".");
            }
            return c;
        }

        /** A non-partial key made of exactly these columns (any order). */
        public Optional<Key> keyOf(List<String> cols) {
            return keys.stream()
                    .filter(k -> k.predicate() == null && k.columns().size() == cols.size()
                                 && k.columns().containsAll(cols))
                    .findFirst();
        }

        /** True when these columns hold a whole non-partial key (so at most one row per value). */
        public boolean holdsKey(List<String> cols) {
            return keys.stream().anyMatch(k -> k.predicate() == null && cols.containsAll(k.columns()));
        }
    }

    public Optional<Relation> find(String datasource, String schema, String relation) {
        Map<String, Object> p = new HashMap<>(Vocabulary.PARAMS);
        p.put("datasource", datasource);
        p.put("schemaName", schema);
        p.put("relationName", relation);
        List<RelationRow> rows = databases.app().query(RELATION_ROW, p, Rows.of(RelationRow.class));
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        RelationRow r = rows.getFirst();
        p.put("relationId", r.id());
        Map<String, ColumnInfo> columns = new LinkedHashMap<>();
        for (ColumnRow c : databases.app().query(COLUMNS, p, Rows.of(ColumnRow.class))) {
            columns.put(c.columnName(), new ColumnInfo(c.columnName(), c.dataType(), c.isArray(),
                    json.readTree(c.facts())));
        }
        List<Key> keys = new ArrayList<>();
        if (r.keys() != null) {
            for (JsonNode k : json.readTree(r.keys())) {
                List<String> cols = new ArrayList<>();
                k.path("columns").forEach(x -> cols.add(x.asString()));
                keys.add(new Key(k.path("kind").asString(), cols,
                        k.path("predicate").isString() ? k.path("predicate").asString() : null));
            }
        }
        return Optional.of(new Relation(r.id(), r.schemaName(), r.relationName(), r.kind(), keys, columns));
    }

    /** The relation, or a refusal saying it is not in the catalog. */
    public Relation require(String datasource, String schema, String relation) {
        return find(datasource, schema, relation).orElseThrow(() -> new ToolRefusal(
                "No relation " + schema + "." + relation + " in the catalog. Use list_tables to see the names."));
    }

    record RelationRow(long id, String schemaName, String relationName, String kind, String keys) {
    }

    record ColumnRow(String columnName, String dataType, boolean isArray, String facts) {
    }
}
