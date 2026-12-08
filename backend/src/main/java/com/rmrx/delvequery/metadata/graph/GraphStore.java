package com.rmrx.delvequery.metadata.graph;

import static com.rmrx.delvequery.metadata.catalog.CatalogTables.COLUMN;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.RELATION;
import static com.rmrx.delvequery.metadata.edges.EdgeStoreQueries.EDGE;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.FACT;

import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.EdgeStatus;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.FactField;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.FactStatus;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;

/**
 * Read side of the Data map: the tables of a datasource with a few facts each, and the edges between them that are
 * {@code active} or {@code unresolved}. Layout, hubs and groups are worked out by the page.
 */
@Component
public class GraphStore {

    /**
     * Tables and partitioned tables (views have no edges). For each fact field the active fact of highest
     * confidence; {@code rows} rounded from the {@code row_count} fact.
     */
    private static final String TABLES = """
            WITH f AS (SELECT DISTINCT ON (relation_id, field) relation_id, field, value
                       FROM %s
                       WHERE datasource = :datasource AND column_id IS NULL AND status = :active
                         AND field IN (:rowCount, :tableType, :description)
                       ORDER BY relation_id, field, confidence DESC, written_at DESC),
                 c AS (SELECT relation_id, count(*) AS n FROM %s WHERE datasource = :datasource GROUP BY relation_id)
            SELECT r.schema_name, r.relation_name, r.kind, coalesce(c.n, 0) AS columns,
                   (SELECT CAST(round(CAST(f.value #>> '{}' AS numeric)) AS bigint)
                    FROM f WHERE f.relation_id = r.id AND f.field = :rowCount
                      AND jsonb_typeof(f.value) = 'number') AS rows,
                   (SELECT f.value #>> '{}' FROM f WHERE f.relation_id = r.id AND f.field = :tableType) AS table_type,
                   (SELECT f.value #>> '{}' FROM f WHERE f.relation_id = r.id AND f.field = :description) AS description
            FROM %s r
            LEFT JOIN c ON c.relation_id = r.id
            WHERE r.datasource = :datasource AND r.kind IN ('table', 'partitioned_table')
            ORDER BY r.schema_name, r.relation_name
            """.formatted(FACT, COLUMN, RELATION);

    private static final String EDGES = """
            SELECT id, schema_name, relation_name, child_columns, parent_schema_name, parent_relation_name,
                   parent_columns, kind, status, cardinality, CAST(confidence AS double precision) AS confidence, note
            FROM %s
            WHERE datasource = :datasource AND status IN (:active, :unresolved)
            ORDER BY schema_name, relation_name, id
            """.formatted(EDGE);

    /** A table: {@code rows}, {@code tableType} and {@code description} are null until known. */
    public record GraphTable(String schemaName, String relationName, String kind, long columns, Long rows,
                             String tableType, String description) {
    }

    /** An edge; the parent fields are null for an {@code external} edge. */
    public record GraphEdge(long id, String schemaName, String relationName, String[] childColumns,
                            String parentSchemaName, String parentRelationName, String[] parentColumns, String kind,
                            String status, String cardinality, double confidence, String note) {
    }

    private final Databases databases;

    public GraphStore(Databases databases) {
        this.databases = databases;
    }

    public List<GraphTable> tables(String datasource) {
        return databases.app().query(TABLES, Map.of(
                "datasource", datasource,
                "active", FactStatus.ACTIVE.key(),
                "rowCount", FactField.ROW_COUNT.key(),
                "tableType", FactField.TABLE_TYPE.key(),
                "description", FactField.DESCRIPTION.key()), Rows.of(GraphTable.class));
    }

    public List<GraphEdge> edges(String datasource) {
        return databases.app().query(EDGES, Map.of(
                "datasource", datasource,
                "active", EdgeStatus.ACTIVE.key(),
                "unresolved", EdgeStatus.UNRESOLVED.key()), Rows.of(GraphEdge.class));
    }
}
