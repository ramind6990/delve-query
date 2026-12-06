# Stage 2 · Statistics collection (as built)

Stage 2 reads what Postgres has already measured about its own data (`pg_class`, `pg_stats`, `pg_stat_user_tables`) and stores it as **evidence**, then derives **facts** from that evidence. It needs no table scans and no sampling, so it is cheap, but the numbers are approximate. This stage also introduces the evidence and fact tables that every later stage writes to. See [metadata-collection.md](../metadata-collection.md) for the overall design and [catalog.md](catalog.md) for Stage 1.

## Rules of this phase

- **Full build only.** The stage deletes its own evidence and facts for the datasource, then writes fresh rows, all in one transaction. A catalog rebuild also removes them by cascade.
- **Stage 1 is the object list.** Every relation in `catalog_relation` except plain views gets statistics, so schema, partition and extension filters are not repeated.
- **Chunks.** The target is read 50 relations at a time (`CHUNK_SIZE`), which keeps each query short and memory flat.
- **Facts are derived in SQL from stored evidence**, so each fact cites exactly the evidence rows it came from, and the Java code holds no logic.
- **We never run `ANALYZE`.** `pg_stats` and `reltuples` exist only after an analyze, but autovacuum runs it automatically once a table changes enough (default 50 rows + 10 %). Write and read counters need no analyze. Gaps stay gaps: a table never analyzed has no column evidence (Stage 4 profiling fills it).
- **Refresh** is out of scope: re-run the harvest. The stage-scoped delete already allows running Stage 2 alone on a schedule later.

Target sessions use `datestyle = ISO` and `timezone = UTC`, so dates read the same everywhere and compare correctly as text.

## Evidence and facts

**Evidence** is one observation or statement, kept as read. **A fact** is one normalized metadata item that the agent and the renderer use. It cites evidence and has no source of its own: it ranks as the **weakest source it cites**. For example, an agent fact citing [catalog PK, `llm_judgment`] ranks as `llm`, so a human can still override it.

### `evidence`
| column | meaning |
|---|---|
| `relation_id`, `column_id` | subject (FK to the catalog, `ON DELETE CASCADE`). Column-level: both set; table-level: `relation_id` only; datasource-level: neither |
| `datasource`, `schema_name`, `relation_name`, `column_name` | names of the subject |
| `stage` | writer stage: `statistics` (later `query_mining`, `profiling`, `edges`, `agent`, `human`) |
| `type` | `table_stats`, `column_stats` (later `declared_fk`, `query_join`, `profile`, `inclusion`, `llm_judgment`, `human_statement`, …) |
| `source` | fixed by type: `catalog` > `human_statement` > `history_query` > `sample` = `statistics` > `llm` |
| `result` | `jsonb`, the measurement |
| `measured_at` | when |

### `fact`
| column | meaning |
|---|---|
| subject and `stage` | as in `evidence` |
| `field` | `row_count`, `write_pattern`, `null_fraction`, `distinct_count`, `cardinality_class`, `common_values`, `value_range` |
| `value` | `jsonb` |
| `confidence` | 0–1 |
| `status` | `active` (later `rejected`, `review`) |
| `evidence_ids` | `bigint[]`, never empty |

Closed value sets (stage, type, source, field, status, classes, patterns) are Java enums in `metadata.knowledge.Vocabulary`, stored as lowercase text with no CHECK. Adding a value needs no migration. SQL refers to them as named parameters of the same name (`:row_count` = `'row_count'`) through `Vocabulary.PARAMS`.

## What is collected

### `table_stats` (one per table, partitioned table, materialized view)

A partitioned table is measured as the sum over its **leaf partitions**.

| key | from | why |
|---|---|---|
| `row_estimate` | `reltuples` per member, or `n_live_tup` where never analyzed | size before sampling; turns `n_distinct` fractions into counts; Stage 5 pruning |
| `analyzed`, `members`, `last_analyzed` | `reltuples >= 0`, member count, `last_(auto)analyze` | how far to trust it |
| `n_tup_ins/upd/del`, `n_live_tup`, `n_dead_tup`, `n_mod_since_analyze` | `pg_stat_user_tables` | write pattern |
| `seq_scan`, `idx_scan` | `pg_stat_user_tables` | how much the app reads it (evidence only for now) |
| `total_bytes` | `pg_total_relation_size` | size (evidence only) |
| `stats_reset`, `in_recovery` | `pg_stat_database`, `pg_is_in_recovery()` | window of the counters; on a replica the write counters stay 0 |

### `column_stats` (one per analyzed column; `inherited` stats for partitioned tables)

