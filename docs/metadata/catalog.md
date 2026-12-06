# Stage 1 · Catalog collection (as built)

Stage 1 reads the structure of a target Postgres database from `pg_catalog` and stores it in our own database, schema `delveq`. Everything collected here is declared by the database itself, so it is exact. Stage 1b, in the same transaction, turns it into citable evidence and a few facts (below). See [metadata-collection.md](../metadata-collection.md) for the overall collection design.

## Rules of this phase

- **Full build only.** A harvest deletes every catalog row of the datasource and inserts a fresh copy, all in one transaction. There is no incremental update, so no OIDs, `attnum`s, run ids or input hashes are stored.
- **Every table has `datasource` and `schema_name`**, so "everything in schema X of datasource Y" is one filter on any table.
- **Identity** is a surrogate `id` per row. Children point to parents by id (`ON DELETE CASCADE`). Natural unique keys use names.
- **Skipped:** system schemas (`pg_*`, `information_schema`), schemas not listed in config, partition children (only the partitioned parent is kept), objects owned by extensions, and constraints cloned onto partitions.
- **Evidence and fact tables** came with Stage 2: see [statistics.md](statistics.md).

## Configuration

There are two kinds of datasource, and they are never mixed:

- **App datasource** (`spring.datasource`): our database. Flyway runs only here, and all our tables live in schema `delveq`.
- **Target datasources** (`delveq.datasources`): the databases to harvest. A harvest runs against `delveq.active-datasource`.

```yaml
spring:
  datasource:
    url: jdbc:postgresql://localhost:5440/delveq
    username: delveq
    password: delveq
  flyway:
    schemas: delveq
    default-schema: delveq

delveq:
  active-datasource: delveq-ds-sample
  statement-timeout: 30s
  lock-timeout: 5s
  datasources:
    delveq-ds-sample:            # map key = value written to every `datasource` column
      url: jdbc:postgresql://localhost:5441/delveq-ds
      username: delveq-ds
      password: delveq-ds
      schemas: ["public"]        # empty = all non-system schemas
```

Connections to a target are read-only (`default_transaction_read_only = on`), use a pool of 2, and get `statement_timeout` and `lock_timeout` set on every connection.

## Running

```
cd backend
mvn spring-boot:run
curl -X POST http://localhost:8080/api/harvest     # 204 when done
```

[`backend/dev/sample-target.sql`](../../backend/dev/sample-target.sql) creates a sample target that can be re-run. It has enums, five tables with most column types, every constraint kind, btree/gin/partial/expression/sorted indexes, a partitioned table, two views, a materialized view, comments, and a `crm` schema outside the filter that holds a cross-schema FK target.

## Code layout

Base package `com.rmrx.delvequery` (Spring Boot 4.1, Java 21, plain JDBC, Maven, in `backend/`).

| Package / class | Role |
|---|---|
| `config.DelveqProperties` | `delveq.*` settings |
| `persistence.Db` | One database: `query`, `update`, `batch`, `inTransaction`. Named params; array params are Java arrays. |
| `persistence.Databases` | `app()`, `target(name)`, `active()`; builds and closes target pools; `APP_SCHEMA = "delveq"` |
| `persistence.Rows` | Maps rows to records (`snake_case` columns to record components, SQL arrays to `String[]`) |
| `metadata.HarvestStage` / `HarvestContext` | Stage contract (`stage()` returns a `Vocabulary.Stage`) and per-run inputs (datasource name, schemas, target `Db`, app `Db`) |
| `metadata.HarvestService` | Runs all stages in `@Order` against the active datasource. The whole-harvest lock will go here. |
| `api.HarvestController` | `POST /api/harvest` |
| `metadata.catalog.CatalogStage` | Stage 1: read, then replace |
| `metadata.catalog.PgCatalogQueries` | SQL read from the target's `pg_catalog` |
| `metadata.catalog.CatalogStoreQueries` | SQL written to `delveq` (delete, inserts) |
| `metadata.catalog.CatalogTables` | Qualified table names |
| `metadata.catalog.CatalogSnapshot` | One nested record per table |
| `metadata.catalog.CatalogKnowledgeQueries` | Stage 1b SQL: catalog evidence, then facts derived from it |
| `metadata.catalog.CheckValues` | Parses a one-column CHECK into its allowed value list (JSqlParser) |

Later stages add sibling packages under `metadata` (statistics, query mining, profiling), each a `HarvestStage` bean.

