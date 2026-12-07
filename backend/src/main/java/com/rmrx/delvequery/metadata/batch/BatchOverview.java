package com.rmrx.delvequery.metadata.batch;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.batch.BatchLock.Busy;
import com.rmrx.delvequery.metadata.batch.BatchTables.BatchTable;
import com.rmrx.delvequery.metadata.batch.DocumentRunStore.DocumentRun;
import com.rmrx.delvequery.metadata.batch.HarvestRunStore.HarvestRun;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.DocumentStatus;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.HarvestStatus;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Keyed;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunMode;
import com.rmrx.delvequery.metadata.question.TableState.Status;
import com.rmrx.delvequery.persistence.Databases;
import org.springframework.stereotype.Component;

/**
 * The flow's four steps at a glance, read from {@code harvest_run}, {@code batch_table}, {@code document_run} and the
 * lock: metadata harvest → agent labeling (harvest runs) → answer resolution (resolve runs) → document generation.
 * <p>
 * Document generation is {@code locked} until some table is finished ({@code done} or {@code exhausted}), {@code done}
 * when its latest run of this generation succeeded after the last change of any table's state, else {@code todo}
 * (or {@code failed}). It can run before every table is finished: it covers the finished ones.
 */
@Component
public class BatchOverview {

    /** Status of a step. {@code locked}: an earlier step must finish first; {@code todo}: something to run. */
    public enum StepStatus implements Keyed { LOCKED, TODO, RUNNING, DONE, FAILED, NOT_RUN }

    public record Metadata(String status, HarvestRun run) {
    }

    public record Labeling(String status, int total, Map<String, Integer> counts) {
    }

    public record Resolution(String status, int openQuestions, int waiting, int ready, int exhausted) {
    }

    /** {@code finished}: tables it covers now; {@code run}: its latest run, of any generation. */
    public record Documents(String status, int finished, DocumentRun run) {
    }

    public record Overview(String datasource, Busy busy, Metadata metadata, Labeling labeling, Resolution resolution,
                           Documents documents) {
    }

    private final Databases databases;
    private final HarvestRunStore harvests;
    private final BatchTables tables;
    private final BatchLock lock;
    private final DocumentRunStore documentRuns;

    public BatchOverview(Databases databases, HarvestRunStore harvests, BatchTables tables, BatchLock lock,
                         DocumentRunStore documentRuns) {
        this.databases = databases;
        this.harvests = harvests;
        this.tables = tables;
        this.lock = lock;
        this.documentRuns = documentRuns;
    }

    public Overview get() {
        String datasource = databases.activeName();
        Busy busy = lock.current().orElse(null);
        HarvestRun latest = harvests.latest(datasource).orElse(null);
        Long generation = harvests.generation(datasource);
        boolean harvesting = busy != null && Busy.HARVEST.equals(busy.kind());

        StepStatus metadata = harvesting ? StepStatus.RUNNING
                : latest == null ? StepStatus.NOT_RUN
                : HarvestStatus.FAILED.key().equals(latest.status()) ? StepStatus.FAILED : StepStatus.DONE;

        List<BatchTable> all = generation == null ? List.of() : tables.list(datasource, null);
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Status s : Status.values()) {
            counts.put(s.key(), 0);
        }
        all.forEach(t -> counts.merge(t.status(), 1, Integer::sum));
        boolean agentRunning = busy != null && Busy.AGENT.equals(busy.kind());
        boolean labelingRun = agentRunning && RunMode.HARVEST.key().equals(busy.mode());
        boolean resolveRun = agentRunning && RunMode.RESOLVE.key().equals(busy.mode());

        boolean locked = generation == null || harvesting;
        boolean labeled = counts.get(Status.NOT_RUN.key()) + counts.get(Status.FAILED.key()) == 0 && !labelingRun;
        StepStatus labeling = locked ? StepStatus.LOCKED
                : labelingRun ? StepStatus.RUNNING
                : labeled ? StepStatus.DONE : StepStatus.TODO;

        int waiting = counts.get(Status.WAITING.key());
        int ready = counts.get(Status.READY.key());
        int open = all.stream().mapToInt(BatchTable::open).sum();
        StepStatus resolution = locked ? StepStatus.LOCKED
                : resolveRun ? StepStatus.RUNNING
                : waiting + ready > 0 ? StepStatus.TODO
                : labeled ? StepStatus.DONE : StepStatus.LOCKED;

        int finished = (int) all.stream().filter(t -> DocumentGenerationRunner.FINISHED.stream().anyMatch(t::is))
                .count();
        DocumentRun docs = documentRuns.latest(datasource).orElse(null);
        boolean generating = busy != null && Busy.DOCUMENTS.equals(busy.kind());
        StepStatus documents = generating ? StepStatus.RUNNING
                : locked || finished == 0 ? StepStatus.LOCKED
                : docs == null || !generation.equals(docs.harvestRunId()) ? StepStatus.TODO
                : DocumentStatus.FAILED.key().equals(docs.status()) ? StepStatus.FAILED
                : documentRuns.upToDate(docs.id()) ? StepStatus.DONE : StepStatus.TODO;

        return new Overview(datasource, busy, new Metadata(metadata.key(), latest),
                new Labeling(labeling.key(), all.size(), counts),
                new Resolution(resolution.key(), open, waiting, ready, counts.get(Status.EXHAUSTED.key())),
                new Documents(documents.key(), finished, docs));
    }
}
