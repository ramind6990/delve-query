# Metadata Collection

Collection reads everything the target database can tell us about itself and stores it as **objects, evidence and deterministic facts** in the metadata DB. It covers harvest stages 1–4. No LLM is involved, and no semantic judgement is made here: code measures, the agent judges later (see [knowledge-harvest.md](knowledge-harvest.md)).

## Ground rules

- Connect with a **read-only role + `pg_read_all_stats`**. Use a replica when one exists.
- Set `statement_timeout` (e.g. 30 s) and `lock_timeout` on the session. **Never scan a full large table.**
- Key every object by **OID + `attnum`**; keep the name as a secondary key.
- Skip system schemas (`pg_catalog`, `information_schema`, `pg_toast*`) and **partition children**; attach all facts to the partition parent.
- Every measurement is stored as an **evidence record** with stable subject IDs, the measured result, `measured_at` and an input hash. Facts derived from it cite its ID.
- Store a **hash of each object's inputs**, so downstream stages process only what changed.
- Stages 1–4 run **per table, in parallel**.

## Stages

| # | Stage | Reads | Produces | Lands in |
|---|---|---|---|---|
| 1 | Catalog | `pg_catalog` | objects, types, constraints, declared FKs, enums, indexes, comments, view definitions | objects, facts, evidence |
| 2 | Statistics | `pg_class`, `pg_stats`, `pg_stat_user_tables` | row counts, write activity, null/distinct, MCVs, ranges | evidence, facts |
| 3 | Query mining | `pg_stat_statements` | observed joins, usual filters, frequency | evidence, facts |
| 4 | Profiling | sampled rows | categorical values, formats, shapes, units, JSONB keys, PII, exposure | values, facts, evidence |

## Stage 1 · Catalog

Free and exact.

| Item | Source |
|---|---|
| Objects: table `r`, partitioned parent `p`, view `v`, matview `m`; partition flag | `pg_class.relkind`, `relispartition`, `pg_namespace` |
| Columns: type (with typmod), nullability, default, generated expression | `pg_attribute` (`attnum > 0 AND NOT attisdropped`), `format_type()` |
| Constraints: PK, unique, FK, CHECK | `pg_constraint` (`contype p/u/f/c`), `pg_get_constraintdef()` |
| Enum types and their labels | `pg_enum` |
| Indexes, column order, leading column | `pg_index`, `pg_get_indexdef()` |
| Comments | `obj_description()`, `col_description()` |
| View definitions | `pg_get_viewdef()` |

Decisions:

- **Type details matter**: `timestamp` vs `timestamptz`, `numeric(12,2)` vs `integer`, `jsonb`, arrays, enums all change meaning.
- **CHECK constraints are free categorical values**: `CHECK (status IN ('active','canceled'))` needs no sampling. Value lists are parsed with JSqlParser (Stage 1b).
- **Views are business logic someone already wrote.** `active_customers` is a definition. View SQL is parsed in Stage 3 (same parser as query mining) and its joins become `view_join` evidence, its filters become facts.
- **Key membership** per column (`primary_key`, `unique`, none + the full key, e.g. "part of `UNIQUE(user_id, day)`") is recorded here. It is the column-side view of grain. Unique indexes without a constraint count as keys; partial ones keep their predicate.
- **Declared FKs** are recorded as `declared_fk` evidence. Turning them into edges happens in harvest stage 5 ([metadata/edges.md](metadata/edges.md)).
- Existing `COMMENT ON` text is rare but the most direct statement of intent; it is kept as a fact to feed descriptions.

## Stage 2 · Statistics

Cheap and approximate. Postgres has already profiled every column.

| Item | Source | Use |
|---|---|---|
| Estimated row count | `pg_class.reltuples` | know a table is large before scanning; plausibility checks |
| Null fraction, distinct count | `pg_stats.null_frac`, `n_distinct` | cardinality class; `n_distinct < 0` = fraction of rows, `-1` = every row distinct (a key) |
| Most-common values + frequencies | `pg_stats.most_common_vals/freqs` | categorical values without sampling |
| Min/max range | `pg_stats.histogram_bounds` | date ranges; evidence for the agent when it tests join candidates |
| Write activity | `pg_stat_user_tables.n_tup_ins/upd/del`, `n_live_tup`, `last_autoanalyze` | liveness |

Decisions:

- **Cardinality class** (low / medium / high) comes from `n_distinct`. Low = categorical candidate. High (e.g. email) = identifier or free text, never value-indexed.
- **Liveness**: Postgres has no "last write time". The `n_tup_*` counters are snapshotted; no change between snapshots means a probably-dead legacy table (`orders_old_2019`).
- **MCVs can hold PII** (emails, names). The PII filter runs before they are stored.

