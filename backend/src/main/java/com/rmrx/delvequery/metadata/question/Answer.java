package com.rmrx.delvequery.metadata.question;

/**
 * A human's answer to one escalated question. Exactly one form applies, as the question was asked: {@code yesNo}
 * ({@code yes_no}), {@code choice} (one of the option labels, or {@code other} with {@code text}) or {@code text}.
 * {@code dismiss = true} means "I don't know" and takes no answer fields. {@code note} is optional context.
 */
public record Answer(long questionId, Boolean yesNo, String choice, String text, String note, Boolean dismiss) {

    public static final String OTHER = "other";

    public boolean dismissed() {
        return Boolean.TRUE.equals(dismiss);
    }
}
