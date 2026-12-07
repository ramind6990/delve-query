-- Document Generation, the last step of the harvest flow: table cards, column cards and the search documents the
-- assistant agent finds tables with. Rendered from facts by code, never edited. Keyed by names (no FK to the
-- catalog), so a re-harvest does not wipe them: they stay readable until the next generation replaces them.

-- pgvector. The extension must be installable by the migration's role (superuser, or pre-installed by an admin).
CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA delveq;

-- One run of Document Generation over the done tables of a generation. Its outputs replace the datasource's
-- previous ones in one transaction. Counters: what was written; prompt_tokens: embedding input tokens.
CREATE TABLE document_run (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    datasource      text NOT NULL,
    harvest_run_id  bigint REFERENCES harvest_run (id) ON DELETE SET NULL,
    status          text NOT NULL,
    model           text,
    tables          int NOT NULL DEFAULT 0,
    columns         int NOT NULL DEFAULT 0,
    skipped         text[] NOT NULL DEFAULT '{}',
    prompt_tokens   bigint NOT NULL DEFAULT 0,
    error           text,
    started_at      timestamptz NOT NULL DEFAULT now(),
    finished_at     timestamptz
);

CREATE INDEX ON document_run (datasource, status);

-- The full card of a table: everything SQL needs about it, as text (attached on request, never embedded).
CREATE TABLE table_card (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    datasource      text NOT NULL,
    schema_name     text NOT NULL,
    relation_name   text NOT NULL,
    document_run_id bigint NOT NULL REFERENCES document_run (id) ON DELETE CASCADE,
    card            text NOT NULL,
    UNIQUE (datasource, schema_name, relation_name)
);

-- One column's full block (allowed values, aliases, ranges, formats, privacy), fetched for the columns SQL uses.
CREATE TABLE column_card (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    datasource       text NOT NULL,
    schema_name      text NOT NULL,
    relation_name    text NOT NULL,
    column_name      text NOT NULL,
    ordinal_position int NOT NULL,
    document_run_id  bigint NOT NULL REFERENCES document_run (id) ON DELETE CASCADE,
    block            text NOT NULL,
    UNIQUE (datasource, schema_name, relation_name, column_name)
);

-- What is embedded: one document per table and per column (column_name null = the table). embedding_text is exactly
-- the text sent to the model. The vector has no fixed dimension, so the model can change; an index (HNSW) needs one
-- and comes with the search tools.
CREATE TABLE search_document (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    datasource      text NOT NULL,
    doc_type        text NOT NULL,
    schema_name     text NOT NULL,
    relation_name   text NOT NULL,
    column_name     text,
    document_run_id bigint NOT NULL REFERENCES document_run (id) ON DELETE CASCADE,
    embedding_text  text NOT NULL,
    metadata        jsonb NOT NULL,
    model           text NOT NULL,
    embedding       delveq.vector NOT NULL
);

CREATE INDEX ON search_document (datasource, doc_type);
CREATE INDEX ON search_document (datasource, schema_name, relation_name);
