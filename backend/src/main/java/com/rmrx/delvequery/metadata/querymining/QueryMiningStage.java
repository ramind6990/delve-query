package com.rmrx.delvequery.metadata.querymining;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.HarvestContext;
import com.rmrx.delvequery.metadata.HarvestStage;
import com.rmrx.delvequery.metadata.knowledge.FactStore;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Keyed;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Stage;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.StatementOrigin;
import com.rmrx.delvequery.metadata.querymining.SqlExtractor.Extraction;
import com.rmrx.delvequery.metadata.querymining.SqlExtractor.Reference;
import com.rmrx.delvequery.persistence.Db;
import com.rmrx.delvequery.persistence.Rows;
import net.sf.jsqlparser.JSQLParserException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Stage 3: mines view definitions and the most called statements of {@code pg_stat_statements}. Each statement is
 * parsed in Java ({@link SqlExtractor}) and stored with its references; evidence and facts are then derived in SQL.
 * Replaces the stage's rows in one transaction. Prerequisites (pg_stat_statements loaded and readable) are checked
 * before the harvest starts.
 */
@Component
@Order(3)
public class QueryMiningStage implements HarvestStage {

    private static final Logger log = LoggerFactory.getLogger(QueryMiningStage.class);

    /** Most called statements read; the rest of {@code pg_stat_statements} is ignored. */
    static final int MAX_STATEMENTS = 5000;

    /** Statements per round trip to the target. */
    static final int CHUNK_SIZE = 200;

    /** Longer statement texts are skipped (generated SQL, huge IN lists). */
    static final int MAX_QUERY_LENGTH = 64 * 1024;

    /** A filter is "usual" from this share of the relation's filterable statements or calls. */
    static final double USUAL_FILTER_MIN_SHARE = 0.05;

    /** Fewer filterable statements than this lower the confidence of {@code usual_filters}. */
    static final int FEW_STATEMENTS = 3;

    private static final int MAX_ERROR_LENGTH = 500;

    /** What happened to one statement read from the target; counted into {@code query_snapshot}. */
    enum Outcome { STORED, NO_REFERENCE, PARSE_FAILED, UTILITY, TOO_LONG }

    @Override
    public Stage stage() {
        return Stage.QUERY_MINING;
    }

    @Override
    public void run(HarvestContext ctx) {
        Db app = ctx.app();
        Db target = ctx.target();
        Map<String, Object> params = new HashMap<>(Vocabulary.PARAMS);
        params.put("datasource", ctx.datasource());
        params.put("stage", stage().key());
        params.put("maxStatements", MAX_STATEMENTS);
        params.put("min_share", USUAL_FILTER_MIN_SHARE);
        params.put("few_statements", FEW_STATEMENTS);
        String pgss = target.query(PgStatementsQueries.EXTENSION_SCHEMA, params, (rs, n) -> rs.getString(1)).getFirst();
        app.inTransaction(() -> {
            app.update(FactStore.DELETE_STAGE, params);
            app.update(QueryMiningStoreQueries.DELETE_STATEMENTS, params);
            SqlExtractor extractor = new SqlExtractor(new CatalogIndex(
                    app.query(QueryMiningStoreQueries.CATALOG_COLUMNS, params, Rows.of(CatalogIndex.Entry.class))));
            for (View v : app.query(QueryMiningStoreQueries.VIEWS, params, Rows.of(View.class))) {
                store(app, extractor, new StatementRow(ctx.datasource(), StatementOrigin.VIEW.key(), null,
                        v.schemaName(), v.relationName(), v.viewDefinition(), null, null, null, null, null));
            }
            Map<Outcome, Integer> outcomes = history(target, app, extractor, pgss, params);
            Info info = target.query(PgStatementsQueries.INFO.formatted(pgss), params, Rows.of(Info.class)).getFirst();
            params.put("serverVersion", info.serverVersion());
            params.put("statsReset", info.statsReset());
            params.put("dealloc", info.dealloc());
            params.put("statementsRead", outcomes.values().stream().mapToInt(Integer::intValue).sum());
            params.put("utility", outcomes.get(Outcome.UTILITY));
            params.put("tooLong", outcomes.get(Outcome.TOO_LONG));
            params.put("noReference", outcomes.get(Outcome.NO_REFERENCE));
            params.put("parseFailed", outcomes.get(Outcome.PARSE_FAILED));
            app.update(QueryMiningStoreQueries.INSERT_SNAPSHOT, params);
            QueryMiningStoreQueries.DERIVE_EVIDENCE.forEach(sql -> app.update(sql, params));
            QueryMiningStoreQueries.DERIVE_FACTS.forEach(sql -> app.update(sql, params));
            log.info("Query mining on '{}': {}", ctx.datasource(), outcomes);
        });
    }

