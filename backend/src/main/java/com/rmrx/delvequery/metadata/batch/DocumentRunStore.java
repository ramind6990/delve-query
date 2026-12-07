package com.rmrx.delvequery.metadata.batch;

import static com.rmrx.delvequery.document.Documents.DOCUMENT_RUN;
import static com.rmrx.delvequery.metadata.batch.BatchSql.BATCH_TABLE;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.DocumentStatus;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;

/** The {@code document_run} record: one Document Generation of a datasource, what it wrote and its outcome. */
@Component
public class DocumentRunStore {

    private static final String COLUMNS = """
            id, datasource, harvest_run_id, status, model, tables, columns, skipped, prompt_tokens, error,
            CAST(started_at AS text) AS started_at, CAST(finished_at AS text) AS finished_at""";

    private static final String INSERT = "INSERT INTO " + DOCUMENT_RUN + """
             (datasource, harvest_run_id, status, skipped) VALUES (:datasource, :harvestRunId, :status, :skipped)
            RETURNING id
            """;

    private static final String FINISH = "UPDATE " + DOCUMENT_RUN + """
             SET status = :status, model = :model, tables = :tables, columns = :columns, prompt_tokens = :promptTokens,
                 error = :error, finished_at = now()
            WHERE id = :id
            """;

    private static final String GET = "SELECT " + COLUMNS + " FROM " + DOCUMENT_RUN + " WHERE id = :id";

    private static final String LATEST = "SELECT " + COLUMNS + " FROM " + DOCUMENT_RUN
                                         + " WHERE datasource = :datasource ORDER BY id DESC LIMIT 1";

    /** The run ended after the last change of any table's state: its documents reflect every done table. */
    private static final String UP_TO_DATE = """
            SELECT r.finished_at >= coalesce((SELECT max(b.updated_at) FROM %s b WHERE b.datasource = r.datasource),
                                             r.finished_at)
            FROM %s r WHERE r.id = :id
            """.formatted(BATCH_TABLE, DOCUMENT_RUN);

    private static final String FAIL_RUNNING = "UPDATE " + DOCUMENT_RUN + """
             SET status = :failed, error = :error, finished_at = now() WHERE status = :running
            """;

    /**
     * A Document Generation run; times as text. {@code skipped}: tables of the generation left out (the agent is not
     * done with them).
     */
    public record DocumentRun(long id, String datasource, Long harvestRunId, String status, String model, int tables,
                              int columns, String[] skipped, long promptTokens, String error, String startedAt,
                              String finishedAt) {
    }

    private final Databases databases;

    public DocumentRunStore(Databases databases) {
        this.databases = databases;
    }

    public long open(String datasource, long harvestRunId, List<String> skipped) {
        return databases.app().query(INSERT, Map.of("datasource", datasource, "harvestRunId", harvestRunId,
                "status", DocumentStatus.RUNNING.key(), "skipped", skipped.toArray(String[]::new)),
                (rs, n) -> rs.getLong(1)).getFirst();
    }

    public void finish(long id, DocumentStatus status, String model, int tables, int columns, long promptTokens,
                       String error) {
        Map<String, Object> p = new HashMap<>();
        p.put("id", id);
        p.put("status", status.key());
        p.put("model", model);
        p.put("tables", tables);
        p.put("columns", columns);
        p.put("promptTokens", promptTokens);
        p.put("error", error);
        databases.app().update(FINISH, p);
    }

    public Optional<DocumentRun> get(long id) {
        return databases.app().query(GET, Map.of("id", id), Rows.of(DocumentRun.class)).stream().findFirst();
    }

    public Optional<DocumentRun> latest(String datasource) {
        return databases.app().query(LATEST, Map.of("datasource", datasource), Rows.of(DocumentRun.class)).stream()
                .findFirst();
    }

    /** Whether a finished run is newer than every table state change of its datasource. */
    public boolean upToDate(long id) {
        List<Boolean> r = databases.app().query(UP_TO_DATE, Map.of("id", id), (rs, n) -> rs.getBoolean(1));
        return !r.isEmpty() && r.getFirst();
    }

    /** Runs left {@code running} by a stopped application become {@code failed}; returns how many. */
    public int failRunning(String error) {
        return databases.app().update(FAIL_RUNNING, Map.of("failed", DocumentStatus.FAILED.key(),
                "running", DocumentStatus.RUNNING.key(), "error", error));
    }
}
