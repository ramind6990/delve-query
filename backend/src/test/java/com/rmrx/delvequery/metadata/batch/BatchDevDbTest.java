package com.rmrx.delvequery.metadata.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.rmrx.delvequery.metadata.agent.ScriptedLlm;
import com.rmrx.delvequery.metadata.batch.BatchTables.BatchTable;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunMode;
import com.rmrx.delvequery.metadata.question.TableStates;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Db;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * The batch flow against the dev databases (app :5440, target :5441), with a scripted model. It does not run the
 * metadata harvest (that would wipe the dev agent data): it opens a done {@code harvest_run} as a new generation and
 * rebuilds {@code batch_table} for it, then removes both (and its agent runs) afterwards and rebuilds the rows of the
 * real generation from its runs. Skipped when the dev
 * databases are not running.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "delveq.agent.llm-retry.initial-backoff=1ms", "delveq.agent.llm-retry.max-backoff=2ms"})
@EnabledIf("devDatabasesUp")
class BatchDevDbTest {

    static boolean devDatabasesUp() {
        try (Connection a = DriverManager.getConnection("jdbc:postgresql://localhost:5440/delveq", "delveq", "delveq");
             Connection t = DriverManager.getConnection("jdbc:postgresql://localhost:5441/delveq-ds", "delveq-ds",
                     "delveq-ds")) {
            return a.isValid(2) && t.isValid(2);
        } catch (Exception e) {
            return false;
        }
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        ScriptedLlm scriptedLlm() {
            return new ScriptedLlm();
        }
    }

    @Autowired ScriptedLlm llm;
    @Autowired Databases databases;
    @Autowired HarvestRunStore harvests;
    @Autowired BatchTables tables;
    @Autowired AgentRunner runner;
    @Autowired BatchLock lock;
    @Autowired BatchOverview overview;
    @Autowired TableStates states;
    @Autowired StartupRecovery recovery;

    private String ds;
    private long generation;

    @BeforeEach
    void setUp() {
        llm.reset();
        ds = databases.activeName();
        generation = harvests.open(ds);
        harvests.finish(generation, com.rmrx.delvequery.metadata.knowledge.Vocabulary.HarvestStatus.DONE, null);
        tables.rebuild(ds, generation);
    }

    @AfterEach
    void cleanup() {
        Db app = databases.app();
        Map<String, Object> p = Map.of("g", generation);
        app.update("DELETE FROM delveq.escalated_question WHERE raised_by IN "
                   + "(SELECT id FROM delveq.agent_run WHERE harvest_run_id = :g)", p);
        app.update("DELETE FROM delveq.agent_run WHERE harvest_run_id = :g", p);
        app.update("DELETE FROM delveq.harvest_run WHERE id = :g", p);
        // the rebuild replaced the rows of the real generation: put them back as its runs say
        Long real = harvests.generation(ds);
        if (real != null) {
            tables.rebuild(ds, real);
            tables.list(ds, null).forEach(t -> tables.refresh(ds, t.schemaName(), t.relationName()));
        }
    }

    @Test
    void rebuildListsEveryRelationParentsFirst() {
        List<BatchTable> all = tables.list(ds, null);
        long relations = count("SELECT count(*) FROM delveq.catalog_relation WHERE datasource = '" + ds + "'");
        assertThat(all).hasSize((int) relations).allMatch(t -> t.status().equals("not_run"));
        BatchTable items = level(all, "order_items");
        assertThat(level(all, "orders").level()).isLessThan(items.level());
        assertThat(tables.list(ds, BatchTables.Step.RESOLUTION)).isEmpty();
        assertThat(overview.get().labeling().status()).isEqualTo("todo");
        assertThat(overview.get().resolution().status()).isEqualTo("locked");
    }

    @Test
    void runStartsInTheBackgroundHoldsTheLockAndRefreshesTheTable() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        llm.then(m -> {
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalArgumentException("401 invalid api key");
        });

        long runId = runner.start("public", "cat_heads", RunMode.HARVEST);

        assertThat(tables.get(ds, "public", "cat_heads").orElseThrow().status()).isEqualTo("running");
        assertThat(lock.current()).get().extracting(BatchLock.Busy::runId).isEqualTo(runId);
        assertThat(overview.get().labeling().status()).isEqualTo("running");
        assertThatThrownBy(() -> runner.start("public", "orders", RunMode.HARVEST))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Busy");

        release.countDown();
        waitUntil(() -> lock.current().isEmpty());

        BatchTable row = tables.get(ds, "public", "cat_heads").orElseThrow();
        assertThat(row.status()).isEqualTo("failed");
        assertThat(row.lastRunId()).isEqualTo(runId);
        assertThat(row.status()).isEqualTo(states.of(ds, "public", "cat_heads").status().key());
        assertThat(scalar("SELECT result::text FROM delveq.agent_run WHERE id = " + runId)).contains("\"factsWritten\": 0");
        assertThat(count("SELECT harvest_run_id FROM delveq.agent_run WHERE id = " + runId)).isEqualTo(generation);
    }

    @Test
    void resolveOfATableNotReadyIsRefusedBeforeAnyRun() {
        long before = count("SELECT count(*) FROM delveq.agent_run");
        assertThatThrownBy(() -> runner.start("public", "cat_heads", RunMode.RESOLVE))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("not ready");
        assertThat(count("SELECT count(*) FROM delveq.agent_run")).isEqualTo(before);
        assertThat(lock.current()).isEmpty();
    }

    @Test
    void runsLeftRunningAreFailedAtStartup() {
        long runId = count("""
                INSERT INTO delveq.agent_run (datasource, schema_name, relation_name, mode, status, harvest_run_id)
                VALUES ('%s', 'public', 'cat_heads', 'harvest', 'running', %d) RETURNING id""".formatted(ds, generation));
        tables.refresh(ds, "public", "cat_heads");
        assertThat(tables.get(ds, "public", "cat_heads").orElseThrow().status()).isEqualTo("running");

        recovery.recover();

        assertThat(scalar("SELECT status FROM delveq.agent_run WHERE id = " + runId)).isEqualTo("failed");
        assertThat(tables.get(ds, "public", "cat_heads").orElseThrow().status()).isEqualTo("failed");
    }

    private static BatchTable level(List<BatchTable> all, String relation) {
        return all.stream().filter(t -> t.relationName().equals(relation)).findFirst().orElseThrow();
    }

    private void waitUntil(java.util.function.BooleanSupplier done) throws InterruptedException {
        long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!done.getAsBoolean()) {
            assertThat(System.nanoTime()).as("timed out").isLessThan(end);
            Thread.sleep(50);
        }
    }

    private String scalar(String sql) {
        return databases.app().query(sql, Map.of(), (rs, n) -> rs.getString(1)).getFirst();
    }

    private long count(String sql) {
        return databases.app().query(sql, Map.of(), (rs, n) -> rs.getLong(1)).getFirst();
    }
}
