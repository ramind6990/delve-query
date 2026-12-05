package com.rmrx.delvequery.metadata.catalog;

import static com.rmrx.delvequery.persistence.Databases.APP_SCHEMA;

/** Qualified names of the Stage 1 tables in our database. */
public final class CatalogTables {

    public static final String SCHEMA = APP_SCHEMA + ".catalog_schema";
    public static final String ENUM = APP_SCHEMA + ".catalog_enum";
    public static final String RELATION = APP_SCHEMA + ".catalog_relation";
    public static final String COLUMN = APP_SCHEMA + ".catalog_column";
    public static final String CONSTRAINT = APP_SCHEMA + ".catalog_constraint";
    public static final String INDEX = APP_SCHEMA + ".catalog_index";

    private CatalogTables() {
    }
}
