# Stage 3 · Query mining (as built)

Stage 3 reads what the application actually runs (`pg_stat_statements`) and what views declare (`view_definition` from Stage 1), parses each statement in Java, and stores which relations and columns it uses: joins, filters, GROUP BY and ORDER BY. Evidence is aggregated from that in SQL, and facts are derived from the evidence, as in Stage 2. Mining gives **structure, not values**: constants arrive normalized as `$n`. See [metadata-collection.md](../metadata-collection.md) for the overall design, [catalog.md](catalog.md) and [statistics.md](statistics.md) for Stages 1 and 2.

## Rules of this phase

- **Full build only.** The stage deletes its statements (references go by cascade) and its own evidence and facts for the datasource, then writes fresh rows, all in one transaction.
- **Prerequisites are checked before any stage runs** (`HarvestPrerequisites`, called first by `HarvestService`): Postgres 16+, `pg_stat_statements` installed and loaded (`shared_preload_libraries`), and a role in `pg_read_all_stats`. A missing one stops the harvest with a message naming it; nothing is written.
- **Stage 1 is the object list.** Names in SQL are resolved against `catalog_relation` / `catalog_column`; anything else (system catalogs, other schemas, partition children, unknown tables) is ignored.
- **Only successful executions count.** `pg_stat_statements` adds to `calls` only when a statement finishes, so failed executions are never counted; entries with `calls = 0` (only planned) are skipped. Statements we fail to parse are stored with their error for diagnosis, but count nowhere except `parse_failed` in the snapshot.
- **Parse in Java, aggregate in SQL.** Postgres has no SQL-callable parser; `EXPLAIN (GENERIC_PLAN)` describes the plan, not the query (removed joins, derived filters, pushed-down conditions) and loads the target. The parser is **JSqlParser** (pure Java, accepts `$n`, `::`, `ANY($1)`, CTEs, LATERAL, MERGE, …). Everything after parsing is SQL.
- **Bounded.** The 5000 most called statements (`MAX_STATEMENTS`), read 200 at a time (`CHUNK_SIZE`); texts over 64 KiB are skipped (`MAX_QUERY_LENGTH`); utility statements (`BEGIN`, `SET`, DDL, …) are counted, not parsed.

## What is read

| Read | From | Notes |
|---|---|---|
| Statements | `pg_stat_statements` of the current database, `calls > 0`, readable text, not tagged `/* delveq harvest */` (our own profiling queries) | grouped by `queryid` (it repeats per user and top-level flag): `sum(calls)`, `sum(total_exec_time)`, `sum(rows)` |
| Counter window | `pg_stat_statements_info.stats_reset`, `dealloc` | evicted entries since the reset |
| View SQL | `catalog_relation.view_definition` (views and materialized views) | no target read |

## What the parser extracts (`SqlExtractor`)

Each use is listed **once per statement**, resolved to a collected relation or column:

| Clause | What | Example |
|---|---|---|
| `relation` | relation read (FROM, JOIN, USING, subqueries) or written (INSERT/UPDATE/DELETE/MERGE target) | `UPDATE orders … FROM customers` → write orders, read customers |
| `filter` | a column compared with a value: `eq`, `ne`, `in`, `not_in`, `range`, `like`, `is_null`, `is_not_null`, `is_true`, `is_false`, `other`. `top_level` = a conjunct of the top AND chain of a WHERE or ON | `deleted_at IS NULL AND (a = $1 OR b IS NULL)` → `deleted_at is_null` top level, `a`, `b` not |
| `join` | equality between columns of two FROM items in a top-level conjunct, `USING`, `NATURAL`, a correlated subquery, `IN (SELECT col …)`. Type `inner`, `left`, `right`, `full`, `semi` (`EXISTS`, `IN`), `anti` (`NOT EXISTS`, `NOT IN`); a correlated scalar subquery counts as `left` | `JOIN customers c ON c.id = o.customer_id` |
| `group_by`, `order_by` | columns in the expressions, also by position (`GROUP BY 1`) or alias (`ORDER BY month`) | `GROUP BY date_trunc($1, placed_at)` → `placed_at` |

Decisions:

