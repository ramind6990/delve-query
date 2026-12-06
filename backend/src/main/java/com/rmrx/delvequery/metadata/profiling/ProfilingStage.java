package com.rmrx.delvequery.metadata.profiling;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.rmrx.delvequery.metadata.HarvestContext;
import com.rmrx.delvequery.metadata.HarvestStage;
import com.rmrx.delvequery.metadata.knowledge.Evidence;
import com.rmrx.delvequery.metadata.knowledge.FactStore;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.EvidenceType;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.SampleMethod;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Stage;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.ValueKind;
import com.rmrx.delvequery.metadata.statistics.StatisticsStage;
import com.rmrx.delvequery.persistence.Db;
import com.rmrx.delvequery.persistence.Rows;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Stage 4: samples each relation once and profiles every column on the target ({@link PgSampleQueries}), stores one
 * {@code column_profile} per column and one {@code table_sample} per relation, then derives facts, PII and exposure
 * first. A relation that fails (timeout, unpopulated materialized view) is recorded with its error and skipped.
 * Replaces the stage's rows in one transaction.
 */
@Component
@Order(4)
public class ProfilingStage implements HarvestStage {

    private static final Logger log = LoggerFactory.getLogger(ProfilingStage.class);

    /** Rows sampled per relation. */
    static final int SAMPLE_ROWS = 10_000;

    /** Sampled rows × columns at most, so wide tables sample fewer rows. */
    static final int MAX_CELLS = 1_000_000;

    /** Fewest rows a wide table still samples. */
    static final int MIN_ROWS = 1_000;

    /** {@code TABLESAMPLE … REPEATABLE} seed: the same data gives the same sample. */
    static final int SEED = 42;

    /** A PII pattern counts from this share of a column's values; any lower hit still withholds values. */
    static final double PII_MIN_SHARE = 0.05;

    /** From this share a PII pattern is strong evidence (confidence 0.9). */
    static final double PII_STRONG_SHARE = 0.5;

    /** A format family is reported from this share of a column's strings. */
    static final double FORMAT_MIN_SHARE = 0.05;

    private static final int MAX_ERROR_LENGTH = 500;

    @Override
    public Stage stage() {
        return Stage.PROFILING;
    }

    @Override
    public void run(HarvestContext ctx) {
        Db app = ctx.app();
        Map<String, Object> params = new HashMap<>(Vocabulary.PARAMS);
        params.put("datasource", ctx.datasource());
        params.put("stage", stage().key());
        params.put("type", EvidenceType.COLUMN_PROFILE.key());
        params.put("source", EvidenceType.COLUMN_PROFILE.source().key());
        params.put("low_max", StatisticsStage.LOW_CARDINALITY_MAX);
        params.put("pii_min_share", PII_MIN_SHARE);
        params.put("strong_share", PII_STRONG_SHARE);
        params.put("format_min_share", FORMAT_MIN_SHARE);
        app.inTransaction(() -> {
            app.update(FactStore.DELETE_STAGE, params);
            Map<String, List<ColumnRef>> columns = app.query(ProfilingStoreQueries.COLUMNS, params, Rows.of(ColumnRef.class))
                    .stream()
                    .collect(Collectors.groupingBy(c -> c.schemaName() + "." + c.relationName(), LinkedHashMap::new,
                            Collectors.toList()));
            for (RelationRef r : app.query(ProfilingStoreQueries.RELATIONS, params, Rows.of(RelationRef.class))) {
                List<ColumnRef> cols = columns.get(r.schemaName() + "." + r.relationName());
                if (cols != null) {
                    sample(ctx.target(), app, r, cols, new HashMap<>(params));
                }
            }
            app.update(ProfilingStoreQueries.DERIVE_FACTS, params);
        });
    }

    private static void sample(Db target, Db app, RelationRef r, List<ColumnRef> cols, Map<String, Object> params) {
        Plan plan = Plan.of(r.rowEstimate(), cols.size());
        params.put("schema_name", r.schemaName());
        params.put("relation_name", r.relationName());
        params.put("names", cols.stream().map(ColumnRef::columnName).toArray(String[]::new));
        params.put("kinds", cols.stream().map(ColumnRef::kind).toArray(String[]::new));
        params.put("hints", cols.stream().map(ColumnRef::hint).toArray(String[]::new));
        params.put("method", plan.method().key());
        params.put("percent", plan.percent());
        params.put("seed", plan.method() == SampleMethod.SYSTEM ? SEED : null);
        params.put("row_limit", plan.rowLimit());
        params.put("full", plan.method() == SampleMethod.FULL);
        params.put("row_estimate", r.rowEstimate());
        params.put("column_count", cols.size());
        String error = null;
        long start = System.currentTimeMillis();
        try {
            String sql = PgSampleQueries.profile(r.schemaName(), r.relationName(), cols,
                    plan.method() == SampleMethod.SYSTEM);
            app.batch(FactStore.INSERT_EVIDENCE, target.query(sql, params, Rows.of(Evidence.class)));
        } catch (DataAccessException e) {
            String message = e.getMostSpecificCause().getMessage();
            error = message.length() > MAX_ERROR_LENGTH ? message.substring(0, MAX_ERROR_LENGTH) : message;
            log.warn("Profiling {}.{} failed: {}", r.schemaName(), r.relationName(), error);
        }
        params.put("duration_ms", System.currentTimeMillis() - start);
        params.put("error", error);
        app.update(ProfilingStoreQueries.INSERT_TABLE_SAMPLE, params);
    }

    /**
     * How one relation is sampled. Up to {@code rowLimit} rows (fewer for wide tables): the whole relation when it is
     * estimated to fit ({@code full}); {@code TABLESAMPLE SYSTEM} sized so the expected sample is the limit, which
     * keeps {@code LIMIT} a cap rather than a cut to the first pages ({@code system}); the first rows when the size is
     * unknown ({@code head}).
     */
    record Plan(SampleMethod method, Double percent, int rowLimit) {

        static Plan of(Long rowEstimate, int columns) {
            int limit = Math.max(MIN_ROWS, Math.min(SAMPLE_ROWS, MAX_CELLS / Math.max(1, columns)));
            if (rowEstimate == null) {
                return new Plan(SampleMethod.HEAD, null, limit);
            }
            if (rowEstimate <= limit) {
                return new Plan(SampleMethod.FULL, null, limit);
            }
            return new Plan(SampleMethod.SYSTEM,
                    Math.max(1, Math.round(1_000_000.0 * limit / rowEstimate)) / 10_000.0, limit);
        }
    }

    record RelationRef(String schemaName, String relationName, Long rowEstimate) {
    }

    /** One column to profile: its kind from the type, and the PII hinted by its name, comment or type. */
    record ColumnRef(String schemaName, String relationName, String columnName, String kind, String hint) {

        boolean opaque() {
            return ValueKind.OPAQUE.key().equals(kind);
        }
    }
}
