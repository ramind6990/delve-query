package com.rmrx.delvequery.metadata.querymining;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Command;
import com.rmrx.delvequery.metadata.querymining.CatalogIndex.Entry;
import com.rmrx.delvequery.metadata.querymining.SqlExtractor.Extraction;
import com.rmrx.delvequery.metadata.querymining.SqlExtractor.Reference;
import net.sf.jsqlparser.JSQLParserException;
import org.junit.jupiter.api.Test;

/**
 * Parser output on a catalog shaped like {@code dev/sample-target.sql}, plus a {@code sales} schema that also has
 * an {@code orders} table (unqualified names then resolve to {@code public}) and a {@code sales.quotes} table that
 * exists only there. References are rendered as short strings: {@code read public.orders},
 * {@code filter public.orders.status eq top}, {@code join inner public.customers.id = public.orders.customer_id #1},
 * {@code group_by public.orders.status}.
 */
class SqlExtractorTest {

    private static final SqlExtractor EXTRACTOR = new SqlExtractor(new CatalogIndex(catalog()));

    private static List<Entry> catalog() {
        List<Entry> entries = new ArrayList<>();
        table(entries, "public", "customers", "id", "public_id", "email", "full_name", "country_code", "role",
                "is_active", "created_at", "deleted_at", "tags", "preferences", "tenant_id");
        table(entries, "public", "orders", "id", "order_number", "customer_id", "status", "payment_method",
                "total_cents", "placed_at", "shipped_at", "notes", "tenant_id");
        table(entries, "public", "order_items", "order_id", "line_no", "product_id", "quantity", "unit_price_cents",
                "line_total_cents");
        table(entries, "public", "products", "id", "sku", "name", "category", "price_cents");
        table(entries, "public", "order_events", "id", "order_id", "event_type", "payload", "created_at");
        table(entries, "public", "employees", "id", "manager_id", "name");
        table(entries, "public", "shipments", "order_id", "line_no", "carrier");
        table(entries, "public", "active_customers", "id", "email", "full_name", "country_code", "role",
                "created_at");
        table(entries, "public", "Mixed Case", "Id", "Name");
        table(entries, "public", "daily", "day", "month", "total");
        table(entries, "sales", "orders", "id", "rep");
        table(entries, "sales", "quotes", "id", "customer_id", "amount");
        return entries;
    }

    private static void table(List<Entry> entries, String schema, String relation, String... columns) {
        for (String c : columns) {
            entries.add(new Entry(schema, relation, c));
        }
    }

    private static Extraction extract(String sql) {
        try {
            return EXTRACTOR.extract(sql);
        } catch (JSQLParserException e) {
            throw new AssertionError("parse failed: " + sql, e);
        }
    }

    private static List<String> refs(String sql) {
        return extract(sql).references().stream().map(SqlExtractorTest::render).toList();
    }

    private static String render(Reference r) {
        String subject = r.schemaName() + "." + r.relationName() + (r.columnName() == null ? "" : "." + r.columnName());
        return switch (r.clause()) {
            case RELATION -> r.access().key() + " " + subject;
            case FILTER -> "filter " + subject + " " + r.predicate().key() + (r.topLevel() ? " top" : " nested");
            case JOIN -> "join " + r.joinType().key() + " " + subject + " = " + r.otherSchemaName() + "."
                         + r.otherRelationName() + "." + r.otherColumnName() + " #" + r.joinGroup();
            case GROUP_BY, ORDER_BY -> r.clause().key() + " " + subject;
        };
    }

    // ------------------------------------------------------------------ statements and commands

    @Test
    void utilityStatementsAreNotQueries() {
        assertThat(SqlExtractor.isQuery("BEGIN")).isFalse();
        assertThat(SqlExtractor.isQuery("SET application_name = $1")).isFalse();
        assertThat(SqlExtractor.isQuery("SHOW timezone")).isFalse();
        assertThat(SqlExtractor.isQuery("CREATE TABLE x (a int)")).isFalse();
        assertThat(SqlExtractor.isQuery("EXPLAIN SELECT 1")).isFalse();
        assertThat(SqlExtractor.isQuery("  select 1")).isTrue();
        assertThat(SqlExtractor.isQuery("/* app=web */ SELECT 1")).isTrue();
        assertThat(SqlExtractor.isQuery("-- note\nWITH x AS (SELECT 1) SELECT * FROM x")).isTrue();
        assertThat(SqlExtractor.isQuery("(SELECT 1) UNION (SELECT 2)")).isTrue();
        assertThat(SqlExtractor.isQuery("update t set a = $1")).isTrue();
        assertThat(SqlExtractor.isQuery("MERGE INTO t USING s ON true WHEN MATCHED THEN DELETE")).isTrue();
        assertThat(SqlExtractor.isQuery("selection")).isFalse();
    }

