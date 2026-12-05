# Knowledge Harvest

Harvest turns the collected metadata (see [metadata-collection.md](metadata-collection.md)) into the knowledge base: **edges** (the join graph), **semantic facts** on tables and columns, **table clusters**, **value aliases** and **search documents**. This phase covers the first full build only; refresh and staleness are out of scope.

## Flow

```
(collection, stages 1–4, per table, parallel)
── barrier: global key index (PK/unique columns by type, with value ranges) ──
1 Edge candidates (stage 5)          global
    score evidence for every candidate column
    code creates certain edges; the rest flagged "ambiguous"
2 Scheduling
    levels from known edges (Kahn's algorithm, cycles broken) · join-graph clustering
3 Table agent (replaces v0.1 stage 6) per level, tables in parallel
    work order + compact cards of processed parents
    investigator subagent per ambiguous column -> set_edge
    writes table and column facts
4 Validation -> cluster naming -> render documents (stage 7)
```

v0.1 ran the LLM as one batched call per table. **v0.2 replaces it with a table agent** that explores the metadata store freely and writes facts and edges through validated tools. Free method, fixed outputs.

## Records

| Record | Fields |
|---|---|
| Fact | id · subject (table OID, or OID + attnum; name secondary) · field · value · confidence · status · evidence IDs · run_id, written_at. No source of its own: it ranks as the weakest source it cites |
| Edge | id · child (OID, attnums) → parent (OID, attnums) or none · kind · cardinality · condition (polymorphic) · path (jsonb) · status · confidence (computed by code) · evidence · usage · note · rationale |
| Evidence | id · type (`declared_fk`, `catalog`, `stats`, `query_join`, `view_join`, `inclusion`, `range_overlap`, `uniqueness`, `timestamp_order`, `naming_type`, `profile`, `llm_judgment`, `human_statement`) · source (`catalog` \| `human_statement` \| `history_query` \| `sample` \| `statistics` \| `llm`, fixed by type) · subject refs (stable IDs) · measured result (for `llm_judgment`: the judgment and its rationale) · measured_at · input hash |

Precedence: **`catalog` > `human_statement` > `history_query` > `sample` = `statistics` > `llm`**. A fact ranks as the weakest source it cites: every LLM fact cites its own `llm_judgment` evidence, every human fact a `human_statement`. The agent can never overwrite or retire a declared or human fact; it can only flag it for review.

## Step 1 · Edge inference (stage 5, deterministic)

Every relationship, declared or inferred, becomes one edge with its evidence.

### Candidate generation

Testing every column against every key grows as n², so candidates are filtered first:

