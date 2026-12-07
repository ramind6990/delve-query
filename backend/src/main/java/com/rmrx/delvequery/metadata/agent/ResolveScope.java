package com.rmrx.delvequery.metadata.agent;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.QuestionTopic;
import com.rmrx.delvequery.metadata.question.QuestionStore.Question;

/**
 * What a resolve run works on, fixed when it starts.
 *
 * @param questions  the answered or dismissed questions it must use (plus resolved ones a fact is still pending on)
 * @param wholeTable a {@code run_limit} question is among them, or the agent has no facts on the table yet: the
 *                   packet and the output cover every column
 * @param columns    the columns the output covers: those the questions or pending facts are about, or all
 * @param lastRound  the last resolve round: no new questions
 */
public record ResolveScope(List<Question> questions, boolean wholeTable, List<String> columns, boolean lastRound) {

    public ResolveScope {
        questions = List.copyOf(questions);
        columns = List.copyOf(columns);
    }

    public Set<Long> questionIds() {
        Set<Long> out = new LinkedHashSet<>();
        questions.forEach(q -> out.add(q.id()));
        return out;
    }

    public boolean runLimit() {
        return questions.stream().anyMatch(q -> q.is(QuestionTopic.RUN_LIMIT));
    }

    /** The questions about one column ({@code column} null = the table). */
    public List<Question> about(String column) {
        return questions.stream().filter(q -> column == null ? q.columnName() == null
                : column.equals(q.columnName())).toList();
    }
}