    @Test
    void commands() {
        assertThat(extract("SELECT 1").command()).isEqualTo(Command.SELECT);
        assertThat(extract("INSERT INTO orders (id) VALUES ($1)").command()).isEqualTo(Command.INSERT);
        assertThat(extract("UPDATE orders SET notes = $1").command()).isEqualTo(Command.UPDATE);
        assertThat(extract("DELETE FROM orders").command()).isEqualTo(Command.DELETE);
        assertThat(extract("MERGE INTO orders o USING customers c ON o.customer_id = c.id "
                           + "WHEN MATCHED THEN DELETE").command()).isEqualTo(Command.MERGE);
        assertThat(extract("VALUES ($1)").command()).isEqualTo(Command.SELECT);
    }

    @Test
    void systemCatalogQueriesResolveToNothing() {
        assertThat(refs("SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace "
                        + "WHERE n.nspname = $1")).isEmpty();
    }

    // ------------------------------------------------------------------ relations and names

    @Test
    void relationsAreResolvedThroughSchemaAndDefaultSchema() {
        assertThat(refs("SELECT * FROM orders")).containsExactly("read public.orders");
        assertThat(refs("SELECT * FROM sales.orders")).containsExactly("read sales.orders");
        assertThat(refs("SELECT * FROM quotes")).containsExactly("read sales.quotes");
        assertThat(refs("SELECT * FROM missing.orders")).isEmpty();
        assertThat(refs("SELECT * FROM \"Mixed Case\" WHERE \"Id\" = $1"))
                .containsExactly("read public.Mixed Case", "filter public.Mixed Case.Id eq top");
        assertThat(refs("SELECT * FROM ORDERS WHERE Status = $1"))
                .containsExactly("read public.orders", "filter public.orders.status eq top");
    }

    @Test
    void aliasHidesTableNameAndSchemaQualifiedColumnsResolve() {
        assertThat(refs("SELECT 1 FROM orders o WHERE orders.status = $1")).containsExactly("read public.orders");
        assertThat(refs("SELECT 1 FROM public.orders WHERE public.orders.status = $1"))
                .containsExactly("read public.orders", "filter public.orders.status eq top");
    }

    @Test
    void ambiguousUnqualifiedColumnsAreSkipped() {
        assertThat(refs("SELECT 1 FROM orders, customers WHERE tenant_id = $1 AND status = $2"))
                .containsExactly("read public.orders", "read public.customers", "filter public.orders.status eq top");
    }

    @Test
    void unknownRelationBlocksUnqualifiedResolutionButNotKnownMatches() {
        // only orders has status: resolves even next to an unknown table (else the query would have failed)
        assertThat(refs("SELECT 1 FROM orders, unknown_table WHERE status = $1 AND mystery = $2"))
                .containsExactly("read public.orders", "filter public.orders.status eq top");
        // a name no known table has may belong to the unknown one: never pushed to an outer scope
        assertThat(refs("SELECT 1 FROM customers c WHERE EXISTS "
                        + "(SELECT 1 FROM generate_series(1, $1) g WHERE country_code = $2)"))
                .containsExactly("read public.customers");
    }

