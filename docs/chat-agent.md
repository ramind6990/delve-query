# Chat agent

Answers one business question about the active datasource ("how many orders were paid with PayPal in the last 6 months?") by finding tables through the documents of [Document Generation](knowledge-harvest.md#step-4--document-generation-as-built), reading their cards, running read-only SQL on the target and answering with a structured output.

First iteration (2026-12-08): **the agent only**: one question in, one answer out, nothing stored. The session (earlier messages as context), users and the WebSocket around it are in [chat-session.md](chat-session.md). Code in `com.rmrx.delvequery.chat.agent`; `chat` itself is kept for later siblings (session, memory, API).

## Decisions

- **Tools read our metadata database**, except `run_sql`, the only tool on the target, which checks inside itself that the SQL is read-only.
- **Five tools**: `search_tables`, `get_table_card`, `get_table_columns`, `get_table_queries` (last resort), `run_sql`. No `list_tables`: finding tables is what the embedded documents are for. More tools come from what the run traces show, so every run returns a **tool trace**.
- **Top-level `LIMIT` ≤ `max-rows`** on every `run_sql`: the prompt says so and the tool refuses otherwise.
- **Structured output**, validated by code, with **no status field**: an ambiguous question is answered with one chosen reading, stated in `assumptions`.
- **Own budget** (`delveq.chat.agent.budget`), separate from the table agent's; model settings (model, temperature, reasoning effort, transport retries) are shared.
- **Prompt** explains each tool: what it returns, when to use it, when not to.
- **PII in `run_sql` results**: not guarded yet (open issue).

## Tools

All work on the active datasource and take names, never ids.

| Tool | Args | Returns |
|---|---|---|
| `search_tables` | `query`, `k?` (default 5, max 10) | Embeds the query (same model as the documents), reads the 40 nearest documents (cosine), rolls them up to tables (a table ranks by its best document). Per table: score, what matched (the table and/or columns with their scores), the table document's text (grain, description, synonyms). Scores below 0.3 are marked weak. |
| `get_table_card` | `schema`, `relation` | The stored table card as is. |
| `get_table_columns` | `schema`, `relation`, `columns?` | Column blocks in ordinal order; names that are not columns are listed. |
| `get_table_queries` | `schema`, `relation`, `column?`, `limit?` (≤ 20) | Mined statements using the table (same SQL as the table agent's `get_queries`). |
| `run_sql` | `sql` | Checked by `ReadOnlySql`, run on the target's read-only pool in a transaction with `SET LOCAL statement_timeout` (15 s), tagged `/* delveq chat */` (`Databases.CHAT_TAG`, left out by query mining). Result as `col \| col` lines, cells cut at 200 characters. A database error goes back as a refusal so the model can fix its SQL. |

A table unknown to the documents is refused with a pointer to `search_tables`. A qualified `relation` without `schema` (`public.orders`) is split.

**`ReadOnlySql`** (JSqlParser): exactly one statement, a `SELECT` (with `WITH`, set operations); no data-modifying CTE, no `SELECT INTO`, no `FOR UPDATE/SHARE`, no state-changing or outside-reaching functions (`set_config`, `pg_sleep`, `pg_terminate_backend`, advisory locks, `dblink`, `lo_*`, file readers, …); a literal top-level `LIMIT` or `FETCH FIRST` ≤ `max-rows`. The connection is read-only as well (`default_transaction_read_only`); the check gives the model a clear reason instead of a database error.

## Graph

langgraph4j-core, same shape as the table agent; the model client (`RetryingLlm` over `OpenAiLlmClient`, Responses API, strict JSON schema) is shared.

```
prepare -> llm -> guard -+- tool calls -> tools -> llm
                         \- final answer -> validate -+- ok -> END (done / budget_spent)
                                                      +- problems, corrections left -> llm
                                                      \- corrections spent -> END (invalid_output)
llm: model calls spent -> END (budget_spent); last call or tool budget spent -> called without tools
     model call failed for good -> END (failed)
```

| Node | Does |
|---|---|
| `ChatPrepareNode` | system prompt (`prompts/chat-agent-system.md`, `{max_rows}` filled) + the question |
| `ChatLlmNode` | one model call with the five tools and the output schema; counts calls and tokens. The last allowed call, and every call once the tool budget is spent, gets no tools and, once, an "answer now" note |
| `ChatGuardNode` | tool calls vs final answer. TODO: repeated calls and loops |
| `ChatToolNode` | runs the calls, answers every call id, records a `TraceEntry` per call and the SQL that ran |
| `ChatValidateNode` | parses `ChatOutput`; a non-empty answer; `sql` (when given) must be one `run_sql` ran successfully in this run (whitespace-normalized); every table must have a card. Problems go back as a user message |

Chat tools implement `ChatTool`, not `AgentTool`: the table agent's nodes take every `AgentTool` bean. `ChatTool.definition()` wraps a chat tool for the shared model client.

**Budget** (`delveq.chat.agent.budget`): 20 model calls, 40 tool calls (refused ones count), 2 corrections.

## Output and result

`ChatOutput`: `answer` (for the user, in their language; it states the business assumptions briefly, since the user sees only the answer and the SQL), `sql` (exactly as run; null when no SQL answers the question), `tables` (`schema.relation`), `assumptions` (reading of an ambiguous question, business definitions, default filters, weak joins; not shown in the UI, kept for follow-ups).

`ChatAgent.ask(history, question, listener)` → `ChatResult` (`ask(question)` = no history, no listener). **History**: the session's earlier messages (`ChatTurn`), given after the system prompt as user / assistant messages; an answer is rendered with its SQL, tables and assumptions, so a follow-up can start from them (the prompt's "Earlier messages" paragraph says how). **Listener** (`ChatListener`): hears each tool call as it starts, with the tool's `activity` text ("Running query"). `ChatResult`: short run id (logs only), status (`done`, `budget_spent` with or without an output, `invalid_output`, `failed`), output, error, last violations, model calls, tool calls, corrections, prompt / cached / completion tokens, the first call's prompt tokens (context size), time, and the **trace** (step, tool, arguments, outcome `ok` / `refused` / `error` / `not_run` / `unknown_tool`, answer length, time, first line).

## Config

`delveq.chat.agent.*`: `budget.{llm-calls, tool-calls, validation-retries}`, `max-rows` (50), `sql-timeout` (15s), `max-cell-chars` (200), `search.{default-k, max-k, documents}` (5, 10, 40).

## Tests

- `ReadOnlySqlTest`: accepted and refused SQL.
- `ChatAgentDevDbTest` (removed with the old dev seed; dev databases with documents, scripted model, fake embedder returning a stored table vector): search → card → columns → run_sql → answer; refused SQL fed back; SQL in the answer that did not run is sent back; corrections run out; tool budget and last model call force an answer without tools; model failure.
- `ChatAgentLiveDevTest` (removed with the old dev seed; manual, `DELVEQ_CHAT_LIVE=1`, question in `DELVEQ_CHAT_QUESTION`): one real run, prints answer, SQL, assumptions, usage and trace.

## Later

- PII guard on `run_sql` results (columns whose exposure withholds values).
- Repeated / looping tool-call detection.
- More tools only from traces (e.g. value lookup, lexical search, join path).
- Storing runs and traces.
