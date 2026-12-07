package com.rmrx.delvequery.metadata.question;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.QuestionStatus;
import com.rmrx.delvequery.metadata.question.QuestionStore.Question;
import com.rmrx.delvequery.persistence.Databases;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Humans answer escalated questions here, one or many at once (all or none). Each answer is checked against the
 * question's form, stored on the question ({@code answered}, or {@code dismissed} for "I don't know") and written as a
 * {@code human_statement} evidence on its subject. An answer can be changed until a resolve run used it.
 */
@Service
public class QuestionService {

    /** Answers that were refused: problems by question id; nothing was stored. */
    public static class AnswersRejected extends RuntimeException {
        private final Map<Long, List<String>> problems;

        public AnswersRejected(Map<Long, List<String>> problems) {
            super("Answers refused: " + problems);
            this.problems = problems;
        }

        public Map<Long, List<String>> problems() {
            return problems;
        }
    }

    /**
     * One stored answer: the question, its new status, its human statement ({@code e…}, null if stale) and its table.
     */
    public record Answered(String question, String status, String evidence, String schemaName, String relationName) {
    }

    private final Databases databases;
    private final QuestionStore questions;
    private final HumanStatements statements;
    private final TableStates states;
    private final ObjectMapper json;

    public QuestionService(Databases databases, QuestionStore questions, HumanStatements statements,
                           TableStates states, ObjectMapper json) {
        this.databases = databases;
        this.questions = questions;
        this.statements = statements;
        this.states = states;
        this.json = json;
    }

    public List<Question> list(String schema, String relation, QuestionStatus status) {
        return questions.list(databases.activeName(), schema, relation, status);
    }

    public TableState state(String schema, String relation) {
        return states.of(databases.activeName(), schema, relation);
    }

    /** Validates every answer, then stores them all in one transaction. */
    public List<Answered> answer(List<Answer> answers, String answeredBy) {
        String datasource = databases.activeName();
        String by = answeredBy == null || answeredBy.isBlank() ? "user" : answeredBy.strip();
        Map<Long, Question> found = questions.byIds(datasource, answers.stream().map(Answer::questionId).toList())
                .stream().collect(Collectors.toMap(Question::id, Function.identity()));
        Map<Long, List<String>> problems = new LinkedHashMap<>();
        Map<Long, Integer> seen = new LinkedHashMap<>();
        for (Answer a : answers) {
            List<String> v = new ArrayList<>();
            if (seen.merge(a.questionId(), 1, Integer::sum) > 1) {
                v.add("q" + a.questionId() + " is answered more than once.");
            }
            Question q = found.get(a.questionId());
            if (q == null) {
                v.add("No question q" + a.questionId() + " on datasource " + datasource + ".");
            } else {
                v.addAll(AnswerValidator.problems(q, a, json));
            }
            if (!v.isEmpty()) {
                problems.computeIfAbsent(a.questionId(), k -> new ArrayList<>()).addAll(v);
            }
        }
        if (answers.isEmpty()) {
            problems.put(0L, List.of("No answers given."));
        }
        if (!problems.isEmpty()) {
            throw new AnswersRejected(problems);
        }

        List<Answered> out = new ArrayList<>();
        databases.app().inTransaction(() -> {
            for (Answer a : answers) {
                Question q = found.get(a.questionId());
                QuestionStatus status = a.dismissed() ? QuestionStatus.DISMISSED : QuestionStatus.ANSWERED;
                questions.saveAnswer(q.id(), status, AnswerValidator.toJson(q, a, json).toString(), by);
                Question saved = questions.byIds(datasource, List.of(q.id())).getFirst();
                Long evidence = statements.write(saved);
                out.add(new Answered(q.ref(), evidence == null ? QuestionStatus.STALE.key() : status.key(),
                        evidence == null ? null : "e" + evidence, q.schemaName(), q.relationName()));
            }
        });
        return out;
    }
}
