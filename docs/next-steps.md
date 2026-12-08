# Next steps

Collection stages 1–4 are built and checked ([catalog](metadata/catalog.md), [statistics](metadata/statistics.md), [query mining](metadata/query-mining.md), [profiling](metadata/profiling.md)), and so are the deterministic parts before the agent: Stage 1b catalog evidence and facts ([catalog.md](metadata/catalog.md#stage-1b--catalog-evidence-and-facts-as-built)), edges from declared FKs ([edges.md](metadata/edges.md)), and the agent's input, the table packet ([packet.md](metadata/packet.md)).

The **table agent** of [knowledge-harvest.md](knowledge-harvest.md) is built for one table, harvest run only ([metadata/table-agent.md](metadata/table-agent.md#as-built-graph-budgets-persistence)): graph, seven tools, output validation, forced `run_limit` escalation, persistence, `POST /api/agent/tables/{schema}/{relation}/run`. Tested with a scripted model and tried on real OpenAI runs on `order_items` of the dev seed: it settles implicit references from evidence and asks a human when the evidence stays weak ([observed runs](metadata/table-agent.md#observed-runs-dev-seed-order_items)).

The **resolve run** for one table is built too ([table-agent.md](metadata/table-agent.md#as-built-answers-and-the-resolve-run)): humans answer questions through `POST /api/questions/answers` (each answer becomes `human_statement` evidence), a table with no open question and unused answers is *ready*, and `POST …/run?mode=resolve` reruns the agent scoped to what the answers are about. Tried on `order_items` of the dev seed.

The **batch flow over all tables** is built ([table-agent.md](metadata/table-agent.md#as-built-the-batch-flow-over-all-tables)): metadata harvest and agent runs start in the background (202, then poll), one at a time; each table's state is stored in `batch_table` (parents-first order, refreshed on every run and answer); a re-harvest starts a new generation (all tables `not_run`, questions `stale`); `GET /api/pipeline` gives the four steps' status. The UI drives the loop. Tried on two tables of the dev seed.

**Document Generation**, the flow's last step, is built ([knowledge-harvest.md](knowledge-harvest.md#step-4--document-generation-as-built)): for the tables the agent is finished with, code renders a table card and column blocks and embeds one short text per table and per column (pgvector, OpenAI `text-embedding-3-small`); `POST /api/documents` (202, then poll), fourth step `documents` in `GET /api/pipeline`. Clustering and business concepts are postponed.

The **admin UI** has its first page ([frontend/README.md](../frontend/README.md)): Angular 21 with `@ngrx/signals`, the harvest flow page with the four steps across the top, a panel per step (stages, table list with tokens and cached tokens, run detail, documents), and the client-side loop that starts one item at a time, pauses while tables wait for answers, and survives a page reload. The Questions, Knowledge and Chat pages followed.

The **chat agent** is built as an agent only ([chat-agent.md](chat-agent.md)): one question in, a structured answer out, with five tools (`search_tables`, `get_table_card`, `get_table_columns`, `get_table_queries`, `run_sql` on the target, read-only and LIMIT-checked) and a tool trace per run. No API, UI, session or memory yet.

The chat **session and WebSocket** are built on the backend ([chat-session.md](chat-session.md)): users (entity + role), one session per user in the database with the earlier questions and answers as context, a limit of 20 questions that warns before the last one and then clears the session, and `/api/chat/ws` streaming progress per tool call and the answer.

The **Chat page** is built ([frontend/README.md](../frontend/README.md#the-chat-page)): a thread with a "› SQL" line under each answer, a progress line that erases and types word by word, a message box whose send button turns into a loader while a question runs, and corner notices for the near-limit warning and the clear.

**Login and roles** are built ([auth.md](auth.md)): a login page, an 8-hour JWT issued by `POST /api/auth/login` and checked by Spring Security's resource server, `GET /api/auth/me` to restore the session, two roles — STAFF (chat only) and ADMIN (everything) — checked with `@PreAuthorize` on the backend and route guards on the frontend. Seeded users: admin/admin and staff/staff.

The **Data Map** page is built ([data-map.md](data-map.md)): ADMIN only, shown once the metadata harvest of the active datasource is done; `GET /api/graph` serves tables and edges, and the frontend draws them with Cytoscape — hubs and lookups in their own lanes, the rest grouped by Louvain communities, with a Groups view from 80 tables on.

The **dev target** is now a network of veterinary clinics ([`backend/dev/vet-clinics.sql`](../backend/dev/vet-clinics.sql)): 20 tables in five areas, `pets` and `staff` as hubs, 22 declared FKs, references the agent has to infer (some backed by joins in the query workload, some by names and values only, one polymorphic) and opaque codes in five tables the agent should ask about. [`backend/dev/wipe-metadata.sql`](../backend/dev/wipe-metadata.sql) empties the app database (all but users) before a fresh harvest.

## Decisions so far

- **Cards = catalog structure + facts.** Names, types, nullability and keys are read from `catalog_*`; meaning comes from `fact`. Evidence is the agent's input, the target of every citation and the audit trail.
- **Only declared FKs become edges in code** (confidence 1.0, FK assumed valid). Query and view joins are **not** trusted as edges: they reach the agent as evidence (they include sibling joins, joins on non-key columns and ad-hoc queries).
- **Every other column goes to the agent with everything collected** (catalog, statistics, usage, profile, allowed values, PII). The agent decides whether a column is a reference and investigates it with its own tools. No candidate list is generated by code.
- **No investigator subagent.** The table agent resolves its columns itself, since it may need to see the other columns of the table.
- **Scheduling (levels) and clustering are not done in code now.** The graph is incomplete until the agent runs. Clustering moves to the end: an agent gets every table's card and its edges and infers clusters (and possibly concepts).
- **Questions to a human**: harvest will run from the UI, and the agent may ask the user about truly ambiguous cases.
- **Table agents run one at a time.** No neighbour cards in the input; a `get_card(table)` tool will return a table's card (agent-written once processed, else deterministic).
- **Wide tables** get compact column blocks plus one extra tool for a column's full block.
- **Table agent** ([table-agent.md](metadata/table-agent.md)): Spring AI `ChatModel` (OpenAI) with tool definitions only, inside a langgraph4j-core graph that executes tools and counts the budget; transport retries are separate from the agent budget; an exhausted budget ends in a forced `run_limit` question and no facts. Final output is a structured output, validated by code. Tools: `list_tables`, `get_table`, `get_column`, `get_queries`, `compare_columns` (stored facts + a bounded inclusion test on the target), `set_edge`, `escalate_to_human`. No pattern search. The agent overwrites only its own earlier decisions.
- **Model API**: OpenAI Responses API (`OpenAiResponsesChatModel`): Chat Completions refused function tools together with `reasoning_effort`. Tokens recorded per run: prompt, completion and cached (prompt cache, about 70 % of input on real runs).
- **Prompt stays short and generic**: SQL-expert persona, "you are given one table", do not assume the domain, look across the whole database before asking a human, no per-scenario examples, no budget numbers. Output has no `unit`, `related_columns` or `bridge` fields: what SQL needs about a value goes in the description; `bridge` is a table type.
- **Edge confidence is code's, never the model's**: from the strongest evidence cited. Value inclusion counts as strong only for values chance cannot explain (uuids, prefixed ids, text codes with a letter, wide integer ranges, composite keys) → 0.85; small integer ids → at most 0.5; a join seen in queries or views → 0.9 (0.95 with strong values).
- **Escalation threshold**: when, after exploring, the agent's confidence in something that matters for SQL stays below `delveq.agent.escalate-below` (0.8), it asks a human; `guess` and `guess_confidence` are required, so the human sees how sure it was.
- **Escalated questions** (non-blocking queue): the agent leaves the asked item `pending`; an answer becomes `human_statement` evidence; a scoped resolve run (at most 2 rounds) settles the table; the next phase starts only when no question is open. Questions are keyed by names and survive a rebuild; their evidence is re-created from them before the agents run.

## Open issues

- **Agent prompt legend** is in `prompts/table-agent-system.md`. Keep it in step with `PacketText` (the legend-drift test was removed with the old dev seed).
- **Table agent, not built yet**: duplicate / looping tool-call detection, output guardrails, cancellation of a running run.
- **Stale answers**: a re-harvest marks every question `stale`; their answers are kept but not used by the next harvest run yet.
- **Table agent, seen on real runs**: `table_type` flips between runs (`event_log` / `current_state` for `order_items`); `value_aliases` sometimes lists values with empty aliases; with a value match alone the agent does not always test the other candidate tables (the 0.8 rule then makes it ask, which is acceptable).
- **Persistence across full rebuilds**: escalated questions and their answers survive (see [table-agent.md](metadata/table-agent.md#escalated-questions)); `HumanStatements.rematerialize` re-creates their evidence but is not wired into a rebuild yet. The agent's own facts and edges are still lost by cascade and paid for again. Not designed yet.
- **Resolve legend**: the resolve-only packet lines (`earlier`, `asked`, `why`, `answer`) are explained in `prompts/table-agent-resolve.md`.
- **FK validation layer**: declared FKs are trusted at 1.0; `validated` (NOT VALID) is recorded so a later check can test them before the edge is created.
- **Person names** without a name hint are not detected (name-only columns, names inside text). Planned: Microsoft Presidio sidecar called over HTTP; languages decided then. See [profiling.md](metadata/profiling.md).
- **Tests independent of the dev seed**: the tests that needed the target database, its seed or harvested metadata were removed with the old shop seed (Table agent, batch, documents, knowledge, graph, chat agent, retrieval smoke, prompt legend, and the `dev/*-checks.sql` scripts). Left: unit tests and app-DB tests with a scripted model (auth, chat session, chat WebSocket). Proper seed-independent tests for those areas are still to write.
- **Retrieval**: lexical search and value lookup are postponed.
- **Chat agent `run_sql` and PII**: values of columns whose exposure withholds them are not hidden from query results yet.
- **Lock is in memory** (`BatchLock`): one application instance only. Progress is polled (`harvest_run.stage`, `agent_run`); no events, no cancellation.
