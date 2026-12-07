package com.rmrx.delvequery.metadata.agent.store;

import static com.rmrx.delvequery.metadata.agent.store.AgentTables.RUN;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunMode;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunStatus;
import com.rmrx.delvequery.persistence.Databases;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** The {@code agent_run} record: opened when a run starts, closed with its outcome and the budget it used. */
@Component
public class AgentRunStore {

    private static final String INSERT = "INSERT INTO " + RUN + """
             (datasource, schema_name, relation_name, mode, status, model)
            VALUES (:datasource, :schemaName, :relationName, :mode, :status, :model)
            RETURNING id
            """;

    private static final String FINISH = "UPDATE " + RUN + """
             SET status = :status, llm_calls = :llmCalls, tool_calls = :toolCalls,
                 validation_retries = :retries, prompt_tokens = :promptTokens,
                 completion_tokens = :completionTokens, cached_tokens = :cachedTokens, violations = CAST(:violations AS jsonb), error = :error,
                 finished_at = now()
            WHERE id = :id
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

    public void finish(long id, RunStatus status, Usage usage, List<String> violations, String error) {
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
        databases.app().update(FINISH, p);
    }
}
