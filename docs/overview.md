# Overview

Postgres Schema-Understanding Agent: an AI agent that answers business questions about a Postgres database ("how many users subscribed since last year?", "revenue in the last 6 months?") by writing its own SQL. To work across hundreds of tables, it relies on a **metadata knowledge base built automatically from the database itself**.

Sources: Design report v0.1, Metadata requirements v0.1, Harvesting pipeline v0.1, Agentic harvest and maintenance v0.2. Where documents disagree, the later one wins (v0.2 replaces v0.1's single-call LLM stage with a table agent).

## Scope of this phase

- In scope: **collecting** metadata from the target database, and **harvesting** it into a knowledge base of facts, edges and search documents. This is a **first, full build**.
- Out of scope: refresh and drift (catalog diff, staleness, change work orders, cascades), retrieval at question time, ambiguity handling, learning from interactions, execution safety.

## Core constraints

| Constraint | Decision |
|---|---|
| Only source of information | The database itself. No docs, no data dictionary, no input from the app team. |
| Automation | Fully automated. Human input is optional and minimal. |
| Privileges | Read-only role + `pg_read_all_stats`. `pg_stat_statements` used when enabled. DDL event triggers (superuser) are optional only. |
| Load on target | Cheap queries only: catalog, statistics views, sampling. Use a replica when one exists. |
| Known limit | Business definitions ("what revenue means here") cannot be fully derived. Handled later by stated assumptions, not upfront configuration. |

## Design principles

1. **Facts with provenance.** Every piece of metadata is a fact with source, confidence and evidence. No unexplained claims.
2. **Canonical facts, rendered documents.** The fact store is the source of truth. Search documents are generated from facts, never edited.
3. **Code measures, the agent judges.** Deterministic stages never call the LLM; semantic decisions never live in hand-written rules.
4. **Deterministic first, LLM last.** Cheap stages run first; the LLM reads facts, edges and values, never raw table data.
5. **Identify by OID, not name.** Table OID and column `attnum` survive renames; the name is a secondary key (OIDs change on dump/restore).
6. **Every write cites evidence**, by stable ID (table OID, OID + attnum, constraint OID).
7. **Humans outrank automation.** Source precedence: `catalog` > `human_statement` > `history_query` > `sample` = `statistics` > `llm`; sources sit on evidence, and a fact ranks as the weakest source it cites.
8. **PII rules are enforced by tools**, not by prompts.
9. **Start simple.** One Postgres metadata database (pgvector + full-text / `pg_trgm`). Graph DB only if ever needed.

## Metadata layers

| # | Layer | Source | Gives | Built in |
|---|---|---|---|---|
| 1 | Structure | `pg_catalog` | tables, columns, types, constraints, declared FKs, enums, comments, indexes, view definitions | Collection |
| 2 | Statistics | `pg_class`, `pg_stats`, `pg_stat_user_tables` | row counts, liveness, null/distinct fractions, ranges | Collection |
| 3 | Usage | `pg_stat_statements` | joins the app really uses, habitual filters, frequency | Collection |
| 4 | Data shape / values | sampling (`TABLESAMPLE`) | categorical values, formats, units, JSONB keys, PII | Collection |
| 5 | Relationships | layers 1–4 + inclusion tests | join edges with cardinality, incl. undeclared ones | Harvest |
| 6 | Semantics | table agent over layers 1–5 | grain, roles, descriptions, synonyms, clusters, value aliases | Harvest |
| 7 | Learned knowledge | interactions | question log, trust-graded examples | Later phase |

## Architecture

```
TARGET DB (read-only)          METADATA DB (Postgres + pgvector)          AGENT
 pg_catalog          ─┐
 pg_stats / pg_class ─┼─ Collection ─► objects, evidence,       ─┐
 pg_stat_statements  ─┤  (stages 1–4)   deterministic facts,     │
 sampled rows        ─┘                 values                   │
                                                                 ▼
                         Harvest ─────► edges + edge evidence,   ─► documents ─► retrieval tools
                         (stage 5 edges, LLM facts, clusters        (vector +
                          table agent,                               lexical +
                          render)                                    metadata)
```

| Store | Holds |
|---|---|
| objects | schemas, tables, columns, identity = OID + attnum, name as secondary key |
| evidence | raw measurements: catalog/stats snapshots, parsed query patterns, profiles, test results |
| facts | every metadata item: subject, field, value, source, confidence, status, evidence IDs |
| edges + edge evidence | the join graph and the reasons behind each edge |
| values | categorical values, frequencies, aliases (value index) |
| documents | rendered search docs: embedding text, lexical text, filter metadata |
| harvest state | job runs, snapshots, input hashes, embedding cache |

## Division of labour

| Concern | Code | Agent |
|---|---|---|
| Catalog, stats, query mining, profiling | Runs and stores facts + evidence | Reads them |
| Edge candidates | Scores every candidate; creates declared and clear-cut edges | Resolves ambiguous candidates |
| Edge confidence | Computed from cited evidence | Decides edge status; its judgment is one evidence item |
| Semantics | — | Writes facts |
| Scheduling | Levels, work orders, retries | — |
| PII / exposure | Sets exposure level; tools enforce it | Sees shapes only for PII |
| Validation | Post-run checks | Fixes what fails |
| Rendering | From facts only | — |

## Detail documents

- [metadata-collection.md](metadata-collection.md): reading tables, columns, constraints, FKs, indexes, statistics, query history and samples from the target DB.
- [metadata/catalog.md](metadata/catalog.md), [metadata/statistics.md](metadata/statistics.md): stages 1 and 2 as built.
- [knowledge-harvest.md](knowledge-harvest.md): turning collected metadata into edges, semantic facts, clusters and search documents.

## Open questions (this phase)

- Fact conflict resolution beyond precedence (e.g. LLM vs query evidence).
- Bootstrap duration of the first harvest at ~500 tables.
- Detailed privacy rules (never-sampled columns, PII detection tuning).
- Whether to enable the defer-once rule for ambiguous edges.
- Tool-call / token budget per agent run and what happens when it runs out.
- Evaluation set: known joins and hand-written descriptions.
- A new name for the "harvest" phase.
