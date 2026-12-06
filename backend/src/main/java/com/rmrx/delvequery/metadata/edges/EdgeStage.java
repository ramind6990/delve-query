package com.rmrx.delvequery.metadata.edges;

import java.util.HashMap;
import java.util.Map;

import com.rmrx.delvequery.metadata.HarvestContext;
import com.rmrx.delvequery.metadata.HarvestStage;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Stage;
import com.rmrx.delvequery.persistence.Db;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Harvest Stage 5, deterministic part: turns declared FKs ({@code declared_fk} evidence of Stage 1b) into edges.
 * Reads and writes our database only. Replaces the stage's edges in one transaction. Every other relationship
 * (query joins, view joins, undeclared references) is left to the table agent.
 */
@Component
@Order(5)
public class EdgeStage implements HarvestStage {

    @Override
    public Stage stage() {
        return Stage.EDGES;
    }

    @Override
    public void run(HarvestContext ctx) {
        Db app = ctx.app();
        Map<String, Object> params = new HashMap<>(Vocabulary.PARAMS);
        params.put("datasource", ctx.datasource());
        params.put("stage", stage().key());
        params.put("noteParentNotCollected", EdgeStoreQueries.NOTE_PARENT_NOT_COLLECTED);
        app.inTransaction(() -> {
            app.update(EdgeStoreQueries.DELETE_STAGE, params);
            app.update(EdgeStoreQueries.DECLARED_EDGES, params);
        });
    }
}
