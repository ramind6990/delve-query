-- The batch flow over all tables: metadata harvest runs, and where each table stands with the agent.

-- One run of the deterministic metadata harvest (every stage) of a datasource. The latest done run of a
-- datasource is its current generation: agent runs and batch_table rows belong to it.
CREATE TABLE harvest_run (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    datasource  text NOT NULL,
    status      text NOT NULL,
    stage       text,
    error       text,
    started_at  timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz
);

CREATE INDEX ON harvest_run (datasource, status);

-- harvest_run_id: the generation the run belongs to; result: what the run wrote (edges, questions, facts, resolved).
ALTER TABLE agent_run
    ADD COLUMN harvest_run_id bigint REFERENCES harvest_run (id) ON DELETE SET NULL,
    ADD COLUMN result         jsonb;

-- Where a table of the current generation stands with the agent. Rebuilt (all not_run) after each metadata
-- harvest; refreshed from agent_run, escalated_question and fact whenever a run starts or ends or an answer is
-- stored. level: parents-first order over declared FKs (0 = no parent).
CREATE TABLE batch_table (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    datasource      text NOT NULL,
    schema_name     text NOT NULL,
    relation_name   text NOT NULL,
    harvest_run_id  bigint NOT NULL REFERENCES harvest_run (id) ON DELETE CASCADE,
    level           int NOT NULL,
    kind            text NOT NULL,
    column_count    int NOT NULL,
    status          text NOT NULL,
    last_run_id     bigint REFERENCES agent_run (id) ON DELETE SET NULL,
    last_run_mode   text,
    last_run_status text,
    open            int NOT NULL DEFAULT 0,
    answered        int NOT NULL DEFAULT 0,
    dismissed       int NOT NULL DEFAULT 0,
    resolved        int NOT NULL DEFAULT 0,
    resolve_rounds  int NOT NULL DEFAULT 0,
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (datasource, schema_name, relation_name)
);
