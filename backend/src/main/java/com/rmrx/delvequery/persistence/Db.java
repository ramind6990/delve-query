package com.rmrx.delvequery.persistence;

import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SimplePropertySqlParameterSource;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * One database, used the same way for the application database and for target databases.
 * Parameters are named ({@code :name}). Array parameters must be Java arrays (e.g. {@code String[]}),
 * because collections are expanded into IN lists.
 */
public final class Db {

    private final String name;
    private final JdbcClient jdbc;
    private final NamedParameterJdbcTemplate named;
    private final TransactionTemplate tx;

    public Db(String name, DataSource dataSource) {
        this.name = name;
        this.named = new NamedParameterJdbcTemplate(dataSource);
        this.jdbc = JdbcClient.create(named);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    public String name() {
        return name;
    }

    public <T> List<T> query(String sql, Map<String, ?> params, RowMapper<T> mapper) {
        return jdbc.sql(sql).params(params).query(mapper).list();
    }

    /**
     * Runs {@code sql} exactly as given, without named-parameter parsing (so {@code ?}, {@code :} and {@code ::} in
     * it stay untouched), and reads the whole result with {@code extractor}.
     */
    public <T> T queryRaw(String sql, ResultSetExtractor<T> extractor) {
        return named.getJdbcTemplate().query(sql, extractor);
    }

    public int update(String sql, Map<String, ?> params) {
        return jdbc.sql(sql).params(params).update();
    }

    /** Runs an {@code INSERT … RETURNING id} with one row's record components / getters bound by name. */
    public long insertReturningId(String sql, Object row) {
        return jdbc.sql(sql).paramSource(row).query(Long.class).single();
    }

    /** Runs {@code sql} once per row; each row's record components / getters bind by name. */
    public void batch(String sql, List<?> rows) {
        if (rows.isEmpty()) {
            return;
        }
        named.batchUpdate(sql, rows.stream()
                .map(SimplePropertySqlParameterSource::new)
                .toArray(SqlParameterSource[]::new));
    }

    public void inTransaction(Runnable work) {
        tx.executeWithoutResult(status -> work.run());
    }
}
