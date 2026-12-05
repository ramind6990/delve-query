package com.rmrx.delvequery.metadata.catalog;

import java.util.Map;

import com.rmrx.delvequery.metadata.HarvestContext;
import com.rmrx.delvequery.metadata.HarvestStage;
import com.rmrx.delvequery.metadata.catalog.CatalogSnapshot.Column;
import com.rmrx.delvequery.metadata.catalog.CatalogSnapshot.Constraint;
import com.rmrx.delvequery.metadata.catalog.CatalogSnapshot.EnumType;
import com.rmrx.delvequery.metadata.catalog.CatalogSnapshot.Index;
import com.rmrx.delvequery.metadata.catalog.CatalogSnapshot.Relation;
import com.rmrx.delvequery.metadata.catalog.CatalogSnapshot.Schema;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Stage;
import com.rmrx.delvequery.persistence.Db;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Stage 1: reads the target's structure and replaces the datasource's {@code catalog_*} rows. */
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

    /** One transaction: delete the datasource's rows, then insert parents before children. */
    void write(Db app, String datasource, CatalogSnapshot s) {
        app.inTransaction(() -> {
            app.update(CatalogStoreQueries.DELETE_DATASOURCE, Map.of("datasource", datasource));
            app.batch(CatalogStoreQueries.INSERT_SCHEMA, s.schemas());
            app.batch(CatalogStoreQueries.INSERT_ENUM, s.enums());
            app.batch(CatalogStoreQueries.INSERT_RELATION, s.relations());
            app.batch(CatalogStoreQueries.INSERT_COLUMN, s.columns());
            app.batch(CatalogStoreQueries.INSERT_CONSTRAINT, s.constraints());
            app.batch(CatalogStoreQueries.INSERT_INDEX, s.indexes());
        });
    }
}
