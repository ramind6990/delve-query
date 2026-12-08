# delve-query

Ask a Postgres database business questions in plain language — "how many cats were vaccinated last month?",
"revenue per clinic this year?" — and get an answer with the SQL behind it.

Writing correct SQL over hundreds of cryptic tables needs more than the schema: which columns join, what a row means,
what code `5` stands for. delve-query builds that knowledge **automatically from the database itself** (catalog,
statistics, query history, a small sample), lets an LLM agent label every table and column, resolves unclear candidates for FK through history SQL and data sampling, asks a human only when
something stays ambiguous, and then answers questions with read-only SQL.

## How it works

The admin runs a **harvest** on a target database from the Harvest page. It has four steps:

1. **Harvesting Metadata** (no LLM). Reads the target and stores evidence and facts in the app database:
   - catalog: tables, columns, constraints, foreign keys, indexes, views, comments;
   - statistics: row counts, null and distinct fractions, value ranges, from `pg_stats`;
   - query mining: the joins and filters the application really uses, parsed from `pg_stat_statements`;
   - profiling: a bounded sample per table for formats, common values and PII signals (raw rows never leave the
     target);
   - declared foreign keys become the first edges of the join graph.
2. **Agent Labeling.** A table agent runs per table, parents first. It reads a packet of everything collected and
   decides the table's grain, type and description, each column's role, description, synonyms and value aliases. It
   also finds the references nobody declared: it compares values on the target and checks the query history. When
   its confidence stays low, it asks a question instead of guessing ("what do codes 1, 2 and 5 of
   `appointments.chan` mean?").
3. **Answer Resolution.** Humans answer the questions on the Questions page. A resolve run then settles each table
   with the answers, which rank above anything the agent inferred.
4. **Document Generation.** Renders a card per table and column and embeds short search documents (OpenAI
   embeddings, pgvector).

<p align="center">
  <a href="assets/screenshots/harvest.png"><img src="assets/screenshots/harvest.png" alt="Harvest page" width="640"></a>
  <br><sub>Harvest: the four steps, tables labeled parents first, and one agent run's details</sub>
</p>

<p align="center">
  <a href="assets/screenshots/questions.png"><img src="assets/screenshots/questions.png" alt="Questions page" width="640"></a>
  <br><sub>Questions: the agent's question on an opaque code, with its guess and the options to answer</sub>
</p>

The **chat** (ADMIN and STAFF) then answers questions about a harvested datasource. The chat agent searches the
documents for tables, reads their cards and columns, runs read-only SQL on the target (single `SELECT`, row limit,
timeout), and replies with the answer, the SQL and its assumptions. Follow-up questions keep the session's context.

<p align="center">
  <a href="assets/screenshots/chat.png"><img src="assets/screenshots/chat.png" alt="Chat page" width="640"></a>
  <br><sub>Chat: a follow-up question grouped per clinic, with the SQL that ran</sub>
</p>

Other pages: **Knowledge** (every fact and its evidence, per table) and **Data Map** (the join graph, grouped).

<p align="center">
  <a href="assets/screenshots/data-map.png"><img src="assets/screenshots/data-map.png" alt="Data Map page" width="640"></a>
  <br><sub>Data Map: hubs and lookups on the left, groups of tables, declared (solid) and inferred (dashed) links</sub>
</p>

## Stack

- Backend: Spring Boot 4.1, Java 21, plain JDBC, Flyway, Spring AI (OpenAI Responses API and embeddings),
  langgraph4j, JSqlParser.
- Frontend: Angular 21 with signals and `@ngrx/signals`, Cytoscape.js.
- Databases: PostgreSQL. The app database needs pgvector. The target needs Postgres 16+ and `pg_stat_statements`.

## Run it

**1. Databases**

- App database, by default `localhost:5440/delveq`, user and password `delveq`. It needs the pgvector extension
  available. Flyway creates schema `delveq` and the users `admin/admin` and `staff/staff`.
- Target database to harvest: Postgres 16+ with `pg_stat_statements` in `shared_preload_libraries`, and a role with
  `pg_read_all_stats`. Connections from delve-query are read-only.

**2. Configuration**

Register the target in `backend/src/main/resources/application.yml`:

```yaml
delveq:
  active-datasource: my-db
  datasources:
    my-db:
      url: jdbc:postgresql://localhost:5441/mydb
      username: reader
      password: secret
      schemas: ["public"]   # empty = all non-system schemas
```

Put secrets in a `.env` file at the repository root (gitignored):

```properties
OPENAI_API_KEY=sk-...
DELVEQ_JWT_SECRET=at-least-32-bytes-of-random-text
# optional: DELVEQ_AGENT_MODEL, DELVEQ_EMBEDDING_MODEL, AI_REASONING_EFFORT
```

**3. Backend** (port 8080)

```
cd backend
mvn spring-boot:run
```

**4. Frontend** (port 4200, proxies `/api` and the chat WebSocket to 8080)

```
cd frontend
npm install
npm start
```

## Use it

1. Open http://localhost:4200 and log in as `admin` / `admin`.
2. **Harvest**: start the flow. It harvests metadata, labels every table, resolves the tables whose questions are
   answered, and generates the documents. It pauses while questions wait for answers.
3. **Questions**: answer or dismiss what the agent asked. The flow resumes by itself.
4. **Knowledge** and **Data Map**: check what was learned.
5. **Chat**: pick the datasource and ask. Staff users (`staff` / `staff`) see only the chat.

## Tests

```
mvn -f backend/pom.xml test             # unit tests; app-database tests run when :5440 is up
cd frontend && npx ng test --watch=false
```

No test needs a target database or harvested data.

## Documentation

Design and as-built notes live in [`.claude/context`](.claude/context): start with
[overview.md](.claude/context/overview.md); [CLAUDE.md](CLAUDE.md) lists the rest.
