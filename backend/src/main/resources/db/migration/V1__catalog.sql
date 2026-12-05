-- Stage 1 (Catalog): structure of target databases.
-- Full build only: re-harvest deletes a datasource's catalog_schema rows; children go by cascade.

CREATE TABLE catalog_schema (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    datasource  text NOT NULL,
    schema_name text NOT NULL,
    UNIQUE (datasource, schema_name)
);

CREATE TABLE catalog_enum (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    schema_id   bigint NOT NULL REFERENCES catalog_schema (id) ON DELETE CASCADE,
    datasource  text NOT NULL,
    schema_name text NOT NULL,
    enum_name   text NOT NULL,
    labels      text[] NOT NULL,
    UNIQUE (datasource, schema_name, enum_name)
);

CREATE TABLE catalog_relation (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    schema_id       bigint NOT NULL REFERENCES catalog_schema (id) ON DELETE CASCADE,
    datasource      text NOT NULL,
    schema_name     text NOT NULL,
    relation_name   text NOT NULL,
    kind            text NOT NULL CHECK (kind IN ('table', 'partitioned_table', 'view', 'materialized_view')),
    partition_key   text,
    comment         text,
    view_definition text,
    UNIQUE (datasource, schema_name, relation_name)
);

CREATE TABLE catalog_column (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    relation_id      bigint NOT NULL REFERENCES catalog_relation (id) ON DELETE CASCADE,
    enum_id          bigint REFERENCES catalog_enum (id) ON DELETE SET NULL,
    datasource       text NOT NULL,
    schema_name      text NOT NULL,
    relation_name    text NOT NULL,
    column_name      text NOT NULL,
    ordinal_position int NOT NULL,
    data_type        text NOT NULL,
    is_array         boolean NOT NULL,
    not_null         boolean NOT NULL,
    default_expr     text,
    is_identity      boolean NOT NULL,
    generated_expr   text,
    comment          text,
    UNIQUE (relation_id, column_name)
);

CREATE TABLE catalog_constraint (
    id                   bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    relation_id          bigint NOT NULL REFERENCES catalog_relation (id) ON DELETE CASCADE,
    datasource           text NOT NULL,
    schema_name          text NOT NULL,
    relation_name        text NOT NULL,
    constraint_name      text NOT NULL,
    type                 text NOT NULL CHECK (type IN ('primary_key', 'unique', 'foreign_key', 'check')),
    columns              text[] NOT NULL,
    definition           text NOT NULL,
    fk_ref_relation_id   bigint REFERENCES catalog_relation (id) ON DELETE CASCADE,
    fk_ref_schema_name   text,
    fk_ref_relation_name text,
    fk_ref_columns       text[],
    fk_on_delete         text,
    UNIQUE (relation_id, constraint_name)
);

CREATE TABLE catalog_index (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    relation_id   bigint NOT NULL REFERENCES catalog_relation (id) ON DELETE CASCADE,
    datasource    text NOT NULL,
    schema_name   text NOT NULL,
    relation_name text NOT NULL,
    index_name    text NOT NULL,
    method        text NOT NULL,
    is_unique     boolean NOT NULL,
    is_primary    boolean NOT NULL,
    columns       text[] NOT NULL,
    predicate     text,
    definition    text NOT NULL,
    UNIQUE (relation_id, index_name)
);

CREATE INDEX ON catalog_enum (schema_id);
CREATE INDEX ON catalog_relation (schema_id);
CREATE INDEX ON catalog_column (enum_id);
CREATE INDEX ON catalog_column (datasource, schema_name);
CREATE INDEX ON catalog_constraint (fk_ref_relation_id);
CREATE INDEX ON catalog_constraint (datasource, schema_name);
CREATE INDEX ON catalog_index (datasource, schema_name);
