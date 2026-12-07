# Knowledge Harvest

Harvest turns the collected metadata (see [metadata-collection.md](metadata-collection.md)) into the knowledge base: **edges** (the join graph), **semantic facts** on tables and columns, **value aliases**, **cards** and **search documents**. Table clusters and business concepts are postponed (see Step 4). This phase covers the first full build only; refresh and staleness are out of scope.

## Flow

```
(collection, stages 1–4 + 1b, per table)
1 Declared edges (stage 5, deterministic)      declared FKs only
2 Table agent (replaces v0.1 stage 6)           per table
    work order: catalog structure + facts + evidence of the table and its columns
    decides every column's role, investigates suspicious columns itself -> set_edge
    writes table and column facts
3 Document Generation (deterministic + embedding model)   cards and search documents
```

v0.1 ran the LLM as one batched call per table. **v0.2 replaces it with a table agent** that explores the metadata store freely and writes facts and edges through validated tools. Free method, fixed outputs. Code does only what is certain; everything that needs judgement goes to the agent.

## Records

| Record | Fields |
|---|---|
| Fact | id · subject (table OID, or OID + attnum; name secondary) · field · value · confidence · status · evidence IDs · run_id, written_at. No source of its own: it ranks as the weakest source it cites |
| Edge | id · child (OID, attnums) → parent (OID, attnums) or none · kind · cardinality · condition (polymorphic) · path (jsonb) · status · confidence (computed by code) · evidence · usage · note · rationale |
| Evidence | id · type (`declared_fk`, `table_catalog`, `column_catalog`, `check_constraint`, `stats`, `query_join`, `view_join`, `inclusion`, `range_overlap`, `uniqueness`, `timestamp_order`, `naming_type`, `profile`, `llm_judgment`, `human_statement`) · source (`catalog` \| `human_statement` \| `history_query` \| `sample` \| `statistics` \| `llm`, fixed by type) · subject refs (stable IDs) · measured result (for `llm_judgment`: the judgment and its rationale) · measured_at · input hash |

Precedence: **`catalog` > `human_statement` > `history_query` > `sample` = `statistics` > `llm`**. A fact ranks as the weakest source it cites: every LLM fact cites its own `llm_judgment` evidence, every human fact a `human_statement`. The agent can never overwrite or retire a declared or human fact; it can only flag it for review.

## Step 1 · Declared edges (stage 5, deterministic)

As built: [metadata/edges.md](metadata/edges.md).

- Every **declared FK** becomes one edge: kind `declared`, status `active`, confidence 1.0. The FK is assumed valid; `validated` (NOT VALID) stays on the `declared_fk` evidence for a later validation layer.
- **Cardinality** is an edge attribute: N:1 unless the child columns hold a full key of the child → 1:1. Many-to-many = two N:1 edges through a bridge table.
- **Query and view joins are not edges.** They are evidence (`query_join`, `view_join`) the agent receives: a join can be between two children of the same parent (`orders.customer_id = invoices.customer_id`), on non-key columns, or come from an ad-hoc query.
- **No candidate generation in code.** The agent infers candidates itself; the tools it uses are designed with the agent.

What the agent decides later, with the evidence it gathers:

| Evidence | Example | Strength |
|---|---|---|
| Declared FK | `orders.user_id REFERENCES users(id)` | Certain (edge already exists) |
| Observed in queries / views | app joins `orders.customer_ref = customers.uuid` 12k/day | Very strong, if one side is a full key |
| Value inclusion | 9,998 of 10,000 sampled values found in parent | Strong, weighted by value distinctiveness |
| Naming + type | `user_id bigint` ↔ `users.id bigint` | Weak alone, good combined |
| LLM judgment | "owner_id probably refers to users" | Tie-breaker only |

- **Small integers match everything.** Values 1–40 are "included" in any table with 40+ rows. uuid ≈ proof; wide bigint range = strong; small int range = weak, needs naming or query evidence.
- **Inclusion is a rate, not yes/no.** A few orphans (deleted parents) are normal.
- **Special kinds** are modelled explicitly:
  - `polymorphic`: `commentable_type` + `commentable_id`, edge carries a condition (`type = 'Post'` → `posts`).
  - `jsonb`: reference inside JSON, edge carries a path (`metadata->>'order_id'`).
  - `external`: IDs into another system (Stripe, another service). No parent, a required note, never joined.

## Step 2 · Scheduling

