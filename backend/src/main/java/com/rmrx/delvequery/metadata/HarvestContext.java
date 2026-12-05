package com.rmrx.delvequery.metadata;

import java.util.List;

import com.rmrx.delvequery.persistence.Db;

/**
 * What a stage needs for one harvest run.
 *
 * @param datasource name written to every {@code datasource} column
 * @param schemas    schemas to collect; empty = all non-system schemas
 * @param target     database being harvested (read-only)
 * @param app        our database (schema {@code delveq})
 */
public record HarvestContext(String datasource, List<String> schemas, Db target, Db app) {
}
