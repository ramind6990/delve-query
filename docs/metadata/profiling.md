# Stage 4 · Profiling (as built)

Stage 4 reads a bounded sample of every relation and profiles each column **on the target**: format families, shape masks, lengths, number shapes, JSON keys, array elements, PII signals. Only aggregates leave the target; values leave only behind a gate. From the stored profile, our database derives the column's **PII flag** and **exposure level**, which later tools enforce. Code measures, the agent judges: roles, units and descriptions are not decided here. See [metadata-collection.md](../metadata-collection.md) for the overall design and [statistics.md](statistics.md), [query-mining.md](query-mining.md) for Stages 2 and 3.

## Rules of this phase

- **Full build only.** The stage deletes its own evidence and facts for the datasource, then writes fresh rows, all in one transaction. No new table and no migration: everything lands in `evidence` / `fact`.
- **Stage 1 is the object list**, Stage 2 gives the row estimate. Every relation except plain views is sampled (a view would run its query; its columns are profiled through the base tables). A partitioned table is sampled through its parent.
- **Raw sample rows are never stored** and never leave the target. One query per relation aggregates in SQL on the target.
- **A failing relation is recorded and skipped** (timeout, unpopulated materialized view): its `table_sample` carries the error; the stage goes on.
- **Harvest queries are tagged.** Profiling reads the target's own tables, so `pg_stat_statements` sees it. Every such query starts with `/* delveq harvest */` (`Databases.HARVEST_TAG`) and query mining leaves those statements out.
- Target sessions now also set `jit = off` (compiling the profile query cost ~3 s per relation) and `work_mem = 64MB` (the default spilled grouping to disk).

## How a relation is sampled

| Case | Method | SQL |
|---|---|---|
| row estimate ≤ limit | `full` | `SELECT … LIMIT :row_limit` |
| larger | `system` | `TABLESAMPLE SYSTEM (p) REPEATABLE (42) LIMIT :row_limit`, `p = 100 × limit / row_estimate` |
| no row estimate (e.g. partitioned without partitions) | `head` | first `:row_limit` rows |

- The limit is 10 000 rows (`SAMPLE_ROWS`), lowered so rows × columns ≤ 1 000 000 (`MAX_CELLS`), never below 1 000 (`MIN_ROWS`). A 120-column table samples 8 333 rows.
- `p` is sized so the **expected** sample equals the limit: `LIMIT` is a cap, not a cut to the first pages read. `SYSTEM` reads whole pages, so it is cheap; `BERNOULLI` would read every page.
- `REPEATABLE (42)`: the same data gives the same sample. Two harvests produce identical evidence.
- Opaque types (`bytea`, `tsvector`, `tsquery`, `xml`) are selected as presence only (`col IS NOT NULL OR NULL`).

## How a column is profiled (`PgSampleQueries`)

Each sampled row becomes JSON (`to_jsonb(s.*)`), each non-null cell an **item**, and so do array elements (level `element`) and JSON values at the first two key levels (level `key`, path `a` or `a.b`). Items are reduced to **distinct values with counts** first, then classified once per distinct value, and every statistic is weighted by the count (medians and p95 by cumulative counts, equal to `percentile_disc`). Strings are classified only for text, network, array and JSON columns, cut to 1 000 chars first.

| Measure | How |
|---|---|
| Format family (first match) | `blank`, `uuid`, `email`, `url`, `iso_timestamp`, `iso_date`, `iso_time`, `mac_address`, `ip_address` (IPv6 needs a hex letter or `::`), `payment_card` (13–19 digits, **Luhn**), `phone` (international, `+…`), `numeric_text`, `iban` (**mod 97**), `json` (`IS JSON`), `prefixed_id` (`cus_9f…`, `ORD-2025-…`) |
| Shape mask | digits → `9`, upper → `A`, lower → `a`, other letters (any script) → `a`, anything not ASCII punctuation/space → `*`; values ≤ 40 chars; top 5 with share. `INV-2024-00012` → `AAA-9999-99999`, Persian `سفارش` → `aaaaa` |
| Length, words | min / median / max chars (full value), median / max words |
| Prefix | most common `^[A-Za-z]{2,10}[_-]` of `prefixed_id` values |
| Numbers | integer share, max decimals (`trim_scale`), multiple-of-100 share, negative and zero shares, min / median / p95 / max |
| JSON | per path: share of rows, types, strings, values; paths with `@`, all-digit or UUID segments are **hidden** (dynamic keys) and only counted |
| Arrays | elements per row (min / median / max), element types, strings, values |
| PII patterns | per value: email (anywhere in the text, also in JSON keys), phone (`+…` anywhere), IPv4 anywhere, MAC, card, IBAN |
| Free text | median ≥ 5 words or median length ≥ 60 chars |

