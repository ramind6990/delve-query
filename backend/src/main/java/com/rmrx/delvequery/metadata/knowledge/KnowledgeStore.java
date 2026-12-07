package com.rmrx.delvequery.metadata.knowledge;

import static com.rmrx.delvequery.metadata.catalog.CatalogTables.COLUMN;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.RELATION;
import static com.rmrx.delvequery.metadata.edges.EdgeStoreQueries.EDGE;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.EVIDENCE;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.FACT;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.FactStatus;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Source;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;

/**
 * Read side of facts and evidence for the Knowledge page: tables with their counts, a table's facts, the evidence
 * behind them, and one evidence row with what cites it. Read-only; every query is scoped to one datasource.
 */
@Component
public class KnowledgeStore {

    private static final String TABLES = """
            WITH f AS (SELECT relation_id, count(*) AS n,
                              count(*) FILTER (WHERE status = :review) AS review,
                              count(*) FILTER (WHERE status = :pending) AS pending
                       FROM %s WHERE datasource = :datasource AND relation_id IS NOT NULL GROUP BY relation_id),
                 e AS (SELECT relation_id, count(*) AS n
                       FROM %s WHERE datasource = :datasource AND relation_id IS NOT NULL GROUP BY relation_id)
            SELECT r.schema_name, r.relation_name, r.kind,
                   coalesce(f.n, 0) AS fact_count, coalesce(e.n, 0) AS evidence_count,
                   coalesce(f.review, 0) AS review_count, coalesce(f.pending, 0) AS pending_count
            FROM %s r
            LEFT JOIN f ON f.relation_id = r.id
            LEFT JOIN e ON e.relation_id = r.id
            WHERE r.datasource = :datasource
            ORDER BY r.schema_name, r.relation_name
            """.formatted(FACT, EVIDENCE, RELATION);

    private static final String TABLE_ID = """
            SELECT id FROM %s WHERE datasource = :datasource AND schema_name = :schemaName AND relation_name = :relationName
            """.formatted(RELATION);

    private static final String COLUMNS = """
            SELECT column_name AS name, data_type, ordinal_position AS position
            FROM %s WHERE relation_id = :relationId ORDER BY ordinal_position
            """.formatted(COLUMN);

    private static final String FACTS = """
            SELECT f.id, f.column_name, f.field, CAST(f.value AS text) AS value,
                   CAST(f.confidence AS double precision) AS confidence, f.status, f.stage, f.evidence_ids,
                   CAST(f.written_at AS text) AS written_at
            FROM %s f
            LEFT JOIN %s c ON c.id = f.column_id
            WHERE f.relation_id = :relationId
            ORDER BY c.ordinal_position NULLS FIRST, f.field, f.id
            """.formatted(FACT, COLUMN);

    /**
     * Evidence about the table or its columns, then evidence elsewhere that its facts or edges cite
     * (datasource-level rows, the other side of a join).
     */
    private static final String TABLE_EVIDENCE = """
            WITH cited AS (SELECT unnest(evidence_ids) AS id FROM %s WHERE relation_id = :relationId
                           UNION
                           SELECT unnest(evidence_ids) FROM %s
                           WHERE child_relation_id = :relationId OR parent_relation_id = :relationId)
            SELECT e.id, e.schema_name, e.relation_name, e.column_name, e.type, e.source, e.stage,
                   CAST(e.result AS text) AS result, CAST(e.measured_at AS text) AS measured_at,
                   (e.relation_id IS NOT DISTINCT FROM CAST(:relationId AS bigint)) AS own
            FROM %s e
            LEFT JOIN %s c ON c.id = e.column_id
            WHERE e.datasource = :datasource
              AND (e.relation_id = :relationId OR e.id IN (SELECT id FROM cited))
            ORDER BY own DESC, c.ordinal_position NULLS FIRST, e.type, e.id
            """.formatted(FACT, EDGE, EVIDENCE, COLUMN);

    private static final String EVIDENCE_BY_ID = """
            SELECT e.id, e.schema_name, e.relation_name, e.column_name, e.type, e.source, e.stage,
                   CAST(e.result AS text) AS result, CAST(e.measured_at AS text) AS measured_at, true AS own
            FROM %s e WHERE e.datasource = :datasource AND e.id = :id
            """.formatted(EVIDENCE);

