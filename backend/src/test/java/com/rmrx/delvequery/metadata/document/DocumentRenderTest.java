package com.rmrx.delvequery.metadata.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Cards, column blocks and embedding texts of a hand-written packet plus agent facts. */
class DocumentRenderTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String PACKET = """
            {'header': {'schema': 'public', 'relation': 'orders', 'columns': 4},
             'table': {'kind': 'table', 'schema': 'public', 'relation': 'orders',
               'facts': {
                 'table_keys': {'id': 'f2', 'value': {'keys': [{'kind': 'primary_key', 'name': 'orders_pkey',
                     'origin': 'constraint', 'columns': ['id'], 'predicate': null}]}},
                 'row_count': {'id': 'f3', 'value': 30000, 'confidence': 0.8},
                 'write_pattern': {'id': 'f4', 'value': 'updated'},
                 'usual_filters': {'id': 'f6', 'value': {'filters': [
                     {'column': 'status', 'predicate': 'eq', 'share_statements': 0.5, 'share_calls': 0.4}]}}},
               'indexes': [{'name': 'orders_pkey', 'method': 'btree', 'unique': true, 'columns': ['id']},
                           {'name': 'orders_placed_idx', 'method': 'btree', 'unique': false, 'columns': ['placed_at']}]},
             'relationships': {
               'outgoing': [{'id': 'g1', 'kind': 'declared', 'columns': ['customer_id'], 'status': 'active',
                   'cardinality': 'many_to_one',
                   'parent': {'schema': 'public', 'relation': 'customers', 'columns': ['id']}},
                 {'id': 'g9', 'kind': 'inferred', 'columns': ['status'], 'status': 'rejected',
                   'cardinality': 'many_to_one',
                   'parent': {'schema': 'public', 'relation': 'statuses', 'columns': ['code']}}],
               'incoming': [{'id': 'g2', 'kind': 'declared', 'columns': ['id'], 'status': 'active',
                   'cardinality': 'many_to_one',
                   'child': {'schema': 'public', 'relation': 'order_items', 'columns': ['order_id']}}]},
             'columns': [
               {'name': 'id', 'position': 1, 'type': 'bigint', 'not_null': true, 'edges': ['g2'],
                'facts': {'key_membership': {'id': 'f10', 'value': {'keys': [{'kind': 'primary_key',
                    'name': 'orders_pkey', 'columns': ['id'], 'predicate': null, 'position': 1}]}}}},
               {'name': 'customer_id', 'position': 2, 'type': 'bigint', 'not_null': true, 'edges': ['g1'],
                'facts': {}},
               {'name': 'status', 'position': 3, 'type': 'order_status', 'enum': 'order_status', 'not_null': true,
                'default': 'pending', 'edges': ['g9'],
                'facts': {
                  'allowed_values': {'id': 'f20', 'value': {'values': ['pending', 'past_due'], 'source': 'enum'}},
                  'common_values': {'id': 'f21', 'value': {'values': [['pending', 0.6], ['past_due', 0.4]],
                      'complete': true}},
                  'null_fraction': {'id': 'f22', 'value': 0}}},
               {'name': 'buyerEmail', 'position': 4, 'type': 'text',
                'facts': {'exposure': {'id': 'f30', 'value': 'shape_only'},
                          'pii': {'id': 'f31', 'value': {'pii': true, 'kinds': ['email']}}}}]}
            """;

    private static TableSource source() {
        ObjectNode packet = (ObjectNode) JSON.readTree(PACKET.replace('\'', '"'));
        List<TableSource.Fact> facts = List.of(
                new TableSource.Fact(null, "grain", "\"One row per order.\""),
                new TableSource.Fact(null, "description", "\"Checkouts of customers.\""),
                new TableSource.Fact(null, "table_type", "\"current_state\""),
                new TableSource.Fact(null, "synonyms", "[\"purchase\", \"checkout\"]"),
                new TableSource.Fact(null, "soft_delete", "null"),
                new TableSource.Fact(null, "tenant_key", "null"),
                new TableSource.Fact("customer_id", "role", "\"foreign_key\""),
                new TableSource.Fact("customer_id", "description", "\"Customer who placed the order.\""),
                new TableSource.Fact("status", "role", "\"status\""),
                new TableSource.Fact("status", "description", "\"Lifecycle status.\""),
                new TableSource.Fact("status", "value_aliases",
                        "[{\"value\": \"past_due\", \"aliases\": [\"overdue\", \"late\"]},"
                        + " {\"value\": \"pending\", \"aliases\": []}]"));
        return new TableSource("ds", "public", "orders", packet, TableSource.Labels.of(facts, JSON));
    }

    @Test
    void splitsIdentifiers() {
        assertThat(Identifiers.split("cust_acq_dt")).isEqualTo("cust acq dt");
        assertThat(Identifiers.split("OrderItems")).isEqualTo("order items");
        assertThat(Identifiers.split("HTTPStatus2")).isEqualTo("http status2");
        assertThat(Identifiers.split("Profile Odd")).isEqualTo("profile odd");
        assertThat(Identifiers.withWords("orders")).isEqualTo("orders");
        assertThat(Identifiers.withWords("order_items")).isEqualTo("order_items (order items)");
    }

    @Test
    void tableCardHasWhatSqlNeedsAndNoIds() {
        String card = CardRenderer.table(source());
        assertThat(card).isEqualTo("""
                # TABLE public.orders (4 columns)
                grain: One row per order.
                description: Checkouts of customers.
                type current state · rows ~30000 · writes updated
                also called: purchase, checkout
                keys: PK (id)
                soft delete: none
                tenant key: none
                usual filters (share of statements): status eq 50%
                index btree (placed_at)

                # RELATIONSHIPS
                out: customer_id -> public.customers id (N:1, declared)
                in: public.order_items order_id -> id (N:1, declared)

                # COLUMNS
                - id: bigint, not null, PK
                - customer_id: bigint, not null · foreign key -> public.customers id · Customer who placed the order.
                - status: order_status (enum), not null · status · Lifecycle status.
                - buyerEmail: text
                """);
    }

    @Test
    void columnBlockHasValuesAliasesAndPrivacy() {
        TableSource s = source();
        assertThat(CardRenderer.column(s, s.packet().path("columns").get(2))).isEqualTo("""
                ## public.orders.status: order_status (enum), not null, default pending
                role: status
                description: Lifecycle status.
                allowed values: pending, past_due
                values: pending 60%, past_due 40% (all values seen)
                value aliases: past_due = overdue, late
                stats: nulls 0%
                """);
        assertThat(CardRenderer.column(s, s.packet().path("columns").get(0))).contains(
                "referenced by: public.order_items order_id -> id (N:1, declared)");
        assertThat(CardRenderer.column(s, s.packet().path("columns").get(3)))
                .contains("values: hidden (privacy)", "privacy: PII email");
    }

    @Test
    void embeddingTexts() {
        TableSource s = source();
        assertThat(EmbeddingTexts.table(s)).isEqualTo("""
                Table orders.
                One row per order.
                Checkouts of customers.
                Also called: purchase, checkout.""");
        assertThat(EmbeddingTexts.column(s, "customer_id")).isEqualTo("""
                Column customer_id (customer id) of table orders.
                Customer who placed the order.""");
        assertThat(EmbeddingTexts.column(s, "buyerEmail")).isEqualTo("Column buyerEmail (buyer email) of table orders.");
    }
}
