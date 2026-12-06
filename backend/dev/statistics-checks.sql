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
     NOT EXISTS (SELECT 1 FROM delveq.fact c WHERE c.stage = 'statistics' AND c.field = 'common_values' AND NOT EXISTS
                 (SELECT 1 FROM delveq.fact k WHERE k.column_id = c.column_id AND k.stage = 'statistics'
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
    ('PII patterns withhold MCVs of low columns: card numbers (Luhn), IBANs (mod 97)',
     (SELECT bool_and((result ->> 'mcv_withheld')::boolean AND result -> 'mcv' = 'null')
      FROM delveq.evidence WHERE stage = 'statistics' AND type = 'column_stats'
                             AND relation_name = 'profile_cases' AND column_name IN ('pay_ref', 'acct'))
     AND NOT EXISTS (SELECT 1 FROM f WHERE rel = 'profile_cases' AND col IN ('pay_ref', 'acct')
                                       AND field = 'common_values')),
    ('PII name hints withhold MCVs and ranges: birth_date, dob, api_token, home_street',
     NOT EXISTS (SELECT 1 FROM f WHERE (rel, col) IN (('customers', 'birth_date'), ('profile_cases', 'dob'),
                                                      ('profile_cases', 'api_token'), ('profile_cases', 'home_street'))
                                   AND field IN ('common_values', 'value_range'))
     AND (SELECT result ->> 'pii_hint' FROM delveq.evidence WHERE stage = 'statistics' AND type = 'column_stats'
                                                            AND relation_name = 'customers' AND column_name = 'birth_date')
         = 'birth_date'),
    ('no PII value of the sample data in any statistics evidence or fact (names without a hint excepted)',
     NOT EXISTS (SELECT 1 FROM (SELECT string_agg(result::text, ' ') AS x FROM delveq.evidence WHERE stage = 'statistics'
                                UNION ALL
                                SELECT string_agg(value::text, ' ') FROM delveq.fact WHERE stage = 'statistics') t
                 WHERE x ~ '@example\.com|@mail\.test|someone@|4111 1111|5555555555554444|378282246310005'
                    OR x ~ 'DE89370400440532013000|GB82 WEST|NL91ABNA|\+1 415 555|\+49 30|192\.168\.|Main Street'
                    OR x ~ '"1970-01-|"19[6-9][0-9]-[0-9]{2}-[0-9]{2}"')),
    ('the PII guard keeps ordinary low columns: time of day, status, currency',
     EXISTS (SELECT 1 FROM f WHERE rel = 'orders' AND col = 'local_cutoff' AND field = 'common_values')
     AND EXISTS (SELECT 1 FROM f WHERE rel = 'products' AND col = 'currency' AND field = 'common_values')
     AND EXISTS (SELECT 1 FROM f WHERE rel = 'profile_cases' AND col = 'remark' AND field = 'common_values')),
    ('arrays / json get no values: customers.tags',
     NOT EXISTS (SELECT 1 FROM f WHERE rel = 'customers' AND col = 'tags'
                                   AND field IN ('common_values', 'value_range')))
) AS t(check_name, ok);
