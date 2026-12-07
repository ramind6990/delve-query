package com.rmrx.delvequery.metadata.batch;

import static com.rmrx.delvequery.metadata.batch.BatchSql.BATCH_TABLE;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.rmrx.delvequery.metadata.question.TableState;
import com.rmrx.delvequery.metadata.question.TableState.Status;
import com.rmrx.delvequery.metadata.question.TableStates;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;

/**
 * The {@code batch_table} record: where each table of the current generation stands with the agent. It has one
 * writer: {@link #refresh} recomputes a row from the runs, questions and facts ({@link TableStates}), and is called
 * whenever a run starts or ends or an answer is stored; nothing sets a status by hand. {@link #rebuild} starts a
 * generation with every table {@code not_run}.
 */
@Component
public class BatchTables {

    private static final String COLUMNS = """
            schema_name, relation_name, level, kind, column_count, status, last_run_id, last_run_mode,
            last_run_status, open, answered, dismissed, resolved, resolve_rounds, CAST(updated_at AS text) AS updated_at""";

    private static final String DELETE = "DELETE FROM " + BATCH_TABLE + " WHERE datasource = :datasource";

    private static final String INSERT = "INSERT INTO " + BATCH_TABLE + """
             (datasource, schema_name, relation_name, harvest_run_id, level, kind, column_count, status)
            VALUES (:datasource, :schemaName, :relationName, :harvestRunId, :level, :kind, :columnCount, :status)
            """;

    private static final String UPDATE = "UPDATE " + BATCH_TABLE + """
             SET status = :status, last_run_id = :lastRunId, last_run_mode = :lastRunMode,
                 last_run_status = :lastRunStatus, open = :open, answered = :answered, dismissed = :dismissed,
                 resolved = :resolved, resolve_rounds = :resolveRounds, updated_at = now()
            WHERE datasource = :datasource AND schema_name = :schemaName AND relation_name = :relationName
            """;

    private static final String LIST = "SELECT " + COLUMNS + " FROM " + BATCH_TABLE + """
             WHERE datasource = :datasource AND (CAST(:statuses AS text[]) IS NULL OR status = ANY (:statuses))
            ORDER BY level, schema_name, relation_name
            """;

    private static final String GET = "SELECT " + COLUMNS + " FROM " + BATCH_TABLE + """
             WHERE datasource = :datasource AND schema_name = :schemaName AND relation_name = :relationName
            """;

    /** A table in the batch flow; {@code status} is a {@link Status} key. */
    public record BatchTable(String schemaName, String relationName, int level, String kind, int columnCount,
                             String status, Long lastRunId, String lastRunMode, String lastRunStatus, int open,
                             int answered, int dismissed, int resolved, int resolveRounds, String updatedAt) {

        public boolean is(Status s) {
            return s.key().equals(status);
        }
    }

    /** Which tables a step of the flow lists. */
    public enum Step {
        /** Every table; the UI picks {@code not_run} and {@code failed} ones to run. */
        LABELING(null),
        /** Tables with questions: waiting for answers, ready to resolve, being resolved, or out of rounds. */
        RESOLUTION(List.of(Status.WAITING, Status.READY, Status.RUNNING, Status.EXHAUSTED));

        private final List<Status> statuses;

        Step(List<Status> statuses) {
            this.statuses = statuses;
        }
    }

    private final Databases databases;
    private final TableStates states;
    private final TableOrder order;

    public BatchTables(Databases databases, TableStates states, TableOrder order) {
        this.databases = databases;
        this.states = states;
        this.order = order;
    }

    /** Replaces the datasource's rows with one {@code not_run} row per relation of the catalog, in FK order. */
    public int rebuild(String datasource, long harvestRunId) {
        List<Map<String, Object>> rows = order.of(datasource).stream().map(o -> {
            Map<String, Object> p = new HashMap<>();
            p.put("datasource", datasource);
            p.put("schemaName", o.schemaName());
            p.put("relationName", o.relationName());
            p.put("harvestRunId", harvestRunId);
            p.put("level", o.level());
            p.put("kind", o.kind());
            p.put("columnCount", o.columnCount());
            p.put("status", Status.NOT_RUN.key());
            return p;
        }).toList();
        databases.app().inTransaction(() -> {
            databases.app().update(DELETE, Map.of("datasource", datasource));
            rows.forEach(p -> databases.app().update(INSERT, p));
        });
        return rows.size();
    }

    /** Recomputes the table's row; a table with no row (none of this generation) is left alone. */
    public void refresh(String datasource, String schema, String relation) {
        TableState s = states.of(datasource, schema, relation);
        Map<String, Object> p = new HashMap<>();
        p.put("datasource", datasource);
        p.put("schemaName", schema);
        p.put("relationName", relation);
        p.put("status", s.status().key());
        p.put("lastRunId", s.lastRunId());
        p.put("lastRunMode", s.lastRunMode());
        p.put("lastRunStatus", s.lastRunStatus());
        p.put("open", s.open());
        p.put("answered", s.answered());
        p.put("dismissed", s.dismissed());
        p.put("resolved", s.resolved());
        p.put("resolveRounds", s.resolveRounds());
        databases.app().update(UPDATE, p);
    }

    /** The datasource's tables in run order; {@code step} null = all. */
    public List<BatchTable> list(String datasource, Step step) {
        Map<String, Object> p = new HashMap<>();
        p.put("datasource", datasource);
        p.put("statuses", step == null || step.statuses == null ? null
                : step.statuses.stream().map(Status::key).toArray(String[]::new));
        return databases.app().query(LIST, p, Rows.of(BatchTable.class));
    }

    public Optional<BatchTable> get(String datasource, String schema, String relation) {
        return databases.app().query(GET, Map.of("datasource", datasource, "schemaName", schema,
                "relationName", relation), Rows.of(BatchTable.class)).stream().findFirst();
    }
}
