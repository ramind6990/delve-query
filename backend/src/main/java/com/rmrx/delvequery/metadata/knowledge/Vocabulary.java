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
    public enum Stage implements Keyed { CATALOG, STATISTICS, QUERY_MINING, PROFILING, EDGES, AGENT, HUMAN }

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
        DECLARED_FK(Source.CATALOG),
        INCLUSION(Source.SAMPLE), LLM_JUDGMENT(Source.LLM), HUMAN_STATEMENT(Source.HUMAN_STATEMENT);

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
        TABLE_KEYS, KEY_MEMBERSHIP, ALLOWED_VALUES, COMMENT,
        // written by the table agent (table level)
        TABLE_TYPE, GRAIN, DESCRIPTION, SYNONYMS, SOFT_DELETE, HISTORY_PATTERN, TENANT_KEY, KEY_COLUMNS,
        // written by the table agent (column level; DESCRIPTION and SYNONYMS shared)
        ROLE, TIMESTAMP_ROLE, VALUE_ALIASES
    }

    /** {@code PENDING}: the agent asked a human; the value holds the question id until a resolve run settles it. */
    public enum FactStatus implements Keyed { ACTIVE, REJECTED, REVIEW, PENDING }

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

    /**
     * Kind of an edge: {@code DECLARED} (a foreign key), {@code INFERRED} (found by the agent),
     * {@code POLYMORPHIC} (with a condition on a sibling type column), {@code JSONB} (a key inside a json column,
     * with a path), {@code EXTERNAL} (ids of another system: no parent, a note).
     */
    public enum EdgeKind implements Keyed { DECLARED, INFERRED, POLYMORPHIC, JSONB, EXTERNAL }

    /**
     * Status of an edge. {@code REJECTED}: kept so it is not proposed again; {@code UNRESOLVED}: plausible, not proven;
     * {@code DEPRECATED}: valid for older rows only.
     */
    public enum EdgeStatus implements Keyed { ACTIVE, REJECTED, UNRESOLVED, DEPRECATED }

    /** Rows of the child per parent row: many (N:1) or at most one (1:1, the child columns hold a key). */
    public enum Cardinality implements Keyed { MANY_TO_ONE, ONE_TO_ONE }

    /** Topic of an escalated question. {@code RUN_LIMIT}: the agent ran out of budget (written by code). */
    public enum QuestionTopic implements Keyed { EDGE, ROLE, MEANING, UNIT, GRAIN, KEY, CONFLICT, OTHER, RUN_LIMIT }

    /** How a human answers an escalated question. */
    public enum QuestionForm implements Keyed { YES_NO, CHOICE, TEXT }

    /** {@code DISMISSED}: "I don't know"; {@code RESOLVED}: a resolve run used the answer; {@code STALE}: its subject is gone after a rebuild. */
    public enum QuestionStatus implements Keyed { OPEN, ANSWERED, DISMISSED, RESOLVED, STALE }

    /** What kind of table the agent judged it to be ({@link FactField#TABLE_TYPE}). */
    public enum TableType implements Keyed {
        EVENT_LOG, CURRENT_STATE, LOOKUP, BRIDGE, HISTORY, STAGING, LEGACY, DERIVED, OTHER
    }

    /** Role of a column ({@link FactField#ROLE}). */
    public enum ColumnRole implements Keyed {
        IDENTIFIER, FOREIGN_KEY, POLYMORPHIC_TYPE, POLYMORPHIC_ID, EXTERNAL_REFERENCE, TIMESTAMP, SOFT_DELETE_MARKER,
        STATUS, CATEGORY, MONEY_AMOUNT, MEASURE, TENANT_KEY, FLAG, FREE_TEXT, JSON_DOCUMENT, ATTRIBUTE;

        /** Roles that must come with an edge (or a pending question). */
        public boolean reference() {
            return this == FOREIGN_KEY || this == POLYMORPHIC_ID || this == EXTERNAL_REFERENCE;
        }
    }

    /** Sub-role of a {@link ColumnRole#TIMESTAMP} column ({@link FactField#TIMESTAMP_ROLE}). */
    public enum TimestampRole implements Keyed { CREATED, UPDATED, EVENT, VALID_FROM, VALID_TO, DELETED }

    /** {@code HARVEST}: first run on a table; {@code RESOLVE}: a run after humans answered its questions. */
    public enum RunMode implements Keyed { HARVEST, RESOLVE }

    /** Outcome of an agent run. {@code ESCALATED}: budget spent, a {@code run_limit} question was raised. */
    public enum RunStatus implements Keyed { RUNNING, DONE, ESCALATED, FAILED }

    /** Outcome of a metadata harvest run (every deterministic stage of a datasource). */
    public enum HarvestStatus implements Keyed { RUNNING, DONE, FAILED }

    /** Outcome of a Document Generation run (cards and search documents of a datasource). */
    public enum DocumentStatus implements Keyed { RUNNING, DONE, FAILED }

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
                    Cardinality.values(), QuestionTopic.values(), QuestionForm.values(), QuestionStatus.values(),
                    TableType.values(), ColumnRole.values(), TimestampRole.values(), RunMode.values(),
                    RunStatus.values(), HarvestStatus.values(), DocumentStatus.values())
            .flatMap(Arrays::stream)
            .map(Keyed::key)
            .distinct()
            .collect(Collectors.toUnmodifiableMap(k -> k, k -> k));

    private Vocabulary() {
    }
}