| key | from | why |
|---|---|---|
| `null_frac` | `pg_stats` | soft-delete markers (`deleted_at` 97 % null), dead columns, required-in-practice columns |
| `n_distinct` | `pg_stats` (negative = fraction of rows) | uniqueness, key candidates, cardinality |
| `avg_width`, `correlation` | `pg_stats` | evidence only: code vs free text (Stage 4); insertion-ordered time columns |
| `value_kind` | column type | `number` (int/numeric/float), `time` (date/time types), `text` (string/enum/boolean); other types (arrays, json, uuid, ranges, …) get no values |
| `mcv`, `mcv_freqs` | `most_common_vals/freqs` | categorical values without sampling. **Kept only** for columns with ≤ 50 distinct values (`LOW_CARDINALITY_MAX`), each value cut to 100 chars, and **dropped** (`mcv_withheld: true`) when the column's name or comment hints at PII or any value matches a PII pattern (email, phone, IP, MAC, card with Luhn, IBAN with mod 97): the same `PiiDetection` SQL as Stage 4 |
| `pii_hint` | column name, else comment | PII kind hinted by the name (`birth_date`, `email`, …); a hinted column also gets no `min` / `max` |
| `min`, `max` | histogram bounds plus MCVs (the histogram leaves MCVs out), number and time only | time coverage, Stage 5 range pruning, unit hints |

## Derived facts

| field | rule | confidence | cites |
|---|---|---|---|
| `row_count` | `row_estimate` | 0.8; 0.6 if a member was never analyzed | `table_stats` |
| `write_pattern` | `unknown` on a replica or without counters; `no_writes` (no writes since `stats_reset`, legacy candidate); `append_only` (inserts only: event log or history hint); else `updated` (current-state table) | 0.8 | `table_stats` |
| `null_fraction` | `null_frac` | 0.9 | `column_stats` |
| `distinct_count` | `n_distinct` if positive; `-n_distinct × row_count` if negative; 0 if all null | 0.7 | `column_stats` (+ the `row_count` evidence when negative) |
| `cardinality_class` | first match: `unique` (≥ 99 % of non-null rows), `low` (≤ 50), `high` (≥ 10 % of non-null rows), `medium`; none when all null or rows unknown | 0.8 | as `distinct_count` |
| `common_values` | `{"values": [[value, freq], …], "complete": bool}`; complete when the list holds every distinct value | 0.9 | `column_stats` |
| `value_range` | `{"min", "max"}`; numbers as JSON numbers (`NaN` / `Infinity` as strings), times as UTC ISO text | 0.7 | `column_stats` |

Example (`orders.status`): `cardinality_class = "low"`, `common_values = {"values": [["delivered", 0.45], ["shipped", 0.2], …], "complete": true}`.

Known limits: `write_pattern` on a materialized view reflects its refreshes, not business writes; counters cover only the time since `stats_reset`; a value range spanning only MCV values comes from the MCV list, which is itself sampled; `NaN` sorts as the largest number.

## Code layout

| Class | Role |
|---|---|
| `metadata.knowledge.Vocabulary` | enums of every closed value set, `PARAMS` for SQL |
| `metadata.knowledge.Evidence` | evidence row record |
| `metadata.knowledge.FactStore` | `evidence` / `fact` table names, `EVIDENCE_HEADER` (leading select list of a target query returning evidence), `DELETE_STAGE`, `INSERT_EVIDENCE`, `INSERT_FACT` |
| `metadata.statistics.StatisticsStage` | `@Order(2)`: delete, read in chunks, insert evidence, derive facts |
| `metadata.statistics.PgStatsQueries` | target SQL: `TABLE_STATS`, `COLUMN_STATS` |
| `metadata.statistics.StatisticsStoreQueries` | app SQL: `RELATIONS`, `DERIVE_TABLE_FACTS`, `DERIVE_COLUMN_FACTS` |

`HarvestStage.stage()` now returns a `Vocabulary.Stage`. Migration: `V2__evidence_fact.sql`.

## Verified

[`backend/dev/sample-target.sql`](../../backend/dev/sample-target.sql) now loads deterministic data and ends with `ANALYZE` and a counter reset on `products`. [`backend/dev/statistics-checks.sql`](../../backend/dev/statistics-checks.sql) runs 20 checks against our database: invariants (cited evidence exists and belongs to the same relation, one fact per subject and field, every subject resolved) and expected values (exact `orders.status` distribution, 97 % null `deleted_at`, 2000 distinct `customer_id` = `medium`, partition sum 54900, write patterns, UTC ranges, MCV-only ranges, all-null and array columns). All pass, and a second harvest gives identical counts. In ad-hoc tests, these were also correct: email-like MCVs withheld; commas, quotes, backslashes, braces and the string `NULL` survive the round trip; long values cut to 100 chars; `NaN`, `-Infinity` and `infinity` ranges; a never-analyzed table (`n_live_tup`, confidence 0.6); and a partitioned table without partitions (no row count, `write_pattern = unknown`).

## Not yet done

- Catalog-derived facts (`allowed_values` from enums and CHECKs, `key_membership`) with thin `catalog` evidence; CHECK parsing waits for the SQL parser of Stage 3.
- Real PII detection and exposure levels: done in Stage 4 ([profiling.md](profiling.md)). This stage shares its patterns and name hints for the MCV guard; names and addresses in plain values are not detected by either.
- Liveness from two snapshots (needs incremental refresh).
