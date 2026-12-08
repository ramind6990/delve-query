# delve-query admin

Angular 21 (standalone components, zoneless, signals) with `@ngrx/signals` stores. The admin page drives the harvest flow of the backend: metadata harvest → agent labeling → answer resolution → document generation.

## Run

The backend runs on port 8080 (`backend/`, Spring Boot). Then:

```bash
npm install
npm start          # http://localhost:4200, /api proxied to :8080 (proxy.conf.json)
npm run start:8091 # same, backend on :8091 (proxy.8091.conf.json)
# both proxies forward WebSockets too ("ws": true), for /api/chat/ws
npm test           # vitest
npm run build      # dist/delve-admin
```

## Layout of `src/app`

| Folder | What goes there |
|---|---|
| `core/` | App-wide singletons: the shell's top bar, toasts (`NoticeStore`), HTTP error helpers. |
| `services/api/` | Typed HTTP clients and models of the backend, one file pair per area (`pipeline`, `harvest`, `agent`, `documents`). Shared by every page. |
| `shared/` | Presentational UI (`icon`, `status-badge`, `metric`, `confirm-dialog`) and pure utilities (formatting, table keys). No store, no HTTP. |
| `features/<feature>/` | A feature's store (`store/`), its components (`components/`) and its models. `harvest-flow` is the first. |
| `pages/` | Routed pages that compose features: Harvest, Questions, Knowledge, Chat. |

Global styles live in `src/styles/` (`_tokens.scss` for colors and sizes, `_components.scss` for cards, tables, pills).

## The harvest flow

`FlowStore` (root-provided, so it keeps running on other pages) polls `GET /api/pipeline` every 2 s while something runs or the flow is armed, every 5 s while it waits for answers, and every 10 s otherwise. Table lists and the agent-run list are fetched again only when the overview changes.

The backend runs one thing at a time and does not loop over tables, so the store does: when armed and the backend is free, `decideNext` (`store/flow-decide.ts`, pure and unit-tested) picks the next item:

1. Metadata harvest, if there is none, the last one failed, or the admin asked for a re-harvest.
2. Label each `not_run` or `failed` table, parents first.
3. Resolve each `ready` table.
4. If tables are still `waiting` for answers, pause. The flow resumes by itself when a table becomes ready.
5. Generate documents.

Each item is tried once per run of the flow, so a failing table cannot loop. "Stop after current" lets the running item finish and starts nothing new. The armed state is kept in `sessionStorage`, so it survives a page reload in the same tab.

## The chat page

`ChatStore` (`features/chat/store`, provided by the page, so the socket lives as long as the page) opens `/api/chat/ws` (backend side and frames: [docs/chat-session.md](../docs/chat-session.md)) and reconnects after 1 s, 2 s, then every 5 s. Every connect gets the user's session again.

- `session` fills the thread and the "n / 20 questions" counter. `question` adds the question at once (with a negative id until the `answer` brings the stored one), `progress` sets the progress line, and `answer` adds the answer and stops the loader. A connection opened while a question runs gets a `progress` right after the session and shows the loader.
- `session_near_limit` and `session_cleared` show as a corner notice for 3 s (`NoticeStore`); a clear (by the limit, the Clear button or a datasource change) empties the thread. `error` shows a notice and drops a question that was not stored.
- The thread (`chat-thread`) shows the user's questions as bubbles and each answer (`chat-answer`) as text with a "› SQL" line that opens the query, colored by `highlightSql` (`features/chat/sql-highlight.ts`, unit-tested; colors `--code-*` in `_tokens.scss`). Tables and assumptions are not shown: the agent states the assumptions that matter in the answer. It follows new content while scrolled to the end.
- The progress line (`progress-line`) shows a spinning loader, then erases the shown text word by word from its end, then types the new one word by word, `WORD_MS` (2 ms) per word. `wordSteps` is the pure part, unit-tested.
- The composer: Enter sends, Shift+Enter starts a new line; its one button is send, or a loader while a question runs.
