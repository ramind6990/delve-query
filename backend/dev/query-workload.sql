-- Known statement mix for Stage 3 (query mining), run against the sample target after dev/sample-target.sql:
--   psql -h localhost -p 5441 -U delveq-ds -d delveq-ds -f dev/query-workload.sql
-- It resets pg_stat_statements, then runs each statement shape a fixed number of times (\gexec runs every row
-- as a top-level statement, which is what pg_stat_statements tracks). Writes run in a rolled-back transaction,
-- so data and the Stage 2 checks stay as they were. dev/query-mining-checks.sql expects exactly these counts.
--
--   #    calls  statement shape                                                             uses
--   Q1     40   customers: deleted_at IS NULL AND country_code = ?                          filters
--   Q2     30   customers JOIN orders, deleted_at IS NULL AND status = ?                    inner join
--   Q3    100   customers WHERE id = ?                                                      hot point lookup
--   Q4     10   customers WHERE deleted_at IS NULL AND EXISTS (orders, placed_at >= date ?) semi join, typed literal
--   Q5     20   UPDATE customers WHERE id = ?                         (rolled back)         write, filter
--   Q6      5   orders LEFT JOIN customers, placed_at >= timestamptz ? - interval ?          right join (flipped),
--               AND (pm = ? OR pm IS NULL), GROUP BY status ORDER BY 2                      OR leaves, group by
--   Q7      8   order_items JOIN orders JOIN products, status IN (…) AND category = ?       two joins, IN
--   Q8      6   INSERT INTO order_events                              (rolled back)         insert only
--   Q9      4   active_customers WHERE country_code = ?                                     a view
--   Q10     3   orders WHERE customer_id IN (SELECT id FROM customers WHERE role = ?)       semi join
--   Q11     2   orders WHERE status OPERATOR(pg_catalog.=) ?          (JSqlParser fails)    parse failure
--   Q12     7   pg_class WHERE relname = ?                                                  no collected relation
--   Q13     3   orders: id / 0                                        (fails on the server) never counted
--   Q14     5   orders, customers WHERE join AND country_code = ? ORDER BY placed_at        implicit join
--   Q15    12   order_summary WHERE status = ?                                              a view
--   BEGIN / ROLLBACK once each                                                              utility

SELECT pg_stat_statements_reset();

SELECT format('SELECT id, email FROM customers WHERE deleted_at IS NULL AND country_code = %L',
              (ARRAY['DE', 'US', 'IR', 'FR'])[1 + i % 4])
FROM generate_series(1, 40) i \gexec

SELECT format('SELECT c.id, o.id FROM customers c JOIN orders o ON o.customer_id = c.id '
              'WHERE c.deleted_at IS NULL AND o.status = %L', (ARRAY['paid', 'shipped'])[1 + i % 2])
FROM generate_series(1, 30) i \gexec

SELECT format('SELECT * FROM customers WHERE id = %s', i) FROM generate_series(1, 100) i \gexec

SELECT format('SELECT count(*) FROM customers c WHERE c.deleted_at IS NULL AND EXISTS '
              '(SELECT 1 FROM orders o WHERE o.customer_id = c.id AND o.placed_at >= date %L)',
              date '2025-01-01' + i * 30)
FROM generate_series(1, 10) i \gexec

BEGIN;
SELECT format('UPDATE customers SET full_name = full_name WHERE id = %s', i) FROM generate_series(1, 20) i \gexec
SELECT format('INSERT INTO order_events (order_id, event_type, created_at) VALUES (%s, %L, %L)',
              i, 'created', '2026-01-02')
FROM generate_series(1, 6) i \gexec
ROLLBACK;

SELECT format('SELECT o.status, count(*) FROM orders o LEFT JOIN customers c ON c.id = o.customer_id '
              'WHERE o.placed_at >= timestamptz %L - interval %L '
              'AND (o.payment_method = %L OR o.payment_method IS NULL) '
              'GROUP BY o.status ORDER BY 2 DESC', '2025-02-01', '31 days', 'card')
FROM generate_series(1, 5) i \gexec

SELECT format('SELECT i.product_id, sum(i.quantity) FROM order_items i JOIN orders o ON o.id = i.order_id '
              'JOIN products p ON p.id = i.product_id WHERE o.status IN (%L, %L) AND p.category = %L '
              'GROUP BY i.product_id', 'paid', 'shipped', 'books')
FROM generate_series(1, 8) i \gexec

SELECT format('SELECT * FROM active_customers WHERE country_code = %L', 'US') FROM generate_series(1, 4) i \gexec

SELECT format('SELECT order_number FROM orders WHERE customer_id IN '
              '(SELECT id FROM customers WHERE role = %L)', 'staff')
FROM generate_series(1, 3) i \gexec

SELECT format('SELECT id FROM orders WHERE status OPERATOR(pg_catalog.=) %L', 'paid')
FROM generate_series(1, 2) i \gexec

SELECT format('SELECT oid FROM pg_class WHERE relname = %L', 'orders') FROM generate_series(1, 7) i \gexec

SELECT format('SELECT id / 0 FROM orders WHERE status = %L', 'paid') FROM generate_series(1, 3) i \gexec

SELECT format('SELECT o.id FROM orders o, customers c WHERE o.customer_id = c.id AND c.country_code = %L '
              'ORDER BY o.placed_at DESC LIMIT 10', 'IR')
FROM generate_series(1, 5) i \gexec

SELECT format('SELECT * FROM order_summary WHERE status = %L', 'shipped') FROM generate_series(1, 12) i \gexec
