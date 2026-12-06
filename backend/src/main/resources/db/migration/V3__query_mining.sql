-- Stage 3 (Query mining): statements read from pg_stat_statements and view definitions, parsed in Java.
-- Full build only: the stage deletes its datasource's statements (references go by cascade) and its own
-- evidence / facts, then writes fresh rows. Evidence and facts are aggregated in SQL from these two tables.
-- Closed value sets (origin, command, clause, access, predicate, join_type) are Java enums
-- (metadata.knowledge.Vocabulary), stored as lowercase text without CHECK.

-- One statement: a pg_stat_statements entry (origin history, grouped by queryid) or a view's definition
-- (origin view). Kept only when it touches a collected relation, or when parsing failed.
CREATE TABLE query_statement (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    relation_id   bigint REFERENCES catalog_relation (id) ON DELETE CASCADE,
    datasource    text NOT NULL,
    schema_name   text,
    relation_name text,
    origin        text NOT NULL,
    queryid       bigint,
    command       text,
    query         text NOT NULL,
    calls         bigint,
    total_exec_ms double precision,
    rows          bigint,
    parse_error   text,
    UNIQUE (datasource, origin, queryid)
);

-- One use of a collected relation or column by a statement, as resolved by the parser. Counted once per statement.
--   relation: access (read / write)
--   filter:   column, predicate, top_level (a conjunct of the top AND chain of WHERE or ON)
--   join:     column = other_column; rows of one join share join_group (composite keys); sides are ordered
--             by name, so a join is stored the same way whichever side the SQL wrote first
--   group_by, order_by: column
CREATE TABLE query_reference (
    id                  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    statement_id        bigint NOT NULL REFERENCES query_statement (id) ON DELETE CASCADE,
    relation_id         bigint REFERENCES catalog_relation (id) ON DELETE CASCADE,
    column_id           bigint REFERENCES catalog_column (id) ON DELETE CASCADE,
    datasource          text NOT NULL,
    schema_name         text NOT NULL,
    relation_name       text NOT NULL,
    column_name         text,
    clause              text NOT NULL,
    access              text,
    predicate           text,
    top_level           boolean,
    join_type           text,
    join_group          int,
    other_relation_id   bigint REFERENCES catalog_relation (id) ON DELETE CASCADE,
    other_column_id     bigint REFERENCES catalog_column (id) ON DELETE CASCADE,
    other_schema_name   text,
    other_relation_name text,
    other_column_name   text
);

CREATE INDEX ON query_statement (relation_id);
CREATE INDEX ON query_reference (statement_id);
CREATE INDEX ON query_reference (relation_id);
CREATE INDEX ON query_reference (column_id);
CREATE INDEX ON query_reference (other_relation_id);
CREATE INDEX ON query_reference (other_column_id);
