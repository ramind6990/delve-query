# Table agent (design)

The table agent turns one table's packet ([packet.md](packet.md)) into semantic facts on the table and its columns, and into edges for the references it finds. It is step 2 of [knowledge-harvest.md](../knowledge-harvest.md). This document fixes its **tools**, its **questions to a human** (escalated questions) and, [as built](#as-built-graph-budgets-persistence), the graph that runs it on one table (harvest run), tried on real OpenAI runs ([observed runs](#observed-runs-dev-seed-order_items)). Next: [the resolve run for one table](#next-resolve-run-one-table). Not built yet: looping over all tables, scheduling order.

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

  A ready table gets a resolve run: the agent runs again on that table with a different prompt and a **fresh packet**, which holds the first run's facts (pending ones included) and the answers as `human_statement` evidence. The run is scoped to the pending items and what the answers touch; human statements are authoritative. It may ask again; at most **2 resolve rounds** per table, then what is still open becomes `unresolved`. How runs are triggered (sync endpoint, UI, events) is designed later.
- **`run_limit` case.** A harvest run that spent its budget ends `escalated` with one table-level `run_limit` question and **no facts**. Once that question (and any other open one) is answered, the resolve run covers the **whole table**, not just pending items, since nothing was settled yet. The answer goes into the prompt as table-level human notes, together with the edges and questions that run wrote before it stopped. A resolve run can itself hit `run_limit`; that counts as a round.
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
| `status` | `open`, `answered`, `dismissed` ("I don't know"), `stale` (subject gone after a rebuild) |
| `answer` | `{choice \| text \| yes_no, note}` |
| `answered_by`, `answered_at`, `raised_by`, `resolved_by` | who answered and when; the runs that asked and settled it |

Lifecycle:

1. The agent asks; the item stays `pending` in its output.
2. A human answers or dismisses it (UI). Code writes one `human_statement` evidence on the subject (stage `human`, source `human_statement`, ranked above everything but the catalog), holding the question and the answer.
3. When a table has no open question left, its resolve run settles the pending items. A dismissed question leads to `unresolved`, not a new question on the same topic.
4. **Rebuild** (later): a catalog rebuild removes the evidence by cascade but keeps the questions. Before the agents run, answered and dismissed questions become `human_statement` evidence again; a question whose subject no longer exists becomes `stale`. Open questions stay open and are reused through the dedupe rule. The prompt treats human statements as authoritative, so the agent does not ask again.

## As built: graph, budgets, persistence

Package `com.rmrx.delvequery.metadata.agent`. Entry: `TableAgent.run(schema, relation, mode)`, exposed as `POST /api/agent/tables/{schema}/{relation}/run` (synchronous; returns the run summary). Only `mode = harvest` is wired; the state, prompt and `agent_run` carry the mode for the resolve run.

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

`agent_run`: datasource, table, mode, status (`running`, `done`, `escalated`, `failed`), model, steps, tool calls, corrections, prompt / completion / cached tokens (cached = served from the provider's prompt cache, part of prompt tokens), last violations, error.

### Tests

`TableAgentDevDbTest` (dev databases, scripted model): tool loop to persisted facts; rejected output fed back then forced escalation; tool and step budgets; pending without a question; raised question not pending; transient vs permanent model failures; `set_edge`, `compare_columns`, `escalate_to_human` checks. `PromptLegendDevDbTest`: every kind of packet line rendered for the dev tables is explained in the prompt's legend.

## Observed runs (dev seed, `order_items`)

Real runs on `public.order_items` of the dev seed (`backend/dev/sample-target.sql`), model via the Responses API. The seed has three implicit references with no foreign key, comment or join in the workload (`wrt_pd_code` → `warranty_terms.code`, a text code; `pq2_id` → `price_quotes.id`, small bigint ids that also exist in other tables; `fgk_id` → `fulfillment_groups.id`, uuid) and one column nothing explains (`gdu_no_repeat`, bigint, 20 % distinct). What each run showed, and the rule it led to:

- **Prompt length.** A long prompt with per-scenario examples and a budget section cost 35 k tokens and gave filler; the short generic prompt with an expert persona and "learn the domain, do not assume it" gave sound descriptions at 13–20 k. Output fields nobody uses (`unit`, `related_columns`, `bridge`) produced filler and were dropped.
- **Look across the database before asking.** Without that sentence the agent escalated `wrt_pd_code` after looking only at the parents of declared FKs. With it, it calls `list_tables`, opens the candidates and runs `compare_columns`.
- **Strong vs weak values.** Edge confidence is code's (`SetEdgeTool.confidence`), never the model's. A full inclusion of text codes or uuids gives 0.85; small integer ids match any serial key by chance and stay at 0.5; a join seen in queries gives 0.9 (0.95 with strong values). Adding a workload query that joins on `pq2_id` raised its edge from 0.5 to 0.9, and the model's own confidence from 0.75 to 0.96.
- **`escalate-below`.** With the 0.8 rule and no query on `pq2_id`, the agent compared it against `price_quotes`, `customers` and `profile_cases` (all 100 %, all weak) and asked a `choice` question (guess `price_quotes.id`, 0.4) instead of setting an edge; `gdu_no_repeat` got a `text` question (guess 0.25) and no edge. Columns with strong evidence were not asked about.
- **Cost.** 4–7 model calls, 5–16 tool calls, 20–66 k tokens in (about 70 % served from the prompt cache; the first call has none), 2.5–4.4 k out, 20–30 s per run.
- **Instabilities** (not fixed): `table_type` of `order_items` flips between `event_log` and `current_state` across runs; `value_aliases` sometimes lists values with empty aliases; with a value match alone the agent does not always test the other candidate tables.

## Next: resolve run (one table)

The flow is in [Decisions](#decisions) (*Resolve run*, *`run_limit` case*). For one table, on demand; looping and triggering come later. Pieces, design open:

1. **Answer or dismiss a question** (API). Code sets the question `answered` / `dismissed` and writes one `human_statement` evidence on its subject (question and answer).
2. **Table state after a run**: done / waiting / ready, from the table's questions. Answering the last open question makes the table ready.
3. **`RunMode.RESOLVE`** wired in `TableAgent.run` (only `harvest` is today): its own prompt (`prompts/table-agent-resolve.md`), scoped to the pending items and what the answers touch, or the whole table after a `run_limit` question.
4. **Packet** for the resolve run: human statements and the agent's pending facts shown, with legend lines for them (`PromptLegendDevDbTest`).
5. **Bookkeeping**: questions get `resolved_by`; the run record carries the mode; the round count per table is enforced (2).
6. **Trigger**: a sync endpoint first; the execution mechanism (UI, async, events) later.

## Vocabulary

Added to `Vocabulary`: stages `agent`, `human`; evidence types `inclusion` (sample), `llm_judgment` (llm), `human_statement` (human_statement); edge kinds `inferred`, `polymorphic`, `jsonb`, `external`; edge statuses `rejected`, `unresolved`, `deprecated`; fact status `pending`; the agent's fact fields; enums `QuestionTopic`, `QuestionForm`, `QuestionStatus`, `TableType`, `ColumnRole`, `TimestampRole`, `RunMode`, `RunStatus`.

## Deferred

- Resolve run: [next step](#next-resolve-run-one-table). Looping over all tables and their order.
- Duplicate and looping tool-call detection (`ResponseGuardNode` TODO); output guardrails.
- Persistence of the agent's own output across a rebuild (only questions survive for now).
