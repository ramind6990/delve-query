-- Checks for harvest Stage 5 (edges from declared FKs), run against our database after a harvest of
-- dev/sample-target.sql. Every row must say ok = true.
--   psql -h localhost -p 5440 -U delveq -d delveq -f dev/edge-checks.sql

WITH g AS (SELECT relation_name AS rel, child_columns AS cols, parent_relation_id, parent_schema_name AS pschema,
                  parent_relation_name AS prel, parent_columns AS pcols, kind, cardinality, status, confidence,
                  evidence_ids, note
           FROM delveq.edge WHERE datasource = 'delveq-ds-sample' AND stage = 'edges')
SELECT * FROM (VALUES
    -- invariants
    ('one edge per declared FK',
     (SELECT count(*) FROM g) = (SELECT count(*) FROM delveq.catalog_constraint
                                 WHERE datasource = 'delveq-ds-sample' AND type = 'foreign_key')),
    ('every cited evidence exists and is catalog evidence of the child relation',
     NOT EXISTS (SELECT 1 FROM delveq.edge x, unnest(x.evidence_ids) i
                 LEFT JOIN delveq.evidence e ON e.id = i
                 WHERE e.id IS NULL OR e.stage <> 'catalog' OR e.relation_id <> x.child_relation_id)),
    ('all declared, active, confidence 1.0; columns line up',
     NOT EXISTS (SELECT 1 FROM g WHERE kind <> 'declared' OR status <> 'active' OR confidence <> 1.0
                                    OR cardinality(cols) <> cardinality(pcols))),
    ('no edge from query or view joins',
     (SELECT count(*) FROM g WHERE rel = 'order_items' AND prel = 'orders') = 1),
    -- cases
    ('orders.customer_id -> customers.id, N:1',
     EXISTS (SELECT 1 FROM g WHERE rel = 'orders' AND cols = '{customer_id}' AND prel = 'customers'
                                AND pcols = '{id}' AND cardinality = 'many_to_one' AND parent_relation_id IS NOT NULL
                                AND cardinality(evidence_ids) = 1)),
    ('order_items.order_id: part of the PK only, N:1',
     (SELECT cardinality FROM g WHERE rel = 'order_items' AND cols = '{order_id}') = 'many_to_one'),
    ('cat_profiles.case_id is its PK: 1:1, cites the key evidence too',
     EXISTS (SELECT 1 FROM g WHERE rel = 'cat_profiles' AND cols = '{case_id}' AND prel = 'cat_cases'
                                AND cardinality = 'one_to_one' AND cardinality(evidence_ids) = 2)),
    ('composite FK stays one edge with columns in order',
     EXISTS (SELECT 1 FROM g WHERE rel = 'cat_cases' AND cols = '{head_region,head_code}' AND prel = 'cat_heads'
                                AND pcols = '{region,code}')),
    ('self reference',
     EXISTS (SELECT 1 FROM g WHERE rel = 'cat_cases' AND cols = '{parent_id}' AND prel = 'cat_cases')),
    ('NOT VALID FK still an edge at 1.0',
     EXISTS (SELECT 1 FROM g WHERE rel = 'cat_cases' AND cols = '{customer_id}' AND prel = 'customers'
                                AND confidence = 1.0)),
    ('parent outside the collected schemas: names kept, no id, note',
     EXISTS (SELECT 1 FROM g WHERE rel = 'customers' AND cols = '{sales_rep_id}' AND pschema = 'crm'
                                AND prel = 'sales_reps' AND pcols = '{id}' AND parent_relation_id IS NULL
                                AND note = 'parent outside the collected schemas')),
    ('partitioned child: order_events.order_id -> orders.id',
     EXISTS (SELECT 1 FROM g WHERE rel = 'order_events' AND cols = '{order_id}' AND prel = 'orders'))
) AS t(check_name, ok);