    @Test
    void writesAndReadsOfTheSameStatement() {
        assertThat(refs("INSERT INTO order_events (order_id, event_type) SELECT id, $1 FROM orders WHERE status = $2"))
                .containsExactly("write public.order_events", "read public.orders",
                        "filter public.orders.status eq top");
        assertThat(refs("UPDATE orders o SET status = $1 FROM customers c "
                        + "WHERE c.id = o.customer_id AND c.deleted_at IS NOT NULL"))
                .containsExactly("write public.orders", "read public.customers",
                        "filter public.customers.deleted_at is_not_null top",
                        "join inner public.customers.id = public.orders.customer_id #1");
        assertThat(refs("DELETE FROM order_items i USING orders o WHERE o.id = i.order_id AND o.status = $1"))
                .containsExactly("write public.order_items", "read public.orders",
                        "filter public.orders.status eq top",
                        "join inner public.order_items.order_id = public.orders.id #1");
        assertThat(refs("INSERT INTO orders (customer_id) VALUES ((SELECT id FROM customers WHERE email = $1))"))
                .containsExactly("write public.orders", "read public.customers", "filter public.customers.email eq top");
    }

    @Test
    void mergeTargetIsWrittenAndOnConditionJoins() {
        assertThat(refs("MERGE INTO orders o USING customers c ON o.customer_id = c.id AND c.is_active "
                        + "WHEN MATCHED THEN UPDATE SET notes = $1"))
                .containsExactly("write public.orders", "read public.customers",
                        "filter public.customers.is_active is_true top",
                        "join inner public.customers.id = public.orders.customer_id #1");
    }

    // ------------------------------------------------------------------ filters

    @Test
    void filterPredicates() {
        assertThat(refs("""
                SELECT 1 FROM orders o
                WHERE o.status = $1 AND o.payment_method <> $2 AND o.customer_id IN ($3, $4)
                  AND o.id NOT IN ($5) AND o.placed_at >= $6 AND o.total_cents BETWEEN $7 AND $8
                  AND o.notes ILIKE $9 AND o.order_number ~ $10 AND o.shipped_at IS NULL
                  AND o.tenant_id IS NOT NULL
                """)).containsExactly("read public.orders",
                "filter public.orders.status eq top", "filter public.orders.payment_method ne top",
                "filter public.orders.customer_id in top", "filter public.orders.id not_in top",
                "filter public.orders.placed_at range top", "filter public.orders.total_cents range top",
                "filter public.orders.notes like top", "filter public.orders.order_number like top",
                "filter public.orders.shipped_at is_null top", "filter public.orders.tenant_id is_not_null top");
    }

    @Test
    void quantifiedComparisonsCastsAndReversedOperands() {
        assertThat(refs("""
                SELECT 1 FROM orders
                WHERE status = ANY($1) AND payment_method <> ALL (ARRAY['card'::payment_method])
                  AND customer_id::text = $2 AND $3 < placed_at AND (total_cents) > $4::bigint
                  AND tenant_id = SOME($5) AND notes > ANY($6)
                """)).containsExactly("read public.orders",
                "filter public.orders.status in top", "filter public.orders.payment_method not_in top",
                "filter public.orders.customer_id eq top", "filter public.orders.placed_at range top",
                "filter public.orders.total_cents range top", "filter public.orders.tenant_id in top",
                "filter public.orders.notes other top");
    }

    @Test
    void typedLiteralParametersAreValues() {
        // pg_stat_statements turns date '2025-01-01' into date $1, which JSqlParser rejects for most types
        assertThat(refs("""
                SELECT 1 FROM orders
                WHERE placed_at >= date $1 AND shipped_at < TIMESTAMP WITH TIME ZONE $2
                  AND placed_at < timestamptz $3 + interval $4 AND total_cents > int8 $5
                  AND notes = pg_catalog.text $6 AND tenant_id = uuid $7
                """)).containsExactly("read public.orders",
                "filter public.orders.placed_at range top", "filter public.orders.shipped_at range top",
                "filter public.orders.total_cents range top", "filter public.orders.notes eq top",
                "filter public.orders.tenant_id eq top");
    }