- **Names follow Postgres.** An alias hides the table name; unquoted names fold to lower case; an unqualified column belongs to the only FROM item of the innermost scope that has it, else to an outer scope. Next to an unknown relation, a name no known relation has is never pushed outward. Ambiguity is skipped, never guessed.
- **Derived tables and CTEs pass plain columns through**, including `*` and `WITH x (a, b)` renames: `JOIN (SELECT customer_id AS cid …) x ON x.cid = c.id` is a join on `orders.customer_id`. Computed columns and UNION outputs resolve to nothing.
- **A join is one group of equalities between the same two FROM items** (composite keys stay together). Sides are **ordered by schema, relation, then columns**, and `left`/`right` flip with them, so a join is stored the same way whichever side the SQL wrote first and always reads "first side TYPE JOIN second side" (`orders LEFT JOIN customers` = `customers right orders`).
- **Wrapped columns are `other`**: `lower(email) = $1`, `preferences @> $1`. Casts are not wrappers (`customer_id::text = $1` is `eq`). `= ANY($1)` is `in`, `<> ALL(…)` is `not_in`.
- **Typed literals become casts before parsing.** `pg_stat_statements` turns `date '2025-01-01'` into `date $1`, which JSqlParser rejects for most types, and it reads `interval $1 AND x = $2` as one interval, hiding the filter on `x`. `SqlExtractor.castTypedParameters` rewrites `<type> $n` to `CAST($n AS <type>)` for a fixed list of type names (date/time types, `interval` with its field qualifier dropped, numeric, text, `uuid`, `json(b)`, …), outside string literals, quoted names and comments. Other words before a parameter are keywords (`LIMIT $1`) and stay. The stored `query` keeps the original text.
- Statements that parse but touch no collected relation are not stored (counted as `no_reference`).

## Tables (migration `V3__query_mining.sql`)

### `query_statement`
| column | meaning |
|---|---|
| `origin` | `history` (pg_stat_statements) or `view` |
| `queryid` | history only; unique per datasource and origin |
| `relation_id`, `schema_name`, `relation_name` | the view (view origin only) |
| `command` | `select` / `insert` / `update` / `delete` / `merge` / `other`; null when parsing failed |
| `query` | statement text (normalized for history, `pg_get_viewdef` for views) |
| `calls`, `total_exec_ms`, `rows` | history only |
| `parse_error` | null when parsed |

### `query_reference`
One row per use per statement: subject (`relation_id`, `column_id`, names), `clause`, then by clause: `access`; `predicate`, `top_level`; `join_type`, `join_group` (rows of one join), `other_*` (the second side).

## Evidence

All `stage = query_mining`. History evidence counts parsed history statements only; view evidence comes from view definitions.

| type | source | subject | result |
|---|---|---|---|
| `query_snapshot` | `history_query` | datasource | `server_version`, `stats_reset`, `dealloc`, `max_statements`, `statements_read`, `utility`, `too_long`, `no_reference`, `parse_failed`, `statements_kept`, `total_calls` |
| `query_table_usage` | `history_query` | relation | `statements`, `calls`, `read_calls`, `write_calls`, `calls_by_command`, `total_exec_ms`, `filterable_statements`, `filterable_calls` |
| `query_column_usage` | `history_query` | column | `{filter|join|group_by|order_by: {statements, calls}}` for the clauses it appears in (filter: top level or not; join: either side) |
| `query_filter` | `history_query` | column | `predicate`, `statements`, `calls`, `queryids` (5 most called, as text); top-level filters only, one per column and predicate |
| `query_join` | `history_query` | first side's relation | `columns`, `with: {schema, relation, columns}`, `join_types: {type: statements}`, `statements`, `calls`, `queryids`. Mirrors `catalog_constraint` (`columns` ↔ `fk_ref_columns`); becomes edges in harvest stage 5 |
| `view_join` | `catalog` | first side's relation | `columns`, `with`, `join_type`, `view: {schema, relation}` |
| `view_filter` | `catalog` | the view | `schema`, `relation`, `column`, `predicate` (a top-level filter on a base column) |

**Filterable statements** of a relation are those whose rows of it a WHERE or ON can restrict: it is read, is an UPDATE/DELETE/MERGE target, or is filtered at all (not a plain INSERT target). They are the denominator of every share.

## Derived facts

