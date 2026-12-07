package com.rmrx.delvequery.metadata.batch;

import java.util.NoSuchElementException;

import com.rmrx.delvequery.metadata.agent.RunInfo;
import com.rmrx.delvequery.metadata.agent.TableAgent;
import com.rmrx.delvequery.metadata.batch.BatchLock.Busy;
import com.rmrx.delvequery.metadata.batch.BatchTables.BatchTable;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunMode;
import com.rmrx.delvequery.metadata.question.TableState.Status;
import com.rmrx.delvequery.persistence.Databases;
import org.springframework.stereotype.Component;

/**
 * Starts an agent run on one table in the background and returns its run id at once; the caller polls the run.
 * Checked before anything is written: a metadata harvest is done, the table is in this generation, nothing else
 * runs, and for a resolve run the table is {@code ready}. The table's {@code batch_table} row is refreshed when the
 * run starts and when it ends.
 */
@Component
public class AgentRunner {

    private final Databases databases;
    private final TableAgent agent;
    private final BatchLock lock;
    private final BatchTables tables;
    private final HarvestRunStore harvests;

    public AgentRunner(Databases databases, TableAgent agent, BatchLock lock, BatchTables tables,
                       HarvestRunStore harvests) {
        this.databases = databases;
        this.agent = agent;
        this.lock = lock;
        this.tables = tables;
        this.harvests = harvests;
    }

    public long start(String schema, String relation, RunMode mode) {
        String datasource = databases.activeName();
        if (harvests.generation(datasource) == null) {
            throw new IllegalStateException("No metadata harvest of " + datasource + " is done yet: run it first.");
        }
        BatchTable table = tables.get(datasource, schema, relation)
                .orElseThrow(() -> new NoSuchElementException("No relation " + schema + "." + relation + " in "
                                                              + datasource));
        if (mode == RunMode.RESOLVE && !table.is(Status.READY)) {
            throw new IllegalStateException(schema + "." + relation + " is not ready for a resolve run ("
                                            + table.status() + ").");
        }
        RunInfo[] prepared = new RunInfo[1];
        Busy busy = lock.start(() -> {
            prepared[0] = agent.prepare(schema, relation, mode, null);
            tables.refresh(datasource, schema, relation);
            return new Busy(Busy.AGENT, prepared[0].runId(), schema, relation, mode.key());
        }, () -> {
            try {
                agent.execute(prepared[0]);
            } finally {
                tables.refresh(datasource, schema, relation);
            }
        });
        return busy.runId();
    }
}
