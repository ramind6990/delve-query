package com.rmrx.delvequery.metadata.document;

import java.util.Locale;

/**
 * Splits an identifier into lowercase words: {@code cust_acq_dt} → {@code cust acq dt}, {@code OrderItems} →
 * {@code order items}, {@code HTTPStatus2} → {@code http status2}. Identifiers embed poorly as one token; the words
 * carry the meaning. No abbreviation expansion: the description says what {@code acq} means.
 */
public final class Identifiers {

    private Identifiers() {
    }

    public static String split(String identifier) {
        if (identifier == null) {
            return "";
        }
        String s = identifier
                // lower or digit followed by upper: orderItems -> order Items
                .replaceAll("([\\p{Ll}\\d])(\\p{Lu})", "$1 $2")
                // acronym followed by a word: HTTPStatus -> HTTP Status
                .replaceAll("(\\p{Lu})(\\p{Lu}\\p{Ll})", "$1 $2")
                .replaceAll("[^\\p{L}\\p{N}]+", " ");
        return s.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /** {@code name (split words)}, or the name alone when splitting changes nothing but case. */
    public static String withWords(String identifier) {
        String words = split(identifier);
        return words.isEmpty() || words.equals(identifier.toLowerCase(Locale.ROOT)) ? identifier
                : identifier + " (" + words + ")";
    }
}
