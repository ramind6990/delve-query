-- Checks for Stage 2 (statistics), run against our database after a harvest of dev/sample-target.sql.
-- Every row must say ok = true.
--   psql -h localhost -p 5440 -U delveq -d delveq -f dev/statistics-checks.sql

WITH f AS (SELECT relation_name AS rel, column_name AS col, field, value, confidence, evidence_ids
           FROM delveq.fact WHERE datasource = 'delveq-ds-sample' AND stage = 'statistics')
SELECT * FROM (VALUES
    -- invariants
    ('every cited evidence exists',
     NOT EXISTS (SELECT 1 FROM delveq.fact x, unnest(x.evidence_ids) i
                 WHERE NOT EXISTS (SELECT 1 FROM delveq.evidence e WHERE e.id = i))),
    ('a fact cites evidence of its own relation only',
     NOT EXISTS (SELECT 1 FROM delveq.fact x, unnest(x.evidence_ids) i JOIN delveq.evidence e ON e.id = i
                 WHERE x.stage = 'statistics' AND e.relation_id IS DISTINCT FROM x.relation_id)),
    ('one fact per subject and field',
     NOT EXISTS (SELECT 1 FROM delveq.fact GROUP BY relation_id, column_id, stage, field HAVING count(*) > 1)),
    ('every non-view relation has table_stats',
     NOT EXISTS (SELECT 1 FROM delveq.catalog_relation r WHERE r.kind <> 'view' AND NOT EXISTS
                 (SELECT 1 FROM delveq.evidence e WHERE e.relation_id = r.id AND e.type = 'table_stats'))),
    ('every evidence subject resolved',
     NOT EXISTS (SELECT 1 FROM delveq.evidence WHERE stage = 'statistics'
                 AND (relation_id IS NULL OR (column_name IS NOT NULL AND column_id IS NULL)))),
    ('common_values only on low columns',
     NOT EXISTS (SELECT 1 FROM delveq.fact c WHERE c.field = 'common_values' AND NOT EXISTS
                 (SELECT 1 FROM delveq.fact k WHERE k.column_id = c.column_id
                                              AND k.field = 'cardinality_class' AND k.value = '"low"'))),
    -- table facts
    ('customers 2000 rows, updated',
     (SELECT value FROM f WHERE rel = 'customers' AND col IS NULL AND field = 'row_count') = '2000'
     AND (SELECT value FROM f WHERE rel = 'customers' AND col IS NULL AND field = 'write_pattern') = '"updated"'),
    ('order_events 54900 rows over partitions, append_only',
     (SELECT value FROM f WHERE rel = 'order_events' AND col IS NULL AND field = 'row_count') = '54900'
     AND (SELECT value FROM f WHERE rel = 'order_events' AND col IS NULL AND field = 'write_pattern') = '"append_only"'),
    ('order_items append_only, products no_writes',
     (SELECT value FROM f WHERE rel = 'order_items' AND col IS NULL AND field = 'write_pattern') = '"append_only"'
     AND (SELECT value FROM f WHERE rel = 'products' AND col IS NULL AND field = 'write_pattern') = '"no_writes"'),
    -- column facts
    ('orders.status low with exact complete values',
     (SELECT value FROM f WHERE rel = 'orders' AND col = 'status' AND field = 'cardinality_class') = '"low"'
     AND (SELECT value FROM f WHERE rel = 'orders' AND col = 'status' AND field = 'common_values')
         = '{"values": [["delivered", 0.45], ["shipped", 0.2], ["paid", 0.15], ["pending", 0.12],
                        ["canceled", 0.05], ["refunded", 0.03]], "complete": true}'),
    ('customers.country_code DE 40 %',
     (SELECT value -> 'values' -> 0 FROM f WHERE rel = 'customers' AND col = 'country_code'
                                           AND field = 'common_values') = '["DE", 0.4]'),
    ('customers.deleted_at 97 % null',
     (SELECT value FROM f WHERE rel = 'customers' AND col = 'deleted_at' AND field = 'null_fraction') = '0.97'),
    ('customers.email unique, no values stored',
     (SELECT value FROM f WHERE rel = 'customers' AND col = 'email' AND field = 'cardinality_class') = '"unique"'
     AND NOT EXISTS (SELECT 1 FROM f WHERE rel = 'customers' AND col = 'email' AND field = 'common_values')),
    ('orders.customer_id 2000 distinct, medium',
     (SELECT value FROM f WHERE rel = 'orders' AND col = 'customer_id' AND field = 'distinct_count') = '2000'
     AND (SELECT value FROM f WHERE rel = 'orders' AND col = 'customer_id' AND field = 'cardinality_class') = '"medium"'),
    ('negative n_distinct: products.weight_kg 40 distinct, cites row_count evidence, complete values',
     (SELECT value FROM f WHERE rel = 'products' AND col = 'weight_kg' AND field = 'distinct_count') = '40'
     AND (SELECT cardinality(evidence_ids) FROM f WHERE rel = 'products' AND col = 'weight_kg'
                                                    AND field = 'distinct_count') = 2
     AND (SELECT value -> 'complete' FROM f WHERE rel = 'products' AND col = 'weight_kg'
                                             AND field = 'common_values') = 'true'),
    ('orders.payment_method 10 % null',
     (SELECT value FROM f WHERE rel = 'orders' AND col = 'payment_method' AND field = 'null_fraction') = '0.1'),
    ('orders.placed_at range in UTC',
     (SELECT value FROM f WHERE rel = 'orders' AND col = 'placed_at' AND field = 'value_range')
         = '{"min": "2025-01-01 00:33:00+00", "max": "2026-11-19 12:00:00+00"}'),
    ('range includes MCV-only values: customers.credit_limit 0..4900',
     (SELECT value FROM f WHERE rel = 'customers' AND col = 'credit_limit' AND field = 'value_range')
         = '{"min": 0.00, "max": 4900.00}'),
    ('all-null column: distinct 0, no class',
     (SELECT value FROM f WHERE rel = 'orders' AND col = 'delivery_window' AND field = 'distinct_count') = '0'
     AND NOT EXISTS (SELECT 1 FROM f WHERE rel = 'orders' AND col = 'delivery_window'
                                       AND field = 'cardinality_class')),
    ('arrays / json get no values: customers.tags',
     NOT EXISTS (SELECT 1 FROM f WHERE rel = 'customers' AND col = 'tags'
                                   AND field IN ('common_values', 'value_range')))
) AS t(check_name, ok);
