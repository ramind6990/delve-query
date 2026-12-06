-- Checks for Stage 4 (profiling), run against our database after a harvest of dev/sample-target.sql.
-- Every row must say ok = true.
--   psql -h localhost -p 5440 -U delveq -d delveq -f dev/profiling-checks.sql

WITH f AS (SELECT relation_name AS rel, column_name AS col, field, value, confidence, evidence_ids
           FROM delveq.fact WHERE datasource = 'delveq-ds-sample' AND stage = 'profiling'),
     e AS (SELECT relation_name AS rel, column_name AS col, type, result
           FROM delveq.evidence WHERE datasource = 'delveq-ds-sample' AND stage = 'profiling'),
     p AS (SELECT rel, col, result AS r FROM e WHERE type = 'column_profile'),
     t AS (SELECT rel, result AS r FROM e WHERE type = 'table_sample'),
     -- pii / exposure / confidence of a column in one row
     c AS (SELECT rel, col,
                  max(value::text) FILTER (WHERE field = 'pii')::jsonb AS pii,
                  max(value #>> '{}') FILTER (WHERE field = 'exposure') AS exposure,
                  max(confidence) FILTER (WHERE field = 'pii')::numeric AS pii_conf
           FROM f GROUP BY rel, col),
     -- every profiling evidence and fact as text, to search for leaked values
     txt AS (SELECT string_agg(result::text, ' ') AS all_text FROM e
             UNION ALL SELECT string_agg(value::text, ' ') FROM f)
SELECT * FROM (VALUES
    -- ------------------------------------------------------------ invariants
    ('every cited evidence exists, of the same relation',
     NOT EXISTS (SELECT 1 FROM delveq.fact x, unnest(x.evidence_ids) i
                 LEFT JOIN delveq.evidence ev ON ev.id = i
                 WHERE x.stage = 'profiling' AND (ev.id IS NULL OR ev.relation_id IS DISTINCT FROM x.relation_id))),
    ('one fact per subject and field',
     NOT EXISTS (SELECT 1 FROM delveq.fact WHERE stage = 'profiling'
                 GROUP BY relation_id, column_id, field HAVING count(*) > 1)),
    ('every evidence subject resolved',
     NOT EXISTS (SELECT 1 FROM delveq.evidence WHERE stage = 'profiling'
                 AND (relation_id IS NULL OR (column_name IS NOT NULL AND column_id IS NULL)))),
    ('every non-view relation has one table_sample',
     NOT EXISTS (SELECT 1 FROM delveq.catalog_relation r WHERE r.kind <> 'view' AND 1 <> (
                 SELECT count(*) FROM delveq.evidence ev WHERE ev.relation_id = r.id AND ev.type = 'table_sample'))),
    ('every column of a sampled relation has a profile, pii and exposure',
     NOT EXISTS (SELECT 1 FROM delveq.catalog_column cc
                 JOIN delveq.evidence ts ON ts.relation_id = cc.relation_id AND ts.type = 'table_sample'
                 WHERE ts.result ->> 'error' IS NULL AND (
                     NOT EXISTS (SELECT 1 FROM delveq.evidence ev WHERE ev.column_id = cc.id AND ev.type = 'column_profile')
                     OR 2 <> (SELECT count(*) FROM delveq.fact x WHERE x.column_id = cc.id AND x.stage = 'profiling'
                                                                  AND x.field IN ('pii', 'exposure'))))),
    ('a failed relation has no column profile',
     NOT EXISTS (SELECT 1 FROM t JOIN p USING (rel) WHERE t.r ? 'error')),
    ('shares and confidences within 0..1',
     NOT EXISTS (SELECT 1 FROM e, jsonb_path_query(e.result, 'lax $.**.share') s WHERE s::numeric NOT BETWEEN 0 AND 1)
     AND NOT EXISTS (SELECT 1 FROM e, jsonb_path_query(e.result, 'lax $.signals.*') s
                     WHERE s::numeric NOT BETWEEN 0 AND 1)
     AND NOT EXISTS (SELECT 1 FROM f WHERE confidence NOT BETWEEN 0 AND 1)),
    -- ------------------------------------------------------------ privacy (the point of this stage)
    ('PII columns are shape_only',
     NOT EXISTS (SELECT 1 FROM c WHERE (pii ->> 'pii')::boolean AND exposure <> 'shape_only')),
    ('a withheld column returns no values, examples, number range or prefix, at any level',
     NOT EXISTS (SELECT 1 FROM p WHERE (r ->> 'values_withheld')::boolean AND (
                 jsonb_path_exists(r, 'lax $.**.values') OR jsonb_path_exists(r, 'lax $.examples')
                 OR jsonb_path_exists(r, 'lax $.**.numbers.min') OR jsonb_path_exists(r, 'lax $.**.numbers.median')
                 OR jsonb_path_exists(r, 'lax $.**.prefix')))),
    ('shape_only columns get no common_values or example_values from this stage',
     NOT EXISTS (SELECT 1 FROM c JOIN f USING (rel, col)
                 WHERE c.exposure = 'shape_only' AND f.field IN ('common_values', 'example_values'))),
    ('no PII value of the sample appears in any profiling evidence or fact',
     NOT EXISTS (SELECT 1 FROM txt WHERE all_text ~ 'customer[0-9]+@example\.com|user[0-9]+@mail\.test|someone@example'
                                      OR all_text ~ '4111 1111|5555555555554444|DE89370400440532013000|GB82 WEST'
                                      OR all_text ~ '\+1 415 555|\+49 30|192\.168\.|10\.0\.[0-9]+\.[0-9]+'
                                      OR all_text ~ 'Customer [0-9]+"|Main Street|City [0-9]+|08:00:2b'
                                      OR all_text ~ 'parcel|lorem|@x\.test|[cr][0-9]+@mail')),
    ('masks hold only ASCII placeholders and punctuation (no letters or digits of the value)',
     NOT EXISTS (SELECT 1 FROM e, jsonb_path_query(e.result, 'lax $.**.masks[*][0]') m
                 WHERE m #>> '{}' !~ '^[ -/:-@[-`{-~Aa9*]*$')),
    -- ------------------------------------------------------------ sampling
    ('customers read in full (full_scan), orders by TABLESAMPLE SYSTEM with seed',
     (SELECT r ->> 'method' FROM t WHERE rel = 'customers') = 'full'
     AND (SELECT (r ->> 'full_scan')::boolean FROM p WHERE rel = 'customers' AND col = 'email')
     AND (SELECT r ->> 'method' FROM t WHERE rel = 'orders') = 'system'
     AND (SELECT (r ->> 'seed')::int FROM t WHERE rel = 'orders') = 42
     AND (SELECT (r ->> 'rows_sampled')::int FROM t WHERE rel = 'orders') BETWEEN 5000 AND 10000
     AND NOT (SELECT (r ->> 'full_scan')::boolean FROM p WHERE rel = 'orders' AND col = 'id')),
    ('partitioned order_events sampled through its parent',
     (SELECT r ->> 'method' FROM t WHERE rel = 'order_events') = 'system'
     AND (SELECT (r ->> 'rows_sampled')::int FROM t WHERE rel = 'order_events') > 5000),
    ('wide table: 120 columns cap the sample at 8333 rows, then SYSTEM',
     (SELECT r ->> 'method' FROM t WHERE rel = 'profile_wide') = 'system'
     AND (SELECT (r ->> 'row_limit')::int FROM t WHERE rel = 'profile_wide') = 8333
     AND (SELECT (r ->> 'rows_sampled')::int FROM t WHERE rel = 'profile_wide') <= 8333
     AND (SELECT count(*) FROM p WHERE rel = 'profile_wide') = 120),
    ('no row estimate (partitioned, no partitions): head, 0 rows, columns shape_only',
     (SELECT r ->> 'method' FROM t WHERE rel = 'profile_empty') = 'head'
     AND (SELECT (r ->> 'rows_sampled')::int FROM t WHERE rel = 'profile_empty') = 0
     AND (SELECT bool_and(exposure = 'shape_only') FROM c WHERE rel = 'profile_empty')),
    ('awkward names (spaces, case, quotes, a column named s) are profiled',
     (SELECT r ->> 'error' FROM t WHERE rel = 'Profile Odd') IS NULL
     AND (SELECT array_agg(col ORDER BY col COLLATE "C") FROM p WHERE rel = 'Profile Odd') = ARRAY['Mixed Case', 'key', 'quo"te', 's']),
    ('unpopulated materialized view: error recorded, stage goes on',
     (SELECT r ->> 'error' FROM t WHERE rel = 'profile_pending') LIKE '%has not been populated%'),
    -- ------------------------------------------------------------ PII detection
    ('email by pattern and name: customers.email, strong',
     (SELECT pii FROM c WHERE rel = 'customers' AND col = 'email') = '{"pii": true, "kinds": ["email"]}'
     AND (SELECT pii_conf FROM c WHERE rel = 'customers' AND col = 'email') = 0.9
     AND (SELECT value FROM f WHERE rel = 'customers' AND col = 'email' AND field = 'value_formats')
         = '{"formats": [{"share": 1.0000, "format": "email"}]}'),
    ('email by pattern only: profile_cases.contact',
     (SELECT pii FROM c WHERE rel = 'profile_cases' AND col = 'contact') = '{"pii": true, "kinds": ["email"]}'
     AND (SELECT pii_conf FROM c WHERE rel = 'profile_cases' AND col = 'contact') = 0.9),
    ('phone, IP, card (Luhn), IBAN (mod 97) by pattern only, strong',
     (SELECT array_agg(pii -> 'kinds' ->> 0 ORDER BY col) FROM c
      WHERE rel = 'profile_cases' AND col IN ('reach', 'origin', 'pay_ref', 'acct') AND pii_conf = 0.9)
         = ARRAY['bank_account', 'ip_address', 'payment_card', 'phone']),
    ('name hints: secret, person_name, address, birth_date; hint alone is 0.6',
     (SELECT array_agg(pii -> 'kinds' ->> 0 ORDER BY col) FROM c
      WHERE rel = 'profile_cases' AND col IN ('api_token', 'customer_name', 'home_street', 'dob') AND pii_conf = 0.6)
         = ARRAY['secret', 'person_name', 'birth_date', 'address']
     AND (SELECT pii FROM c WHERE rel = 'customers' AND col = 'full_name') = '{"pii": true, "kinds": ["person_name"]}'
     AND (SELECT pii FROM c WHERE rel = 'customers' AND col = 'birth_date') = '{"pii": true, "kinds": ["birth_date"]}'),
    ('type hints: inet → ip_address, macaddr → device_id (a MAC is not an IPv6 address)',
     (SELECT pii FROM c WHERE rel = 'orders' AND col = 'client_ip') = '{"pii": true, "kinds": ["ip_address"]}'
     AND (SELECT pii FROM c WHERE rel = 'profile_cases' AND col = 'device') = '{"pii": true, "kinds": ["device_id"]}'),
    ('JSON: key hint (shipping_address.city), nested key hint + pattern (doc.customer.email), email-like keys (dyn)',
     (SELECT pii FROM c WHERE rel = 'orders' AND col = 'shipping_address') = '{"pii": true, "kinds": ["address"]}'
     AND (SELECT value -> 'paths' -> 0 ->> 'pii' FROM f WHERE rel = 'orders' AND col = 'shipping_address'
                                                         AND field = 'json_keys') = 'address'
     AND (SELECT pii FROM c WHERE rel = 'profile_cases' AND col = 'doc') = '{"pii": true, "kinds": ["email"]}'
     AND (SELECT pii FROM c WHERE rel = 'profile_cases' AND col = 'dyn') = '{"pii": true, "kinds": ["email"]}'),
    ('array of emails: profile_cases.recipients',
     (SELECT pii FROM c WHERE rel = 'profile_cases' AND col = 'recipients') = '{"pii": true, "kinds": ["email"]}'),
    ('one stray email in 3000 values: not PII, but values withheld (remark)',
     (SELECT pii FROM c WHERE rel = 'profile_cases' AND col = 'remark') = '{"pii": false, "kinds": []}'
     AND (SELECT exposure FROM c WHERE rel = 'profile_cases' AND col = 'remark') = 'shape_only'
     AND (SELECT r -> 'signals' FROM p WHERE rel = 'profile_cases' AND col = 'remark') = '{"email": 0.0003}'),
    ('known gap: person names without a hint are not detected (label)',
     (SELECT pii FROM c WHERE rel = 'profile_cases' AND col = 'label') = '{"pii": false, "kinds": []}'),
    ('no false positives on ordinary columns',
     NOT EXISTS (SELECT 1 FROM c WHERE (rel, col) IN (('products', 'name'), ('products', 'sku'), ('orders', 'order_number'),
                                                      ('orders', 'status'), ('customers', 'public_id'), ('orders', 'placed_at'),
                                                      ('orders', 'local_cutoff'), ('profile_cases', 'website'),
                                                      ('profile_cases', 'ext_uuid'), ('profile_cases', 'happened_on'),
                                                      ('profile_cases', 'stripe_customer_id'), ('profile_cases', 'meta'),
                                                      ('profile_cases', 'code_text'), ('profile_cases', 'memo'))
                                 AND (pii ->> 'pii')::boolean)),
    -- ------------------------------------------------------------ exposure levels
    ('values: low cardinality per Stage 2 (country_code cites Stage 2 too), bool, enum',
     (SELECT exposure FROM c WHERE rel = 'customers' AND col = 'country_code') = 'values'
     AND (SELECT cardinality(evidence_ids) FROM f WHERE rel = 'customers' AND col = 'country_code'
                                                    AND field = 'exposure') = 2
     AND (SELECT exposure FROM c WHERE rel = 'order_items' AND col = 'gift_wrap') = 'values'
     AND (SELECT exposure FROM c WHERE rel = 'orders' AND col = 'status') = 'values'),
    ('values without Stage 2 (never analyzed): profile_unanalyzed.state, sample common_values complete',
     (SELECT exposure FROM c WHERE rel = 'profile_unanalyzed' AND col = 'state') = 'values'
     AND (SELECT value FROM f WHERE rel = 'profile_unanalyzed' AND col = 'state' AND field = 'common_values')
         = '{"values": [["closed", 0.5000], ["open", 0.5000]], "complete": true}'),
    ('examples: codes and ids, 5 examples, cut to 200 chars',
     (SELECT exposure FROM c WHERE rel = 'orders' AND col = 'order_number') = 'examples'
     AND (SELECT jsonb_array_length(value -> 'examples') FROM f WHERE rel = 'orders' AND col = 'order_number'
                                                                AND field = 'example_values') = 5
     AND (SELECT bool_and(x #>> '{}' ~ '^ORD-[0-9]{4}-[0-9]{6}$') FROM f, jsonb_array_elements(f.value -> 'examples') x
          WHERE rel = 'orders' AND col = 'order_number' AND field = 'example_values')
     AND (SELECT exposure FROM c WHERE rel = 'profile_cases' AND col = 'stripe_customer_id') = 'examples'
     AND (SELECT exposure FROM c WHERE rel = 'customers' AND col = 'public_id') = 'examples'
     AND NOT EXISTS (SELECT 1 FROM f, jsonb_array_elements(f.value -> 'examples') x
                     WHERE field = 'example_values' AND length(x::text) > 210)),
    ('shape_only: free text (memo, long_text), opaque types, all-null columns',
     (SELECT array_agg(col ORDER BY col) FROM c WHERE rel = 'profile_cases' AND exposure = 'shape_only'
                                               AND NOT (pii ->> 'pii')::boolean)
         = ARRAY['empty_col', 'long_text', 'memo', 'remark']
     AND (SELECT (r ->> 'free_text')::boolean FROM p WHERE rel = 'profile_cases' AND col = 'memo')
     AND (SELECT exposure FROM c WHERE rel = 'products' AND col = 'image') = 'shape_only'
     AND (SELECT exposure FROM c WHERE rel = 'products' AND col = 'search') = 'shape_only'
     AND (SELECT exposure FROM c WHERE rel = 'orders' AND col = 'delivery_window') = 'shape_only'),
    -- ------------------------------------------------------------ formats, masks, lengths
    ('formats of text columns',
     (SELECT jsonb_object_agg(col, value -> 'formats' -> 0 ->> 'format') FROM f
      WHERE rel = 'profile_cases' AND field = 'value_formats'
        AND col IN ('stripe_customer_id', 'code_text', 'website', 'ext_uuid', 'happened_on', 'blank_col'))
         = '{"stripe_customer_id": "prefixed_id", "code_text": "numeric_text", "website": "url",
             "ext_uuid": "uuid", "happened_on": "iso_date", "blank_col": "blank"}'),
    ('prefix of prefixed ids (stripe cus_, order ORD-), none for bank_transfer',
     (SELECT r #>> '{cell,strings,prefix,value}' FROM p WHERE rel = 'profile_cases' AND col = 'stripe_customer_id') = 'cus_'
     AND (SELECT r #>> '{cell,strings,prefix,value}' FROM p WHERE rel = 'orders' AND col = 'order_number') = 'ORD-'
     AND NOT jsonb_path_exists((SELECT r FROM p WHERE rel = 'order_events' AND col = 'payload'), 'lax $.**.prefix')),
    ('masks: order_number, sku, Persian text (no letters kept)',
     (SELECT value -> 'masks' -> 0 FROM f WHERE rel = 'orders' AND col = 'order_number' AND field = 'shape_masks')
         = '{"mask": "AAA-9999-999999", "share": 1.0000}'
     AND (SELECT value -> 'masks' -> 0 ->> 'mask' FROM f WHERE rel = 'products' AND col = 'sku'
                                                       AND field = 'shape_masks') = 'AAA-99999'
     AND (SELECT value -> 'masks' -> 0 ->> 'mask' FROM f WHERE rel = 'profile_cases' AND col = 'title_fa'
                                                       AND field = 'shape_masks') = 'aaaaa'),
    ('no masks for free text; lengths cover the full value beyond the 1000-char cut',
     NOT EXISTS (SELECT 1 FROM f WHERE rel = 'profile_cases' AND col IN ('memo', 'long_text') AND field = 'shape_masks')
     AND (SELECT (value ->> 'max')::int FROM f WHERE rel = 'profile_cases' AND col = 'long_text'
                                                AND field = 'text_length') = 1440
     AND (SELECT (value ->> 'free_text')::boolean FROM f WHERE rel = 'profile_cases' AND col = 'long_text'
                                                       AND field = 'text_length')),
    -- ------------------------------------------------------------ numbers
    ('numeric shape: cents, two decimals, negatives, NaN left out of numbers',
     (SELECT value ->> 'integer_share' FROM f WHERE rel = 'products' AND col = 'price_cents' AND field = 'numeric_shape') = '1.0000'
     AND (SELECT value ->> 'multiple_of_100_share' FROM f WHERE rel = 'profile_cases' AND col = 'amount_minor'
                                                           AND field = 'numeric_shape') = '0.9800'
     AND (SELECT (value ->> 'max_decimals')::int FROM f WHERE rel = 'profile_cases' AND col = 'amount'
                                                         AND field = 'numeric_shape') = 2
     AND (SELECT value ->> 'integer_share' FROM f WHERE rel = 'profile_cases' AND col = 'amount'
                                                AND field = 'numeric_shape') = '0.0000'
     AND (SELECT value ->> 'negative_share' FROM f WHERE rel = 'profile_cases' AND col = 'balance'
                                                 AND field = 'numeric_shape') = '0.4763'
     AND (SELECT r #>> '{cell,numbers,count}' FROM p WHERE rel = 'profile_cases' AND col = 'score') = '2970'),
    ('weighted median and p95 match percentile_disc (price_cents 200 distinct values)',
     (SELECT value ->> 'median' FROM f WHERE rel = 'products' AND col = 'price_cents' AND field = 'numeric_shape')
         = (SELECT percentile_disc(0.5) WITHIN GROUP (ORDER BY (199 + (i * 4999) % 99701))::text
            FROM generate_series(1, 200) i)
     AND (SELECT value ->> 'median' FROM f WHERE rel = 'profile_cases' AND col = 'amount_minor' AND field = 'numeric_shape')
         = (SELECT percentile_disc(0.5) WITHIN GROUP (ORDER BY (i % 50) * 100)::text FROM generate_series(1, 3000) i)
     AND (SELECT value ->> 'p95' FROM f WHERE rel = 'profile_cases' AND col = 'amount_minor' AND field = 'numeric_shape')
         = (SELECT percentile_disc(0.95) WITHIN GROUP (ORDER BY (i % 50) * 100)::text FROM generate_series(1, 3000) i)),
    -- ------------------------------------------------------------ JSON and arrays
    ('json_keys: nulls inside JSON values survive (payload {"method": null})',
     jsonb_path_exists((SELECT value FROM f WHERE rel = 'order_events' AND col = 'payload' AND field = 'json_keys'),
                       '$.paths[*] ? (@.path == "method").values[*] ? (@[0] == null)')
     AND (SELECT value -> 'values' FROM f WHERE rel = 'order_events' AND col = 'payload' AND field = 'common_values')
         @> '[[{"method": null}]]'),
    ('json_keys: nested paths, formats, types; clean JSON keeps per-path values',
     (SELECT value FROM f WHERE rel = 'profile_cases' AND col = 'doc' AND field = 'json_keys')
         @> '{"paths": [{"path": "order_id", "formats": {"uuid": 1.0000}}, {"path": "customer.email", "pii": "email"},
                        {"path": "customer.tier"}]}'
     AND (SELECT value FROM f WHERE rel = 'profile_cases' AND col = 'meta' AND field = 'json_keys')
         @> '{"paths": [{"path": "source", "values": [["app", 0.3333], ["pos", 0.3333], ["web", 0.3333]]},
                        {"path": "flags", "types": {"array": 1.0000}}]}'
     AND (SELECT value FROM f WHERE rel = 'customers' AND col = 'preferences' AND field = 'json_keys')
         @> '{"paths": [{"path": "newsletter", "types": {"boolean": 1.0000}}]}'),
    ('json_keys: dynamic keys are hidden, never listed',
     (SELECT value FROM f WHERE rel = 'profile_cases' AND col = 'dyn' AND field = 'json_keys')
         = '{"paths": [], "hidden_paths": 3000, "distinct_paths": 3000}'),
    ('array_elements: tags, allowed_methods, tag_ids',
     (SELECT value -> 'values' FROM f WHERE rel = 'customers' AND col = 'tags' AND field = 'array_elements') = '[["vip", 1.0000]]'
     AND (SELECT value -> 'per_row' FROM f WHERE rel = 'products' AND col = 'allowed_methods' AND field = 'array_elements')
         = '{"max": 2, "min": 2, "median": 2}'
     AND (SELECT (value ->> 'distinct')::int FROM f WHERE rel = 'profile_cases' AND col = 'tag_ids'
                                                     AND field = 'array_elements') = 7),
    ('common_values from the sample only where Stage 2 has none (country_code has, tags has not)',
     NOT EXISTS (SELECT 1 FROM f WHERE rel = 'customers' AND col = 'country_code' AND field = 'common_values')
     AND (SELECT value FROM f WHERE rel = 'customers' AND col = 'tags' AND field = 'common_values')
         = '{"values": [[[], 0.6670], [["vip"], 0.3330]], "complete": true}')
) AS t(check_name, ok);
