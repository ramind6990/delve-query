package com.rmrx.delvequery.metadata;

import java.util.List;

import com.rmrx.delvequery.persistence.Databases;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Runs every stage, in order, against the active datasource. The whole-harvest lock will live here. */
@Service
public class HarvestService {

    private static final Logger log = LoggerFactory.getLogger(HarvestService.class);

    private final Databases databases;
    private final HarvestPrerequisites prerequisites;
    private final List<HarvestStage> stages;

    public HarvestService(Databases databases, HarvestPrerequisites prerequisites, List<HarvestStage> stages) {
        this.databases = databases;
        this.prerequisites = prerequisites;
        this.stages = stages;
    }

    /** Checks the target's prerequisites first: nothing is written when one is missing. */
    public void run() {
        String name = databases.activeName();
        HarvestContext ctx = new HarvestContext(name, databases.config(name).schemas(),
                databases.target(name), databases.app());
        prerequisites.check(ctx.target());
        for (HarvestStage stage : stages) {
            long start = System.currentTimeMillis();
            stage.run(ctx);
            log.info("Stage '{}' on '{}' done in {} ms", stage.stage().key(), name, System.currentTimeMillis() - start);
        }
    }
}
