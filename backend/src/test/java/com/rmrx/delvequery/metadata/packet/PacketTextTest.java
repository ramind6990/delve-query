package com.rmrx.delvequery.metadata.packet;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Text form of hand-written packets shaped like {@link PacketBuilder}'s output. */
class PacketTextTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static JsonNode parse(String json) {
        return JSON.readTree(json.replace('\'', '"'));
    }

    /** A queried table with a key, an outgoing edge, one query join, an index and a multi-column check. */
    private static final String ORDERS = """
            {'header': {'type': 'harvest', 'schema': 'public', 'relation': 'orders', 'columns': 3, 'wide': false},
             'table': {'kind': 'table', 'schema': 'public', 'relation': 'orders',
               'facts': {
                 'comment': {'id': 'f1', 'value': 'One checkout'},
                 'table_keys': {'id': 'f2', 'value': {'keys': [{'kind': 'primary_key', 'name': 'orders_pkey',
                     'origin': 'constraint', 'columns': ['id'], 'predicate': null}]}},
                 'row_count': {'id': 'f3', 'value': 30000, 'confidence': 0.8},
                 'write_pattern': {'id': 'f4', 'value': 'updated', 'confidence': 0.8},
                 'query_activity': {'id': 'f5', 'value': {'calls': 61, 'call_share': 0.251, 'read_calls': 61,
                     'statements': 6, 'write_calls': 0}, 'confidence': 0.9},
                 'usual_filters': {'id': 'f6', 'value': {'calls': 61, 'statements': 6, 'filters': [
                     {'column': 'status', 'predicate': 'eq', 'share_statements': 0.1667, 'share_calls': 0.4918}]},
                     'confidence': 0.8},
                 'future_fact': {'id': 'f7', 'value': {'a': 1}}},
               'indexes': [{'name': 'orders_pkey', 'method': 'btree', 'unique': true, 'columns': ['id']},
                           {'name': 'orders_open_idx', 'method': 'btree', 'unique': false, 'columns': ['placed_at'],
                            'predicate': 'status = \\u0027paid\\u0027::order_status'}],
               'checks': [{'id': 'e1', 'constraint': 'orders_shipped', 'validated': true,
                           'definition': 'CHECK (shipped_at IS NULL OR shipped_at >= placed_at)'}],
               'sample': {'id': 'e2', 'method': 'system', 'row_estimate': 30000, 'rows_sampled': 10000}},
             'relationships': {
               'outgoing': [{'id': 'g1', 'kind': 'declared', 'columns': ['customer_id'], 'status': 'active',
                   'confidence': 1, 'cardinality': 'many_to_one',
                   'parent': {'schema': 'public', 'relation': 'customers', 'columns': ['id']}}],
               'query_joins': [{'id': 'e3', 'calls': 53, 'statements': 5, 'columns': ['customer_id'],
                   'join_types': {'inner': 2, 'left': 1},
                   'other': {'schema': 'public', 'relation': 'customers', 'columns': ['id']}}]},
             'columns': [
               {'name': 'id', 'position': 1, 'id': 'e10', 'type': 'bigint', 'not_null': true, 'identity': true,
                'indexes': [{'name': 'orders_pkey', 'position': 1, 'unique': true, 'partial': false, 'method': 'btree'}],
                'facts': {'key_membership': {'id': 'f10', 'value': {'keys': [{'kind': 'primary_key',
                    'name': 'orders_pkey', 'origin': 'constraint', 'columns': ['id'], 'predicate': null,
                    'position': 1}]}}}},
               {'name': 'status', 'position': 2, 'id': 'e11', 'type': 'order_status', 'enum': 'order_status',
                'not_null': true, 'default': '\\u0027pending\\u0027::order_status',
                'facts': {
                  'allowed_values': {'id': 'f20', 'value': {'values': ['pending', 'paid'], 'source': 'enum',
                      'complete': true}},
                  'common_values': {'id': 'f21', 'value': {'values': [['paid', 0.6], ['pending', 0.4]],
                      'complete': true}, 'confidence': 0.9},
                  'null_fraction': {'id': 'f22', 'value': 0, 'confidence': 0.9},
                  'cardinality_class': {'id': 'f23', 'value': 'low', 'confidence': 0.8},
                  'column_usage': {'id': 'f24', 'value': {'filter': {'statements': 2, 'calls': 38},
                      'join': {'statements': 0, 'calls': 0}, 'group_by': {'statements': 1, 'calls': 5},
                      'order_by': {'statements': 0, 'calls': 0}, 'filter_share': 0.3333}, 'confidence': 0.9},
                  'pii': {'id': 'f25', 'value': {'pii': false, 'kinds': []}, 'confidence': 0.7},
                  'exposure': {'id': 'f26', 'value': 'values', 'confidence': 0.7}}},
               {'name': 'contact', 'position': 3, 'id': 'e12', 'type': 'text',
                'facts': {
                  'pii': {'id': 'f30', 'value': {'pii': true, 'kinds': ['email']}, 'confidence': 0.9},
                  'exposure': {'id': 'f31', 'value': 'shape_only', 'confidence': 0.9},
                  'value_formats': {'id': 'f32', 'value': {'formats': [{'format': 'email', 'share': 1.0}]}}}}]}
            """;

    @Test
    void tableSection() {
        String text = PacketText.render(parse(ORDERS));
        assertThat(text).contains(
                "# TABLE public.orders (table · 3 columns)\n",
                "comment: One checkout [f1]\n",
                "keys: PK (id) [f2]\n",
                "rows: ~30000 (0.8) [f3] · writes: updated (0.8) [f4]\n",
                "activity: 6 statements, 61 calls (25% of all calls), read only (0.9) [f5]\n",
                "usual filters (share of statements / calls): status eq 17% / 49% (0.8) [f6]\n",
                "future fact: {\"a\":1} [f7]\n",
                "index orders_open_idx btree (placed_at) WHERE status = 'paid'::order_status\n",
                "check orders_shipped: shipped_at IS NULL OR shipped_at >= placed_at [e1]\n",
                "sample: system, 10000 of ~30000 rows [e2]\n");
        assertThat(text).doesNotContain("index orders_pkey");
    }

    @Test
    void relationshipsWithNoneLines() {
        String text = PacketText.render(parse(ORDERS));
        assertThat(text).contains(
                "out: customer_id -> public.customers id, N:1, declared [g1]\n",
                "in: none declared\n",
                "query join: customer_id = public.customers id: 5 statements, 53 calls; inner 2, left 1 [e3]\n");
        assertThat(text).doesNotContain("view join", "read by views", "out: none");
    }

    @Test
    void columnBlocks() {
        String text = PacketText.render(parse(ORDERS));
        assertThat(text).contains(
                "## id: bigint, not null, identity [e10]\nkey: PK [f10]\nusage: none\n",
                "## status: order_status (enum), not null, default 'pending'::order_status [e11]\n",
                "allowed: pending, paid (enum) [f20]\n",
                "values: paid 60%, pending 40% (complete) (0.9) [f21]\n",
                "stats: nulls 0%, low cardinality (0.8–0.9) [f22 f23]\n",
                "usage: filter 2 st / 38 calls (33% of statements), group by 1 st / 5 calls (0.9) [f24]\n",
                "privacy: no PII, exposure values (0.7) [f25 f26]\n",
                "## contact: text [e12]\nvalues: hidden (exposure shape_only)\n",
                "formats: email 100% [f32]\n",
                "privacy: PII email, exposure shape_only (0.9) [f30 f31]\n");
        // empty parts produce no line: id has no indexes line (its only index is the key), no comment, no checks
        assertThat(text).doesNotContain("indexes: orders_pkey", "links:\n");
    }

    @Test
    void emptyTableSaysNone() {
        String text = PacketText.render(parse("""
                {'header': {'schema': 's', 'relation': 'log', 'columns': 1, 'wide': false},
                 'table': {'kind': 'table', 'facts': {'table_keys': {'id': 'f1', 'value': {'keys': []}}}},
                 'relationships': {},
                 'columns': [{'name': 'msg', 'position': 1, 'id': 'e1', 'type': 'text', 'facts': {}}]}
                """));
        assertThat(text).isEqualTo("""
                # TABLE s.log (table · 1 columns)
                keys: none [f1]
                activity: not seen in queries

                # RELATIONSHIPS
                out: none declared
                in: none declared
                query joins: none observed

                # COLUMNS
                ## msg: text [e1]
                """);
    }

    @Test
    void queriedButNeverFiltered() {
        String text = PacketText.render(parse("""
                {'header': {'schema': 's', 'relation': 't', 'columns': 0, 'wide': false},
                 'table': {'kind': 'table', 'facts': {
                   'query_activity': {'id': 'f1', 'value': {'calls': 3, 'call_share': 0.01, 'read_calls': 0,
                       'statements': 1, 'write_calls': 3}},
                   'usual_filters': {'id': 'f2', 'value': {'calls': 3, 'statements': 1, 'filters': []}}}},
                 'relationships': {}, 'columns': []}
                """));
        assertThat(text).contains("activity: 1 statement, 3 calls (1% of all calls), write only [f1]\n",
                "usual filters: none (queried, never filtered) [f2]\n");
    }

    @Test
    void wideTableCompactLines() {
        String text = PacketText.render(parse("""
                {'header': {'schema': 's', 'relation': 'w', 'columns': 2, 'wide': true},
                 'table': {'kind': 'table', 'facts': {}}, 'relationships': {},
                 'columns': [
                   {'name': 'id', 'position': 1, 'type': 'integer', 'not_null': true, 'key': ['primary_key'],
                    'cardinality': 'unique', 'null_fraction': 0, 'exposure': 'examples', 'edges': ['g4']},
                   {'name': 'mail', 'position': 2, 'type': 'text', 'pii': ['email'], 'format': 'email',
                    'exposure': 'shape_only'}]}
                """));
        assertThat(text).contains("(table · 2 columns · wide: compact columns, full block on request)",
                "- id: integer, not null, PK, unique cardinality, nulls 0%, exposure examples, links g4\n",
                "- mail: text, format email, PII email, exposure shape_only\n");
    }
}
