# Table agent (design)

The table agent turns one table's packet ([packet.md](packet.md)) into semantic facts on the table and its columns, and into edges for the references it finds. It is step 2 of [knowledge-harvest.md](../knowledge-harvest.md). This document fixes its **tools** and its **questions to a human** (escalated questions). Not designed yet: the run record, post-run validation, the resolve-run mechanics in detail, the prompt text and the LLM stack.

## Decisions

- **Provider-neutral.** The LLM stack comes later (Spring AI or langgraph4j, with OpenAI). Tools are JSON-schema functions; the final answer is a structured output (JSON schema).
- **Final output = structured output**: table-level fields and one entry per column (fields in [knowledge-harvest.md](../knowledge-harvest.md#required-outputs)). Code validates it after the response (designed later).
- **Edges and questions are written through tools during the run**, so the agent gets an immediate, validated answer (an edge id, a refusal reason, a question id).
- **Reads**: our Postgres for everything gathered so far; the target only for bounded tests (`compare_columns`).
- **No pattern-search tools.** The agent sees the list of all tables with their keys and picks candidates itself; it matches names (`amt_po_id` → `purchase_orders`) better than a `LIKE` pattern would.
- **The agent overwrites only its own earlier decisions** (this run or a previous one), never catalog, declared or human ones. When it disagrees with one of those, it asks a human (topic `conflict`).
- **Escalated items stay open.** An item the agent asked about is returned with `pending` and the question id, and no guessed value for the asked part. Everything else in the output is filled normally, so its facts exist before the human answers.
- **Resolve run.** When every question of a table is answered, the agent runs again on that table with a different prompt, scoped to the pending items (and what the answers touch). Its packet now holds the facts of the first run and the answers as `human_statement` evidence. At most **2 resolve rounds** per table; what is still open after that becomes `unresolved`.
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

**`escalate_to_human(subject, topic, form, question, context, evidence_ids, options?, guess)`** creates an escalated question and returns its id.

| Argument | Values |
|---|---|
| `subject` | the table, or one of its columns |
| `topic` | `edge`, `role`, `meaning`, `unit`, `grain`, `key`, `conflict`, `other` |
| `form` | `yes_no`; `text`; `choice`: 2–6 options, each a label and what it implies (for example the edge it would create), always with an "other" answer |
| `question`, `context` | the question, and what the agent checked and why it is still ambiguous |
| `evidence_ids` | required: the ids it looked at (shows it tried before asking) |
| `guess` | its best answer and confidence; shown to the human, never written as a fact |

Limits: at most 5 questions per run; an open question on the same subject and topic is returned instead of a new one.

### How an ambiguous column is resolved

Guidance for the prompt, not a fixed order: the packet (joins, usage, statistics, profile, sibling columns) → `list_tables` → `get_table` / `get_column` of a suspect → `compare_columns` (types and inclusion) → `get_queries` when the meaning is still unclear → `set_edge`, or `escalate_to_human` if it stays ambiguous.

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

## Vocabulary to add

Stages `agent`, `human`; evidence types `inclusion` (sample), `llm_judgment` (llm), `human_statement` (human_statement); edge kinds `inferred`, `polymorphic`, `jsonb`, `external`; edge statuses `rejected`, `unresolved`, `deprecated`; enums for question topic, form and status. Fact fields of the agent's output come with the output schema.

## Deferred

- Run record (`agent_run`), post-run validation and re-prompting, resolve-run prompt.
- Persistence of the agent's own output across a rebuild (only questions survive for now).
- LLM wiring, the prompt (with the packet legend of [packet.md](packet.md#text-form-what-the-agent-reads)), scheduling order.
