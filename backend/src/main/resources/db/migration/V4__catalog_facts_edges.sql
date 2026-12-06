-- Stage 1b (catalog evidence and facts) and harvest Stage 5 (edges).
-- Full build only, as before: a catalog rebuild removes everything below by cascade.

-- convalidated: false for a constraint added NOT VALID (FK or CHECK); existing rows are not guaranteed.
ALTER TABLE catalog_constraint ADD COLUMN validated boolean NOT NULL DEFAULT true;
ALTER TABLE catalog_constraint ALTER COLUMN validated DROP DEFAULT;

-- column_names: attname per key part, in key order; NULL for an expression part (columns keeps its text).
-- backs_constraint: the index enforces a PRIMARY KEY or UNIQUE constraint (it is already a key there).
ALTER TABLE catalog_index ADD COLUMN column_names text[] NOT NULL DEFAULT '{}';
ALTER TABLE catalog_index ADD COLUMN backs_constraint boolean NOT NULL DEFAULT false;
ALTER TABLE catalog_index ALTER COLUMN column_names DROP DEFAULT;
ALTER TABLE catalog_index ALTER COLUMN backs_constraint DROP DEFAULT;

-- One relationship: child columns -> parent columns (a PK or unique key of the parent).
-- stage = writer: 'edges' (declared FKs, code), later the agent or a human.
-- parent_relation_id is null when the parent lies outside the collected schemas (names are kept).
-- confidence is computed by code from the cited evidence; kind / cardinality / status are vocabulary values.
CREATE TABLE edge (
    id                   bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    child_relation_id    bigint NOT NULL REFERENCES catalog_relation (id) ON DELETE CASCADE,
    datasource           text NOT NULL,
    stage                text NOT NULL,
    schema_name          text NOT NULL,
    relation_name        text NOT NULL,
    child_columns        text[] NOT NULL,
    parent_relation_id   bigint REFERENCES catalog_relation (id) ON DELETE CASCADE,
    parent_schema_name   text,
    parent_relation_name text,
    parent_columns       text[],
    kind                 text NOT NULL,
    cardinality          text,
    condition            text,
    path                 text,
    status               text NOT NULL,
    confidence           real NOT NULL CHECK (confidence BETWEEN 0 AND 1),
    evidence_ids         bigint[] NOT NULL CHECK (cardinality(evidence_ids) > 0),
    note                 text,
    rationale            text,
    written_at           timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX ON edge (datasource, stage);
CREATE INDEX ON edge (child_relation_id);
CREATE INDEX ON edge (parent_relation_id);
