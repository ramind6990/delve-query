-- Checks for Stage 3 (query mining), run against our database after: dev/sample-target.sql,
-- dev/query-workload.sql, then a harvest. Every row must say ok = true.
--   psql -h localhost -p 5440 -U delveq -d delveq -f dev/query-mining-checks.sql
-- Expected numbers follow from the table at the top of dev/query-workload.sql: 12 parsed statements touch
-- collected relations, 243 calls in all. customers: 8 statements / 213 calls (Q5's 20 are writes);
-- orders: 6 / 61; order_items, products: 1 / 8; order_events: 1 / 6 (insert only).

WITH f AS (SELECT relation_name AS rel, column_name AS col, field, value, confidence, evidence_ids
           FROM delveq.fact WHERE datasource = 'delveq-ds-sample' AND stage = 'query_mining'),
     e AS (SELECT id, relation_name AS rel, column_name AS col, type, result
           FROM delveq.evidence WHERE datasource = 'delveq-ds-sample' AND stage = 'query_mining'),
     s AS (SELECT * FROM delveq.query_statement WHERE datasource = 'delveq-ds-sample')
SELECT * FROM (VALUES
    -- ---------------------------------------------------------------- invariants
    ('every cited evidence exists',
     NOT EXISTS (SELECT 1 FROM delveq.fact x, unnest(x.evidence_ids) i
                 WHERE NOT EXISTS (SELECT 1 FROM delveq.evidence v WHERE v.id = i))),
    ('a fact cites evidence of its own relation or of the datasource',
     NOT EXISTS (SELECT 1 FROM delveq.fact x, unnest(x.evidence_ids) i JOIN delveq.evidence v ON v.id = i
                 WHERE x.stage = 'query_mining' AND v.relation_id IS NOT NULL
                   AND v.relation_id IS DISTINCT FROM x.relation_id)),
    ('one fact per subject and field',
     NOT EXISTS (SELECT 1 FROM delveq.fact WHERE stage = 'query_mining'
                 GROUP BY relation_id, column_id, field HAVING count(*) > 1)),
    ('every evidence subject resolved',
     NOT EXISTS (SELECT 1 FROM delveq.evidence WHERE stage = 'query_mining'
                 AND ((relation_name IS NOT NULL AND relation_id IS NULL)
                      OR (column_name IS NOT NULL AND column_id IS NULL)))),
    ('every reference resolved',
     NOT EXISTS (SELECT 1 FROM delveq.query_reference
                 WHERE relation_id IS NULL OR (column_name IS NOT NULL AND column_id IS NULL)
                    OR (other_relation_name IS NOT NULL AND other_relation_id IS NULL)
                    OR (other_column_name IS NOT NULL AND other_column_id IS NULL))),
    ('parse failures have no references, parsed statements have some',
     NOT EXISTS (SELECT 1 FROM s WHERE parse_error IS NOT NULL
                 AND EXISTS (SELECT 1 FROM delveq.query_reference r WHERE r.statement_id = s.id))
     AND NOT EXISTS (SELECT 1 FROM s WHERE parse_error IS NULL
                     AND NOT EXISTS (SELECT 1 FROM delveq.query_reference r WHERE r.statement_id = s.id))),
    ('history statements completed at least once',
     NOT EXISTS (SELECT 1 FROM s WHERE origin = 'history' AND NOT calls > 0)),
    ('a join is stored once per pair, sides ordered by name',
     NOT EXISTS (SELECT 1 FROM e a JOIN e b ON a.type = 'query_join' AND b.type = 'query_join' AND a.id <> b.id
                 AND a.rel = b.result -> 'with' ->> 'relation' AND b.rel = a.result -> 'with' ->> 'relation'
                 AND a.result -> 'columns' = b.result -> 'with' -> 'columns')
     AND NOT EXISTS (SELECT 1 FROM e WHERE type IN ('query_join', 'view_join')
                     AND rel > result -> 'with' ->> 'relation')),
    ('shares are within 0..1 and kept filters reach 5 %',
     NOT EXISTS (SELECT 1 FROM f, jsonb_array_elements(f.value -> 'filters') x
                 WHERE f.field = 'usual_filters'
                   AND (CAST(x ->> 'share_statements' AS numeric) NOT BETWEEN 0 AND 1
                        OR CAST(x ->> 'share_calls' AS numeric) NOT BETWEEN 0 AND 1
                        OR greatest(CAST(x ->> 'share_statements' AS numeric),
                                    CAST(x ->> 'share_calls' AS numeric)) < 0.05))),
    ('filter evidence is top level only: 10 rows',
     (SELECT count(*) FROM e WHERE type = 'query_filter') = 10),
    -- ---------------------------------------------------------------- what was counted
    ('snapshot: 12 kept, 243 calls, the parse failure and utility statements counted',
     (SELECT result -> 'statements_kept' FROM e WHERE type = 'query_snapshot') = '12'
     AND (SELECT result -> 'total_calls' FROM e WHERE type = 'query_snapshot') = '243'
     AND (SELECT CAST(result ->> 'parse_failed' AS int) >= 1 AND CAST(result ->> 'utility' AS int) >= 2
                 AND CAST(result ->> 'no_reference' AS int) >= 1
          FROM e WHERE type = 'query_snapshot')),
    ('Q11 stored as a parse failure with its calls',
     EXISTS (SELECT 1 FROM s WHERE query LIKE '%OPERATOR(pg_catalog.=)%' AND parse_error IS NOT NULL
             AND calls = 2 AND command IS NULL)),
    ('Q12 (system catalog only) not stored, Q13 (failed on the server) never seen',
     NOT EXISTS (SELECT 1 FROM s WHERE query LIKE '%pg_class%relname%')
     AND NOT EXISTS (SELECT 1 FROM s WHERE query LIKE '%id / $1%')),
    ('commands of kept statements',
     (SELECT jsonb_object_agg(command, n) FROM (SELECT command, count(*) AS n FROM s
                                                WHERE origin = 'history' AND parse_error IS NULL GROUP BY command) c)
         = '{"select": 10, "update": 1, "insert": 1}'),
    -- ---------------------------------------------------------------- query_activity
    ('customers activity: 8 statements, 213 calls, 20 written, share 0.8765',
     (SELECT value FROM f WHERE rel = 'customers' AND col IS NULL AND field = 'query_activity')
         = '{"statements": 8, "calls": 213, "read_calls": 193, "write_calls": 20, "call_share": 0.8765}'),
    ('customers usage by command',
     (SELECT result -> 'calls_by_command' FROM e WHERE rel = 'customers' AND type = 'query_table_usage')
         = '{"select": 193, "update": 20}'),
    ('orders activity: 6 statements, 61 calls',
     (SELECT value FROM f WHERE rel = 'orders' AND col IS NULL AND field = 'query_activity')
         = '{"statements": 6, "calls": 61, "read_calls": 61, "write_calls": 0, "call_share": 0.2510}'),
    ('order_events activity: insert only',
     (SELECT value FROM f WHERE rel = 'order_events' AND col IS NULL AND field = 'query_activity')
         = '{"statements": 1, "calls": 6, "read_calls": 0, "write_calls": 6, "call_share": 0.0247}'),
    ('activity cites usage and snapshot',
     (SELECT cardinality(evidence_ids) FROM f WHERE rel = 'orders' AND field = 'query_activity') = 2),
    ('monthly_revenue never queried: no activity',
     NOT EXISTS (SELECT 1 FROM f WHERE rel = 'monthly_revenue' AND field = 'query_activity')),
    -- ---------------------------------------------------------------- usual_filters
    ('customers usual filters with exact shares and order',
     (SELECT value FROM f WHERE rel = 'customers' AND field = 'usual_filters')
         = '{"statements": 8, "calls": 213, "filters": [
              {"column": "deleted_at", "predicate": "is_null", "statements": 3, "calls": 80,
               "share_statements": 0.375, "share_calls": 0.3756},
              {"column": "id", "predicate": "eq", "statements": 2, "calls": 120,
               "share_statements": 0.25, "share_calls": 0.5634},
              {"column": "country_code", "predicate": "eq", "statements": 2, "calls": 45,
               "share_statements": 0.25, "share_calls": 0.2113},
              {"column": "role", "predicate": "eq", "statements": 1, "calls": 3,
               "share_statements": 0.125, "share_calls": 0.0141}]}'
     AND (SELECT confidence FROM f WHERE rel = 'customers' AND field = 'usual_filters') = 0.8::real
     AND (SELECT cardinality(evidence_ids) FROM f WHERE rel = 'customers' AND field = 'usual_filters') = 5),
    ('orders usual filters: OR leaves excluded, Q13 not counted',
     (SELECT value FROM f WHERE rel = 'orders' AND field = 'usual_filters')
         = '{"statements": 6, "calls": 61, "filters": [
              {"column": "placed_at", "predicate": "range", "statements": 2, "calls": 15,
               "share_statements": 0.3333, "share_calls": 0.2459},
              {"column": "status", "predicate": "eq", "statements": 1, "calls": 30,
               "share_statements": 0.1667, "share_calls": 0.4918},
              {"column": "status", "predicate": "in", "statements": 1, "calls": 8,
               "share_statements": 0.1667, "share_calls": 0.1311}]}'),
    ('order_items queried but never filtered: empty list, low confidence',
     (SELECT value FROM f WHERE rel = 'order_items' AND field = 'usual_filters')
         = '{"statements": 1, "calls": 8, "filters": []}'
     AND (SELECT confidence FROM f WHERE rel = 'order_items' AND field = 'usual_filters') = 0.5
     AND (SELECT cardinality(evidence_ids) FROM f WHERE rel = 'order_items' AND field = 'usual_filters') = 1),
    ('products filtered by category in its only statement',
     (SELECT value FROM f WHERE rel = 'products' AND field = 'usual_filters')
         = '{"statements": 1, "calls": 8, "filters": [{"column": "category", "predicate": "eq", "statements": 1,
              "calls": 8, "share_statements": 1, "share_calls": 1}]}'),
    ('views queried by the app have their own usual filters',
     (SELECT value -> 'filters' -> 0 ->> 'column' FROM f WHERE rel = 'active_customers' AND field = 'usual_filters')
         = 'country_code'
     AND (SELECT value -> 'filters' -> 0 ->> 'column' FROM f WHERE rel = 'order_summary' AND field = 'usual_filters')
         = 'status'),
    ('insert-only table has no usual filters',
     NOT EXISTS (SELECT 1 FROM f WHERE rel = 'order_events' AND field = 'usual_filters')),
    -- ---------------------------------------------------------------- column_usage
    ('orders.status: filtered twice, grouped once',
     (SELECT value FROM f WHERE rel = 'orders' AND col = 'status' AND field = 'column_usage')
         = '{"filter": {"statements": 2, "calls": 38}, "join": {"statements": 0, "calls": 0},
             "group_by": {"statements": 1, "calls": 5}, "order_by": {"statements": 0, "calls": 0},
             "filter_share": 0.3333}'),
    ('orders.placed_at: filtered and ordered',
     (SELECT value FROM f WHERE rel = 'orders' AND col = 'placed_at' AND field = 'column_usage')
         = '{"filter": {"statements": 2, "calls": 15}, "join": {"statements": 0, "calls": 0},
             "group_by": {"statements": 0, "calls": 0}, "order_by": {"statements": 1, "calls": 5},
             "filter_share": 0.3333}'),
    ('orders.payment_method: OR leaves count as usage, not as usual filter',
     (SELECT value -> 'filter' FROM f WHERE rel = 'orders' AND col = 'payment_method' AND field = 'column_usage')
         = '{"statements": 1, "calls": 5}'
     AND NOT EXISTS (SELECT 1 FROM e WHERE rel = 'orders' AND col = 'payment_method' AND type = 'query_filter')),
    ('customers.id: point lookups and both join sides',
     (SELECT value FROM f WHERE rel = 'customers' AND col = 'id' AND field = 'column_usage')
         = '{"filter": {"statements": 2, "calls": 120}, "join": {"statements": 5, "calls": 53},
             "group_by": {"statements": 0, "calls": 0}, "order_by": {"statements": 0, "calls": 0},
             "filter_share": 0.25}'),
    ('orders.customer_id: joined only',
     (SELECT value FROM f WHERE rel = 'orders' AND col = 'customer_id' AND field = 'column_usage')
         = '{"filter": {"statements": 0, "calls": 0}, "join": {"statements": 5, "calls": 53},
             "group_by": {"statements": 0, "calls": 0}, "order_by": {"statements": 0, "calls": 0},
             "filter_share": 0}'),
    ('order_items.product_id: joined and grouped',
     (SELECT value -> 'join' FROM f WHERE rel = 'order_items' AND col = 'product_id' AND field = 'column_usage')
         = '{"statements": 1, "calls": 8}'
     AND (SELECT value -> 'group_by' FROM f WHERE rel = 'order_items' AND col = 'product_id'
                                              AND field = 'column_usage') = '{"statements": 1, "calls": 8}'),
    ('unused columns get no usage fact',
     NOT EXISTS (SELECT 1 FROM f WHERE rel = 'customers' AND col = 'preferences' AND field = 'column_usage')),
    -- ---------------------------------------------------------------- joins
    ('customers.id = orders.customer_id: 5 statements of 3 kinds',
     (SELECT result - 'queryids' FROM e WHERE type = 'query_join' AND rel = 'customers'
                                         AND result -> 'with' ->> 'relation' = 'orders')
         = '{"columns": ["id"], "with": {"schema": "public", "relation": "orders", "columns": ["customer_id"]},
             "join_types": {"inner": 2, "semi": 2, "right": 1}, "statements": 5, "calls": 53}'
     AND (SELECT jsonb_array_length(result -> 'queryids') FROM e WHERE type = 'query_join' AND rel = 'customers')
         = 5),
    ('Q7 joins: order_items to orders and to products',
     (SELECT count(*) FROM e WHERE type = 'query_join' AND rel = 'order_items'
                              AND result -> 'join_types' = '{"inner": 1}' AND result -> 'calls' = '8'
                              AND ((result -> 'columns' = '["order_id"]' AND result -> 'with' ->> 'relation' = 'orders'
                                    AND result -> 'with' -> 'columns' = '["id"]')
                                OR (result -> 'columns' = '["product_id"]'
                                    AND result -> 'with' ->> 'relation' = 'products'
                                    AND result -> 'with' -> 'columns' = '["id"]'))) = 2
     AND (SELECT count(*) FROM e WHERE type = 'query_join') = 3),
    -- ---------------------------------------------------------------- views
    ('order_summary view joins: inner to customers, order_items right join orders',
     (SELECT jsonb_agg(result ORDER BY rel) FROM e WHERE type = 'view_join')
         = '[{"columns": ["id"], "with": {"schema": "public", "relation": "orders", "columns": ["customer_id"]},
              "join_type": "inner", "view": {"schema": "public", "relation": "order_summary"}},
             {"columns": ["order_id"], "with": {"schema": "public", "relation": "orders", "columns": ["id"]},
              "join_type": "right", "view": {"schema": "public", "relation": "order_summary"}}]'),
    ('active_customers view filters: live and active customers',
     (SELECT value FROM f WHERE rel = 'active_customers' AND field = 'view_filters')
         = '{"filters": [
              {"schema": "public", "relation": "customers", "column": "deleted_at", "predicate": "is_null"},
              {"schema": "public", "relation": "customers", "column": "is_active", "predicate": "is_true"}]}'
     AND (SELECT confidence FROM f WHERE rel = 'active_customers' AND field = 'view_filters') = 1
     AND (SELECT cardinality(evidence_ids) FROM f WHERE rel = 'active_customers' AND field = 'view_filters') = 2),
    ('monthly_revenue view filter: excluded statuses, through a derived table',
     (SELECT value FROM f WHERE rel = 'monthly_revenue' AND field = 'view_filters')
         = '{"filters": [{"schema": "public", "relation": "orders", "column": "status", "predicate": "not_in"}]}'),
    ('order_summary has no view filters, views add nothing to history evidence',
     NOT EXISTS (SELECT 1 FROM f WHERE rel = 'order_summary' AND field = 'view_filters')
     -- 3 views of the shop, plus profile_pending (Stage 4's unpopulated materialized view)
     AND (SELECT count(*) FROM s WHERE origin = 'view') = 4)
) AS t(check_name, ok);
