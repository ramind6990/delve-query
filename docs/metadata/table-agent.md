# Table agent (design)

The table agent turns one table's packet ([packet.md](packet.md)) into semantic facts on the table and its columns, and into edges for the references it finds. It is step 2 of [knowledge-harvest.md](../knowledge-harvest.md). This document fixes its **tools**, its **questions to a human** (escalated questions) and, [as built](#as-built-graph-budgets-persistence), the graph that runs it on one table (harvest run), tried on real OpenAI runs ([observed runs](#observed-runs-dev-seed-order_items)), and [the resolve run](#as-built-answers-and-the-resolve-run) that settles a table once humans answered its questions. Not built yet: triggering resolve runs automatically, looping over all tables, scheduling order.

## Decisions

- **Stack.** Spring AI 2.x `OpenAiResponsesChatModel` (the Responses API, `spring.ai.openai.chat.api: responses`; Chat Completions refused function tools together with `reasoning_effort` for the model) called directly with tool *definitions* only (it never executes tools), in a langgraph4j-core graph whose nodes are our classes; our graph executes the tools and counts the budget. Tools are JSON-schema functions; the final answer is OpenAI structured output (strict JSON schema). The model sits behind `LlmClient`, so another provider is one class.
- **Final output = structured output**: table-level fields and one entry per column (fields in [knowledge-harvest.md](../knowledge-harvest.md#required-outputs)). Code validates it after the response (designed later).
- **Edges and questions are written through tools during the run**, so the agent gets an immediate, validated answer (an edge id, a refusal reason, a question id).
- **Reads**: our Postgres for everything gathered so far; the target only for bounded tests (`compare_columns`).
- **No pattern-search tools.** The agent sees the list of all tables with their keys and picks candidates itself; it matches names (`amt_po_id` → `purchase_orders`) better than a `LIKE` pattern would.
- **The agent overwrites only its own earlier decisions** (this run or a previous one), never catalog, declared or human ones. When it disagrees with one of those, it asks a human (topic `conflict`).
- **Escalated items stay open.** An item the agent asked about is returned with `pending` and the question id, and no guessed value for the asked part. Everything else in the output is filled normally, so its facts exist before the human answers.
- **Resolve run.** After a harvest run a table is in one of three states:
  - **done**: no question was asked. It waits for the end steps (validation, clustering, rendering; later).
  - **waiting**: some question is still open. Nothing runs; the table is left as it is.
  - **ready to resolve**: every question is answered or dismissed. Answering the last open question of a table is what makes it ready.

  A ready table gets a resolve run: the same graph, tools and system prompt (plus a resolve section) with a **fresh packet** holding the agent's earlier output and, after the table and each column, the questions it asked with the answers (as `human_statement` evidence). The run is scoped to the columns the answers and pending items are about; human statements are authoritative. It may ask again, except in the last of at most **2 resolve rounds** per table. Resolve runs are started by hand (endpoint) for now; triggering them is designed later. A checkpointed harvest graph resumed with the answers was considered and rejected: Spring AI messages are not serializable, the transcript's ids die with a rebuild, a `run_limit` transcript is the largest context, and hours later the prompt cache is cold.
- **`run_limit` case.** A harvest run that spent its budget ends `escalated` with one table-level `run_limit` question and **no facts**. Once that question (and any other open one) is answered, the resolve run covers the **whole table** (full packet, every column in the output), since nothing was settled yet. The answer is shown after the table section as the human's notes for the run; the edges that run wrote before it stopped are in the packet's relationships. A resolve run can itself hit `run_limit`; that counts as a round.
- **Gate.** The next phase (clustering, cards) starts only when no escalated question is open.

## Tools

Every tool works on the active datasource, takes names (never SQL) and answers in the packet's text notation, with citable ids (`f` fact, `e` evidence, `g` edge, `q` escalated question).

### Read (our Postgres)

| Tool | Returns | Purpose |
|---|---|---|
| `list_tables(schema?)` | one line per relation: name, kind, ~rows, keys with column types (`PK id bigint`, `UNIQUE code text`), comment, or the agent's description once the table is processed | candidate parents, chosen by the agent |
| `get_table(schema, relation)` | another relation's agent card if processed, else its compact packet: table section, relationships, compact column lines; the view definition for a view | inspect a candidate parent or a view reading the table |
| `get_column(schema, relation, column)` | the full column block of any relation (`PacketBuilder.columnText`) | wide tables (their packet has compact blocks only); a parent key's range, values, formats |
| `get_queries(schema, relation, column?, limit)` | the most called mined statements using it (`query_statement` joined to `query_reference`), normalized with `$n` instead of values, with calls | meaning the aggregates lose: `amount / 100`, CASE or polymorphic joins, `->>` paths, `SUM(amount) … GROUP BY currency` |

### Test (target, bounded)

`compare_columns(child_columns, parent, parent_columns, condition?, path?)`

- **Stored-fact comparison**: type family, range containment, distinct counts (child ≤ parent), overlap of common values (only where both columns' exposure permits), formats and id prefixes, null fraction.
- **Live inclusion test** on the target: share of distinct sampled child values found in the parent, orphan count, sample size. Composite keys are tested as tuples.
- **Distinctive** values: a match means something only when chance cannot explain it. Uuids, prefixed ids, json values, integer ranges spanning ≥ 100 000, composite keys, and text codes with a letter and at least two characters (shape masks and text length facts, e.g. `W12`; at least two distinct values sampled) are distinctive. Small integers, digit strings and one-letter values are not: they match many tables by chance. `set_edge` derives the edge confidence from the best inclusion cited: rate ≥ 98 % → 0.85, ≥ 90 % → 0.7, else 0.4, capped at 0.5 when not distinctive; a query or view join gives 0.9 (0.95 with a good inclusion).
- `condition`: a child-side `column = value` filter on a sibling column (polymorphic: `commentable_type = 'Post'`); the value must be in that column's allowed or common values and is passed as a parameter.
- `path`: a jsonb key of the child column (jsonb references); it must be in the column's `json_keys` fact.
- Stores one `inclusion` evidence (source `sample`) on the child column and returns its id together with the findings.

Safety, as in profiling: read-only transaction, statement timeout, sampled child values, SQL tagged `/* delveq harvest */`, identifiers taken only from the catalog and quoted, aggregates only: no raw value leaves the target.

### Write

**`set_edge(child_columns, parent, parent_columns, kind, status, condition?, path?, note?, evidence_ids, rationale)`** returns the edge id and the confidence code computed, or the reason for a refusal. Checks:

- child columns exist in this table; parent relation and columns exist in the catalog;
- parent columns are exactly a declared PK / unique constraint or a unique index; same number of columns on both sides;
- compatible type family on each pair (integer ↔ integer, uuid ↔ uuid, text family ↔ text family; uuid ↔ text only when the text column's format fact says uuid);
- on the same child columns: a declared or human edge → refused; the agent's own earlier edge (this run or a previous one) → replaced. `status = rejected` therefore withdraws an edge and keeps it from being proposed again;
- at most one active edge per child column set, except `polymorphic` edges with different conditions;
- kind-specific fields: `polymorphic` → condition; `jsonb` → path; `external` → note and no parent;
- evidence: not empty; every cited id exists and belongs to the child or parent relation (or is a `human_statement` on the subject). An `active` inferred edge needs at least one join (`query_join` / `view_join`), an `inclusion` result or a human statement; with names and types only, its status must be `unresolved`.

**Code** computes the cardinality (`one_to_one` when the child columns hold a key of the child) and the confidence (from the strength of the cited evidence; [knowledge-harvest.md](../knowledge-harvest.md#set_edge-and-confidence)). The agent never sets either.

**`escalate_to_human(subject, topic, form, question, context, evidence_ids, options?, guess, guess_confidence)`** creates an escalated question and returns its id. `guess_confidence` (0–1) is required, so the human sees how sure the agent was.

| Argument | Values |
|---|---|
| `subject` | the table, or one of its columns |
| `topic` | `edge`, `role`, `meaning`, `unit`, `grain`, `key`, `conflict`, `other` (`run_limit` is written by code only) |
| `form` | `yes_no`; `text`; `choice`: 2–6 options, each a label and what it implies (for example the edge it would create), always with an "other" answer |
| `question`, `context` | the question, and what the agent checked and why it is still ambiguous |
| `evidence_ids` | required: the ids it looked at (shows it tried before asking) |
| `guess` | its best answer and confidence; shown to the human, never written as a fact |

Limits: at most `delveq.agent.budget.questions` (10) questions per run; an open question on the same subject and topic is returned instead of a new one; a question a human already answered or dismissed on the same subject and topic is refused. Topic `run_limit` is reserved for the forced escalation (below).

### How an ambiguous column is resolved

Guidance for the prompt, not a fixed order: the packet (joins, usage, statistics, profile, sibling columns) → `list_tables` → `get_table` / `get_column` of a suspect → `compare_columns` (types and inclusion) → `get_queries` when the meaning is still unclear → `set_edge`, or `escalate_to_human` if it stays ambiguous. Rule of thumb in the prompt: when, after exploring, the agent's confidence in something that matters for SQL (meaning of the table or a column, a role, a reference) stays below `delveq.agent.escalate-below` (0.8), it asks instead of settling it, giving its guess and confidence and citing the evidence.

Dropped after discussion: `find_tables`, `find_columns`, `find_keys` (keys are in `list_tables`), `find_values` (values are in packets and `get_column`), `retract_edge` (`set_edge` replaces the agent's own edge). Later, only if needed: a uniqueness test for parents without a declared key, a timestamp-order test for validity bounds.

## Escalated questions

Record `escalated_question`, keyed by names with **no foreign key to the catalog**, so it survives a full rebuild:

| Field | Meaning |
|---|---|
| `id`, `datasource`, `schema_name`, `relation_name`, `column_name` | subject (`column_name` null = the table) |
| `topic`, `form`, `question`, `context`, `options`, `allow_other`, `guess`, `guess_confidence` | as asked |
| `evidence_ids` | ids cited when asking; `context` keeps the text, since the ids die with a rebuild |
| `status` | `open` → `answered` / `dismissed` ("I don't know") → `resolved` (a resolve run used it); `stale` (subject gone after a rebuild) |
| `answer` | `{choice \| text \| yes_no, note}` |
| `answered_by`, `answered_at`, `raised_by`, `resolved_by`, `resolved_at` | who answered and when; the runs that asked and settled it |
| `evidence_id` | its `human_statement` evidence (`ON DELETE SET NULL`: a rebuild nulls it, the evidence is re-created from the question) |

Lifecycle:

1. The agent asks; the item stays `pending` in its output.
2. A human answers or dismisses it (UI). Code writes one `human_statement` evidence on the subject (stage `human`, source `human_statement`, ranked above everything but the catalog), holding the question and the answer.
3. When a table has no open question left, its resolve run settles the pending items. A dismissed question leads to `unresolved`, not a new question on the same topic.
4. **Rebuild**: as built, a metadata re-harvest marks every question of the datasource `stale` (answers kept on the rows, not used yet; see [the batch flow](#as-built-the-batch-flow-over-all-tables)). The design below is for later: a catalog rebuild removes the evidence by cascade but keeps the questions. Before the agents run, answered and dismissed questions become `human_statement` evidence again; a question whose subject no longer exists becomes `stale`. Open questions stay open and are reused through the dedupe rule. The prompt treats human statements as authoritative, so the agent does not ask again.

## As built: graph, budgets, persistence

Package `com.rmrx.delvequery.metadata.agent`. Entry: `TableAgent.run(schema, relation, mode)` (synchronous, used by tests), split into `prepare` (checks, `agent_run` record) and `execute` (the graph). The API starts it in the background through the batch flow ([below](#as-built-the-batch-flow-over-all-tables)): `POST /api/agent/tables/{schema}/{relation}/run?mode=harvest|resolve` returns 202 with the run id. The resolve run is described [below](#as-built-answers-and-the-resolve-run).

### Graph

```
prepare -> llm -> guard -+- tool calls -> tools -+- budget left -> llm
                         |                       \- budget spent -> escalate
                         \- final answer -> validate -+- ok -> persist -> END (done)
                                                      +- problems, corrections left -> llm (feedback)
                                                      \- corrections spent -> escalate
llm: step budget spent -> escalate; model call failed for good -> END (failed)
escalate -> END (escalated, run_limit question)
```

| Node | Does |
|---|---|
| `PrepareNode` | system prompt (`prompts/table-agent-system.md`, `{escalate_below}` and `{vocabularies}` filled in) and the user message holding the packet text (compact for wide tables) |
| `LlmNode` | one model call with all seven tools and the output schema; counts steps and tokens |
| `ResponseGuardNode` | routes tool calls vs final answer. TODO: duplicate and looping tool calls |
| `ToolNode` | runs the calls of one message, answers every call id; refusals and errors go back as text; records raised questions and edges set in the state |
| `ValidateNode` | parses the output and runs `OutputValidator`; problems go back as one user message while corrections remain |
| `ForceEscalateNode` | the run_limit question (below) |
| `PersistNode` | writes facts (below) |

The state is not cloned between nodes (`disableCloneState`): Spring AI messages are not serializable.

### Budgets and retries (`delveq.agent.*`)

Two separate mechanisms:

- **Transport retry** (`RetryingLlm`, `llm-retry`): a transient failure (429, 5xx, 408/409, I/O) is retried with exponential backoff, 3 attempts, 2 s → 30 s. Retries are not steps. Out of attempts, or a non-transient error (401, bad request): the run ends `failed`, no question; just run it again.
- **Agent budget**, generous and scaled with the table width (`budget`): model calls 30 + 1 per column (cap 150), tool calls 40 + 3 per column (cap 400), output corrections 2, questions 10. A refused tool call counts. A message asking for more tools than remain runs those that fit; the rest are answered "Not run: the tool budget … is spent" and the run escalates.
- **`escalate-below`** (0.8): the prompt's rule of thumb; the agent asks a human when its confidence in something that matters for SQL stays below it after exploring.

### Run-limit question (forced escalation)

When the steps, tools or corrections are spent, one last model call offers **only** `escalate_to_human`, forced (`tool_choice`), with `prompts/force-escalate.md`: explain, as a `text` question, what was finished, what blocked the run and what is still open. Code stores it as topic `run_limit` on the table (no column), appends the counters and the last output problems to `context`, and updates an open `run_limit` question of the table instead of adding a second. If even this call fails or returns no tool call, code writes the question with "The agent gave no summary." The run ends `escalated` and **no facts are written**; edges, questions and inclusion evidence written by tools during the run stay (each was checked on its own call). In the resolve run, the human's answer goes into the prompt as table-level human notes.

### Output and validation

Structured output: `table` (table_type, grain, description, synonyms, soft_delete, history, tenant_key, key_columns) and one item per column (role, timestamp_role, description, synonyms, value_aliases), each with confidence, evidence_ids, rationale and `pending` entries `{field, question_id}`. There is no unit field and no related-columns field: what SQL needs about a value (stored in cents, a currency elsewhere) goes in the column's description, and the columns that must be used together have their own fields (`key_columns`, polymorphic edges with a `condition`, `history`, `soft_delete`). The prompt's vocabularies come with a one-line meaning per value (`PromptBuilder`). `OutputValidator` checks:

- every column exactly once, no unknown column; required fields filled unless pending; vocabulary values valid;
- a pending field is null and cites a question raised in this run or open on the table, on the same subject; every question raised in this run is pending on its subject;
- timestamp role only with role `timestamp`;
- a column with a declared out-edge has role `foreign_key`; a reference role needs an edge on the column; an active agent edge conflicts with a non-reference role;
- every cited id resolves (`Citations`), evidence ids not empty.

### Persistence

`AgentFactStore.persist`, one transaction: delete the table's earlier agent facts and `llm_judgment` evidence (stage `agent`; `inclusion` evidence stays, edges cite it), then per item one `llm_judgment` evidence (the item as judged) and one fact per field, citing that judgment plus the evidence behind the cited ids (facts and edges expanded to their evidence). Confidence is clamped to ≤ 0.9. A pending field becomes a fact with status `pending` and value `{"question": "q12"}`.

### Run record

`agent_run`: datasource, table, mode, status (`running`, `done`, `escalated`, `failed`), model, steps, tool calls, corrections, prompt / completion / cached tokens (cached = served from the provider's prompt cache, part of prompt tokens), last violations, error, `harvest_run_id` (its generation, below) and `result` (edges set, questions raised, `run_limit` question, facts written, questions resolved).

### Tests

`TableAgentDevDbTest` (removed with the old dev seed; dev databases, scripted model): tool loop to persisted facts; rejected output fed back then forced escalation; tool and step budgets; pending without a question; raised question not pending; transient vs permanent model failures; `set_edge`, `compare_columns`, `escalate_to_human` checks. `PromptLegendDevDbTest` (also removed): every kind of packet line rendered for the dev tables is explained in the prompt's legend.

## Observed runs (dev seed, `order_items`)

Real runs on `public.order_items` of the dev seed (the former `backend/dev/sample-target.sql`, since removed), model via the Responses API. The seed has three implicit references with no foreign key, comment or join in the workload (`wrt_pd_code` → `warranty_terms.code`, a text code; `pq2_id` → `price_quotes.id`, small bigint ids that also exist in other tables; `fgk_id` → `fulfillment_groups.id`, uuid) and one column nothing explains (`gdu_no_repeat`, bigint, 20 % distinct). What each run showed, and the rule it led to:

- **Prompt length.** A long prompt with per-scenario examples and a budget section cost 35 k tokens and gave filler; the short generic prompt with an expert persona and "learn the domain, do not assume it" gave sound descriptions at 13–20 k. Output fields nobody uses (`unit`, `related_columns`, `bridge`) produced filler and were dropped.
- **Look across the database before asking.** Without that sentence the agent escalated `wrt_pd_code` after looking only at the parents of declared FKs. With it, it calls `list_tables`, opens the candidates and runs `compare_columns`.
- **Strong vs weak values.** Edge confidence is code's (`SetEdgeTool.confidence`), never the model's. A full inclusion of text codes or uuids gives 0.85; small integer ids match any serial key by chance and stay at 0.5; a join seen in queries gives 0.9 (0.95 with strong values). Adding a workload query that joins on `pq2_id` raised its edge from 0.5 to 0.9, and the model's own confidence from 0.75 to 0.96.
- **`escalate-below`.** With the 0.8 rule and no query on `pq2_id`, the agent compared it against `price_quotes`, `customers` and `profile_cases` (all 100 %, all weak) and asked a `choice` question (guess `price_quotes.id`, 0.4) instead of setting an edge; `gdu_no_repeat` got a `text` question (guess 0.25) and no edge. Columns with strong evidence were not asked about.
- **Cost.** 4–7 model calls, 5–16 tool calls, 20–66 k tokens in (about 70 % served from the prompt cache; the first call has none), 2.5–4.4 k out, 20–30 s per run.
- **Instabilities** (not fixed): `table_type` of `order_items` flips between `event_log` and `current_state` across runs; `value_aliases` sometimes lists values with empty aliases; with a value match alone the agent does not always test the other candidate tables.

## As built: answers and the resolve run

### Answering (package `metadata.question`)

- `POST /api/questions/answers` `{answeredBy, answers: [{questionId, yesNo | choice | text, note, dismiss}]}`: one or many answers, all or none. `AnswerValidator` checks each against the question's form: `yes_no` → `yesNo`; `choice` → one of the option labels, or `other` with `text`; `text` (and `run_limit`) → `text`; `dismiss: true` takes no answer. Only `open`, `answered` or `dismissed` questions can be answered (an answer can be changed until a resolve run used it). 400 lists the problems per question id.
- Stored on the question as `answer` JSON (`{"yes_no": true}`, `{"choice": …}`, `{"choice": "other", "text": …}`, `{"text": …}`, `{"dismissed": true}`, each with an optional `note`), status `answered` / `dismissed`.
- `HumanStatements.write` creates one `human_statement` evidence (stage `human`) on the subject: question, options, the agent's guess and the answer; its id goes to `escalated_question.evidence_id`. A changed answer replaces it. The same call is the rebuild path: `rematerialize(datasource)` re-creates the missing ones (subject gone → `stale`); not wired into a rebuild yet.
- `GET /api/questions?schema&relation&status`; `GET /api/agent/tables/{schema}/{relation}/state`: `TableStates` computes `not_run`, `waiting` (a question open), `ready` (none open; some answered or dismissed and not resolved, or a resolved one a fact is still pending on), `failed` (last run failed), `done`, plus the resolve rounds used.

### Resolve run

- `POST …/run?mode=resolve`: refused (409) unless the table is `ready` and has rounds left (`delveq.agent.resolve-rounds`, 2; a round is a resolve run ending `done` or `escalated` after the last harvest run). `GET …/resolve-preview` returns the system prompt and the packet the run would get, without running it.
- **Scope** (`ResolveScopes` → `ResolveScope` in `RunInfo`): the in-scope questions; the columns they are about plus columns with `pending` agent facts; `wholeTable` when a `run_limit` question is in scope or the agent has no facts on the table (then every column). Budget from the scoped column count. Last round: `escalate_to_human` refuses.
- **Packet** (`ResolvePacket`, through `PacketText.Extras`): the harvest table and relationships sections, then `earlier <field>: …` lines (the agent's table facts with ids, `pending on q…`) and the table-level questions; `# COLUMNS IN SCOPE (n of N)` with each column's full block, its `earlier` lines and its questions (`asked q… (topic, form): …` with options and guess, `why:` the context, `answer q… [e…] by …: …`); `# OTHER COLUMNS`, one line each (type · role · description, with fact ids). A whole-table run gets `# COLUMNS` with every column. The agent's own facts are no longer rendered as plain fact lines in any packet (they show only as `earlier` lines and in `get_table`'s agent summary).
- **Prompt**: the system prompt plus `prompts/table-agent-resolve.md`: answers are authoritative, settle what each is about and cite its `e…`; the earlier output may be overwritten or returned unchanged; a dismissed question is decided with an honest confidence (or the edge left `unresolved`) and not asked again; ask again only for a new point an answer opens; legend of the extra lines.
- **Validation** (`OutputValidator`): the output covers exactly the scoped columns (all for `wholeTable`) and the table item; a field pending on an answered question is refused; **every answer is used**: settled by an edge in this run, or cited (`e…` or `q…`) by its subject's item, or its subject's item is pending on a new question. Otherwise the feedback names the answer to cite; corrections spent → forced `run_limit` as in harvest.
- **Resolving**: a final edge (`active`, `rejected`, `deprecated`) whose `set_edge` cites an answer about the table or one of its child columns marks that question `resolved` at once (`resolved_by` = the run). Persist (one transaction) replaces the agent facts and judgments of the table item and the output's columns only (all for `wholeTable`), then marks the remaining in-scope questions `resolved`. A failed or escalated run leaves them `answered`; edge-resolved ones stay resolved, and the table stays `ready` while a fact is still pending on them.
- **Edges**: never removed by persist. An agent edge resting on a human statement is replaced only by a `set_edge` that cites a human statement too.

### Tried on the dev seed (`order_items`)

Harvest run 104 asked two questions: `pq2_id` (`yes_no`, guess `price_quotes.id` 0.68; it also set g121 unresolved, 0.5) and `gdu_no_repeat` (`text`, guess 0.45). Answering one left the table `waiting` (resolve refused, 409); the second made it `ready`. The resolve packet held the table section with the earlier table facts, the two scoped columns with their questions and answers, and nine one-line other columns. Resolve run 105: 3 model calls, 7 tool calls, 21 k tokens in (13 k cached). It replaced g121 by g123 (`active`, 0.95, citing the answer), which resolved q40 during the run; persist rewrote the table item and the two columns (both now cite their answers), kept the nine other columns' facts, and resolved q39. The table is then `done`; a second resolve and a new answer to a resolved question are refused.

## As built: the batch flow over all tables

Package `com.rmrx.delvequery.metadata.batch`. The UI shows four steps (metadata harvest → agent labeling → answer resolution → agent inference) and drives the loop itself: it starts one table, polls the run, then starts the next. Migration `V8__batch.sql`.

- **Generation**: `harvest_run` records each metadata harvest (status, the stage it is in, error). The datasource's latest `done` harvest run is its current generation (`BatchSql.CURRENT_GENERATION`): `agent_run.harvest_run_id` is set to it when a run opens, and `TableStates` counts only the runs of it. A re-harvest wipes the agent's facts and edges by cascade, so every table goes back to `not_run`. `HarvestService` first marks every question of the datasource `stale` (answers stay on the rows; bringing them into a later harvest run comes later).
- **`batch_table`**: one row per relation of the generation: level, kind, column count, status (`not_run`, `running`, `waiting`, `ready`, `exhausted`, `failed`, `done`), last run, question counts, resolve rounds. One writer: `BatchTables.refresh` recomputes a row with `TableStates` and is called when a run starts and ends, after answers are stored (once per table touched), and at startup recovery. `rebuild` writes all rows `not_run` after a done harvest. `exhausted` = ready but out of resolve rounds; `running` = a run of the table is in progress.
- **Order**: `TableOrder`, parents first: Kahn levels over the declared-FK edges; the tables of a cycle (strongly connected component) share a level; self-references ignored. Lists come in `level, schema, name` order.
- **One thing at a time**: `BatchLock` holds a single in-memory slot (a metadata harvest or one agent run) and a single background thread. `AgentRunner.start` checks before writing anything (a done harvest exists, the table has a row, a resolve run needs `ready`), opens the run while holding the slot, refreshes the row to `running`, runs the graph in the background and refreshes again at the end. `HarvestRunner.start` checks the target's prerequisites synchronously, then runs the stages in the background and rebuilds `batch_table`. Answers are refused (409) while a harvest runs. No cancellation: the UI stops starting the next table.
- **Startup**: `StartupRecovery` marks runs left `running` (agent and harvest) `failed` and refreshes their tables.

| Method | Path | Returns |
|---|---|---|
| POST | `/api/harvest` | 202 `{harvestRunId}`; 409 busy or prerequisite missing |
| GET | `/api/harvest/runs/latest`, `/api/harvest/runs/{id}` | harvest run (status, stage, times, error) |
| GET | `/api/pipeline` | what runs now, and each step's status (`locked`, `todo`, `running`, `done`, ...) with counts |
| GET | `/api/agent/tables?step=labeling\|resolution` | `batch_table` rows in run order (labeling: all; resolution: waiting, ready, running, exhausted) |
| POST | `/api/agent/tables/{schema}/{relation}/run?mode=` | 202 `{runId}`; 409 busy, not ready, or no harvest yet |
| GET | `/api/agent/runs/{id}`, `/api/agent/runs?schema&relation&limit` | the run with its `result`, and its table's row |
| POST | `/api/questions/answers` | the answers stored, plus the touched tables' rows |

Step status in `/api/pipeline`: labeling is `done` when no table is `not_run` or `failed` and no harvest-mode run is going; resolution is `todo` while a table is `waiting` or `ready`, `done` once labeling is done and none is, `locked` before.

**Tried on the dev seed** (two tables): harvest run 9 (11 s, 20 tables; `customers` level 0, `orders` 1, `order_items` 2). Labeling `orders` (run 124: 4 model calls, 7 tools, 35 k tokens in, 1 question) and `order_items` (run 125: 10 calls, 26 tools, 113 k tokens in, 4 edges, 2 questions): both `waiting`. Answering one of `order_items`' two questions kept it `waiting` (resolve refused, 409); answering the rest made both `ready`. Resolve runs 126 (`orders`, 1 call, q46 resolved) and 127 (`order_items`, 2 calls, 1 tool, edge g142, q47 and q48 resolved): both `done`, a further resolve refused (409).

## Vocabulary

Added to `Vocabulary`: stages `agent`, `human`; evidence types `inclusion` (sample), `llm_judgment` (llm), `human_statement` (human_statement); edge kinds `inferred`, `polymorphic`, `jsonb`, `external`; edge statuses `rejected`, `unresolved`, `deprecated`; fact status `pending`; the agent's fact fields; enums `QuestionTopic`, `QuestionForm`, `QuestionStatus`, `TableType`, `ColumnRole`, `TimestampRole`, `RunMode`, `RunStatus`.

## Deferred

- Cancelling a running agent run or harvest; a server-side loop over tables (the UI drives it now).
- Bringing the answers of `stale` questions into a later harvest run.
- Wiring `HumanStatements.rematerialize` into a full rebuild (the agent's own facts and edges are still lost by cascade).
- Duplicate and looping tool-call detection (`ResponseGuardNode` TODO); output guardrails.
- Persistence of the agent's own output across a rebuild (only questions survive for now).