    private static final String CITING_FACTS = """
            SELECT id, schema_name, relation_name, column_name, field, CAST(value AS text) AS value, status
            FROM %s WHERE datasource = :datasource AND :id = ANY (evidence_ids)
            ORDER BY schema_name, relation_name, column_name NULLS FIRST, field, id
            """.formatted(FACT);

    private static final String CITING_EDGES = """
            SELECT id, schema_name, relation_name, child_columns, parent_schema_name, parent_relation_name,
                   parent_columns, kind, status
            FROM %s WHERE datasource = :datasource AND :id = ANY (evidence_ids)
            ORDER BY id
            """.formatted(EDGE);

    private final Databases databases;

    public KnowledgeStore(Databases databases) {
        this.databases = databases;
    }

    /** A table of the catalog with how much the harvest knows about it. */
    public record KnowledgeTable(String schemaName, String relationName, String kind, long factCount,
                                 long evidenceCount, long reviewCount, long pendingCount) {
    }

    /** A column of the table, in catalog order: the Facts tab groups by it. */
    public record KnowledgeColumn(String name, String dataType, int position) {
    }

    /** A fact; {@code value} is its JSON as stored. {@code columnName} null: about the table. */
    public record FactRow(long id, String columnName, String field, @JsonRawValue String value, double confidence,
                          String status, String stage, Long[] evidenceIds, String writtenAt) {
    }

    /** The facts of one table and its columns. */
    public record TableFacts(List<KnowledgeColumn> columns, List<FactRow> facts) {
    }

    /** Evidence as stored. {@code own}: about this table (else cited by its facts or edges). */
    public record EvidenceRow(long id, String schemaName, String relationName, String columnName, String type,
                              String source, String stage, String result, String measuredAt, boolean own) {
    }

    /** A fact citing an evidence row. */
    public record CitingFact(long id, String schemaName, String relationName, String columnName, String field,
                             @JsonRawValue String value, String status) {
    }

    /** An edge citing an evidence row. */
    public record CitingEdge(long id, String schemaName, String relationName, String[] childColumns,
                             String parentSchemaName, String parentRelationName, String[] parentColumns, String kind,
                             String status) {
    }

    public List<KnowledgeTable> tables(String datasource) {
        Map<String, Object> p = new HashMap<>();
        p.put("datasource", datasource);
        p.put("review", FactStatus.REVIEW.key());
        p.put("pending", FactStatus.PENDING.key());
        return databases.app().query(TABLES, p, Rows.of(KnowledgeTable.class));
    }

    /** Empty when the table is not in the catalog of the datasource. */
    public Optional<TableFacts> facts(String datasource, String schema, String relation) {
        return tableId(datasource, schema, relation).map(id -> new TableFacts(
                databases.app().query(COLUMNS, Map.of("relationId", id), Rows.of(KnowledgeColumn.class)),
                databases.app().query(FACTS, Map.of("relationId", id), Rows.of(FactRow.class))));
    }

    /** Empty when the table is not in the catalog of the datasource. */
    public Optional<List<EvidenceRow>> evidence(String datasource, String schema, String relation) {
        return tableId(datasource, schema, relation).map(id -> databases.app().query(TABLE_EVIDENCE,
                Map.of("datasource", datasource, "relationId", id), Rows.of(EvidenceRow.class)));
    }

    public Optional<EvidenceRow> evidence(String datasource, long id) {
        return databases.app().query(EVIDENCE_BY_ID, Map.of("datasource", datasource, "id", id),
                Rows.of(EvidenceRow.class)).stream().findFirst();
    }

    public List<CitingFact> citingFacts(String datasource, long evidenceId) {
        return databases.app().query(CITING_FACTS, Map.of("datasource", datasource, "id", evidenceId),
                Rows.of(CitingFact.class));
    }

    public List<CitingEdge> citingEdges(String datasource, long evidenceId) {
        return databases.app().query(CITING_EDGES, Map.of("datasource", datasource, "id", evidenceId),
                Rows.of(CitingEdge.class));
    }

    /** Rank of a stored source key (lower wins); 0 when unknown. */
    public static int sourceRank(String source) {
        for (Source s : Source.values()) {
            if (s.key().equals(source)) {
                return s.rank();
            }
        }
        return 0;
    }

    private Optional<Long> tableId(String datasource, String schema, String relation) {
        return databases.app().query(TABLE_ID,
                Map.of("datasource", datasource, "schemaName", schema, "relationName", relation),
                (rs, n) -> rs.getLong(1)).stream().findFirst();
    }
}
