package com.rmrx.delvequery.metadata.batch;

import static com.rmrx.delvequery.persistence.Databases.APP_SCHEMA;

/** Qualified names of the batch tables and the SQL other packages share with them. */
public final class BatchSql {

    public static final String HARVEST_RUN = APP_SCHEMA + ".harvest_run";
    public static final String BATCH_TABLE = APP_SCHEMA + ".batch_table";

    /**
     * The current generation of {@code :datasource}: its latest {@code done} metadata harvest run (null before the
     * first). Agent runs are counted only within it, so a re-harvest puts every table back to {@code not_run}.
     */
    public static final String CURRENT_GENERATION = "(SELECT max(g.id) FROM " + HARVEST_RUN
                                                    + " g WHERE g.datasource = :datasource AND g.status = 'done')";

    private BatchSql() {
    }
}
