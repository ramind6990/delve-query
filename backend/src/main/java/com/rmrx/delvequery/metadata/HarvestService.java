package com.rmrx.delvequery.metadata;

import java.util.List;
import java.util.function.Consumer;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Stage;
import com.rmrx.delvequery.metadata.question.QuestionStore;
import com.rmrx.delvequery.persistence.Databases;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Runs every stage, in order, against the active datasource. A full rebuild: the catalog stage wipes what every
 * stage and the agent wrote, so the datasource's escalated questions become {@code stale} first (their answers stay
 * on them). The batch flow ({@code metadata.batch.HarvestRunner}) records the run and holds the lock.
 */
@Service
public class HarvestService {

    private static final Logger log = LoggerFactory.getLogger(HarvestService.class);

    private final Databases databases;
    private final HarvestPrerequisites prerequisites;
    private final List<HarvestStage> stages;
    private final QuestionStore questions;

    public HarvestService(Databases databases, HarvestPrerequisites prerequisites, List<HarvestStage> stages,
                          QuestionStore questions) {
        this.databases = databases;
        this.prerequisites = prerequisites;
        this.stages = stages;
        this.questions = questions;
    }

    /** Checks the target's prerequisites; throws when one is missing. */
    public void check() {
        prerequisites.check(databases.target(databases.activeName()));
    }

    public void run() {
        run(stage -> {
        });
    }

    /** Checks the target's prerequisites first: nothing is written when one is missing. */
    public void run(Consumer<Stage> onStage) {
        String name = databases.activeName();
        HarvestContext ctx = new HarvestContext(name, databases.config(name).schemas(),
                databases.target(name), databases.app());
        prerequisites.check(ctx.target());
        int stale = questions.markAllStale(name);
        log.info("Harvest of '{}': {} questions marked stale", name, stale);
        for (HarvestStage stage : stages) {
            onStage.accept(stage.stage());
            long start = System.currentTimeMillis();
            stage.run(ctx);
            log.info("Stage '{}' on '{}' done in {} ms", stage.stage().key(), name, System.currentTimeMillis() - start);
        }
    }
}
