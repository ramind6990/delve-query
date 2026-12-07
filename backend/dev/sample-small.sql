-- Small sample target for trying the harvest from the UI (re-runnable). Replaces everything in schemas public and crm
-- (dev/sample-target.sql restores the full fixture):
--   psql -h localhost -p 5441 -U delveq-ds -d delveq-ds -f dev/sample-small.sql
--
-- Five small tables, 5-7 columns each. Most columns explain themselves (names, FKs, CHECKs, comments, queries);
-- a few hold opaque codes that nothing explains, so the table agent should ask about them:
--   orders.src          smallint codes 1 / 2 / 7, no comment, no lookup table, no query filters on it
--   shipments.flag      char(1) codes A / B / X, no comment, no lookup table
--   shipments.wh_cd     W1 / W2 / W9, no warehouse table
-- customers, products and order_items should go through without questions.

-- ---------------------------------------------------------------- wipe (keeps extension pg_stat_statements)
DROP SCHEMA IF EXISTS crm CASCADE;
DO $$
DECLARE r record;
BEGIN
    FOR r IN SELECT c.oid::regclass AS rel, c.relkind FROM pg_class c
             WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('m', 'v')
               AND NOT EXISTS (SELECT 1 FROM pg_depend d WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid
                               AND d.deptype = 'e')
    LOOP
        EXECUTE format('DROP %s IF EXISTS %s CASCADE',
                       CASE r.relkind WHEN 'm' THEN 'MATERIALIZED VIEW' ELSE 'VIEW' END, r.rel);
    END LOOP;
    FOR r IN SELECT c.oid::regclass AS rel FROM pg_class c
             WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r', 'p') AND NOT c.relispartition
    LOOP
        EXECUTE format('DROP TABLE IF EXISTS %s CASCADE', r.rel);
    END LOOP;
    FOR r IN SELECT t.oid::regtype AS typ FROM pg_type t
             WHERE t.typnamespace = 'public'::regnamespace AND t.typtype = 'e'
    LOOP
        EXECUTE format('DROP TYPE IF EXISTS %s CASCADE', r.typ);
    END LOOP;
END $$;

