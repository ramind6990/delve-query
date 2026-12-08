package com.rmrx.delvequery.api;

import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;

import com.rmrx.delvequery.metadata.agent.store.AgentRunStore;
import com.rmrx.delvequery.metadata.batch.BatchOverview;
import com.rmrx.delvequery.metadata.batch.BatchTables;
import com.rmrx.delvequery.metadata.batch.BatchTables.BatchTable;
import com.rmrx.delvequery.persistence.Databases;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * What the UI's flow reads: the overview of the four steps, the tables of a step in run order, and agent runs.
 * Starting work: {@code POST /api/harvest} and {@code POST /api/agent/tables/{schema}/{relation}/run}.
 */
@RestController
@PreAuthorize("hasRole('ADMIN')")
public class BatchController {

    /** An agent run with its JSON fields parsed, and its table as the batch flow sees it now. */
    public record RunView(long id, String schemaName, String relationName, String mode, String status, String model,
                          int llmCalls, int toolCalls, int validationRetries, long promptTokens, long completionTokens,
                          long cachedTokens, JsonNode violations, String error, JsonNode result, Long harvestRunId,
                          String startedAt, String finishedAt, BatchTable table) {
    }

    private final BatchOverview overview;
    private final BatchTables tables;
    private final AgentRunStore runs;
    private final Databases databases;
    private final ObjectMapper json;

    public BatchController(BatchOverview overview, BatchTables tables, AgentRunStore runs, Databases databases,
                           ObjectMapper json) {
        this.overview = overview;
        this.tables = tables;
        this.runs = runs;
        this.databases = databases;
        this.json = json;
    }

    @GetMapping("/api/pipeline")
    public BatchOverview.Overview pipeline() {
        return overview.get();
    }

    /** {@code step=labeling}: every table; {@code step=resolution}: tables with questions; none = every table. */
    @GetMapping("/api/agent/tables")
    public List<BatchTable> tables(@RequestParam(required = false) String step) {
        BatchTables.Step s = null;
        if (step != null) {
            try {
                s = BatchTables.Step.valueOf(step.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Unknown step " + step + " (labeling or resolution)");
            }
        }
        return tables.list(databases.activeName(), s);
    }

    @GetMapping("/api/agent/runs/{id}")
    public RunView run(@PathVariable long id) {
        return view(runs.get(id).orElseThrow(() -> new NoSuchElementException("No agent run " + id)));
    }

    /** Latest first, at most {@code limit}. */
    @GetMapping("/api/agent/runs")
    public List<RunView> runs(@RequestParam(required = false) String schema,
                              @RequestParam(required = false) String relation,
                              @RequestParam(defaultValue = "50") int limit) {
        return runs.list(databases.activeName(), schema, relation, Math.clamp(limit, 1, 500)).stream()
                .map(this::view).toList();
    }

    private RunView view(AgentRunStore.Run r) {
        return new RunView(r.id(), r.schemaName(), r.relationName(), r.mode(), r.status(), r.model(), r.llmCalls(),
                r.toolCalls(), r.validationRetries(), r.promptTokens(), r.completionTokens(), r.cachedTokens(),
                r.violations() == null ? null : json.readTree(r.violations()), r.error(),
                r.result() == null ? null : json.readTree(r.result()), r.harvestRunId(), r.startedAt(),
                r.finishedAt(), tables.get(r.datasource(), r.schemaName(), r.relationName()).orElse(null));
    }

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String notFound(NoSuchElementException e) {
        return e.getMessage();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public String badRequest(IllegalArgumentException e) {
        return e.getMessage();
    }
}