1. Parent must be a **PK or unique** column.
2. **Types must match** (uuid → uuid, bigint → bigint).
3. **Name similarity ranks, never gates**: strip `_id`, `_ref`, `_uuid`, `_code`, match stem to table names (singular/plural). An unhinted uuid column is still tested against all uuid keys.
4. **Statistics prune for free**: child range must fit inside parent range; child distinct count ≤ parent row count.
5. Only the **top 3–5 candidates** per column get an **inclusion test** (~10k sampled child values, looked up via the parent's PK index).

### Evidence strength

| Evidence | Example | Strength |
|---|---|---|
| Declared FK | `orders.user_id REFERENCES users(id)` | Certain |
| Observed in queries / views | app joins `orders.customer_ref = customers.uuid` 12k/day | Very strong |
| Value inclusion | 9,998 of 10,000 sampled values found in parent | Strong, weighted by value distinctiveness |
| Naming + type | `user_id bigint` ↔ `users.id bigint` | Weak alone, good combined |
| LLM judgment | "owner_id probably refers to users" | Tie-breaker only |

Decisions:

- **Small integers match everything.** Values 1–40 are "included" in any table with 40+ rows. uuid ≈ proof; wide bigint range = strong; small int range = weak, needs naming or query evidence.
- **Inclusion is a rate, not yes/no.** A few orphans (deleted parents) are normal.
- **Cardinality** is an edge attribute: N:1 unless the child is unique (constraint, or distinct ≈ rows) → 1:1. Many-to-many = two N:1 edges through a bridge table.
- **Special kinds** are modelled explicitly:
  - `polymorphic`: `commentable_type` + `commentable_id`, edge carries a condition (`type = 'Post'` → `posts`).
  - `jsonb`: reference inside JSON, edge carries a path (`metadata->>'order_id'`).
  - `external`: IDs into another system (Stripe, another service). No parent, a required note, never joined.
- **Code creates** declared FKs and clear-cut inferred edges. Remaining candidate columns are flagged **ambiguous** for the agent.

## Step 2 · Scheduling

- **Levels** via Kahn's algorithm on known edges: lookups and roots = level 0, their children = level 1, etc. Each level runs **in parallel**; a serial queue is too slow for hundreds of tables.
- **Cycles** (`users` ↔ `orders` via `last_order_id`): when Kahn stalls, the table with more incoming edges goes first; the other side gets only the parent's deterministic packet.
- **Clustering** on the join graph (deterministic) groups tables into `table_cluster`s. Named later by the LLM. Called "cluster" not "domain" to make clear it comes from join structure.
- **One-directional order**: incoming edges never change a parent's semantic facts (grain, role, bridge flag, description come from its own columns and outgoing edges). "Referenced by" is added at render time, so parents are never revisited.

## Step 3 · Table agent

One run per table, started by a **work order** of type `harvest`. The work order carries **structured facts with IDs**, never rendered cards, so the agent can cite them.

| Part | Content |
|---|---|
| Header | type, table, run ID |
| Table facts | current deterministic table facts with IDs, source, confidence |
| Columns | full facts/profiles; compact form (name, type, key membership) for wide tables |
| Edges | incoming and outgoing, with status, confidence, evidence |
| Neighbours | **compact cards** of already-processed parents: grain, one-line description, key columns |
| Required outputs | fields that must exist when the run ends |

### Investigator subagent

- Called by the table agent via `investigate_column` for **one ambiguous child column**.
- Can read any table's packet or card, search names, run bounded tests, as far as needed (settling `amt_po_id` may take three tables).
- **Never starts another table agent** (that caused cycles and repeated work in the first design).
- Returns **only the edge decision**; its exploration stays out of the table agent's context.
- Each investigation is owned by one child column, so no edge is investigated twice.
- If the parent is not yet processed, it uses the parent's deterministic packet. Optional **defer once**: on low confidence, return `defer(parent)` and re-queue the child after it, at most once per table.

### Tools

| Kind | Tools |
|---|---|
| Read | `get_table_packet`, `get_card`, `get_edges`, `get_candidates`, `get_query_joins`, `get_usual_filters`, `get_view_joins`, `find_columns`, `find_tables`, `profile_column` (always safe), `sample_values` (only at `values` / `examples` exposure) |
| Test | `inclusion_test`, `range_overlap`, `uniqueness_check`, `timestamp_order`. Bounded (sampled, timeout, read-only, replica); each stores an evidence record and returns its ID |
| Write | `upsert_fact`, `set_edge`, `flag_for_review`, `investigate_column` (table agent only) |

The investigator gets read, test and `set_edge`. The table agent gets everything.

**Write validation** (code, on every call): evidence non-empty and every cited ID exists; subject OID/attnum is live; field from the allowed vocabulary and value of the right type (roles and table types are enums); declared/human facts cannot be overwritten. Failures return a reason so the agent can retry.

**PII**: for `shape_only` columns, `sample_values` returns the profile with a refusal note. The agent can still record e.g. role = contact email, PII, not joinable, without seeing a single value.

### set_edge and confidence

```
set_edge(child = orders.client_uuid, parent = customers.uuid,
         kind = inferred, cardinality = N:1, status = active,
         evidence = [ev#901 inclusion 100%, ev#902 query joins 3k/day, ev#903 type uuid = uuid],
         rationale = "...")
```

- **The agent decides the status; code computes the confidence** from the cited evidence using the strength table. The agent's own judgment is added as one `llm_judgment` item (tie-breaker). A name match alone can never produce 0.95.
- Statuses used at build time: `active`, `deprecated` (valid for older rows), `rejected` (kept so it is not re-proposed), `external`, `unresolved` (retried after table descriptions exist).
- Checks: parent is PK/unique with compatible type; evidence IDs exist; a declared FK cannot be overridden; kind-specific fields complete (polymorphic → condition, jsonb → path, external → note and no parent); **at most one active edge per child column** (except polymorphic with different conditions).

### Required outputs

| Level | Fields |
|---|---|
| Table | table_type · grain · description · synonyms · soft-delete marker (or none) · history/versioning pattern (or none) · tenant key (or none) · key_columns · bridge flag |
| Every live column | role (with timestamp sub-role) · description · synonyms where meaningful · unit/currency for amounts · value aliases for categorical columns · edge decision for every join candidate |

Key semantic decisions:

- **Grain** (what one row represents) is the single most important fact. Inferred from PK/unique constraints, edge cardinality and column patterns. Example: `subscriptions` = one row per subscription, many per user, so "how many users subscribed" needs `COUNT(DISTINCT user_id)`. Grain + edge cardinality prevent **fan-out** errors.
- **Table type**: event log, current state, lookup/enum, bridge, audit/history, staging, legacy.
- **Column role**: identifier, foreign key, timestamp (created / updated / event / validity bound), soft-delete marker, status/enum, money amount (with currency and unit), tenant key, flag, free text, external reference, polymorphic type/id.
- **History pattern** and its current-row filter: `valid_to IS NULL`, `is_current`, max version, latest snapshot, latest event per entity.
- **Descriptions are decoded from evidence**, not guessed from names (`apt_mnt` → "apartment maintenance requests" only if evidence supports it).
- **Synonyms** for tables and columns; **value aliases** per categorical value (`DE` → Germany, Deutschland; `past_due` → overdue).

### Wide tables

Other columns are listed compactly; the agent fetches details with tools, and validation catches skipped columns. If quality drops, split into batches of 30–50 columns sharing table facts, keeping related columns together (`*_from`/`*_to`, `*_type`/`*_id`, amount/currency, key or index members).

## Step 4 · Validation, cluster naming, rendering

**Post-run validation** (code):

- Every required field present for the table and every live column.
- No fact or edge references a dropped OID/attnum.
- Every LLM fact and edge decision has evidence and a rationale.
- Edge invariants hold.
- On failure: re-prompt with the missing list, **at most twice**, then flag for human review.

**Cluster naming**: after all tables are processed, the LLM names each join-graph cluster (billing, auth, catalog…). Supports navigation cluster → table → column.

**Render documents (stage 7, deterministic)**: generated from facts, never hand-edited.

| Document | One per | Matches a question mentioning… |
|---|---|---|
| Cluster card | table_cluster | an area of the business |
| Table card | table | an entity |
| Column doc | column | an attribute, not the table |
| Value entry | categorical value | a data value ("Germany", "premium plan") |

Each document has three parts:

1. **Embedding text**: natural-language description, for semantic match.
2. **Lexical text**: identifiers split and expanded (`cust_acq_dt` → "cust acq dt customer acquisition date") + synonyms and aliases. Identifiers embed poorly; exact tokens matter.
3. **Filter metadata**: doc type, cluster, schema, object ID, is-live, fact versions it was rendered from.

Join edges are **not** documents; they stay in the graph (edges table, loaded in memory for path-finding). Example documents (trusted Q→SQL) come later from the interaction log, not from harvest.

```
TABLE CARD
subscriptions - one row per subscription (user may have many). Cluster: billing.
Rows ~240k, active writes. Soft-delete: deleted_at.
Key cols: user_id->users.id, plan_id->plans.id,
  status{trialing,active,past_due,canceled}, started_at (timestamptz), canceled_at.
Usually filtered: deleted_at IS NULL.
```
