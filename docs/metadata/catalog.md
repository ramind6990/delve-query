# Stage 1 · Catalog collection (as built)

Stage 1 reads the structure of a target Postgres database from `pg_catalog` and stores it in our own database, schema `delveq`. Everything collected here is declared by the database itself, so it is exact: no statistics, sampling, evidence or facts yet. See [metadata-collection.md](../metadata-collection.md) for the overall collection design.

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
| `view_definition` | `pg_get_viewdef()`; views and matviews only, not parsed yet |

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

Which key a column belongs to (PK or unique) is read from this table.

### `catalog_index`
| column | meaning |
|---|---|
| `relation_id`, `relation_name`, `index_name` | unique `(relation_id, index_name)` |
| `method` | `btree`, `gin`, `gist`, … |
| `is_unique`, `is_primary` | |
| `columns` | key columns in order. Expressions appear as text, and non-default ordering is appended: `{category,"price_cents DESC"}`, `{"created_at DESC NULLS LAST"}`, `{lower(email)}`. Leading column = `columns[1]`. |
| `predicate` | `WHERE` of a partial index, e.g. `deleted_at IS NULL` |
| `definition` | `pg_get_indexdef()` |

```
catalog_schema ─┬─ catalog_relation ─┬─ catalog_column ──(enum_id)──┐
                │                    ├─ catalog_constraint          │
                │                    └─ catalog_index               │
                └─ catalog_enum ◄───────────────────────────────────┘
```

## Verified

Against the sample target (schema filter `public`): 1 schema, 3 enums, 8 relations, 73 columns, 27 constraints, 22 indexes. Partitions and `crm` are absent, the FK into `crm` keeps its names with a null `fk_ref_relation_id`, and a second harvest gives identical counts.

## Not yet done

- **View SQL parsing** (joins and filters as evidence). It needs a Java Postgres parser and will be done together with query mining (Stage 3).
- **Whole-harvest lock** (in `HarvestService`).
- Domains, composite types, sequences, functions, triggers, EXCLUDE constraints, foreign tables.
- Incremental refresh and drift (OID-based identity, input hashes).