    @Test
    void typedParameterRewriteSkipsQuotedTextAndKeywords() {
        assertThat(SqlExtractor.castTypedParameters("SELECT date $1, time $2 FROM t LIMIT $3 OFFSET $4"))
                .isEqualTo("SELECT CAST($1 AS date), CAST($2 AS time) FROM t LIMIT $3 OFFSET $4");
        assertThat(SqlExtractor.castTypedParameters(
                "SELECT 'date $1', \"date\" $2, E'it\\'s date $3', $$date $4$$, $q$date $5$q$ "
                        + "-- date $6\n/* date $7 /* date $8 */ */ FROM t WHERE d = Date\n$9"))
                .isEqualTo("SELECT 'date $1', \"date\" $2, E'it\\'s date $3', $$date $4$$, $q$date $5$q$ "
                        + "-- date $6\n/* date $7 /* date $8 */ */ FROM t WHERE d = CAST($9 AS Date)");
        assertThat(SqlExtractor.castTypedParameters("SELECT t.date $1, x::date $2, mydate $3, date $1x, date $10"))
                .isEqualTo("SELECT t.date $1, x::date $2, mydate $3, date $1x, CAST($10 AS date)");
        assertThat(SqlExtractor.castTypedParameters("SELECT ts AT TIME ZONE $1, x - Interval $2"))
                .isEqualTo("SELECT ts AT TIME ZONE $1, x - CAST($2 AS interval)");
        // field qualifiers are dropped; a following word that is not one stays
        assertThat(SqlExtractor.castTypedParameters(
                "SELECT interval $1 day, interval $2 hour to minute, interval(3) $3 second(2), interval $4 days"))
                .isEqualTo("SELECT CAST($1 AS interval), CAST($2 AS interval), CAST($3 AS interval), "
                        + "CAST($4 AS interval) days");
    }

    @Test
    void booleanAndDistinctPredicates() {
        assertThat(refs("""
                SELECT 1 FROM customers c
                WHERE c.is_active AND NOT c.deleted_at IS NULL AND c.email IS NOT DISTINCT FROM $1
                  AND c.role IS DISTINCT FROM $2 AND c.tenant_id IS TRUE AND c.country_code IS FALSE
                  AND c.full_name IS NOT TRUE
                """)).containsExactly("read public.customers",
                "filter public.customers.is_active is_true top", "filter public.customers.deleted_at is_not_null top",
                "filter public.customers.email eq top", "filter public.customers.role ne top",
                "filter public.customers.tenant_id is_true top", "filter public.customers.country_code is_false top",
                "filter public.customers.full_name other top");
        assertThat(refs("SELECT 1 FROM customers WHERE NOT is_active"))
                .containsExactly("read public.customers", "filter public.customers.is_active is_false top");
    }

    @Test
    void orBranchesAndNegationsAreNotTopLevel() {
        assertThat(refs("""
                SELECT 1 FROM customers
                WHERE deleted_at IS NULL AND (country_code = $1 OR role = $2) AND NOT (email = $3)
                """)).containsExactly("read public.customers",
                "filter public.customers.deleted_at is_null top", "filter public.customers.country_code eq nested",
                "filter public.customers.role eq nested", "filter public.customers.email eq nested");
    }

    @Test
    void wrappedColumnsAndOperatorsAreOther() {
        assertThat(refs("""
                SELECT 1 FROM customers
                WHERE lower(email) = $1 AND preferences @> $2 AND tags && $3 AND preferences->>$4 = $5
                  AND created_at::date = current_date
                """)).containsExactly("read public.customers",
                "filter public.customers.email other top", "filter public.customers.preferences other top",
                "filter public.customers.tags other top", "filter public.customers.created_at eq top");
    }

    @Test
    void sameItemColumnComparisonIsOtherForBoth() {
        assertThat(refs("SELECT 1 FROM orders WHERE shipped_at >= placed_at"))
                .containsExactly("read public.orders", "filter public.orders.shipped_at other top",
                        "filter public.orders.placed_at other top");
    }

    @Test
    void rowComparisonSplitsIntoColumns() {
        assertThat(refs("SELECT 1 FROM order_items WHERE (order_id, line_no) = ($1, $2)"))
                .containsExactly("read public.order_items", "filter public.order_items.order_id eq top",
                        "filter public.order_items.line_no eq top");
    }

    @Test
    void eachUseIsCountedOncePerStatement() {
        assertThat(refs("SELECT 1 FROM orders WHERE status = $1 AND status = $2 AND (status = $3 OR id = $4)"))
                .containsExactly("read public.orders", "filter public.orders.status eq top",
                        "filter public.orders.status eq nested", "filter public.orders.id eq nested");
    }

    // ------------------------------------------------------------------ joins

