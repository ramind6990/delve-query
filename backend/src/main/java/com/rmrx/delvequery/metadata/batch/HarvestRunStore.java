package com.rmrx.delvequery.metadata.batch;

import static com.rmrx.delvequery.metadata.batch.BatchSql.CURRENT_GENERATION;
import static com.rmrx.delvequery.metadata.batch.BatchSql.HARVEST_RUN;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.HarvestStatus;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;

/** The {@code harvest_run} record: one metadata harvest of a datasource, the stage it is in and its outcome. */
@Component
public class HarvestRunStore {

    private static final String COLUMNS = """
            id, datasource, status, stage, error, CAST(started_at AS text) AS started_at,
            CAST(finished_at AS text) AS finished_at""";

    private static final String INSERT = "INSERT INTO " + HARVEST_RUN
                                         + " (datasource, status) VALUES (:datasource, :status) RETURNING id";

    private static final String STAGE = "UPDATE " + HARVEST_RUN + " SET stage = :stage WHERE id = :id";

    private static final String FINISH = "UPDATE " + HARVEST_RUN
                                         + " SET status = :status, error = :error, finished_at = now() WHERE id = :id";

    private static final String GET = "SELECT " + COLUMNS + " FROM " + HARVEST_RUN + " WHERE id = :id";

    private static final String LATEST = "SELECT " + COLUMNS + " FROM " + HARVEST_RUN
                                         + " WHERE datasource = :datasource ORDER BY id DESC LIMIT 1";

    private static final String GENERATION = "SELECT " + CURRENT_GENERATION;

    private static final String FAIL_RUNNING = "UPDATE " + HARVEST_RUN + """
             SET status = :failed, error = :error, finished_at = now() WHERE status = :running
            """;

    /** A metadata harvest run; times as text. {@code stage}: the stage running, or the last one reached. */
    public record HarvestRun(long id, String datasource, String status, String stage, String error, String startedAt,
                             String finishedAt) {
    }

    private final Databases databases;

    public HarvestRunStore(Databases databases) {
        this.databases = databases;
    }

    public long open(String datasource) {
        return databases.app().query(INSERT, Map.of("datasource", datasource, "status", HarvestStatus.RUNNING.key()),
                (rs, n) -> rs.getLong(1)).getFirst();
    }

    public void stage(long id, String stage) {
        databases.app().update(STAGE, Map.of("id", id, "stage", stage));
    }

    public void finish(long id, HarvestStatus status, String error) {
        Map<String, Object> p = new HashMap<>();
        p.put("id", id);
        p.put("status", status.key());
        p.put("error", error);
        databases.app().update(FINISH, p);
    }

    public Optional<HarvestRun> get(long id) {
        return databases.app().query(GET, Map.of("id", id), Rows.of(HarvestRun.class)).stream().findFirst();
    }

    public Optional<HarvestRun> latest(String datasource) {
        return databases.app().query(LATEST, Map.of("datasource", datasource), Rows.of(HarvestRun.class)).stream()
                .findFirst();
    }

    /** The datasource's latest done harvest run, null before the first. */
    public Long generation(String datasource) {
        List<Long> ids = databases.app().query(GENERATION, Map.of("datasource", datasource),
                (rs, n) -> rs.getObject(1, Long.class));
        return ids.isEmpty() ? null : ids.getFirst();
    }

    /** Runs left {@code running} by a stopped application become {@code failed}; returns how many. */
    public int failRunning(String error) {
        return databases.app().update(FAIL_RUNNING, Map.of("failed", HarvestStatus.FAILED.key(),
                "running", HarvestStatus.RUNNING.key(), "error", error));
    }
}
