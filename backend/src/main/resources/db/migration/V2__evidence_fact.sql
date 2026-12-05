-- Evidence (observations) and facts (metadata items derived from evidence), shared by Stage 2 onwards.
-- Full build only: each stage deletes its own rows (datasource + stage) before writing; a catalog
-- rebuild also removes them by cascade through relation_id / column_id.
-- Closed value sets (stage, type, source, field, status) are Java enums (metadata.knowledge.Vocabulary),
-- stored as lowercase text without CHECK, so adding a value needs no migration.

-- One observation or statement about a subject, kept as read. Subject: column (column_id set),
-- table (only relation_id set) or the whole datasource (both null).
CREATE TABLE evidence (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    relation_id   bigint REFERENCES catalog_relation (id) ON DELETE CASCADE,
    column_id     bigint REFERENCES catalog_column (id) ON DELETE CASCADE,
    datasource    text NOT NULL,
    schema_name   text,
    relation_name text,
    column_name   text,
    stage         text NOT NULL,
    type          text NOT NULL,
    source        text NOT NULL,
    result        jsonb NOT NULL,
    measured_at   timestamptz NOT NULL DEFAULT now()
);

-- One metadata item about a subject. It has no source of its own: it ranks as the weakest source it cites.
CREATE TABLE fact (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    relation_id   bigint REFERENCES catalog_relation (id) ON DELETE CASCADE,
    column_id     bigint REFERENCES catalog_column (id) ON DELETE CASCADE,
    datasource    text NOT NULL,
    schema_name   text,
    relation_name text,
    column_name   text,
    stage         text NOT NULL,
    field         text NOT NULL,
    value         jsonb NOT NULL,
    confidence    real NOT NULL CHECK (confidence BETWEEN 0 AND 1),
    status        text NOT NULL,
    evidence_ids  bigint[] NOT NULL CHECK (cardinality(evidence_ids) > 0),
    written_at    timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX ON evidence (datasource, stage, type);
CREATE INDEX ON evidence (relation_id);
CREATE INDEX ON evidence (column_id);
CREATE INDEX ON fact (datasource, stage, field);
CREATE INDEX ON fact (relation_id);
CREATE INDEX ON fact (column_id);
