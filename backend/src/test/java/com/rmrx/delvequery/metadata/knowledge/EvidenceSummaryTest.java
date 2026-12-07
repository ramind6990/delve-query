package com.rmrx.delvequery.metadata.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** One line per evidence type, from results shaped like the harvest stages write them. */
class EvidenceSummaryTest {

    private static String of(String type, String column, String json) {
        return EvidenceSummary.of(type, "orders", column, json.replace('\'', '"'));
    }

    @Test
    void tableStats() {
        assertThat(of("table_stats", null, """
                {'analyzed': true, 'idx_scan': 1000, 'seq_scan': 41, 'n_tup_del': 0, 'n_tup_ins': 200, 'n_tup_upd': 1,
                 'n_live_tup': 1204551, 'total_bytes': 90112}"""))
                .isEqualTo("1,204,551 live rows · 200 inserts, 1 update, 0 deletes · 41 seq scans, 1,000 index scans · 88 kB");
    }

    @Test
    void columnStats() {
        assertThat(of("column_stats", "active", """
                {'mcv': ['t', 'f'], 'mcv_freqs': [0.945, 0.055], 'null_frac': 0, 'n_distinct': 2, 'mcv_withheld': false}"""))
                .isEqualTo("0% null · 2 distinct · top t 95%, f 6%");
        assertThat(of("column_stats", "id", "{'min': 1, 'max': 200, 'null_frac': 0, 'n_distinct': -1, 'mcv': null}"))
                .isEqualTo("0% null · all distinct · range 1 … 200");
        assertThat(of("column_stats", "email", "{'null_frac': 0.25, 'n_distinct': -0.5, 'mcv_withheld': true}"))
                .isEqualTo("25% null · ~50% of rows distinct · common values withheld");
    }

    @Test
    void queryMining() {
        assertThat(of("query_snapshot", null, """
                {'total_calls': 61, 'statements_kept': 7, 'statements_read': 33, 'stats_reset': '2026-12-07 22:31'}"""))
                .isEqualTo("7 of 33 statements kept · 61 calls · since 2026-12-07 22:31");
        assertThat(of("query_table_usage", null, """
                {'calls': 7, 'read_calls': 7, 'statements': 2, 'write_calls': 0, 'calls_by_command': {'select': 7}}"""))
                .isEqualTo("2 statements, 7 calls · 7 read, 0 write · select 7");
        assertThat(of("query_column_usage", "carrier", "{'group_by': {'calls': 6, 'statements': 1}}"))
                .isEqualTo("group by in 1 statement (6 calls)");
        assertThat(of("query_filter", "id", "{'calls': 20, 'predicate': 'is_null', 'statements': 1}"))
                .isEqualTo("is null filter · 1 statement, 20 calls");
        assertThat(of("query_join", null, """
                {'with': {'schema': 'public', 'columns': ['id'], 'relation': 'customers'}, 'calls': 20,
                 'columns': ['customer_id'], 'join_types': {'inner': 1}, 'statements': 1}"""))
                .isEqualTo("orders.customer_id = customers.id · inner · 1 statement, 20 calls");
    }

    @Test
    void profiling() {
        assertThat(of("table_sample", null, "{'method': 'full', 'duration_ms': 77, 'row_estimate': 200, 'rows_sampled': 200}"))
                .isEqualTo("whole table, 200 of ~200 rows · 77 ms");
        assertThat(of("column_profile", "email", """
                {'cell': {'strings': {'formats': {'email': 1.0}}, 'distinct': 200}, 'hint': 'email', 'kind': 'text',
                 'rows': 200, 'non_null': 200, 'values_withheld': true}"""))
                .isEqualTo("text · 200 of 200 non-null · 200 distinct · formats email 100% · hint email · values withheld");
        assertThat(of("column_profile", "id", """
                {'cell': {'distinct': 200}, 'kind': 'number', 'rows': 200, 'non_null': 200, 'examples': [168, 138],
                 'values_withheld': false}"""))
                .isEqualTo("number · 200 of 200 non-null · 200 distinct · e.g. 168, 138");
    }

    @Test
    void catalog() {
        assertThat(of("table_catalog", null, """
                {'keys': [{'kind': 'primary_key', 'columns': ['id']}, {'kind': 'unique', 'columns': ['email']}],
                 'kind': 'table', 'comment': 'People who buy', 'partition_key': null}"""))
                .isEqualTo("table · PK (id) · UNIQUE (email) · “People who buy”");
        assertThat(of("column_catalog", "id", """
                {'enum': null, 'comment': null, 'indexes': [{'name': 'pk'}], 'is_array': false, 'not_null': true,
                 'data_type': 'integer', 'is_identity': true, 'default_expr': null}"""))
                .isEqualTo("integer · not null · identity · 1 index");
        assertThat(of("check_constraint", "quantity", "{'validated': true, 'definition': 'CHECK (quantity > 0)'}"))
                .isEqualTo("CHECK (quantity > 0)");
        assertThat(of("declared_fk", null, """
                {'ref': {'schema': 'public', 'columns': ['id'], 'relation': 'customers'}, 'columns': ['customer_id'],
                 'on_delete': 'cascade'}"""))
                .isEqualTo("orders (customer_id) → customers (id) · on delete cascade");
    }

    @Test
    void agentAndHuman() {
        assertThat(of("llm_judgment", null, """
                {'item': {'table_type': 'current_state', 'description': 'One row per order.'}, 'run_id': 1}"""))
                .isEqualTo("agent run 1 · current state · One row per order.");
        assertThat(of("human_statement", "src", """
                {'question_id': 'q1', 'question': 'What is src?', 'answer': {'choice': 'External code'}}"""))
                .isEqualTo("q1: What is src? → External code");
    }

    @Test
    void unknownTypeFallsBackToScalars() {
        assertThat(of("inclusion", "x", "{'share': 0.98, 'rows': 10, 'nested': {'a': 1}, 'none': null}"))
                .isEqualTo("share=0.98 · rows=10");
        assertThat(of("brand_new", null, "{'a': 'b'}")).isEqualTo("a=b");
        assertThat(of("table_stats", null, "not json")).isEqualTo("not json");
    }
}