**Write path:** one transaction deletes `catalog_schema` rows for the datasource (children go by cascade), then batch-inserts schemas, enums, relations, columns, constraints and indexes. Parent ids are looked up by name inside each `INSERT` (scalar subqueries), so the Java code keeps no id maps.

## Tables (schema `delveq`, migration `V1__catalog.sql`)

All tables have `id` (identity PK), `datasource` and `schema_name`.

### `catalog_schema`
One row per collected schema. Unique `(datasource, schema_name)`.

### `catalog_enum`
| column | meaning |
|---|---|
| `schema_id` | parent schema |
| `enum_name` | type name |
| `labels` | `text[]` in declared order, e.g. `{pending,paid,shipped}` |

Enum values are allowed values for free, with no sampling needed.

### `catalog_relation`
| column | meaning |
|---|---|
| `schema_id`, `relation_name` | unique `(datasource, schema_name, relation_name)` |
| `kind` | `table` / `partitioned_table` / `view` / `materialized_view` |
| `partition_key` | e.g. `RANGE (created_at)`; partitioned tables only |
| `comment` | `COMMENT ON TABLE/VIEW` |
| `view_definition` | `pg_get_viewdef()`; views and matviews only, parsed in Stage 3 ([query-mining.md](query-mining.md)) |

### `catalog_column`
| column | meaning |
|---|---|
| `relation_id`, `relation_name`, `column_name` | unique `(relation_id, column_name)` |
| `ordinal_position` | `attnum`; gives order only, so gaps are possible |
| `data_type` | `format_type()`, e.g. `numeric(12,2)`, `timestamp with time zone`, `payment_method[]` |
| `is_array` | array type |
| `enum_id` | set for enum columns and arrays of enums |
| `not_null` | |
| `default_expr` | e.g. `now()`, `nextval('products_id_seq'::regclass)` |
| `is_identity` | `GENERATED … AS IDENTITY`, a surrogate key hint |
| `generated_expr` | formula of a computed column, e.g. `((price_cents)::numeric / 100.0)` |
| `comment` | `COMMENT ON COLUMN` |

### `catalog_constraint`
| column | meaning |
|---|---|
| `relation_id`, `relation_name`, `constraint_name` | unique `(relation_id, constraint_name)` |
| `type` | `primary_key` / `unique` / `foreign_key` / `check` |
| `columns` | `text[]` in key order (for CHECK: the columns it references) |
| `definition` | `pg_get_constraintdef()`, e.g. `CHECK (currency = ANY (ARRAY['EUR'::bpchar, …]))` |
| `fk_ref_relation_id` | referenced relation; **null when it lies outside the collected schemas** |
| `fk_ref_schema_name`, `fk_ref_relation_name`, `fk_ref_columns` | always filled for FKs; `fk_ref_columns` lines up position by position with `columns` |
| `fk_on_delete` | `no_action` / `restrict` / `cascade` / `set_null` / `set_default` |
| `validated` | `convalidated`: false for a FK or CHECK added `NOT VALID` (old rows are not guaranteed) |

Which key a column belongs to (PK or unique) is read from this table.

### `catalog_index`
| column | meaning |
|---|---|
| `relation_id`, `relation_name`, `index_name` | unique `(relation_id, index_name)` |
| `method` | `btree`, `gin`, `gist`, … |
| `is_unique`, `is_primary` | |
| `columns` | key columns in order. Expressions appear as text, and non-default ordering is appended: `{category,"price_cents DESC"}`, `{"created_at DESC NULLS LAST"}`, `{lower(email)}`. Leading column = `columns[1]`. |
| `column_names` | plain column name per key part, in key order; null for an expression part (V4) |
| `backs_constraint` | the index enforces a PRIMARY KEY or UNIQUE constraint (V4) |
| `predicate` | `WHERE` of a partial index, e.g. `deleted_at IS NULL` |
| `definition` | `pg_get_indexdef()` |

```
catalog_schema ─┬─ catalog_relation ─┬─ catalog_column ──(enum_id)──┐
                │                    ├─ catalog_constraint          │
                │                    └─ catalog_index               │
                └─ catalog_enum ◄───────────────────────────────────┘
```

## Stage 1b · Catalog evidence and facts (as built)

Right after the catalog write, in the same transaction, `CatalogStage` writes evidence about what the catalog states and derives a few facts from it (`CatalogKnowledgeQueries`). Everything is read from our own `catalog_*` rows; the target is not read again. All rows have `stage = catalog`, `source = catalog`, and every fact has confidence 1.0, because the database declares it. Structure itself (names, types, nullability) is **not** copied into facts: cards read it from `catalog_*`. Evidence is what the agent reads and cites.