### PII hints from names (`PiiDetection.hint`)

One SQL expression, shared with Stage 2's MCV guard and used on both sides: on column names and comments in our database, on JSON key paths in the target. The name is normalized to words between underscores (`customerEmail` → `_customer_email_`) and matched first-match: `secret` (password, token, api_key, …), `email`, `phone`, `ip_address`, `device_id`, `birth_date` (dob, birth…), `national_id` (ssn, passport, tax_id, …), `payment_card` (card_number, cvv, …), `bank_account` (iban, …), `person_name` (first/last/full/customer/user…_name; a bare `name` is not a hint), `address` (address, street, city, zip, …). Types hint too: `inet`/`cidr` → `ip_address`, `macaddr` → `device_id`. Hints over-flag on purpose: a wrong hint only hides values.

### The gate

A column's gate is **open** when nothing hints at PII (name, comment, type, JSON key), **no value matches a PII pattern even once**, its strings are not free text, and its type is not opaque. Only an open column returns:

- `values`: every distinct value with its share, for groups with ≤ 50 distinct values (`LOW_CARDINALITY_MAX`); strings cut to 100 chars; non-string values over 100 chars drop the list
- `examples`: 5 cell values (most frequent, then by hash), strings cut to 200 chars
- number min / median / p95 / max, and the prefix

A closed column still returns shares, masks, lengths and number shapes. JSON values are appended after `jsonb_strip_nulls`, so `{"method": null}` stays as it was.

## Evidence

All `stage = profiling`, `source = sample`.

| type | subject | result |
|---|---|---|
| `table_sample` | relation | `method`, `percent`, `seed`, `row_limit`, `row_estimate`, `columns`, `rows_sampled`, `duration_ms`, `error` |
| `column_profile` | column | `kind`, `rows`, `full_scan` (whole relation read), `non_null`, `null_share`, `hint`, `path_hints`, `signals` (PII kind → share of values), `free_text`, `values_withheld`, `cell` / `elements` / `paths` (each: `count`, `distinct`, `types`, `strings`, `numbers`, `values`, `hint`), `distinct_paths`, `hidden_paths`, `examples` |

`kind` comes from the type: `text`, `number`, `time`, `bool`, `uuid`, `net`, `array`, `json`, `opaque`.

## Derived facts

| field | subject | rule | confidence |
|---|---|---|---|
| `pii` | column | `{"pii", "kinds"}`: kinds from hints and patterns matching ≥ 5 % of values (`PII_MIN_SHARE`) | 0.9 if a pattern matches ≥ 50 % (`PII_STRONG_SHARE`); 0.6 on hints alone; 0.7 when nothing was found |
| `exposure` | column | first match: `shape_only` if PII, if the gate was closed, or if no value was seen; `values` if Stage 2 says `low` cardinality (or, without Stage 2, the sample returned values); else `examples`. Cites Stage 2's evidence when used | as `pii` |
| `value_formats` | text column | `{"formats": [{format, share}]}`, families ≥ 5 % | 0.8 |
| `shape_masks` | text column, not free text | `{"masks": [{mask, share}], "distinct"}` | 0.8 |
| `text_length` | text column | `{min, median, max, median_words, max_words, free_text}` | 0.8 |
| `numeric_shape` | number column | the `numbers` measures | 0.8 |
| `json_keys` | JSON column | `{"paths": [{path, share, types, formats, pii, values}], "distinct_paths", "hidden_paths"}` | 0.8 |
| `array_elements` | array column | `{per_row, count, distinct, types, formats, values}` | 0.8 |
| `common_values` | column | only when Stage 2 wrote none and exposure is `values`; same shape as Stage 2 (share of all sampled rows); `complete` only when the whole relation was read | 0.6 |
| `example_values` | column | only when exposure is `examples`: `{"examples": [...]}` | 0.8 |

Example (`profile_cases`, sample data): `contact` (emails, no hint) → `pii = {"pii": true, "kinds": ["email"]}` 0.9, `shape_only`; `remark` (categorical, one value in 3000 contains an email) → not PII, but `shape_only`; `stripe_customer_id` → `value_formats` `prefixed_id` 1.0, prefix `cus_`, `examples`.

