package com.rmrx.delvequery.chat.agent.tool;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ReadOnlySqlTest {

    static final int MAX = 50;

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT count(*) FROM public.orders LIMIT 1",
            "select id, total_cents / 100.0 AS total from public.orders where created_at >= CURRENT_DATE - INTERVAL '6 months' order by id limit 50;",
            "WITH paid AS (SELECT * FROM public.orders WHERE payment_method = 'paypal') SELECT count(*) FROM paid LIMIT 1",
            "SELECT a FROM t1 UNION ALL SELECT b FROM t2 LIMIT 10",
            "(SELECT a FROM t1) UNION (SELECT b FROM t2) LIMIT 10",
            "SELECT a FROM t1 INTERSECT SELECT b FROM t2 FETCH FIRST 5 ROWS ONLY",
            "SELECT o.data->>'k', o.tags ? 'x', o.created_at::date FROM public.orders o LIMIT 5",
            "SELECT id FROM public.orders FETCH FIRST 10 ROWS ONLY",
            "SELECT id FROM public.orders LIMIT 10 OFFSET 20"
    })
    void acceptsReadOnlySelectsWithLimit(String sql) {
        assertThat(ReadOnlySql.problems(sql, MAX)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "INSERT INTO public.orders (id) VALUES (1)",
            "UPDATE public.orders SET total_cents = 0",
            "DELETE FROM public.orders",
            "DROP TABLE public.orders",
            "TRUNCATE public.orders",
            "SET statement_timeout = 0",
            "CREATE TABLE x AS SELECT 1"
    })
    void refusesWhatIsNotASelect(String sql) {
        assertThat(ReadOnlySql.problems(sql, MAX)).singleElement().asString()
                .containsAnyOf("Only a SELECT", "does not parse");
    }

    @Test
    void refusesSeveralStatements() {
        assertThat(ReadOnlySql.problems("SELECT 1 LIMIT 1; DELETE FROM public.orders", MAX)).singleElement()
                .asString().contains("Exactly one statement");
    }

    @Test
    void refusesDataModifyingCte() {
        assertThat(ReadOnlySql.problems(
                "WITH d AS (DELETE FROM public.orders RETURNING id) SELECT count(*) FROM d LIMIT 1", MAX))
                .singleElement().asString().contains("modifies data");
    }

    @Test
    void refusesSelectInto() {
        assertThat(ReadOnlySql.problems("SELECT * INTO copy FROM public.orders LIMIT 1", MAX)).singleElement()
                .asString().contains("SELECT INTO");
    }

    @Test
    void refusesRowLocks() {
        assertThat(ReadOnlySql.problems("SELECT * FROM public.orders LIMIT 1 FOR UPDATE", MAX)).singleElement()
                .asString().contains("Row locks");
    }

    @Test
    void refusesStateChangingFunctions() {
        assertThat(ReadOnlySql.problems("SELECT pg_sleep(10) LIMIT 1", MAX)).singleElement().asString()
                .contains("pg_sleep");
        assertThat(ReadOnlySql.problems("SELECT set_config('x', 'y', false) LIMIT 1", MAX)).singleElement()
                .asString().contains("set_config");
    }

    @Test
    void requiresATopLevelLimitWithinTheMaximum() {
        assertThat(ReadOnlySql.problems("SELECT count(*) FROM public.orders", MAX)).singleElement().asString()
                .contains("Add a top-level LIMIT");
        assertThat(ReadOnlySql.problems("SELECT * FROM (SELECT * FROM public.orders LIMIT 5) x", MAX))
                .singleElement().asString().contains("Add a top-level LIMIT");
        assertThat(ReadOnlySql.problems("SELECT * FROM public.orders LIMIT ALL", MAX)).singleElement().asString()
                .contains("Add a top-level LIMIT");
        assertThat(ReadOnlySql.problems("SELECT * FROM public.orders LIMIT 500", MAX)).singleElement().asString()
                .contains("above the maximum of 50");
    }

    @Test
    void requiresATopLevelLimitOnSetOperations() {
        assertThat(ReadOnlySql.problems("SELECT a FROM t1 UNION ALL SELECT b FROM t2", MAX)).singleElement()
                .asString().contains("Add a top-level LIMIT");
        assertThat(ReadOnlySql.problems("SELECT a FROM t1 UNION ALL (SELECT b FROM t2 LIMIT 10)", MAX))
                .singleElement().asString().contains("Add a top-level LIMIT");
        assertThat(ReadOnlySql.problems("SELECT a FROM t1 UNION SELECT b FROM t2 LIMIT 500", MAX))
                .singleElement().asString().contains("above the maximum of 50");
        assertThat(ReadOnlySql.problems("(SELECT a FROM t1) EXCEPT (SELECT b FROM t2) LIMIT 500", MAX))
                .singleElement().asString().contains("above the maximum of 50");
    }

    @Test
    void reportsParseErrors() {
        assertThat(ReadOnlySql.problems("SELEC id FROM", MAX)).singleElement().asString()
                .contains("does not parse");
    }

    @Test
    void normalizesWhitespaceAndTrailingSemicolons() {
        assertThat(ReadOnlySql.normalize("  SELECT  1\n FROM t\tLIMIT 1 ;; "))
                .isEqualTo("SELECT 1 FROM t LIMIT 1");
    }
}
