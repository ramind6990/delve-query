# Stage 5 · Declared edges (as built)

Stage 5 turns every declared foreign key into an **edge** of the join graph. It reads only our database (the `declared_fk` evidence of Stage 1b, see [catalog.md](catalog.md)) and is the only place where code creates edges. Everything else, including joins observed in queries and views, is left to the table agent (see [knowledge-harvest.md](../knowledge-harvest.md)).

## Rules of this phase

- **Full build only.** The stage deletes its own edges (`datasource` + `stage = edges`), then writes fresh ones, in one transaction. A catalog rebuild also removes them by cascade (child and parent relation ids).
- **Declared FKs only, trusted.** Each becomes an edge with confidence 1.0, including FKs added `NOT VALID`. `validated` stays on the `declared_fk` evidence for a later check that tests an FK before trusting it.
- **Query and view joins are not edges.** A join can be between two children of one parent (`orders.customer_id = invoices.customer_id`), on non-key columns, or come from an ad-hoc query. They stay `query_join` / `view_join` evidence for the agent.
- **Who wrote an edge** is its `stage`: `edges` here; the agent and humans will write their own.

## Table `edge` (migration `V4__catalog_facts_edges.sql`)

| column | meaning |
|---|---|
| `child_relation_id`, `schema_name`, `relation_name`, `child_columns` | the referencing side; composite keys stay one edge, columns in key order |
| `parent_relation_id`, `parent_schema_name`, `parent_relation_name`, `parent_columns` | the referenced key, lined up with `child_columns`; `parent_relation_id` is null when the parent lies outside the collected schemas (names kept) |
| `kind` | `declared` (later `inferred`, `polymorphic`, `jsonb`, `external`) |
| `cardinality` | `many_to_one`, or `one_to_one` when the child columns contain a full key of the child |
| `condition`, `path` | for polymorphic and jsonb edges (agent) |
| `status` | `active` (later `deprecated`, `rejected`, `unresolved`, …) |
| `confidence` | 0–1, computed by code from the cited evidence |
| `evidence_ids` | `bigint[]`, never empty |
| `note`, `rationale` | free text; `note` = "parent outside the collected schemas" when the parent id is null |
| `stage`, `datasource`, `written_at` | writer, datasource, time |

## How a declared edge is built (`EdgeStoreQueries.DECLARED_EDGES`)

One `INSERT … SELECT` over the datasource's `declared_fk` evidence:

- child and parent columns from the evidence; the parent relation resolved by name;
- kind `declared`, status `active`, confidence 1.0;
- cardinality `one_to_one` when some key of the child without a predicate (from its `table_catalog` evidence) has all its columns among the child columns; the edge then also cites that `table_catalog`. Otherwise `many_to_one`, citing the `declared_fk` only.

Examples (sample target): `orders.customer_id → customers.id` N:1; `order_items.order_id → orders.id` N:1 (part of the PK only); `cat_profiles.case_id → cat_cases.id` 1:1 (it is the child's PK); `cat_cases (head_region, head_code) → cat_heads (region, code)` one composite edge; `customers.sales_rep_id → crm.sales_reps.id` with a null parent id and a note.

## Code layout

| Class | Role |
|---|---|
| `metadata.edges.EdgeStage` | `@Order(5)`: delete the stage's edges, insert declared edges |
| `metadata.edges.EdgeStoreQueries` | `EDGE`, `DELETE_STAGE`, `DECLARED_EDGES` |

New vocabulary in `Vocabulary`: stage `edges`; enums `EdgeKind`, `EdgeStatus`, `Cardinality` (only the values used so far).

## Verified

[`backend/dev/edge-checks.sql`](../../backend/dev/edge-checks.sql) runs 12 checks: one edge per declared FK; cited evidence exists and is catalog evidence of the child relation; all declared, active, 1.0, child and parent columns of equal length; no edge from query joins; N:1 vs 1:1 (1:1 cites the key evidence too); composite and self-referencing FKs; a NOT VALID FK; the FK into `crm`; a partitioned child. All pass after two consecutive harvests with identical counts.

## Purge

Ours: `DELETE FROM delveq.edge WHERE datasource = '<name>' AND stage = 'edges';`. A catalog rebuild also removes them by cascade.
