# delve-query

An AI agent that answers business questions about a Postgres database by writing its own read-only SQL. To work
across many tables it relies on a **metadata knowledge base built automatically from the database itself**: the
harvest reads the target's catalog, statistics, query history and a bounded sample, a table agent (LLM) labels every
table and column and infers the joins, humans answer the questions it cannot settle, and Document Generation renders
cards and embedded search documents. The chat agent then searches those documents, reads the cards and runs SQL on
the target.

## Layout

| Path | What |
|---|---|
| `backend/` | Spring Boot 4.1 (Java 21, Maven, plain JDBC, Flyway, Spring AI OpenAI, langgraph4j-core, JSqlParser). Base package `com.rmrx.delvequery` |
| `backend/src/main/resources/application.yml` | databases, the target datasource(s), agent and chat budgets, security |
| `backend/src/main/resources/db/migration` | Flyway migrations of the app database, schema `delveq` |
| `backend/src/main/resources/prompts` | system prompts of the table agent (harvest, resolve, forced escalation) and the chat agent |
| `frontend/` | Angular 21 admin and chat UI (standalone components, signals, `@ngrx/signals`, Cytoscape). See `frontend/README.md` |
| `.claude/context/` | design and as-built documentation, listed below |

Backend packages: `metadata.*` (collection stages, edges, table agent, questions, batch flow, documents, graph),
`document` (cards and search documents, shared with the chat), `chat.*` (agent, session, WebSocket), `security` and
`user` (JWT login, roles), `persistence` (`Db`, `Databases`: app database plus read-only target pools), `api`
(REST controllers).

## Databases

- **App database** (`DELVEQ_DB_URL`, default `localhost:5440/delveq`): everything we store, schema `delveq`, with
  pgvector. Migrations create the users `admin/admin` (ADMIN) and `staff/staff` (STAFF).
- **Target datasources** (`delveq.datasources.<name>`, active one in `delveq.active-datasource`): only read.
  Connections are read-only with statement and lock timeouts. Needs Postgres 16+, `pg_stat_statements` loaded and a
  role with `pg_read_all_stats`. The datasource name is written to every `datasource` column.

## Conventions

- Plain JDBC through `Db` (named parameters, records mapped by `Rows`); SQL lives in `*Queries` / `*Sql` classes.
- Every harvest is a full rebuild: a stage deletes its own rows for the datasource and writes fresh ones in one
  transaction.
- Code measures, the agent judges: deterministic stages never call the LLM; every fact and edge cites evidence ids.
- Exposure (PII) is enforced by code and tools, never by prompts.
- Everything sent to the target by us is tagged (`/* delveq harvest */`, `/* delveq chat */`) and left out of query
  mining.
- Secrets (`OPENAI_API_KEY`, `DELVEQ_JWT_SECRET`, model choice) come from a gitignored `.env`; never read or print it.

## Tests

- Tests never depend on a target database, a seed or harvested metadata. Unit tests need nothing; `*DevDbTest`
  classes need only the app database on `:5440` (they skip themselves when it is down) and use `ScriptedLlm` instead
  of a real model.
- Backend: `mvn -f backend/pom.xml test`. Frontend: `npx ng test --watch=false` and `npx ng build` in `frontend/`.

## Context documents (`.claude/context`)

Read the one that matches the area before changing it.

| File | Covers |
|---|---|
| [overview.md](.claude/context/overview.md) | goals, constraints, design principles, metadata layers, architecture |
| [metadata-collection.md](.claude/context/metadata-collection.md) | collection stages 1–4: what is read from the target and why |
| [metadata/catalog.md](.claude/context/metadata/catalog.md) | stage 1 and 1b: catalog tables, config, code layout, catalog facts |
| [metadata/statistics.md](.claude/context/metadata/statistics.md) | stage 2: statistics evidence and facts; the evidence and fact tables |
| [metadata/query-mining.md](.claude/context/metadata/query-mining.md) | stage 3: `pg_stat_statements`, SQL parsing, joins and filters |
| [metadata/profiling.md](.claude/context/metadata/profiling.md) | stage 4: sampling, column profiles, PII and exposure levels |
| [metadata/edges.md](.claude/context/metadata/edges.md) | stage 5: declared FK edges and the `edge` table |
| [knowledge-harvest.md](.claude/context/knowledge-harvest.md) | harvest design: edges, table agent, required outputs, Document Generation |
| [metadata/packet.md](.claude/context/metadata/packet.md) | the table packet (the table agent's input) and its text form |
| [metadata/table-agent.md](.claude/context/metadata/table-agent.md) | table agent tools, graph, budgets, questions, resolve runs, batch flow and API |
| [chat-agent.md](.claude/context/chat-agent.md) | chat agent tools, `ReadOnlySql`, graph, output, config |
| [chat-session.md](.claude/context/chat-session.md) | chat sessions, datasource readiness, WebSocket protocol |
| [data-map.md](.claude/context/data-map.md) | the Data Map tab: graph API, hubs, lookups, groups, rendering |
| [auth.md](.claude/context/auth.md) | login, JWT, ADMIN and STAFF roles, guards |