### Evidence

| type | subject | result |
|---|---|---|
| `table_catalog` | every relation | `kind`, `partition_key`, `comment`, `keys`: each PRIMARY KEY and UNIQUE constraint, then each unique index that backs no constraint and has no expression part, as `{kind: primary_key \| unique, name, columns, origin: constraint \| index, predicate}` (PK first; a partial index keeps its predicate) |
| `column_catalog` | every column | `data_type`, `is_array`, `enum {schema, name, labels}`, `not_null`, `default_expr`, `is_identity`, `generated_expr`, `comment`, `indexes`: `{name, position, unique, partial, method}` for each index holding the column as a plain key part |
| `check_constraint` | the column when the CHECK references exactly one, else the relation | `constraint`, `definition`, `columns`, `validated`, `values` (parsed list or null) |
| `declared_fk` | the child relation (composite keys stay together) | `constraint`, `columns`, `ref {schema, relation, columns}`, `ref_collected` (false when the parent is outside the collected schemas), `on_delete`, `validated` |

**CHECK value lists** are parsed in Java by `CheckValues` (JSqlParser, as in Stage 3). Accepted: `col = ANY (ARRAY[...])` (how Postgres prints `IN`), `col IN (...)`, an OR chain of `col = 'x'`, with casts anywhere and `col IS NULL` parts skipped. Anything else (ranges, regexes, functions, several columns) gives `values = null`.

### Facts

| field | subject | value | cites |
|---|---|---|---|
| `table_keys` | every relation but plain views | `{"keys": [...]}` as in `table_catalog` | `table_catalog` |
| `key_membership` | every column in at least one key | `{"keys": [...]}`: the keys holding the column, each with its 1-based `position`. Absent = in no key (`table_keys` lists them all) | `table_catalog` |
| `allowed_values` | column with enum labels and/or a **validated** CHECK list | `{"values", "source": enum \| check \| enum_check, "complete": true}`, plus `"elements": true` on array columns (values per element). With several sources, the values of the first (the enum, in declared order) found in all of them | every source |
| `comment` | relation or column with `COMMENT ON` | the text | `table_catalog` / `column_catalog` |

Decisions:

- **Unique indexes are keys** even without a constraint (`CREATE UNIQUE INDEX` is common). An index with an expression part (`lower(name)`) is not a key of plain columns; a partial one is a conditional key and keeps its predicate, so consumers can leave it out of grain.
- **NOT VALID CHECKs give no `allowed_values`**: old rows may break them. Their values stay on the evidence.
- **A declared FK gets no fact of its own**: its normalized form is an edge ([edges.md](edges.md)).

Example (`cat_cases.phase`, enum `order_status` with `CHECK (phase IN ('pending', 'paid'))`): `allowed_values = {"values": ["pending", "paid"], "source": "enum_check", "complete": true}`, citing the column's `column_catalog` and the CHECK's `check_constraint`.

## Verified

Against the sample target (schema filter `public`): 1 schema, 3 enums, 8 relations, 73 columns, 27 constraints, 22 indexes (before the profiling and catalog cases were added). Partitions and `crm` are absent, the FK into `crm` keeps its names with a null `fk_ref_relation_id`, and a second harvest gives identical counts.

Stage 1b: [`backend/dev/sample-target.sql`](../../backend/dev/sample-target.sql) adds catalog cases (`cat_heads`, `cat_cases`, `cat_profiles`): a unique index without constraint, a partial unique index, an OR-chain CHECK, enum + CHECK columns, a NOT VALID CHECK and FK, a composite FK, a self reference and a 1:1 FK. [`backend/dev/catalog-checks.sql`](../../backend/dev/catalog-checks.sql) runs 25 checks (invariants: cited evidence exists in the same relation, one fact per subject and field, evidence for every relation, column, FK and CHECK, `key_membership` exactly on the columns of a key and never empty; exact keys, positions, allowed values, comments and column definitions). `CheckValuesTest` covers the parser. All pass, together with the statistics, query mining and profiling checks, after two consecutive harvests with identical counts.

## Not yet done

- **Whole-harvest lock** (in `HarvestService`).
- Domains, composite types, sequences, functions, triggers, EXCLUDE constraints, foreign tables.
- Incremental refresh and drift (OID-based identity, input hashes).