    @Test
    void joinSidesAreOrderedByNameWhicheverWayTheyAreWritten() {
        List<String> expected = List.of("read public.orders", "read public.customers",
                "join inner public.customers.id = public.orders.customer_id #1");
        assertThat(refs("SELECT 1 FROM orders o JOIN customers c ON c.id = o.customer_id")).isEqualTo(expected);
        assertThat(refs("SELECT 1 FROM orders o JOIN customers c ON o.customer_id = c.id")).isEqualTo(expected);
        assertThat(refs("SELECT 1 FROM orders o, customers c WHERE o.customer_id = c.id")).isEqualTo(expected);
        assertThat(refs("SELECT 1 FROM orders o INNER JOIN customers c ON (c.id = o.customer_id)")).isEqualTo(expected);
    }

    @Test
    void outerJoinsFlipWithTheSides() {
        // orders LEFT JOIN customers = customers RIGHT JOIN orders
        assertThat(refs("SELECT 1 FROM orders o LEFT JOIN customers c ON c.id = o.customer_id"))
                .contains("join right public.customers.id = public.orders.customer_id #1");
        assertThat(refs("SELECT 1 FROM customers c LEFT JOIN orders o ON o.customer_id = c.id"))
                .contains("join left public.customers.id = public.orders.customer_id #1");
        assertThat(refs("SELECT 1 FROM customers c RIGHT OUTER JOIN orders o ON o.customer_id = c.id"))
                .contains("join right public.customers.id = public.orders.customer_id #1");
        assertThat(refs("SELECT 1 FROM customers c FULL JOIN orders o ON o.customer_id = c.id"))
                .contains("join full public.customers.id = public.orders.customer_id #1");
    }

    @Test
    void onClauseFiltersAreFilters() {
        assertThat(refs("SELECT 1 FROM customers c LEFT JOIN orders o ON o.customer_id = c.id AND o.status = $1 "
                        + "WHERE c.deleted_at IS NULL"))
                .containsExactly("read public.customers", "read public.orders",
                        "filter public.orders.status eq top", "filter public.customers.deleted_at is_null top",
                        "join left public.customers.id = public.orders.customer_id #1");
    }

    @Test
    void compositeJoinIsOneGroup() {
        assertThat(refs("SELECT 1 FROM order_items i JOIN shipments s ON s.line_no = i.line_no AND s.order_id = i.order_id "
                        + "JOIN orders o ON o.id = i.order_id"))
                .containsExactly("read public.order_items", "read public.shipments", "read public.orders",
                        "join inner public.order_items.line_no = public.shipments.line_no #1",
                        "join inner public.order_items.order_id = public.shipments.order_id #1",
                        "join inner public.order_items.order_id = public.orders.id #2");
    }

    @Test
    void usingAndNatural() {
        assertThat(refs("SELECT 1 FROM order_items JOIN shipments USING (order_id, line_no)"))
                .containsExactly("read public.order_items", "read public.shipments",
                        "join inner public.order_items.line_no = public.shipments.line_no #1",
                        "join inner public.order_items.order_id = public.shipments.order_id #1");
        assertThat(refs("SELECT 1 FROM order_items NATURAL JOIN shipments"))
                .contains("join inner public.order_items.line_no = public.shipments.line_no #1",
                        "join inner public.order_items.order_id = public.shipments.order_id #1");
    }

    @Test
    void selfJoinKeepsBothColumns() {
        assertThat(refs("SELECT 1 FROM employees e JOIN employees m ON m.id = e.manager_id"))
                .containsExactly("read public.employees",
                        "join inner public.employees.id = public.employees.manager_id #1");
    }

    @Test
    void nonEquiAndNestedEqualitiesAreNotJoins() {
        assertThat(refs("SELECT 1 FROM orders o JOIN order_events e ON e.created_at >= o.placed_at"))
                .containsExactly("read public.orders", "read public.order_events",
                        "filter public.order_events.created_at other top", "filter public.orders.placed_at other top");
        assertThat(refs("SELECT 1 FROM orders o, customers c WHERE o.customer_id = c.id OR o.id = $1"))
                .contains("filter public.orders.customer_id other nested", "filter public.customers.id other nested")
                .noneMatch(r -> r.startsWith("join"));
    }

