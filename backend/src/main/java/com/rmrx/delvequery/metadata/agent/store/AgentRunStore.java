package com.rmrx.delvequery.metadata.agent.store;

import static com.rmrx.delvequery.metadata.agent.store.AgentTables.RUN;
import static com.rmrx.delvequery.metadata.batch.BatchSql.CURRENT_GENERATION;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunMode;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunStatus;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * The {@code agent_run} record: opened when a run starts (in the datasource's current generation), closed with its
 * outcome, the budget it used and what it wrote.
 */
@Component
public class AgentRunStore {

    private static final String INSERT = "INSERT INTO " + RUN + """
             (datasource, schema_name, relation_name, mode, status, model, harvest_run_id)
            VALUES (:datasource, :schemaName, :relationName, :mode, :status, :model, %s)
            RETURNING id
            """.formatted(CURRENT_GENERATION);

    private static final String FINISH = "UPDATE " + RUN + """
             SET status = :status, llm_calls = :llmCalls, tool_calls = :toolCalls,
                 validation_retries = :retries, prompt_tokens = :promptTokens,
                 completion_tokens = :completionTokens, cached_tokens = :cachedTokens, violations = CAST(:violations AS jsonb), error = :error,
                 result = CAST(:result AS jsonb), finished_at = now()
            WHERE id = :id
            """;

    private static final String COLUMNS = """
            id, datasource, schema_name, relation_name, mode, status, model, llm_calls, tool_calls,
            validation_retries, prompt_tokens, completion_tokens, cached_tokens, CAST(violations AS text) AS violations,
            error, CAST(result AS text) AS result, harvest_run_id, CAST(started_at AS text) AS started_at,
            CAST(finished_at AS text) AS finished_at""";

    private static final String GET = "SELECT " + COLUMNS + " FROM " + RUN + " WHERE id = :id";

    private static final String LIST = "SELECT " + COLUMNS + " FROM " + RUN + """
             WHERE datasource = :datasource
              AND (CAST(:schemaName AS text) IS NULL OR schema_name = :schemaName)
              AND (CAST(:relationName AS text) IS NULL OR relation_name = :relationName)
            ORDER BY id DESC LIMIT :limit
            """;

    private static final String FAIL_RUNNING = "UPDATE " + RUN + """
             SET status = :failed, error = :error, finished_at = now() WHERE status = :running
            RETURNING datasource, schema_name, relation_name
            """;

    private final Databases databases;
    private final ObjectMapper json;

    public AgentRunStore(Databases databases, ObjectMapper json) {
        this.databases = databases;
        this.json = json;
    }

    public long open(String datasource, String schema, String relation, RunMode mode, String model) {
        Map<String, Object> p = new HashMap<>();
        p.put("datasource", datasource);
        p.put("schemaName", schema);
        p.put("relationName", relation);
        p.put("mode", mode.key());
        p.put("status", RunStatus.RUNNING.key());
        p.put("model", model);
        return databases.app().query(INSERT, p, (rs, n) -> rs.getLong(1)).getFirst();
    }

    /** Budget used by a run. */
    public record Usage(int llmCalls, int toolCalls, int retries, long promptTokens, long completionTokens,
                        long cachedTokens) {
    }

    /**
     * What a run wrote, kept on the run for the UI.
     *
     * @param questions        refs of the questions it raised ({@code q12})
     * @param runLimitQuestion its forced {@code run_limit} question, if escalated
     * @param resolved         refs of the questions it resolved
     */
    public record Outcome(List<Long> edges, List<String> questions, Long runLimitQuestion, int factsWritten,
                          List<String> resolved) {

        public static final Outcome NONE = new Outcome(List.of(), List.of(), null, 0, List.of());
    }

    public void finish(long id, RunStatus status, Usage usage, List<String> violations, String error,
                       Outcome outcome) {
        Map<String, Object> p = new HashMap<>();
        p.put("id", id);
        p.put("status", status.key());
        p.put("llmCalls", usage.llmCalls());
        p.put("toolCalls", usage.toolCalls());
        p.put("retries", usage.retries());
        p.put("promptTokens", usage.promptTokens());
        p.put("completionTokens", usage.completionTokens());
        p.put("cachedTokens", usage.cachedTokens());
        p.put("violations", violations == null || violations.isEmpty() ? null : json.writeValueAsString(violations));
        p.put("error", error);
        p.put("result", json.writeValueAsString(outcome));
        databases.app().update(FINISH, p);
    }

    /** A run as stored; {@code violations} and {@code result} are JSON text, times are text. */
    public record Run(long id, String datasource, String schemaName, String relationName, String mode, String status,
                      String model, int llmCalls, int toolCalls, int validationRetries, long promptTokens,
                      long completionTokens, long cachedTokens, String violations, String error, String result,
                      Long harvestRunId, String startedAt, String finishedAt) {
    }

    public Optional<Run> get(long id) {
        return databases.app().query(GET, Map.of("id", id), Rows.of(Run.class)).stream().findFirst();
    }

    /** Latest runs first; null filters match everything. */
    public List<Run> list(String datasource, String schema, String relation, int limit) {
        Map<String, Object> p = new HashMap<>();
        p.put("datasource", datasource);
        p.put("schemaName", schema);
        p.put("relationName", relation);
        p.put("limit", limit);
        return databases.app().query(LIST, p, Rows.of(Run.class));
    }

    /** A table a run was on. */
    public record Subject(String datasource, String schemaName, String relationName) {
    }

    /** Runs left {@code running} by a stopped application become {@code failed}; returns their tables. */
    public List<Subject> failRunning(String error) {
        return databases.app().query(FAIL_RUNNING, Map.of("failed", RunStatus.FAILED.key(),
                "running", RunStatus.RUNNING.key(), "error", error), Rows.of(Subject.class));
    }
}
