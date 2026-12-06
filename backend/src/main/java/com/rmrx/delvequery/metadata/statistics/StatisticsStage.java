package com.rmrx.delvequery.metadata.statistics;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.HarvestContext;
import com.rmrx.delvequery.metadata.HarvestStage;
import com.rmrx.delvequery.metadata.knowledge.Evidence;
import com.rmrx.delvequery.metadata.knowledge.FactStore;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.EvidenceType;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Stage;
import com.rmrx.delvequery.persistence.Db;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Stage 2: reads what Postgres already measured ({@code pg_class}, {@code pg_stats}, {@code pg_stat_user_tables})
 * as evidence, chunk by chunk, then derives facts from it. Replaces the stage's rows in one transaction.
 */
@Component
@Order(2)
public class StatisticsStage implements HarvestStage {

    /** Relations per round trip to the target: keeps each query short and memory flat. */
    static final int CHUNK_SIZE = 50;

    /** Most distinct values of a low-cardinality (categorical) column. */
    public static final int LOW_CARDINALITY_MAX = 50;

    @Override
    public Stage stage() {
        return Stage.STATISTICS;
    }

    @Override
    public void run(HarvestContext ctx) {
        Db app = ctx.app();
        Map<String, Object> params = new HashMap<>(Vocabulary.PARAMS);
        params.put("datasource", ctx.datasource());
        params.put("stage", stage().key());
        params.put("low_max", LOW_CARDINALITY_MAX);
        app.inTransaction(() -> {
            app.update(FactStore.DELETE_STAGE, params);
            List<RelationRef> relations = app.query(StatisticsStoreQueries.RELATIONS, params, Rows.of(RelationRef.class));
            for (int i = 0; i < relations.size(); i += CHUNK_SIZE) {
                List<RelationRef> chunk = relations.subList(i, Math.min(i + CHUNK_SIZE, relations.size()));
                params.put("schemaNames", chunk.stream().map(RelationRef::schemaName).toArray(String[]::new));
                params.put("relationNames", chunk.stream().map(RelationRef::relationName).toArray(String[]::new));
                collect(ctx.target(), app, PgStatsQueries.TABLE_STATS, EvidenceType.TABLE_STATS, params);
                collect(ctx.target(), app, PgStatsQueries.COLUMN_STATS, EvidenceType.COLUMN_STATS, params);
            }
            app.update(StatisticsStoreQueries.DERIVE_TABLE_FACTS, params);
            app.update(StatisticsStoreQueries.DERIVE_COLUMN_FACTS, params);
        });
    }

    private static void collect(Db target, Db app, String sql, EvidenceType type, Map<String, Object> params) {
        params.put("type", type.key());
        params.put("source", type.source().key());
        app.batch(FactStore.INSERT_EVIDENCE, target.query(sql, params, Rows.of(Evidence.class)));
    }

    record RelationRef(String schemaName, String relationName) {
    }
}
