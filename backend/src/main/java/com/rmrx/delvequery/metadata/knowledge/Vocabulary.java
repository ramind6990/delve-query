package com.rmrx.delvequery.metadata.knowledge;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Closed value sets of evidence and facts. Stored as lowercase text ({@code APPEND_ONLY} → {@code append_only}).
 * New values are added here as stages arrive; the database has no CHECK on them.
 */
public final class Vocabulary {

    /** Stored form: lowercase constant name. */
    public interface Keyed {
        String name();

        default String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** Harvest stage that wrote a row. */
    public enum Stage implements Keyed { CATALOG, STATISTICS, QUERY_MINING, PROFILING, EDGES }

    /** Where evidence comes from. Lower rank wins; a fact ranks as the weakest source it cites. */
    public enum Source implements Keyed {
        CATALOG(1), HUMAN_STATEMENT(2), HISTORY_QUERY(3), SAMPLE(4), STATISTICS(4), LLM(5);

        private final int rank;

        Source(int rank) {
            this.rank = rank;
        }

        public int rank() {
            return rank;
        }
    }

    /** Kind of evidence; each kind has exactly one source. */
    public enum EvidenceType implements Keyed {
        TABLE_STATS(Source.STATISTICS), COLUMN_STATS(Source.STATISTICS),
        QUERY_SNAPSHOT(Source.HISTORY_QUERY), QUERY_TABLE_USAGE(Source.HISTORY_QUERY),
        QUERY_COLUMN_USAGE(Source.HISTORY_QUERY), QUERY_FILTER(Source.HISTORY_QUERY), QUERY_JOIN(Source.HISTORY_QUERY),
        VIEW_JOIN(Source.CATALOG), VIEW_FILTER(Source.CATALOG),
        TABLE_SAMPLE(Source.SAMPLE), COLUMN_PROFILE(Source.SAMPLE),
        TABLE_CATALOG(Source.CATALOG), COLUMN_CATALOG(Source.CATALOG), CHECK_CONSTRAINT(Source.CATALOG),
        DECLARED_FK(Source.CATALOG);

        private final Source source;

        EvidenceType(Source source) {
            this.source = source;
        }

        public Source source() {
            return source;
        }
    }

    public enum FactField implements Keyed {
        ROW_COUNT, WRITE_PATTERN, NULL_FRACTION, DISTINCT_COUNT, CARDINALITY_CLASS, COMMON_VALUES, VALUE_RANGE,
        QUERY_ACTIVITY, USUAL_FILTERS, COLUMN_USAGE, VIEW_FILTERS,
        PII, EXPOSURE, VALUE_FORMATS, SHAPE_MASKS, TEXT_LENGTH, NUMERIC_SHAPE, JSON_KEYS, ARRAY_ELEMENTS, EXAMPLE_VALUES,
        TABLE_KEYS, KEY_MEMBERSHIP, ALLOWED_VALUES, COMMENT
    }

    public enum FactStatus implements Keyed { ACTIVE, REJECTED, REVIEW }

    /** Value of {@link FactField#CARDINALITY_CLASS}. */
    public enum CardinalityClass implements Keyed { UNIQUE, HIGH, MEDIUM, LOW }

    /** Value of {@link FactField#WRITE_PATTERN}. */
    public enum WritePattern implements Keyed { APPEND_ONLY, UPDATED, NO_WRITES, UNKNOWN }

    /** Where a mined statement comes from: {@code pg_stat_statements} or a view definition. */
    public enum StatementOrigin implements Keyed { HISTORY, VIEW }

    /** Kind of a mined statement. */
    public enum Command implements Keyed { SELECT, INSERT, UPDATE, DELETE, MERGE, OTHER }

    /** Where a mined statement uses a relation or column. */
    public enum Clause implements Keyed { RELATION, FILTER, JOIN, GROUP_BY, ORDER_BY }

    /** How a statement uses a relation: read (FROM, JOIN, USING) or write (INSERT/UPDATE/DELETE/MERGE target). */
    public enum Access implements Keyed { READ, WRITE }

    /** Shape of a filter on one column; values are never kept (they arrive normalized as {@code $n}). */
    public enum Predicate implements Keyed {
        EQ, NE, IN, NOT_IN, RANGE, LIKE, IS_NULL, IS_NOT_NULL, IS_TRUE, IS_FALSE, OTHER
    }

