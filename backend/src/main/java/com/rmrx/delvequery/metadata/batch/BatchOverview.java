package com.rmrx.delvequery.metadata.batch;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.batch.BatchLock.Busy;
import com.rmrx.delvequery.metadata.batch.BatchTables.BatchTable;
import com.rmrx.delvequery.metadata.batch.HarvestRunStore.HarvestRun;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.HarvestStatus;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Keyed;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunMode;
import com.rmrx.delvequery.metadata.question.TableState.Status;
import com.rmrx.delvequery.persistence.Databases;
import org.springframework.stereotype.Component;

/**
 * The flow's four steps at a glance, read from {@code harvest_run}, {@code batch_table} and the lock:
 * metadata harvest → agent labeling (harvest runs) → answer resolution (resolve runs) → agent inference (not built).
 */
@Component
public class BatchOverview {

    /** Status of a step. {@code locked}: an earlier step must finish first; {@code todo}: something to run. */
    public enum StepStatus implements Keyed { LOCKED, TODO, RUNNING, DONE, FAILED, NOT_RUN, NOT_BUILT }

    public record Metadata(String status, HarvestRun run) {
    }

    public record Labeling(String status, int total, Map<String, Integer> counts) {
    }

    public record Resolution(String status, int openQuestions, int waiting, int ready, int exhausted) {
    }

    public record Inference(String status) {
    }

    public record Overview(String datasource, Busy busy, Metadata metadata, Labeling labeling, Resolution resolution,
                           Inference inference) {
    }

    private final Databases databases;
    private final HarvestRunStore harvests;
    private final BatchTables tables;
    private final BatchLock lock;

    public BatchOverview(Databases databases, HarvestRunStore harvests, BatchTables tables, BatchLock lock) {
        this.databases = databases;
        this.harvests = harvests;
        this.tables = tables;
        this.lock = lock;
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

        return new Overview(datasource, busy, new Metadata(metadata.key(), latest), new Labeling(labeling.key(), all.size(), counts),
                new Resolution(resolution.key(), open, waiting, ready, counts.get(Status.EXHAUSTED.key())),
                new Inference(StepStatus.NOT_BUILT.key()));
    }
}
