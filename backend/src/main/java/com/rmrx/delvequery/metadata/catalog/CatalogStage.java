package com.rmrx.delvequery.metadata.catalog;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.HarvestContext;
import com.rmrx.delvequery.metadata.HarvestStage;
import com.rmrx.delvequery.metadata.catalog.CatalogSnapshot.Column;
import com.rmrx.delvequery.metadata.catalog.CatalogSnapshot.Constraint;
import com.rmrx.delvequery.metadata.catalog.CatalogSnapshot.EnumType;
import com.rmrx.delvequery.metadata.catalog.CatalogSnapshot.Index;
import com.rmrx.delvequery.metadata.catalog.CatalogSnapshot.Relation;
import com.rmrx.delvequery.metadata.catalog.CatalogSnapshot.Schema;
import com.rmrx.delvequery.metadata.knowledge.FactStore;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.EvidenceType;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Stage;
import com.rmrx.delvequery.persistence.Db;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Stage 1: reads the target's structure and replaces the datasource's {@code catalog_*} rows.
 * Stage 1b, in the same transaction: writes catalog evidence and derives catalog facts from the stored rows
 * ({@link CatalogKnowledgeQueries}).
 */
@Component
@Order(1)
public class CatalogStage implements HarvestStage {

    @Override
    public Stage stage() {
        return Stage.CATALOG;
    }

    @Override
    public void run(HarvestContext ctx) {
        write(ctx.app(), ctx.datasource(), read(ctx));
    }

    CatalogSnapshot read(HarvestContext ctx) {
        Map<String, Object> params = Map.of(
                "datasource", ctx.datasource(),
                "schemas", ctx.schemas().toArray(String[]::new));
        Db target = ctx.target();
        return new CatalogSnapshot(
                target.query(PgCatalogQueries.SCHEMAS, params, Rows.of(Schema.class)),
                target.query(PgCatalogQueries.ENUMS, params, Rows.of(EnumType.class)),
                target.query(PgCatalogQueries.RELATIONS, params, Rows.of(Relation.class)),
                target.query(PgCatalogQueries.COLUMNS, params, Rows.of(Column.class)),
                target.query(PgCatalogQueries.CONSTRAINTS, params, Rows.of(Constraint.class)),
                target.query(PgCatalogQueries.INDEXES, params, Rows.of(Index.class)));
    }

    /**
     * One transaction: delete the datasource's rows (evidence and facts of every stage go by cascade), insert
     * parents before children, then write catalog evidence and derive catalog facts.
     */
    void write(Db app, String datasource, CatalogSnapshot s) {
        Map<String, Object> params = new HashMap<>(Vocabulary.PARAMS);
        params.put("datasource", datasource);
        params.put("stage", stage().key());
        app.inTransaction(() -> {
            app.update(FactStore.DELETE_STAGE, params);
            app.update(CatalogStoreQueries.DELETE_DATASOURCE, params);
            app.batch(CatalogStoreQueries.INSERT_SCHEMA, s.schemas());
            app.batch(CatalogStoreQueries.INSERT_ENUM, s.enums());
            app.batch(CatalogStoreQueries.INSERT_RELATION, s.relations());
            app.batch(CatalogStoreQueries.INSERT_COLUMN, s.columns());
            app.batch(CatalogStoreQueries.INSERT_CONSTRAINT, s.constraints());
            app.batch(CatalogStoreQueries.INSERT_INDEX, s.indexes());
            CatalogKnowledgeQueries.INSERT_EVIDENCE.forEach(sql -> app.update(sql, params));
            app.batch(CatalogKnowledgeQueries.INSERT_CHECK_EVIDENCE, checkRows(s.constraints()));
            CatalogKnowledgeQueries.DERIVE_FACTS.forEach(sql -> app.update(sql, params));
        });
    }

    /** One row per CHECK, with its value list parsed when it references exactly one column. */
    private List<CheckRow> checkRows(List<Constraint> constraints) {
        EvidenceType type = EvidenceType.CHECK_CONSTRAINT;
        return constraints.stream()
                .filter(c -> "check".equals(c.type()))
                .map(c -> new CheckRow(c.datasource(), stage().key(), type.key(), type.source().key(),
                        c.schemaName(), c.relationName(), c.constraintName(),
                        c.columns().length == 1 ? CheckValues.parse(c.definition(), c.columns()[0]) : null))
                .toList();
    }

    /** Binds {@link CatalogKnowledgeQueries#INSERT_CHECK_EVIDENCE}; {@code values} null when not a value list. */
    record CheckRow(String datasource, String stage, String type, String source, String schemaName,
                    String relationName, String constraintName, String[] values) {
    }
}