    /**
     * Kind of an observed join. {@code SEMI} / {@code ANTI}: {@code [NOT] EXISTS} or {@code [NOT] IN} a subquery;
     * a correlated scalar subquery counts as {@code LEFT}.
     */
    public enum JoinType implements Keyed { INNER, LEFT, RIGHT, FULL, SEMI, ANTI }

    /** How a relation was sampled: whole (small), {@code TABLESAMPLE SYSTEM}, or first rows (size unknown). */
    public enum SampleMethod implements Keyed { FULL, SYSTEM, HEAD }

    /** How a column is profiled, from its type. {@code OPAQUE} (bytea, tsvector, xml): presence only. */
    public enum ValueKind implements Keyed { TEXT, NUMBER, TIME, BOOL, UUID, NET, ARRAY, JSON, OPAQUE }

    /** Format family of one text value (first match). */
    public enum ValueFormat implements Keyed {
        BLANK, UUID, EMAIL, URL, ISO_TIMESTAMP, ISO_DATE, ISO_TIME, MAC_ADDRESS, IP_ADDRESS, PAYMENT_CARD, PHONE,
        NUMERIC_TEXT, IBAN, JSON, PREFIXED_ID
    }

    /** Kind of personal or secret data, from value patterns, the column type or name hints. */
    public enum PiiKind implements Keyed {
        EMAIL, PHONE, IP_ADDRESS, DEVICE_ID, PAYMENT_CARD, BANK_ACCOUNT, PERSON_NAME, ADDRESS, BIRTH_DATE,
        NATIONAL_ID, SECRET
    }

    /**
     * What later tools may show of a column's values: {@code VALUES} (values with frequencies),
     * {@code EXAMPLES} (a few truncated examples), {@code SHAPE_ONLY} (formats, masks, lengths; no value).
     */
    public enum Exposure implements Keyed { VALUES, EXAMPLES, SHAPE_ONLY }

    /** Kind of a key of a table ({@link FactField#TABLE_KEYS}, {@link FactField#KEY_MEMBERSHIP}). */
    public enum KeyKind implements Keyed { PRIMARY_KEY, UNIQUE }

    /** What declares a key: a PRIMARY KEY / UNIQUE constraint, or a unique index with no constraint. */
    public enum KeyOrigin implements Keyed { CONSTRAINT, INDEX }

    /** Where {@link FactField#ALLOWED_VALUES} come from: enum labels, parsed CHECK lists, or both (intersected). */
    public enum ValueSource implements Keyed { ENUM, CHECK, ENUM_CHECK }

    /** Kind of an edge. Only declared FKs so far; inferred, polymorphic, jsonb and external come with the agent. */
    public enum EdgeKind implements Keyed { DECLARED }

    /** Status of an edge. More statuses (deprecated, rejected, unresolved, …) come with the agent. */
    public enum EdgeStatus implements Keyed { ACTIVE }

    /** Rows of the child per parent row: many (N:1) or at most one (1:1, the child columns hold a key). */
    public enum Cardinality implements Keyed { MANY_TO_ONE, ONE_TO_ONE }

    /**
     * Every value above as a named SQL parameter of the same name ({@code :row_count} = {@code 'row_count'}),
     * so SQL refers to the vocabulary without repeating literals.
     */
    public static final Map<String, String> PARAMS = Stream.<Keyed[]>of(
                    Stage.values(), Source.values(), EvidenceType.values(), FactField.values(),
                    FactStatus.values(), CardinalityClass.values(), WritePattern.values(),
                    StatementOrigin.values(), Command.values(), Clause.values(), Access.values(),
                    Predicate.values(), JoinType.values(), SampleMethod.values(), ValueKind.values(),
                    ValueFormat.values(), PiiKind.values(), Exposure.values(), KeyKind.values(),
                    KeyOrigin.values(), ValueSource.values(), EdgeKind.values(), EdgeStatus.values(),
                    Cardinality.values())
            .flatMap(Arrays::stream)
            .map(Keyed::key)
            .distinct()
            .collect(Collectors.toUnmodifiableMap(k -> k, k -> k));

    private Vocabulary() {
    }
}
