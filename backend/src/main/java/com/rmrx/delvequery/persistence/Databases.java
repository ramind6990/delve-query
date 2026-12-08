package com.rmrx.delvequery.persistence;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.sql.DataSource;

import com.rmrx.delvequery.config.DelveqProperties;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/**
 * Entry point to every database: {@link #app()} is our own (schema {@code delveq}),
 * {@link #target(String)} / {@link #active()} are the databases declared under {@code delveq.datasources}.
 * Target pools are read-only, small, time-limited, built on first use and closed on shutdown.
 */
@Component
public class Databases implements DisposableBean {

    /** Schema holding all our tables in the application database. */
    public static final String APP_SCHEMA = "delveq";

    /**
     * Leading comment of every query we run on a target's own tables (profiling samples). {@code pg_stat_statements}
     * keeps it, so query mining can leave the harvest's own statements out of the observed workload.
     */
    public static final String HARVEST_TAG = "/* delveq harvest */";

    /**
     * Leading comment of the chat agent's own SQL on a target. Query mining leaves it out too, so the agent never
     * learns from its own queries.
     */
    public static final String CHAT_TAG = "/* delveq chat */";

    private final DelveqProperties props;
    private final Db app;
    private final Map<String, Db> targets = new ConcurrentHashMap<>();
    private final Map<String, HikariDataSource> pools = new ConcurrentHashMap<>();

    public Databases(DataSource appDataSource, DelveqProperties props) {
        this.props = props;
        this.app = new Db(APP_SCHEMA, appDataSource);
        config(props.activeDatasource());
    }

    public Db app() {
        return app;
    }

    public Db active() {
        return target(props.activeDatasource());
    }

    public Db target(String name) {
        return targets.computeIfAbsent(name, this::open);
    }

    public DelveqProperties.Target config(String name) {
        DelveqProperties.Target target = props.datasources().get(name);
        if (target == null) {
            throw new IllegalStateException("Datasource '" + name + "' is not declared under delveq.datasources");
        }
        return target;
    }

    public String activeName() {
        return props.activeDatasource();
    }

    private Db open(String name) {
        DelveqProperties.Target target = config(name);
        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName("target-" + name);
        cfg.setJdbcUrl(target.url());
        cfg.setUsername(target.username());
        cfg.setPassword(target.password());
        cfg.setReadOnly(true);
        cfg.setMaximumPoolSize(2);
        // jit off: our queries are short, and compiling a large profiling query costs seconds per relation.
        // work_mem: profiling groups ~100k JSON values per relation; the 4MB default spills them to disk.
        cfg.setConnectionInitSql("SET default_transaction_read_only = on; SET datestyle = ISO; SET timezone = 'UTC'; "
                + "SET jit = off; SET work_mem = '64MB'; "
                + "SET statement_timeout = " + props.statementTimeout().toMillis() + "; "
                + "SET lock_timeout = " + props.lockTimeout().toMillis());
        HikariDataSource pool = new HikariDataSource(cfg);
        pools.put(name, pool);
        return new Db(name, pool);
    }

    @Override
    public void destroy() {
        pools.values().forEach(HikariDataSource::close);
    }
}
