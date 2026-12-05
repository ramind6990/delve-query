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
    public enum Stage implements Keyed { CATALOG, STATISTICS }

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
        TABLE_STATS(Source.STATISTICS), COLUMN_STATS(Source.STATISTICS);

        private final Source source;

        EvidenceType(Source source) {
            this.source = source;
        }

        public Source source() {
            return source;
        }
    }

    public enum FactField implements Keyed {
        ROW_COUNT, WRITE_PATTERN, NULL_FRACTION, DISTINCT_COUNT, CARDINALITY_CLASS, COMMON_VALUES, VALUE_RANGE
    }

    public enum FactStatus implements Keyed { ACTIVE, REJECTED, REVIEW }

    /** Value of {@link FactField#CARDINALITY_CLASS}. */
    public enum CardinalityClass implements Keyed { UNIQUE, HIGH, MEDIUM, LOW }

    /** Value of {@link FactField#WRITE_PATTERN}. */
    public enum WritePattern implements Keyed { APPEND_ONLY, UPDATED, NO_WRITES, UNKNOWN }

    /**
     * Every value above as a named SQL parameter of the same name ({@code :row_count} = {@code 'row_count'}),
     * so SQL refers to the vocabulary without repeating literals.
     */
    public static final Map<String, String> PARAMS = Stream.<Keyed[]>of(
                    Stage.values(), Source.values(), EvidenceType.values(), FactField.values(),
                    FactStatus.values(), CardinalityClass.values(), WritePattern.values())
            .flatMap(Arrays::stream)
            .map(Keyed::key)
            .distinct()
            .collect(Collectors.toUnmodifiableMap(k -> k, k -> k));

    private Vocabulary() {
    }
}
