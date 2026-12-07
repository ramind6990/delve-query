package com.rmrx.delvequery.metadata.agent;

import static com.rmrx.delvequery.metadata.knowledge.FactStore.FACT;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.QuestionStatus;
import com.rmrx.delvequery.metadata.question.HumanStatements;
import com.rmrx.delvequery.metadata.question.QuestionStore;
import com.rmrx.delvequery.metadata.question.QuestionStore.Question;
import com.rmrx.delvequery.metadata.question.TableState;
import com.rmrx.delvequery.metadata.question.TableStates;
import com.rmrx.delvequery.persistence.Databases;
import org.springframework.stereotype.Component;

/**
 * Decides what a resolve run covers. Refuses a table that is not {@code ready} (a question still open, or nothing
 * answered) or has used its resolve rounds. Re-creates missing human statements first (after a rebuild).
 */
@Component
public class ResolveScopes {

    private static final String AGENT_FACT_COLUMNS = """
            SELECT DISTINCT f.column_name, f.status FROM %s f
            WHERE f.relation_id = :relationId AND f.stage = :agent AND f.status IN (:active, :pending)
            """.formatted(FACT);

    record FactColumn(String columnName, String status) {
    }

    private final TableStates states;
    private final QuestionStore questions;
    private final HumanStatements statements;
    private final Databases databases;

    public ResolveScopes(TableStates states, QuestionStore questions, HumanStatements statements,
                         Databases databases) {
        this.states = states;
        this.questions = questions;
        this.statements = statements;
        this.databases = databases;
    }

    /** @param columns the table's columns, in ordinal order */
    public ResolveScope build(String datasource, String schema, String relation, long relationId,
                              List<String> columns) {
        TableState state = states.of(datasource, schema, relation);
        String table = schema + "." + relation;
        if (state.status() == TableState.Status.EXHAUSTED) {
            throw new IllegalStateException(table + " used its " + state.maxResolveRounds()
                                             + " resolve rounds since its harvest run.");
        }
        if (state.status() != TableState.Status.READY) {
            throw new IllegalStateException(table + " is not ready for a resolve run (" + state.status().key()
                                             + ": " + state.open() + " open, " + state.inScope().size()
                                             + " answered and not used yet).");
        }
        List<Question> missing = state.inScope().stream().filter(q -> q.evidenceId() == null).toList();
        if (!missing.isEmpty()) {
            databases.app().inTransaction(() -> missing.forEach(statements::write));
        }
        List<Question> inScope = questions.byIds(datasource, state.inScope().stream().map(Question::id).toList())
                .stream().filter(q -> !q.is(QuestionStatus.STALE)).toList();
        if (inScope.isEmpty()) {
            throw new IllegalStateException(table + " has no answered question left to use.");
        }

        Map<String, Object> p = new HashMap<>(Vocabulary.PARAMS);
        p.put("relationId", relationId);
        List<FactColumn> facts = databases.app().query(AGENT_FACT_COLUMNS, p,
                (rs, n) -> new FactColumn(rs.getString(1), rs.getString(2)));
        boolean runLimit = inScope.stream().anyMatch(q -> q.is(Vocabulary.QuestionTopic.RUN_LIMIT));
        boolean whole = runLimit || facts.isEmpty();

        Set<String> wanted = new HashSet<>();
        inScope.forEach(q -> {
            if (q.columnName() != null) {
                wanted.add(q.columnName());
            }
        });
        facts.stream().filter(f -> f.columnName() != null && Vocabulary.FactStatus.PENDING.key().equals(f.status()))
                .forEach(f -> wanted.add(f.columnName()));
        List<String> scoped = whole ? columns : columns.stream().filter(wanted::contains).toList();
        boolean lastRound = state.resolveRounds() + 1 >= state.maxResolveRounds();
        return new ResolveScope(inScope, whole, scoped, lastRound);
    }
}