## Stage 3 · Query mining (SQL history)

Cheap and strong. `pg_stat_statements` is a prerequisite, checked before the harvest starts. As built: [metadata/query-mining.md](metadata/query-mining.md).

- Read `queryid, query, calls, total_exec_time` and store the **snapshot**. Call counts weight every pattern; only completed executions are counted.
- Parse each query with a real SQL parser (**JSqlParser**, in Java), never regex. Postgres offers no SQL-callable parser, and `EXPLAIN` shows the plan, not the query.
- Extract per query: **join pairs** (`orders.customer_ref = customers.uuid`), **filtered columns**, `IS NULL` / `IS NOT NULL` predicates, `GROUP BY` columns.
- Aggregate per table into **usual filters with their share**, e.g. `users: deleted_at IS NULL (97%), tenant_id = ? (100%)`.
- Per-column **usage**: how often it is filtered, joined or grouped on.

Decisions and limits:

- **Constants are normalized** (`status = 'succeeded'` becomes `status = $1`). Mining gives **structure, not values**. Values come from enums, CHECKs, MCVs and profiling.
- **Filters define the default population**: which rows the business counts as real (soft deletes, tenant scoping, status filters). `tenant_id = ?` on 100% of queries means multi-tenant.
- Observed joins are stored as `query_join` evidence. They are **not** turned into edges by code: the agent weighs them (sibling joins, non-key joins and ad-hoc queries look the same).
- `pg_stat_activity` misses short queries and truncates text: a bonus source at most.

## Stage 4 · Profiling (sampling)

Reads a bounded sample: `TABLESAMPLE SYSTEM (p) ... LIMIT 10000`. `SYSTEM` reads whole pages and is cheap; `BERNOULLI` is more uniform but scans more. As built: [metadata/profiling.md](metadata/profiling.md) (regex and name hints for PII, no NER yet: person names are planned through a Presidio sidecar over HTTP; free text is `shape_only`).

| Detect | How | Example |
|---|---|---|
| Categorical values + frequencies | Enum/CHECK values and MCVs first; sample only the rest; low-cardinality columns only | `country_code: US 31%, DE 18%, IR 9%` |
| Format | Share of values per format family: email, URL, phone, UUID, JSON, ISO date in text, IP, prefixed IDs | text column of UUIDs behaves like an identifier |
| Shape masks | Letters `a`/`A`, digits `9`, runs collapsed; top masks with frequency | `INV-2024-00012` → `AAA-9999-99999` |
| Length / tokens | min / median / max length, words per value | free text: median 40 words, almost all distinct |
| Unit | Magnitude checks on numeric money columns | `1999, 4900` → probably cents |
| External ID | Prefix patterns + values matching no key in this DB | `stripe_customer_id = cus_9f8a…` |
| JSONB keys | `jsonb_object_keys` over the sample, with frequency | `metadata->>'order_id'` → reference candidate |
| PII | Regex for emails/phones; NER detector (e.g. Presidio, spaCy) for names/addresses | sets the column's PII flag |

### Exposure levels

Code sets one exposure level per column from the profile. Tools enforce it later, so the rule cannot be bypassed from a prompt.

| Exposure | Columns | What may be seen downstream |
|---|---|---|
| `values` | low cardinality, not PII (`status`, `country_code`) | actual values with frequencies |
| `examples` | non-PII codes and ids (SKUs, order numbers) | 3–5 examples, truncated to ~200 chars, only after the PII scan passes |
| `shape_only` | PII (names, emails, phones, addresses) | formats, masks, lengths; nothing else |

PII and high-cardinality free text are **never sampled into outputs and never value-indexed**.

## What collection delivers

Per table: object kind, partitioning, PK/unique constraints, estimated row count, liveness, indexes, existing comment, usual filters with shares, view joins/filters.

Per column: data type, nullability/default/generated, constraints, key membership, comment, statistics, cardinality class, allowed values (enum/CHECK), categorical values with frequencies, format, shape masks, length stats, unit hints, JSONB keys, external-ID hint, PII flag, exposure level, usage, indexed (and leading column).

Global evidence for edges: declared FKs (edges in stage 5), and for the agent query joins, view joins, value ranges.

Everything semantic (grain, roles, descriptions, synonyms, edges, clusters, aliases) is **not** decided here; it is built in [knowledge-harvest.md](knowledge-harvest.md).