To be designed with the agent. Levels (Kahn's algorithm) can only use declared edges before the agent runs, so they are a best-effort order: a child sees the compact cards of parents already processed, otherwise their deterministic packet. Incoming edges never change a parent's semantic facts (grain, role, table type, description come from its own columns and outgoing edges); "referenced by" is added at render time, so parents are never revisited.

## Step 3 · Table agent

One run per table, started by a **work order** of type `harvest`. Before the call, code gathers the table and its columns: **structure from `catalog_*`** plus **structured facts and evidence with IDs**, never rendered cards, so the agent can cite them.

The input is the **table packet**, as built: [metadata/packet.md](metadata/packet.md).

| Part | Content |
|---|---|
| Header | type, table, column count, wide flag (run ID later) |
| Table | structure, table facts, indexes, multi-column CHECKs, sample |
| Relationships | declared edges in and out, query joins and view joins seen from the table, views reading it |
| Columns | one full block per column; compact blocks for wide tables (full block through a tool) |
| Required outputs | fields that must exist when the run ends (later) |

Table agents run **one at a time**; related tables are named in the relationships section, and a `get_card` tool (later) returns any table's card on request instead of pushing neighbour cards into the input.

### Column investigation

- The table agent receives **every column with everything collected** (catalog, statistics, usage, profile, allowed values, PII) and decides each column's role. Most are plain columns.
- When a column looks like a reference, the agent **investigates it itself** (no subagent): it can read any table's packet or card, search names, run bounded tests, as far as needed (settling `amt_po_id` may take three tables), and it sees the table's other columns (`*_type` next to `*_id`, amount next to currency).
- It never starts another table agent.
- If the parent is not yet processed, it uses the parent's deterministic packet.
- Truly ambiguous cases (the agent's confidence stays below `delveq.agent.escalate-below` after exploring) are put to a human as **escalated questions** (a non-blocking queue; the item stays pending). A table with no question is done; one with open questions waits; once all its questions are answered, a resolve run settles it with a fresh packet. Designed in [metadata/table-agent.md](metadata/table-agent.md#escalated-questions).

### Tools

Designed in [metadata/table-agent.md](metadata/table-agent.md#tools). In short:

| Kind | Tools |
|---|---|
| Read (our Postgres) | `list_tables` (with keys and their types), `get_table` (card or compact packet), `get_column` (full column block), `get_queries` (mined statements) |
| Test (target, bounded) | `compare_columns`: stored-fact comparison plus an inclusion test (sampled, timeout, read-only, tagged `/* delveq harvest */`, aggregates only); stores an `inclusion` evidence and returns its ID |
| Write | `set_edge`, `escalate_to_human`. Table and column facts come from the run's structured output, not from a tool |

No name-pattern search: the agent picks candidates from the table list. Uniqueness and timestamp-order tests are left for later, if needed.

**Write validation** (code, on every call): evidence non-empty and every cited ID exists; the subject is live; values from the allowed vocabulary; declared, catalog and human facts or edges cannot be overwritten, only the agent's own earlier ones. Failures return a reason so the agent can retry.

**PII**: values withheld by exposure stay withheld in every tool (`get_column` shows `values: hidden`), and `compare_columns` returns aggregates only. The agent can still record e.g. role = contact email, PII, not joinable, without seeing a single value.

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
| Table | table_type · grain · description · synonyms · soft-delete marker (or none) · history/versioning pattern (or none) · tenant key (or none) · key_columns |
| Every live column | role (with timestamp sub-role) · description (including what SQL needs, such as the unit of an amount) · synonyms where meaningful · value aliases for categorical columns · an edge for every reference role (foreign key, polymorphic id, external reference) |

Key semantic decisions:

- **Grain** (what one row represents) is the single most important fact. Inferred from PK/unique constraints, edge cardinality and column patterns. Example: `subscriptions` = one row per subscription, many per user, so "how many users subscribed" needs `COUNT(DISTINCT user_id)`. Grain + edge cardinality prevent **fan-out** errors.
- **Table type**: event log, current state, lookup/enum, bridge, audit/history, staging, legacy.
- **Column role**: identifier, foreign key, timestamp (created / updated / event / validity bound), soft-delete marker, status/enum, money amount (its unit in the description), tenant key, flag, free text, external reference, polymorphic type/id.
- **History pattern** and its current-row filter: `valid_to IS NULL`, `is_current`, max version, latest snapshot, latest event per entity.
- **Descriptions are decoded from evidence**, not guessed from names (`apt_mnt` → "apartment maintenance requests" only if evidence supports it).
- **Synonyms** for tables and columns; **value aliases** per categorical value (`DE` → Germany, Deutschland; `past_due` → overdue).

### Wide tables

Other columns are listed compactly; the agent fetches details with tools, and validation catches skipped columns. If quality drops, split into batches of 30–50 columns sharing table facts, keeping related columns together (`*_from`/`*_to`, `*_type`/`*_id`, amount/currency, key or index members).

## Step 4 · Document Generation (as built)

The flow's last step: Harvesting Metadata → Agent Labeling → Answer Resolution → **Document Generation**. Deterministic except the embedding model; no LLM writes a document. It covers the tables the agent is finished with (`batch_table` status `done` or `exhausted`) and replaces the datasource's cards and documents in one transaction.

The assistant agent (later) works table-first: search the embedded documents to find tables, read the **table card** of the ones it picks, then the **column blocks** of the columns it filters or aggregates on, then write SQL.

**Embedded** (one `search_document` per table and per column, vector only):

| Doc | Embedding text | Metadata (not embedded) |
|---|---|---|
| Table | kind + name (raw and split into words; schema when not `public`), grain, description, synonyms | kind, table_type, rows |
| Column | column name (raw and split) + its table's name, description, synonyms | type, role, timestamp_role |

Short labelled sentences, one per line, a line left out when its fact is missing:

```
Table order_items (order items).
One row per product line of an order.
Each line holds the product, quantity and unit price of one item in a customer's order.
Also called: order lines, line items, basket items.

Column total_cents (total cents) of table orders.
Order total expressed in cents. Divide by 100 for major currency units.
```

- Role is not embedded (noise in the vector); it stays in the metadata.
- The table's own description stays out of its columns' texts, so the columns of a table do not all share one vector.
- Column documents exist to **find tables**: an attribute a table description cannot list (wide tables) or a question that names an attribute rather than an entity. The search tool will roll column hits up to their table; its prompt must say so.
- `embedding_text` holds exactly what was embedded.

**Attached, never embedded** (rendered from `catalog_*` + `fact` + `edge` through the packet with full column blocks, exposure already enforced; no evidence ids, confidences or statistics internals):

- `table_card`: grain, description, type, rows, writes, synonyms, comment, keys, identifying columns, soft delete / history / tenant key, usual filters, indexes, checks, edges out and in (rejected left out), views reading it, and one line per column (type, key, role, reference, description).
- `column_card`: one block per column: definition, role, description, synonyms, key, references, allowed values, common values, examples (or `values: hidden (privacy)`), value aliases, nulls / distinct / range, numbers, length, formats, JSON keys, array elements, PII.

**Code**: shared package `document` (harvest writes, the assistant reads): `Documents` (records), `DocumentStore`, `Embedder` (Spring AI `EmbeddingModel`, OpenAI `text-embedding-3-small` by default, `DELVEQ_EMBEDDING_MODEL`), `DocumentProperties` (`delveq.document.embedding-batch-size`). Generation in `metadata.document`: `TableSources`, `CardRenderer`, `EmbeddingTexts`, `Identifiers`, `DocumentGenerator`. Batch step: `metadata.batch.DocumentGenerationRunner` + `DocumentRunStore` (`document_run`), `POST /api/documents` (202, then `GET /api/documents/runs/{id}` or `latest`), fourth step `documents` in `GET /api/pipeline`.

**Storage** (`V9__documents.sql`): pgvector created in schema `delveq`; `search_document.embedding` has no fixed dimension (the model can change); no vector index yet (it needs a dimension and comes with the search tools). Keyed by names, no FK to the catalog: a re-harvest leaves them readable until the next generation replaces them.

### Retrieval smoke test (dev seed, 2026-12-07)

Seven finished tables (64 columns), `text-embedding-3-small`, plain cosine search, column hits rolled up to tables. 11 of 13 questions rank the right table first: "total revenue in the last 6 months" → `monthly_revenue`, "when was each order shipped" → `orders.shipped_at`, "orders paid with paypal" → `orders.payment_method`, "customers from Germany" → `customers.country_code` (its description lists `DE`), "how long is the warranty of a product" → `warranty_terms`; the bare identifiers `customer_id` and `sku` come first too, so lexical search is not needed yet on this seed. Misses: "how many units of each product were sold" and "average basket size" need `order_items`, which was not finished (waiting on two questions); their scores stay low (≈ 0.2–0.4), which tells the assistant the match is weak. Column hits often beat the table's own document (`payment_method` 0.41 vs `orders` 0.35), which supports embedding columns.

### Later

- **Search tools** for the assistant: `search_tables(query, k)` (column hits rolled up to tables), `get_table_card(table)`, `get_table_columns(table, columns?)`.
- **Lexical search** (tsvector / `pg_trgm` on names) if the retrieval smoke test (`RetrievalSmokeDevTest`) shows exact names or abbreviations missed.
- **Value lookup** ("Germany" → `'DE'`): values are in the column blocks, not searchable yet.
- **Clustering** of tables and **business concepts**: postponed. Concepts are open-ended; they may come from the learning stage (questions, answers and their SQL).
- **Post-run validation** over all tables (required fields, edge invariants, reference-signal audit): not built.