-- ---------------------------------------------------------------- customers
CREATE TABLE public.customers (
    id           int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    email        text NOT NULL UNIQUE,
    full_name    text NOT NULL,
    country_code char(2) NOT NULL,
    is_active    boolean NOT NULL DEFAULT true,
    created_at   timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE public.customers IS 'People who buy from the shop';
COMMENT ON COLUMN public.customers.country_code IS 'ISO 3166-1 alpha-2 country of the billing address';

-- ---------------------------------------------------------------- products
CREATE TABLE public.products (
    id         int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sku        varchar(20) NOT NULL UNIQUE,
    name       text NOT NULL,
    category   text NOT NULL CHECK (category IN ('books', 'electronics', 'garden', 'toys')),
    price      numeric(10, 2) NOT NULL CHECK (price > 0),
    in_stock   boolean NOT NULL DEFAULT true
);
COMMENT ON TABLE public.products IS 'Catalog of items for sale';
COMMENT ON COLUMN public.products.price IS 'Current unit price in EUR, VAT included';

-- ---------------------------------------------------------------- orders
CREATE TABLE public.orders (
    id          int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id int NOT NULL REFERENCES public.customers (id),
    placed_at   timestamptz NOT NULL,
    status      text NOT NULL CHECK (status IN ('pending', 'paid', 'shipped', 'canceled')),
    total       numeric(12, 2) NOT NULL,
    src         smallint NOT NULL
);
COMMENT ON TABLE public.orders IS 'Customer orders';
COMMENT ON COLUMN public.orders.total IS 'Order total in EUR, sum of its items';
CREATE INDEX orders_customer_idx ON public.orders (customer_id, placed_at DESC);

-- ---------------------------------------------------------------- order_items
CREATE TABLE public.order_items (
    order_id   int NOT NULL REFERENCES public.orders (id) ON DELETE CASCADE,
    line_no    smallint NOT NULL,
    product_id int NOT NULL REFERENCES public.products (id),
    quantity   int NOT NULL CHECK (quantity > 0),
    unit_price numeric(10, 2) NOT NULL,
    PRIMARY KEY (order_id, line_no)
);
COMMENT ON TABLE public.order_items IS 'Lines of an order: one product each';
COMMENT ON COLUMN public.order_items.unit_price IS 'Product price in EUR at the time of the order';

-- ---------------------------------------------------------------- shipments
CREATE TABLE public.shipments (
    id          int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id    int NOT NULL REFERENCES public.orders (id),
    carrier     text NOT NULL,
    shipped_at  timestamptz NOT NULL,
    delivered_at timestamptz,
    flag        char(1) NOT NULL,
    wh_cd       text NOT NULL
);
COMMENT ON TABLE public.shipments IS 'Parcels sent for shipped orders';

-- ---------------------------------------------------------------- data (deterministic)
INSERT INTO public.customers (email, full_name, country_code, is_active, created_at)
SELECT 'customer' || i || '@example.com',
       (ARRAY['Anna', 'Ben', 'Chloe', 'David', 'Emma', 'Farid', 'Greta', 'Hugo'])[1 + i % 8] || ' ' ||
       (ARRAY['Meyer', 'Smith', 'Rossi', 'Dubois', 'Novak', 'Karimi'])[1 + i % 6],
       (ARRAY['DE', 'DE', 'US', 'FR', 'GB', 'NL', 'IR', 'DE'])[1 + i % 8],
       i % 17 <> 0,
       timestamptz '2024-01-01' + i * interval '1 day 3 hours'
FROM generate_series(1, 200) i;

INSERT INTO public.products (sku, name, category, price, in_stock)
SELECT 'SKU-' || lpad(i::text, 4, '0'),
       (ARRAY['Classic', 'Smart', 'Mini', 'Pro', 'Eco'])[1 + i % 5] || ' ' ||
       (ARRAY['Novel', 'Speaker', 'Shovel', 'Puzzle'])[1 + i % 4] || ' ' || i,
       (ARRAY['books', 'electronics', 'garden', 'toys'])[1 + i % 4],
       round((4.99 + (i * 7.37) % 180)::numeric, 2),
       i % 9 <> 0
FROM generate_series(1, 50) i;

INSERT INTO public.orders (customer_id, placed_at, status, total, src)
SELECT 1 + (i * 37) % 200,
       timestamptz '2025-01-01' + i * interval '7 hours 13 minutes',
       CASE WHEN i % 20 = 0 THEN 'canceled' WHEN i % 7 = 0 THEN 'pending' WHEN i % 3 = 0 THEN 'paid' ELSE 'shipped' END,
       0,
       CASE WHEN i % 10 < 6 THEN 1 WHEN i % 10 < 9 THEN 2 ELSE 7 END
FROM generate_series(1, 1000) i;

INSERT INTO public.order_items (order_id, line_no, product_id, quantity, unit_price)
SELECT o.id, l, p.id, 1 + (o.id + l) % 3, p.price
FROM public.orders o
CROSS JOIN LATERAL generate_series(1, 1 + o.id % 3) l
JOIN public.products p ON p.id = 1 + (o.id * 11 + l * 13) % 50;

UPDATE public.orders o SET total = s.total
FROM (SELECT order_id, sum(quantity * unit_price) AS total FROM public.order_items GROUP BY order_id) s
WHERE s.order_id = o.id;

INSERT INTO public.shipments (order_id, carrier, shipped_at, delivered_at, flag, wh_cd)
SELECT o.id,
       (ARRAY['DHL', 'UPS', 'DPD'])[1 + o.id % 3],
       o.placed_at + interval '1 day',
       CASE WHEN o.id % 8 = 0 THEN NULL ELSE o.placed_at + interval '3 days' END,
       CASE WHEN o.id % 10 < 7 THEN 'A' WHEN o.id % 10 < 9 THEN 'B' ELSE 'X' END,
       CASE WHEN o.id % 5 < 3 THEN 'W1' WHEN o.id % 5 < 4 THEN 'W2' ELSE 'W9' END
FROM public.orders o
WHERE o.status = 'shipped';

ANALYZE public.customers, public.products, public.orders, public.order_items, public.shipments;

-- ---------------------------------------------------------------- small query workload (Stage 3)
-- Joins along the FKs and filters on the self-explaining columns; nothing touches src, flag or wh_cd.
SELECT pg_stat_statements_reset();

SELECT format('SELECT id, email FROM customers WHERE is_active AND country_code = %L',
              (ARRAY['DE', 'US', 'FR'])[1 + i % 3])
FROM generate_series(1, 15) i \gexec

SELECT format('SELECT o.id, o.total FROM orders o JOIN customers c ON c.id = o.customer_id '
              'WHERE c.id = %s AND o.status = %L', i, (ARRAY['paid', 'shipped'])[1 + i % 2])
FROM generate_series(1, 20) i \gexec

SELECT format('SELECT p.category, sum(oi.quantity * oi.unit_price) FROM order_items oi '
              'JOIN products p ON p.id = oi.product_id JOIN orders o ON o.id = oi.order_id '
              'WHERE o.placed_at >= %L GROUP BY p.category', date '2025-01-01' + i * 30)
FROM generate_series(1, 8) i \gexec

SELECT format('SELECT s.carrier, count(*) FROM shipments s JOIN orders o ON o.id = s.order_id '
              'WHERE s.delivered_at IS NULL AND o.placed_at < %L GROUP BY s.carrier', date '2025-03-01' + i * 20)
FROM generate_series(1, 6) i \gexec

SELECT format('SELECT * FROM products WHERE in_stock AND category = %L ORDER BY price',
              (ARRAY['books', 'toys', 'garden'])[1 + i % 3])
FROM generate_series(1, 10) i \gexec
