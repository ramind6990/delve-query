# Table packet (as built)

The packet is the table agent's input for one table: everything collected so far (catalog structure, facts, evidence, declared edges) gathered into one JSON document, rendered as line text for the prompt (see [Text form](#text-form-what-the-agent-reads)). Building it is deterministic and read-only, from our database only. The agent's output and the prompt come later (see [knowledge-harvest.md](../knowledge-harvest.md)).

## Rules

- **Cards = catalog structure + facts.** Structure comes from `catalog_*`, meaning from `fact`; evidence appears where it is the only record (CHECK definitions, the sample, joins, column definitions).
- **Everything citable carries its id**, prefixed by kind: `f` fact, `e` evidence, `g` edge. A fact is `{"id", "value"}`, plus `"confidence"` when below 1.
- **Exposure is enforced by the builder**, whatever stage wrote the values: `common_values` only at exposure `values`, `example_values` only at `values` or `examples`. A column with no exposure fact (a view's) shows neither. This also covers the known case where Stage 2 kept `common_values` on a column that profiling closed (`profile_cases.remark`).
- **Joins are seen from the table.** `query_join` / `view_join` evidence is stored once, under its first side; the builder also finds the joins where the table is the second side, swaps the sides and flips `left` ↔ `right`.
- **No neighbour cards.** Related tables are named in the relationships section; a later `get_card` tool will return a table's card on request.
- **Null and empty parts are left out**, so a missing key means "nothing there".

## Sections

| Section | Content | From |
|---|---|---|
| `header` | work order type `harvest`, datasource, schema, relation, `built_at`, column count, `wide` | |
| `table` | `kind`, `partition_key`, `view_definition` | `catalog_relation` |
| | `facts`: every active table-level fact by field (`comment`, `table_keys`, `row_count`, `write_pattern`, `query_activity`, `usual_filters`, `view_filters`, …) | `fact` |
| | `indexes`: name, method, unique, columns (expressions and ordering as text), predicate | `catalog_index` |
| | `checks`: CHECKs over several columns | `check_constraint` evidence |
| | `sample`: method, rows sampled, row estimate, error | `table_sample` evidence |
| `relationships` | `outgoing` / `incoming`: declared edges (columns, parent or child, kind, cardinality, status, confidence, note) | `edge` |
| | `query_joins`: columns, other side, join types, statements, calls (most called first) | `query_join` evidence |
| | `view_joins`: columns, other side, join type, view | `view_join` evidence |
| | `views`: views and materialized views reading the table | `query_statement` / `query_reference` |
| `columns` | one block per column, in ordinal order (below) | |

### Column block

| Part | Content |
|---|---|
| definition | `name`, `position`, `type`, `not_null`, `array`, `enum` (name), `default`, `identity`, `generated`; `id` = its `column_catalog` evidence |
| `indexes` | indexes holding it as a plain key part: name, position, unique, partial, method |
| `facts` | every active column fact by field: `comment`, `key_membership`, `allowed_values`, `null_fraction`, `distinct_count`, `cardinality_class`, `value_range`, `common_values` / `example_values` (exposure permitting), `column_usage`, `pii`, `exposure`, `value_formats`, `shape_masks`, `text_length`, `numeric_shape`, `json_keys`, `array_elements` |
| `checks` | CHECKs on it that gave no `allowed_values` (ranges, regexes, NOT VALID lists) |
| `edges`, `joins` | ids of the edges and joins it takes part in (details in `relationships`) |

## Wide tables

A table is **wide** when its full column blocks exceed `PacketBuilder.WIDE_COLUMNS_CHARS` (40 000 characters, about 10k tokens). Its packet then holds **compact blocks**: name, position, type, not null, array, enum, key kinds, cardinality class, null fraction, exposure, PII kinds, top value format, number of allowed values, edge and join ids. The agent of a wide table gets one extra tool that returns a column's full block (`PacketBuilder.column`).

## Text form (what the agent reads)

JSON is the source; `PacketText` renders it as line text for the prompt. One line per item, citable ids in brackets at the end, a confidence in parentheses only when below 1. On the sample target the text is about 44 % of the compact JSON, and every id of the JSON appears in it.

```
# TABLE public.orders (table · 15 columns)
comment: One checkout of a customer [f31501]
keys: PK (id) · UNIQUE (order_number) [f31458]
rows: ~30000 (0.8) [f31529] · writes: updated (0.8) [f31530]
activity: 6 statements, 61 calls (25% of all calls), read only (0.9) [f32419]
usual filters (share of statements / calls): placed_at range 33% / 25% · status eq 17% / 49% (0.8) [f32426]
index orders_open_idx btree (placed_at) WHERE status = ANY (...)
check orders_shipped_after_placed: shipped_at IS NULL OR shipped_at >= placed_at [e10261]
sample: system, 10000 of ~30000 rows [e10609]

# RELATIONSHIPS
out: customer_id -> public.customers id, N:1, declared [g35]
in: public.order_items order_id -> id, N:1, declared [g31]
query join: customer_id = public.customers id: 5 statements, 53 calls; left 1, semi 2, inner 2 [e10533]
view join: id = public.order_items order_id, left, in view public.order_summary [e10537]
read by views: public.monthly_revenue, public.order_summary

# COLUMNS
## status: order_status (enum), not null, default 'pending'::order_status [e10055]
allowed: pending, paid, shipped, delivered, canceled, refunded (enum) [f31489]
values: delivered 45%, shipped 20%, paid 15%, pending 12%, canceled 5%, refunded 3% (complete) (0.9) [f31695]
stats: nulls 0%, distinct 6, low cardinality (0.7–0.9) [f31692 f31693 f31694]
usage: filter 2 st / 38 calls (33% of statements), group by 1 st / 5 calls (0.9) [f32439]
masks: aaaaaaaaa 46%, aaaaaaa 31%, aaaa 15%, … (4 distinct) (0.8) [f32633]
privacy: no PII, exposure values (0.7) [f32631 f32632]
## client_ip: inet [e10060]
values: hidden (exposure shape_only)
...
```

Rules:

- **Empty parts are left out** (comment, indexes, checks, views, view joins, zero usage clauses, confidence 1). Indexes that are keys are not repeated.
- **"None" lines only where the absence is information**: `keys: none`, `out: none declared`, `in: none declared`, `query joins: none observed`, `activity: not seen in queries` (not for views), `usual filters: none (queried, never filtered)`, a column's `usage: none` when the table is queried, `values: hidden (exposure …)` when values exist but are withheld.
- Statistics facts share one `stats:` line and privacy facts one `privacy:` line, each with all ids and the confidence span.
- Shape masks are capped at 3; lists of values are shown whole (they are at most 50).
- **A fact field without a formatter is still rendered** as `field: <compact JSON> [id]`, so a new fact never disappears from the prompt.
- Wide table: one `- name: …` line per column from its compact block; the column tool returns the full block as text (`renderColumn`).

## Code layout

| Class | Role |
|---|---|
| `metadata.packet.PacketBuilder` | `build(datasource, schema, relation)` → packet; `column(…)` → one full column block; compact form for wide tables |
| `metadata.packet.PacketQueries` | one SQL per section, each returning one `jsonb` value |
| `metadata.packet.PacketText` | renders a packet (or one column block) as line text; pure, unit-tested in `PacketTextTest` |
| `api.PacketController` | `GET /api/packets/{schema}/{relation}` and `GET /api/packets/{schema}/{relation}/columns/{column}` on the active datasource (for inspection); `?format=text` for the text form; 404 when unknown |

## Verified (sample target)

Packets built for every kind of relation: tables, a partitioned table, views, a materialized view, the wide table and `"Profile Odd"`. Sizes: `orders` 19k characters (15 columns), `customers` 20k, `profile_cases` 34k (33 columns, not wide), `profile_wide` 120 columns → wide, 17k with compact blocks. Checked by hand: exposure rules (`remark`, `contact`, `stripe_customer_id`), no sampled PII value in any packet or column block (names without a hint excepted: the known gap), join orientation and flipped join types, edge and join ids on columns, NOT VALID CHECK listed on its column and validated lists not repeated, unknown table or column → 404.