| field | subject | rule | confidence | cites |
|---|---|---|---|---|
| `query_activity` | relation used by a statement | `statements`, `calls`, `read_calls`, `write_calls`, `call_share` (its calls over `total_calls`; shares add up to more than 1 since a statement uses several relations). Relations never queried get none | 0.9 | `query_table_usage` + `query_snapshot` |
| `usual_filters` | relation with filterable statements | `{"statements", "calls", "filters": [{column, predicate, statements, calls, share_statements, share_calls}]}`; shares over the filterable statements / calls, 4 places; kept when either share ≥ 5 % (`USUAL_FILTER_MIN_SHARE`); sorted by statement share, then call share. An empty list means "queried, never filtered" | 0.8; 0.5 under 3 statements (`FEW_STATEMENTS`) | `query_table_usage` + kept `query_filter` rows |
| `column_usage` | used column | `{filter|join|group_by|order_by: {statements, calls}}` (zeros when unused that way) and `filter_share` (filter statements over the relation's filterable statements) | 0.9 | `query_column_usage` + `query_table_usage` |
| `view_filters` | view | `{"filters": [{schema, relation, column, predicate}]}` | 1.0 | every `view_filter` of the view |

Both shares are kept because calls are skewed by hot point lookups: in the sample workload, `customers.id = ?` is 56 % of the calls but 25 % of the statements, while `deleted_at IS NULL` is in 38 % of both. Interpreting them (soft-delete marker, tenant key, default population) is the agent's job.

Example (`customers`, sample workload): `usual_filters = {"statements": 8, "calls": 213, "filters": [{"column": "deleted_at", "predicate": "is_null", "statements": 3, "calls": 80, "share_statements": 0.375, "share_calls": 0.3756}, {"column": "id", "predicate": "eq", …}, …]}`.

Known limits: statements hitting partition children directly are lost (the catalog holds parents only); `pg_stat_statements` evicts rare statements (`dealloc`) and its counters cover only the time since `stats_reset`; JSqlParser is not the Postgres grammar, so rare syntax fails (`OPERATOR(pg_catalog.=)`, `TABLESAMPLE`) and is counted; a statement's joins inside a view it queries are not attributed to the statement (they are `view_join` evidence); `SELECT` targets of `INSERT … ON CONFLICT … WHERE` are not walked.

## Code layout

| Class | Role |
|---|---|
| `metadata.HarvestPrerequisites` | target checks before any stage: version, `pg_stat_statements` loaded, `pg_read_all_stats` |
| `metadata.querymining.QueryMiningStage` | `@Order(3)`: delete, mine views, mine history in chunks, snapshot, derive evidence, derive facts |
| `metadata.querymining.SqlExtractor` | JSqlParser walk: scopes, name resolution, references; no database access |
| `metadata.querymining.CatalogIndex` | Stage 1's relations and columns in memory |
| `metadata.querymining.PgStatementsQueries` | target SQL: `EXTENSION_SCHEMA`, `INFO`, `TOP_QUERYIDS`, `STATEMENTS` |
| `metadata.querymining.QueryMiningStoreQueries` | app SQL: deletes, inserts, `DERIVE_EVIDENCE`, `DERIVE_FACTS` |
| `metadata.querymining.QueryMiningTables` | qualified table names |

New vocabulary in `Vocabulary`: stage `query_mining`; evidence types above; fact fields `query_activity`, `usual_filters`, `column_usage`, `view_filters`; enums `StatementOrigin`, `Command`, `Clause`, `Access`, `Predicate`, `JoinType`. No new source. `FactStore.INSERT_EVIDENCE_ROWS` (head of an `INSERT … SELECT` into `evidence`) and `Db.insertReturningId` were added.

## Verified

`SqlExtractorTest` (unit, no database) covers name resolution, every predicate, OR/NOT nesting, join ordering and type flips, composite / USING / NATURAL / self / correlated / LATERAL / IN-subquery joins, derived tables, CTEs (incl. renames, shadowing, data-modifying), UNION, GROUP BY / ORDER BY by position and alias, the three sample view definitions, and typed-literal parameters (`date $1`, `timestamptz $1 - interval $2`, rewrite skipping strings, quoted names, dollar quotes and comments).

[`backend/dev/query-workload.sql`](../../backend/dev/query-workload.sql) resets `pg_stat_statements` and runs a known mix of 15 statement shapes (with a parse failure, typed literals in Q4 and Q6, a system-catalog query, a statement that fails on the server, and rolled-back writes). [`backend/dev/query-mining-checks.sql`](../../backend/dev/query-mining-checks.sql) checks invariants (cited evidence exists and belongs to the relation or the datasource, one fact per subject and field, every reference resolved, joins stored once per pair, shares within 0..1) and exact expected values for every fact field.

## Purge

Target (forget the observed statements): `SELECT pg_stat_statements_reset();`
Ours: `DELETE FROM delveq.query_statement WHERE datasource = '<name>';` and `DELETE FROM delveq.fact / delveq.evidence WHERE datasource = '<name>' AND stage = 'query_mining';` (facts first). A catalog rebuild also removes the references and view statements by cascade.
