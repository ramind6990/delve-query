package com.rmrx.delvequery.metadata.batch;

import com.rmrx.delvequery.metadata.HarvestService;
import com.rmrx.delvequery.metadata.batch.BatchLock.Busy;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.HarvestStatus;
import com.rmrx.delvequery.persistence.Databases;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Starts the metadata harvest (every deterministic stage) in the background and returns its {@code harvest_run} id at
 * once. The target's prerequisites are checked first, synchronously. A done harvest starts a new generation: every
 * table of the catalog gets a {@code not_run} row in {@code batch_table}.
 */
@Component
public class HarvestRunner {

    private static final Logger log = LoggerFactory.getLogger(HarvestRunner.class);

    private final Databases databases;
    private final HarvestService harvest;
    private final HarvestRunStore runs;
    private final BatchLock lock;
    private final BatchTables tables;

    public HarvestRunner(Databases databases, HarvestService harvest, HarvestRunStore runs, BatchLock lock,
                         BatchTables tables) {
        this.databases = databases;
        this.harvest = harvest;
        this.runs = runs;
        this.lock = lock;
        this.tables = tables;
    }

    public long start() {
        String datasource = databases.activeName();
        harvest.check();
        long[] id = new long[1];
        lock.start(() -> {
            id[0] = runs.open(datasource);
            return new Busy(Busy.HARVEST, id[0], null, null, null);
        }, () -> run(datasource, id[0]));
        return id[0];
    }

    private void run(String datasource, long id) {
        try {
            harvest.run(stage -> runs.stage(id, stage.key()));
            int n = tables.rebuild(datasource, id);
            runs.finish(id, HarvestStatus.DONE, null);
            log.info("Metadata harvest run {} of '{}' done: {} tables to label", id, datasource, n);
        } catch (RuntimeException e) {
            log.error("Metadata harvest run {} of '{}' failed", id, datasource, e);
            runs.finish(id, HarvestStatus.FAILED, e.toString());
        }
    }
}
