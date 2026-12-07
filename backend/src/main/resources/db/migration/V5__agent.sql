-- Table agent: one row per agent run, and the questions it puts to a human.
-- Closed value sets (mode, status, topic, form) are Java enums (metadata.knowledge.Vocabulary), lowercase text.

-- One run of the table agent on one table. Counters are the budget actually used.
CREATE TABLE agent_run (
    id                 bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    datasource         text NOT NULL,
    schema_name        text NOT NULL,
    relation_name      text NOT NULL,
    mode               text NOT NULL,
    status             text NOT NULL,
    model              text,
    llm_calls          int NOT NULL DEFAULT 0,
    tool_calls         int NOT NULL DEFAULT 0,
    validation_retries int NOT NULL DEFAULT 0,
    prompt_tokens      bigint NOT NULL DEFAULT 0,
    completion_tokens  bigint NOT NULL DEFAULT 0,
    violations         jsonb,
    error              text,
    started_at         timestamptz NOT NULL DEFAULT now(),
    finished_at        timestamptz
);

-- A question to a human about a table or one of its columns (column_name null = the table).
-- Keyed by names with no foreign key to the catalog, so it survives a full rebuild.
-- evidence_ids are the prefixed ids cited when asking (e12, f34, g5); they die with a rebuild, context keeps the text.
CREATE TABLE escalated_question (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    datasource       text NOT NULL,
    schema_name      text NOT NULL,
    relation_name    text NOT NULL,
    column_name      text,
    topic            text NOT NULL,
    form             text NOT NULL,
    question         text NOT NULL,
    context          text NOT NULL,
    options          jsonb,
    allow_other      boolean NOT NULL DEFAULT false,
    guess            text,
    guess_confidence real CHECK (guess_confidence BETWEEN 0 AND 1),
    evidence_ids     text[] NOT NULL DEFAULT '{}',
    status           text NOT NULL,
    answer           jsonb,
    answered_by      text,
    answered_at      timestamptz,
    raised_by        bigint REFERENCES agent_run (id) ON DELETE SET NULL,
    resolved_by      bigint REFERENCES agent_run (id) ON DELETE SET NULL,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX ON agent_run (datasource, schema_name, relation_name);
CREATE INDEX ON escalated_question (datasource, schema_name, relation_name, status);