    @Test
    void correlatedSubqueriesJoinWithTheirKind() {
        assertThat(refs("SELECT 1 FROM customers c WHERE EXISTS "
                        + "(SELECT 1 FROM orders o WHERE o.customer_id = c.id AND o.status = $1)"))
                .containsExactly("read public.customers", "read public.orders",
                        "filter public.orders.status eq top",
                        "join semi public.customers.id = public.orders.customer_id #1");
        assertThat(refs("SELECT 1 FROM customers c WHERE NOT EXISTS (SELECT 1 FROM orders o WHERE o.customer_id = c.id)"))
                .contains("join anti public.customers.id = public.orders.customer_id #1");
        assertThat(refs("SELECT c.id, (SELECT count(*) FROM orders o WHERE o.customer_id = c.id) FROM customers c"))
                .contains("join left public.customers.id = public.orders.customer_id #1");
        assertThat(refs("SELECT 1 FROM customers c CROSS JOIN LATERAL "
                        + "(SELECT o.id FROM orders o WHERE o.customer_id = c.id ORDER BY o.placed_at DESC LIMIT $1) x"))
                .contains("join inner public.customers.id = public.orders.customer_id #1",
                        "order_by public.orders.placed_at");
        assertThat(refs("SELECT 1 FROM customers c LEFT JOIN LATERAL "
                        + "(SELECT o.id FROM orders o WHERE o.customer_id = c.id) x ON true"))
                .contains("join left public.customers.id = public.orders.customer_id #1");
    }

    @Test
    void inSubqueryIsSemiJoin() {
        assertThat(refs("SELECT 1 FROM orders WHERE customer_id IN (SELECT id FROM customers WHERE country_code = $1)"))
                .containsExactly("read public.orders", "read public.customers",
                        "filter public.customers.country_code eq top",
                        "join semi public.customers.id = public.orders.customer_id #1");
        assertThat(refs("SELECT 1 FROM orders WHERE customer_id NOT IN (SELECT id FROM customers)"))
                .contains("join anti public.customers.id = public.orders.customer_id #1");
        assertThat(refs("SELECT 1 FROM orders WHERE customer_id = ANY (SELECT id FROM customers)"))
                .contains("join semi public.customers.id = public.orders.customer_id #1");
        assertThat(refs("SELECT 1 FROM orders WHERE customer_id IN (SELECT max(id) FROM customers)"))
                .noneMatch(r -> r.startsWith("join"));
    }

    @Test
    void sameJoinTwiceInAStatementIsListedOnce() {
        assertThat(refs("SELECT 1 FROM orders o JOIN customers c ON c.id = o.customer_id WHERE o.status = $1 "
                        + "UNION ALL SELECT 1 FROM customers c2 JOIN orders o2 ON o2.customer_id = c2.id"))
                .filteredOn(r -> r.startsWith("join"))
                .containsExactly("join inner public.customers.id = public.orders.customer_id #1");
    }

    // ------------------------------------------------------------------ derived tables and CTEs

    @Test
    void derivedTablesPassPlainColumnsThrough() {
        assertThat(refs("""
                SELECT 1 FROM customers c
                JOIN (SELECT customer_id AS cid, count(*) AS n FROM orders GROUP BY customer_id) x ON x.cid = c.id
                WHERE x.n > $1
                """)).containsExactly("read public.customers", "read public.orders",
                "group_by public.orders.customer_id",
                "join inner public.customers.id = public.orders.customer_id #1");
    }

    @Test
    void ctesPassColumnsThroughIncludingStarAndRenames() {
        assertThat(refs("""
                WITH recent AS (SELECT * FROM orders WHERE placed_at > now() - $1::interval),
                     buyers (cust) AS (SELECT customer_id FROM recent)
                SELECT 1 FROM buyers b JOIN customers c ON c.id = b.cust WHERE recent_unknown = $2
                """)).containsExactly("read public.orders", "filter public.orders.placed_at range top",
                "read public.customers", "join inner public.customers.id = public.orders.customer_id #1");
        assertThat(refs("WITH r AS (SELECT o.* FROM orders o) SELECT 1 FROM r WHERE r.status = $1"))
                .containsExactly("read public.orders", "filter public.orders.status eq top");
    }

    @Test
    void cteNameShadowsCatalogTable() {
        assertThat(refs("WITH orders AS (SELECT id AS x FROM customers) SELECT 1 FROM orders WHERE status = $1"))
                .containsExactly("read public.customers");
    }