Known limits:
- **Names and addresses in plain values are not detected** without a name hint (no NER yet): `label` with "Anna Schmidt" gets `values`, and a name inside short text can reach `examples`. Open issue, planned fix: a Microsoft Presidio sidecar (spaCy NER) called over HTTP for candidate text columns; values go to that local service only and are never stored. Languages to cover are decided then.
- National phone numbers without `+` are only caught by name hints.
- 16-digit ids that pass Luhn by chance (1 in 10) can withhold values.
- `SYSTEM` sampling is page-clustered: on insertion-ordered tables a small percentage sees fewer distinct time periods.
- Stage 2 applies the same patterns and name hints to its MCVs, but only to the MCVs it sees: a categorical column with one rare PII value (`remark`) keeps Stage 2's `common_values` (which hold no PII) while profiling sets `shape_only`. Tools must honor exposure over Stage 2's values.

## Code layout

| Class | Role |
|---|---|
| `metadata.profiling.ProfilingStage` | `@Order(4)`: delete, plan each relation's sample, profile it on the target, store `column_profile` + `table_sample`, derive facts |
| `metadata.profiling.PgSampleQueries` | target SQL: `profile(...)` builds the sample CTE (quoted identifiers) + the fixed profile body |
| `metadata.knowledge.PiiDetection` | PII as SQL expressions, shared with Stage 2: name hints, email / phone / IP / MAC patterns, card (Luhn), IBAN (mod 97) |
| `metadata.profiling.ProfilingStoreQueries` | app SQL: `RELATIONS`, `COLUMNS` (kind + hint), `INSERT_TABLE_SAMPLE`, `DERIVE_FACTS` |

New vocabulary in `Vocabulary`: stage `profiling`; evidence types `table_sample`, `column_profile`; fact fields above; enums `SampleMethod`, `ValueKind`, `ValueFormat`, `PiiKind`, `Exposure`. `StatisticsStage.LOW_CARDINALITY_MAX` is now public; `Databases.HARVEST_TAG` added.

## Verified

[`backend/dev/sample-target.sql`](../../backend/dev/sample-target.sql) adds `profile_cases` (one column per case: patterns without hints, hints without patterns, a stray email, free text, Persian text, numbers with NaN and negatives, nested and dynamic JSON, arrays of emails, values over the 1000-char cut, an all-null column, …), a 120-column table, a partitioned table without partitions, a never-analyzed table, an unpopulated materialized view, and `"Profile Odd"` (spaces, case, quotes, a column named `s`).

[`backend/dev/profiling-checks.sql`](../../backend/dev/profiling-checks.sql) runs 43 checks:
- invariants: cited evidence exists in the same relation, one fact per subject and field, every column of a sampled relation has a profile and `pii` + `exposure`, shares in 0..1
- **privacy**: PII columns are `shape_only`; a withheld column holds no values, examples, number range or prefix at any level; no sampled PII value (emails, phones, IPs, cards, IBANs, MACs, names, streets, free text) appears anywhere in profiling evidence or facts; masks keep no letters or digits
- sampling methods, the wide-table cap, the error path, odd identifiers
- detection of every PII kind by pattern, by name, by type and inside JSON / arrays, plus false-positive checks on ordinary columns
- each exposure level, every format family, masks, the weighted median against `percentile_disc`, JSON nulls kept, hidden dynamic keys

All 43 pass. Statistics (24, with four new PII checks on Stage 2's MCVs and ranges) and query mining (39) checks still pass after two consecutive harvests, which also shows the harvest's own queries are not mined. Two checks were rescoped for the new sample objects: Stage 2's "common_values only on low columns" now looks at Stage 2 facts only, and query mining expects 4 view statements (`profile_pending`). Bugs found and fixed while testing: `jsonb_strip_nulls` altering sampled JSON values, a column named `s` shadowing the sample row, MAC addresses read as IPv6, `bank_transfer` reported as a prefix, and the harvest's own queries showing up in query mining.

Timing on the dev machine: 150 000 cells (`orders`, 10 000 × 15) in about 1.5 s; the whole sample target in about 10 s.

## Purge

Target: nothing (no state is written there).
Ours: `DELETE FROM delveq.fact WHERE datasource = '<name>' AND stage = 'profiling';` then the same on `delveq.evidence`. A catalog rebuild also removes them by cascade.
