-- Checks for Stage 1b (catalog evidence and facts), run against our database after a harvest of
-- dev/sample-target.sql. Every row must say ok = true.
--   psql -h localhost -p 5440 -U delveq -d delveq -f dev/catalog-checks.sql

WITH f AS (SELECT relation_name AS rel, column_name AS col, field, value, confidence, evidence_ids
           FROM delveq.fact WHERE datasource = 'delveq-ds-sample' AND stage = 'catalog'),
     ev AS (SELECT relation_name AS rel, column_name AS col, type, result
            FROM delveq.evidence WHERE datasource = 'delveq-ds-sample' AND stage = 'catalog')
SELECT * FROM (VALUES
    -- invariants
    ('every cited evidence exists and belongs to the same relation',
     NOT EXISTS (SELECT 1 FROM delveq.fact x, unnest(x.evidence_ids) i
                 LEFT JOIN delveq.evidence e ON e.id = i
                 WHERE x.stage = 'catalog' AND (e.id IS NULL OR e.relation_id IS DISTINCT FROM x.relation_id))),
    ('one fact per subject and field',
     NOT EXISTS (SELECT 1 FROM delveq.fact WHERE stage = 'catalog'
                 GROUP BY relation_id, column_id, field HAVING count(*) > 1)),
    ('every relation has table_catalog, every column column_catalog',
     NOT EXISTS (SELECT 1 FROM delveq.catalog_relation r WHERE NOT EXISTS
                 (SELECT 1 FROM delveq.evidence e WHERE e.relation_id = r.id AND e.column_id IS NULL
                                                    AND e.type = 'table_catalog'))
     AND NOT EXISTS (SELECT 1 FROM delveq.catalog_column c WHERE NOT EXISTS
                 (SELECT 1 FROM delveq.evidence e WHERE e.column_id = c.id AND e.type = 'column_catalog'))),
    ('every FK has declared_fk, every CHECK has check_constraint',
     (SELECT count(*) FROM delveq.catalog_constraint WHERE type = 'foreign_key')
         = (SELECT count(*) FROM ev WHERE type = 'declared_fk')
     AND (SELECT count(*) FROM delveq.catalog_constraint WHERE type = 'check')
         = (SELECT count(*) FROM ev WHERE type = 'check_constraint')),
    ('key_membership exactly on columns of a table_keys key',
     NOT EXISTS (SELECT 1 FROM delveq.catalog_column c
                 WHERE EXISTS (SELECT 1 FROM delveq.fact t, jsonb_array_elements(t.value -> 'keys') k
                               WHERE t.relation_id = c.relation_id AND t.field = 'table_keys'
                                 AND k -> 'columns' ? c.column_name)
                       <> EXISTS (SELECT 1 FROM delveq.fact x WHERE x.column_id = c.id
                                                                AND x.field = 'key_membership'))),
    ('no empty key_membership',
     NOT EXISTS (SELECT 1 FROM f WHERE field = 'key_membership' AND value = '{"keys": []}')),
    ('all catalog facts have confidence 1.0',
     NOT EXISTS (SELECT 1 FROM f WHERE confidence <> 1.0)),
    -- keys
    ('orders: PK then unique order_number',
     (SELECT value FROM f WHERE rel = 'orders' AND col IS NULL AND field = 'table_keys')
         = '{"keys": [{"kind": "primary_key", "name": "orders_pkey", "columns": ["id"], "origin": "constraint", "predicate": null},
                      {"kind": "unique", "name": "orders_order_number_key", "columns": ["order_number"], "origin": "constraint", "predicate": null}]}'),
    ('order_items.order_id: position 1 of the PK and of the unique key',
     (SELECT value FROM f WHERE rel = 'order_items' AND col = 'order_id' AND field = 'key_membership')
         = '{"keys": [{"kind": "primary_key", "name": "order_items_pkey", "columns": ["order_id", "line_no"], "origin": "constraint", "predicate": null, "position": 1},
                      {"kind": "unique", "name": "order_items_order_product_key", "columns": ["order_id", "product_id"], "origin": "constraint", "predicate": null, "position": 1}]}'),
    ('column in no key: no key_membership',
     NOT EXISTS (SELECT 1 FROM f WHERE rel = 'orders' AND col = 'notes' AND field = 'key_membership')),
    ('unique index without constraint is a key (origin index), constraint-backed index not repeated',
     (SELECT value -> 'keys' FROM f WHERE rel = 'cat_cases' AND col = 'ext_code' AND field = 'key_membership')
         = '[{"kind": "unique", "name": "cat_cases_ext_code_idx", "columns": ["ext_code"], "origin": "index", "predicate": null, "position": 1}]'
     AND (SELECT jsonb_array_length(value -> 'keys') FROM f WHERE rel = 'customers' AND col = 'email'
                                                             AND field = 'key_membership') = 1),
    ('partial unique index keeps its predicate',
     (SELECT value -> 'keys' -> 0 ->> 'predicate' FROM f WHERE rel = 'cat_cases' AND col = 'slug'
                                                          AND field = 'key_membership') = 'slug IS NOT NULL'),
    ('expression unique index is no key: products.category in no key',
     NOT EXISTS (SELECT 1 FROM f WHERE rel = 'products' AND col = 'category' AND field = 'key_membership')),
    ('materialized view unique index is a key',
     (SELECT value -> 'keys' -> 0 ->> 'name' FROM f WHERE rel = 'monthly_revenue' AND col IS NULL
                                                      AND field = 'table_keys') = 'monthly_revenue_month_status_idx'),
    ('partitioned parent PK spans the partition key',
     (SELECT value -> 'keys' -> 0 -> 'columns' FROM f WHERE rel = 'order_events' AND col IS NULL
                                                       AND field = 'table_keys') = '["id", "created_at"]'),
    -- allowed values
    ('orders.status: enum labels in declared order',
     (SELECT value FROM f WHERE rel = 'orders' AND col = 'status' AND field = 'allowed_values')
         = '{"values": ["pending", "paid", "shipped", "delivered", "canceled", "refunded"], "source": "enum", "complete": true}'),
    ('products.category and currency: CHECK lists',
     (SELECT value FROM f WHERE rel = 'products' AND col = 'category' AND field = 'allowed_values')
         = '{"values": ["books", "electronics", "garden", "toys"], "source": "check", "complete": true}'
     AND (SELECT value -> 'values' FROM f WHERE rel = 'products' AND col = 'currency' AND field = 'allowed_values')
         = '["EUR", "USD", "GBP"]'),
    ('enum array: element values',
     (SELECT value FROM f WHERE rel = 'products' AND col = 'allowed_methods' AND field = 'allowed_values')
         = '{"values": ["card", "paypal", "bank_transfer", "voucher"], "source": "enum", "complete": true, "elements": true}'),
    ('OR chain CHECK',
     (SELECT value -> 'values' FROM f WHERE rel = 'cat_cases' AND col = 'level' AND field = 'allowed_values')
         = '["low", "mid", "high"]'),
    ('enum + list CHECK: intersection; enum + other CHECK: enum only',
     (SELECT value FROM f WHERE rel = 'cat_cases' AND col = 'phase' AND field = 'allowed_values')
         = '{"values": ["pending", "paid"], "source": "enum_check", "complete": true}'
     AND (SELECT cardinality(evidence_ids) FROM f WHERE rel = 'cat_cases' AND col = 'phase'
                                                  AND field = 'allowed_values') = 2
     AND (SELECT value ->> 'source' FROM f WHERE rel = 'cat_cases' AND col = 'status'
                                             AND field = 'allowed_values') = 'enum'),
    ('NOT VALID list CHECK: values on the evidence, no fact',
     (SELECT result -> 'values' FROM ev WHERE rel = 'cat_cases' AND type = 'check_constraint'
                                         AND result ->> 'constraint' = 'cat_cases_tier_check') = '["gold", "silver"]'
     AND (SELECT result -> 'validated' FROM ev WHERE rel = 'cat_cases' AND type = 'check_constraint'
                                              AND result ->> 'constraint' = 'cat_cases_tier_check') = 'false'
     AND NOT EXISTS (SELECT 1 FROM f WHERE rel = 'cat_cases' AND col = 'tier' AND field = 'allowed_values')),
    ('regex / range / multi-column CHECKs: no list, multi-column on the relation',
     NOT EXISTS (SELECT 1 FROM f WHERE field = 'allowed_values' AND (rel, col) IN
                 (('customers', 'country_code'), ('orders', 'discount_pct'), ('products', 'rating'),
                  ('orders', 'order_number'), ('products', 'stock')))
     AND (SELECT col IS NULL AND result -> 'values' = 'null' FROM ev
          WHERE type = 'check_constraint' AND result ->> 'constraint' = 'orders_shipped_after_placed')),
    -- comments and column evidence
    ('comments on tables, views and columns',
     (SELECT value FROM f WHERE rel = 'customers' AND col IS NULL AND field = 'comment')
         = '"People and companies that buy from the shop"'
     AND (SELECT value FROM f WHERE rel = 'active_customers' AND col IS NULL AND field = 'comment')
         = '"Live, active customers"'
     AND (SELECT value FROM f WHERE rel = 'cat_cases' AND col = 'ext_code' AND field = 'comment')
         = '"Code in the partner system"'
     AND NOT EXISTS (SELECT 1 FROM f WHERE rel = 'orders' AND col = 'notes' AND field = 'comment')),
    ('column_catalog: definition and indexes',
     (SELECT result - 'indexes' FROM ev WHERE rel = 'products' AND col = 'price' AND type = 'column_catalog')
         = '{"data_type": "numeric(12,2)", "is_array": false, "enum": null, "not_null": false, "default_expr": null,
             "is_identity": false, "generated_expr": "((price_cents)::numeric / 100.0)", "comment": null}'
     AND (SELECT result -> 'indexes' FROM ev WHERE rel = 'orders' AND col = 'placed_at' AND type = 'column_catalog')
         = '[{"name": "orders_customer_placed_idx", "position": 2, "unique": false, "partial": false, "method": "btree"},
             {"name": "orders_open_idx", "position": 1, "unique": false, "partial": true, "method": "btree"}]'),
    ('declared_fk: NOT VALID and uncollected parent recorded',
     (SELECT result -> 'validated' FROM ev WHERE type = 'declared_fk'
                                          AND result ->> 'constraint' = 'cat_cases_customer_fk') = 'false'
     AND (SELECT result -> 'ref_collected' FROM ev WHERE type = 'declared_fk'
                                              AND result ->> 'constraint' = 'customers_sales_rep_id_fkey') = 'false')
) AS t(check_name, ok);