    @Test
    void dataModifyingCte() {
        assertThat(refs("WITH moved AS (DELETE FROM orders WHERE status = $1 RETURNING *) "
                        + "INSERT INTO order_events (order_id) SELECT id FROM moved"))
                .containsExactly("write public.orders", "filter public.orders.status eq top",
                        "write public.order_events");
    }

    @Test
    void unionColumnsAreComputed() {
        assertThat(refs("SELECT 1 FROM (SELECT id FROM orders UNION SELECT id FROM customers) u "
                        + "JOIN order_items i ON i.order_id = u.id"))
                .noneMatch(r -> r.startsWith("join"));
    }

    // ------------------------------------------------------------------ group by and order by

    @Test
    void groupByAndOrderByByExpressionPositionAndAlias() {
        assertThat(refs("""
                SELECT date_trunc($1, placed_at) AS month, status AS s, count(*) AS n
                FROM orders GROUP BY 1, s ORDER BY month DESC, n, customer_id
                """)).containsExactly("read public.orders",
                "group_by public.orders.placed_at", "group_by public.orders.status",
                "order_by public.orders.placed_at", "order_by public.orders.customer_id");
        assertThat(refs("SELECT count(*) FROM orders GROUP BY GROUPING SETS ((status), (payment_method))"))
                .contains("group_by public.orders.status", "group_by public.orders.payment_method");
    }

    @Test
    void dateUnitKeywordsAreColumnNames() {
        assertThat(refs("SELECT month, sum(total) FROM daily WHERE day >= $1 AND month = $2 GROUP BY month ORDER BY day"))
                .containsExactly("read public.daily", "filter public.daily.day range top",
                        "filter public.daily.month eq top", "group_by public.daily.month", "order_by public.daily.day");
    }

    @Test
    void groupByPrefersInputColumnOrderByPrefersAlias() {
        assertThat(refs("SELECT customer_id AS status FROM orders GROUP BY status ORDER BY status"))
                .containsExactly("read public.orders", "group_by public.orders.status",
                        "order_by public.orders.customer_id");
    }

    // ------------------------------------------------------------------ view definitions (pg_get_viewdef output)

    @Test
    void sampleViewDefinitions() {
        assertThat(refs("""
                 SELECT id, email, full_name, country_code, role, created_at
                   FROM customers
                  WHERE ((deleted_at IS NULL) AND is_active);
                """)).containsExactly("read public.customers", "filter public.customers.deleted_at is_null top",
                "filter public.customers.is_active is_true top");
        assertThat(refs("""
                 SELECT o.id AS order_id, o.order_number, c.email AS customer_email, o.status,
                    count(i.line_no) AS item_count,
                    COALESCE(sum(i.line_total_cents), (0)::numeric) AS items_total_cents
                   FROM ((orders o
                     JOIN customers c ON ((c.id = o.customer_id)))
                     LEFT JOIN order_items i ON ((i.order_id = o.id)))
                  GROUP BY o.id, o.order_number, c.email, o.status;
                """)).containsExactly("read public.orders", "read public.customers", "read public.order_items",
                "group_by public.orders.id", "group_by public.orders.order_number", "group_by public.customers.email",
                "group_by public.orders.status",
                "join inner public.customers.id = public.orders.customer_id #1",
                "join right public.order_items.order_id = public.orders.id #2");
        assertThat(refs("""
                 SELECT date_trunc('month'::text, placed_at) AS month, status,
                    sum(total_cents) AS revenue_cents, count(*) AS orders
                   FROM ( SELECT orders.placed_at, orders.status, orders.total_cents
                           FROM orders
                          WHERE (orders.status <> ALL (ARRAY['canceled'::order_status, 'refunded'::order_status]))) currency_free
                  GROUP BY (date_trunc('month'::text, placed_at)), status;
                """)).containsExactly("read public.orders", "filter public.orders.status not_in top",
                "group_by public.orders.placed_at", "group_by public.orders.status");
    }

    @Test
    void unparsableStatementThrows() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> EXTRACTOR.extract("SELECT FROM WHERE ((("))
                .isInstanceOf(JSQLParserException.class);
    }
}
