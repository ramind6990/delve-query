package com.rmrx.delvequery.metadata.question;

import java.util.ArrayList;
import java.util.List;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.QuestionForm;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.QuestionStatus;
import com.rmrx.delvequery.metadata.question.QuestionStore.Question;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Checks an answer against the question's form and status, and turns it into the stored answer JSON:
 * {@code {"yes_no": true}}, {@code {"choice": "label"}}, {@code {"choice": "other", "text": …}}, {@code {"text": …}}
 * or {@code {"dismissed": true}}, each with an optional {@code note}. Pure: no database.
 */
public final class AnswerValidator {

    private AnswerValidator() {
    }

    /** Problems with {@code a} as an answer to {@code q}; empty = valid. */
    public static List<String> problems(Question q, Answer a, ObjectMapper json) {
        List<String> v = new ArrayList<>();
        if (!(q.is(QuestionStatus.OPEN) || q.is(QuestionStatus.ANSWERED) || q.is(QuestionStatus.DISMISSED))) {
            v.add(q.ref() + " is " + q.status() + " and cannot be answered any more.");
            return v;
        }
        boolean hasYesNo = a.yesNo() != null;
        boolean hasChoice = !blank(a.choice());
        boolean hasText = !blank(a.text());
        if (a.dismissed()) {
            if (hasYesNo || hasChoice || hasText) {
                v.add(q.ref() + ": a dismissal takes no answer (only an optional note).");
            }
            return v;
        }
        QuestionForm form = form(q);
        switch (form) {
            case YES_NO -> {
                if (!hasYesNo) {
                    v.add(q.ref() + " is a yes/no question: give yesNo.");
                }
                if (hasChoice || hasText) {
                    v.add(q.ref() + " is a yes/no question: give yesNo only (and an optional note).");
                }
            }
            case CHOICE -> {
                if (hasYesNo) {
                    v.add(q.ref() + " is a choice question: yesNo does not apply.");
                }
                if (!hasChoice) {
                    v.add(q.ref() + " is a choice question: give choice (one of " + labels(q, json) + ").");
                } else if (Answer.OTHER.equalsIgnoreCase(a.choice().strip())) {
                    if (!q.allowOther()) {
                        v.add(q.ref() + " does not accept 'other'.");
                    } else if (!hasText) {
                        v.add(q.ref() + ": choice 'other' needs the answer in text.");
                    }
                } else if (!labels(q, json).contains(a.choice().strip())) {
                    v.add(q.ref() + ": '" + a.choice() + "' is not one of " + labels(q, json)
                          + (q.allowOther() ? " or 'other'" : "") + ".");
                } else if (hasText) {
                    v.add(q.ref() + ": text goes with choice 'other' only; use note for extra context.");
                }
            }
            case TEXT -> {
                if (!hasText) {
                    v.add(q.ref() + " is an open question: give text.");
                }
                if (hasYesNo || hasChoice) {
                    v.add(q.ref() + " is an open question: give text only (and an optional note).");
                }
            }
        }
        return v;
    }

    /** The answer as stored on the question ({@link #problems} must be empty). */
    public static ObjectNode toJson(Question q, Answer a, ObjectMapper json) {
        ObjectNode out = json.createObjectNode();
        if (a.dismissed()) {
            out.put("dismissed", true);
        } else {
            switch (form(q)) {
                case YES_NO -> out.put("yes_no", a.yesNo());
                case CHOICE -> {
                    boolean other = Answer.OTHER.equalsIgnoreCase(a.choice().strip());
                    out.put("choice", other ? Answer.OTHER : a.choice().strip());
                    if (other) {
                        out.put("text", a.text().strip());
                    }
                }
                case TEXT -> out.put("text", a.text().strip());
            }
        }
        if (!blank(a.note())) {
            out.put("note", a.note().strip());
        }
        return out;
    }

    /** The stored answer as one line for a human or the agent: {@code yes}, {@code price_quotes.id}, … */
    public static String describe(JsonNode answer) {
        if (answer == null || answer.isNull() || answer.isMissingNode()) {
            return "(no answer)";
        }
        String main;
        if (answer.path("dismissed").asBoolean(false)) {
            main = "dismissed (the human does not know)";
        } else if (answer.has("yes_no")) {
            main = answer.path("yes_no").asBoolean() ? "yes" : "no";
        } else if (answer.has("choice")) {
            main = Answer.OTHER.equals(answer.path("choice").asString())
                    ? "other: " + answer.path("text").asString() : answer.path("choice").asString();
        } else {
            main = answer.path("text").asString();
        }
        String note = answer.path("note").asString("");
        return note.isBlank() ? main : main + " (note: " + note + ")";
    }

    static QuestionForm form(Question q) {
        for (QuestionForm f : QuestionForm.values()) {
            if (f.key().equals(q.form())) {
                return f;
            }
        }
        throw new IllegalStateException(q.ref() + " has an unknown form " + q.form());
    }

    static List<String> labels(Question q, ObjectMapper json) {
        List<String> out = new ArrayList<>();
        if (q.options() != null) {
            json.readTree(q.options()).forEach(o -> out.add(o.path("label").asString()));
        }
        return out;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