    /** Reads the most called statements in chunks and stores each one that touches a collected relation. */
    private Map<Outcome, Integer> history(Db target, Db app, SqlExtractor extractor, String pgss,
                                          Map<String, Object> params) {
        Map<Outcome, Integer> outcomes = new EnumMap<>(Outcome.class);
        for (Outcome o : Outcome.values()) {
            outcomes.put(o, 0);
        }
        List<Long> ids = target.query(PgStatementsQueries.TOP_QUERYIDS.formatted(pgss), params,
                (rs, n) -> rs.getLong(1));
        for (int i = 0; i < ids.size(); i += CHUNK_SIZE) {
            params.put("queryids", ids.subList(i, Math.min(i + CHUNK_SIZE, ids.size())).toArray(Long[]::new));
            for (PgStatement s : target.query(PgStatementsQueries.STATEMENTS.formatted(pgss), params,
                    Rows.of(PgStatement.class))) {
                Outcome outcome;
                if (s.query().length() > MAX_QUERY_LENGTH) {
                    outcome = Outcome.TOO_LONG;
                } else if (!SqlExtractor.isQuery(s.query())) {
                    outcome = Outcome.UTILITY;
                } else {
                    outcome = store(app, extractor, new StatementRow(params.get("datasource").toString(),
                            StatementOrigin.HISTORY.key(), s.queryid(), null, null, s.query(), null,
                            s.calls(), s.totalExecMs(), s.rows(), null));
                }
                outcomes.merge(outcome, 1, Integer::sum);
            }
        }
        params.remove("queryids");
        return outcomes;
    }

    /**
     * Parses and stores one statement with its references. Not stored when it parses but touches no collected
     * relation; stored with its error when it does not parse.
     */
    private static Outcome store(Db app, SqlExtractor extractor, StatementRow row) {
        Extraction extraction = null;
        String error = null;
        try {
            extraction = extractor.extract(row.query());
        } catch (JSQLParserException | RuntimeException | StackOverflowError e) {
            error = message(e);
        }
        if (extraction != null && extraction.references().isEmpty()) {
            return Outcome.NO_REFERENCE;
        }
        String command = extraction == null ? null : extraction.command().key();
        long id = app.insertReturningId(QueryMiningStoreQueries.INSERT_STATEMENT, row.parsed(command, error));
        if (extraction != null) {
            app.batch(QueryMiningStoreQueries.INSERT_REFERENCE, extraction.references().stream()
                    .map(r -> ReferenceRow.of(id, row.datasource(), r)).toList());
        }
        return error == null ? Outcome.STORED : Outcome.PARSE_FAILED;
    }

    private static String message(Throwable e) {
        Throwable cause = e.getCause() != null && e.getMessage() == null ? e.getCause() : e;
        String text = String.valueOf(cause.getMessage()).strip().lines().findFirst().orElse(cause.toString());
        text = cause.getClass().getSimpleName() + ": " + text;
        return text.length() > MAX_ERROR_LENGTH ? text.substring(0, MAX_ERROR_LENGTH) : text;
    }

    private static String key(Keyed value) {
        return value == null ? null : value.key();
    }

    record View(String schemaName, String relationName, String viewDefinition) {
    }

    record Info(String serverVersion, String statsReset, Long dealloc) {
    }

    record PgStatement(long queryid, String query, long calls, double totalExecMs, long rows) {
    }

    /** A {@code query_statement} row. */
    record StatementRow(String datasource, String origin, Long queryid, String schemaName, String relationName,
                        String query, String command, Long calls, Double totalExecMs, Long rows, String parseError) {

        StatementRow parsed(String command, String parseError) {
            return new StatementRow(datasource, origin, queryid, schemaName, relationName, query, command,
                    calls, totalExecMs, rows, parseError);
        }
    }

    /** A {@code query_reference} row. */
    record ReferenceRow(long statementId, String datasource, String schemaName, String relationName,
                        String columnName, String clause, String access, String predicate, Boolean topLevel,
                        String joinType, Integer joinGroup, String otherSchemaName, String otherRelationName,
                        String otherColumnName) {

        static ReferenceRow of(long statementId, String datasource, Reference r) {
            return new ReferenceRow(statementId, datasource, r.schemaName(), r.relationName(), r.columnName(),
                    key(r.clause()), key(r.access()), key(r.predicate()), r.topLevel(), key(r.joinType()),
                    r.joinGroup(), r.otherSchemaName(), r.otherRelationName(), r.otherColumnName());
        }
    }
}
