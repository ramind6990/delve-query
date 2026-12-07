package com.rmrx.delvequery.metadata.question;

import static com.rmrx.delvequery.metadata.agent.store.AgentTables.RUN;
import static com.rmrx.delvequery.metadata.batch.BatchSql.CURRENT_GENERATION;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.FACT;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.rmrx.delvequery.metadata.agent.AgentProperties;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.QuestionStatus;
import com.rmrx.delvequery.metadata.question.QuestionStore.Question;
import com.rmrx.delvequery.metadata.question.TableState.Status;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;

/** Computes a table's {@link TableState}. Only agent runs of the current generation count. */
@Component
public class TableStates {

    private static final String LAST_RUN = """
            SELECT id, mode, status FROM %s
            WHERE datasource = :datasource AND schema_name = :schemaName AND relation_name = :relationName
              AND harvest_run_id IS NOT DISTINCT FROM %s
            ORDER BY id DESC LIMIT 1
            """.formatted(RUN, CURRENT_GENERATION);

    /** Resolve runs that count as a round, since the last harvest run of the table. */
    private static final String ROUNDS = """
            SELECT count(*) FROM %1$s r
            WHERE r.datasource = :datasource AND r.schema_name = :schemaName AND r.relation_name = :relationName
              AND r.mode = :resolve AND r.status IN (:done, :escalated)
              AND r.harvest_run_id IS NOT DISTINCT FROM %2$s
              AND r.id > coalesce((SELECT max(h.id) FROM %1$s h
                                   WHERE h.datasource = r.datasource AND h.schema_name = r.schema_name
                                     AND h.relation_name = r.relation_name AND h.mode = :harvest), 0)
            """.formatted(RUN, CURRENT_GENERATION);

    /** Question ids the table's pending agent facts wait on. */
    private static final String PENDING_ON = """
            SELECT DISTINCT CAST(substring(f.value ->> 'question' FROM 2) AS bigint)
            FROM %s f
            WHERE f.datasource = :datasource AND f.schema_name = :schemaName AND f.relation_name = :relationName
              AND f.stage = :agent AND f.status = :pending AND f.value ->> 'question' ~ '^q[0-9]+$'
            """.formatted(FACT);

    record LastRun(long id, String mode, String status) {
    }

    private final Databases databases;
    private final QuestionStore questions;
    private final AgentProperties props;

    public TableStates(Databases databases, QuestionStore questions, AgentProperties props) {
        this.databases = databases;
        this.questions = questions;
        this.props = props;
    }

    public TableState of(String datasource, String schema, String relation) {
        Map<String, Object> p = new HashMap<>(Vocabulary.PARAMS);
        p.put("datasource", datasource);
        p.put("schemaName", schema);
        p.put("relationName", relation);
        LastRun last = databases.app().query(LAST_RUN, p, Rows.of(LastRun.class)).stream().findFirst().orElse(null);
        int rounds = databases.app().query(ROUNDS, p, (rs, n) -> rs.getInt(1)).getFirst();
        Set<Long> pendingOn = new LinkedHashSet<>(databases.app().query(PENDING_ON, p, (rs, n) -> rs.getLong(1)));

        List<Question> all = questions.list(datasource, schema, relation, null);
        Map<String, Integer> counts = new LinkedHashMap<>();
        all.forEach(q -> counts.merge(q.status(), 1, Integer::sum));
        List<Question> inScope = all.stream()
                .filter(q -> q.is(QuestionStatus.ANSWERED) || q.is(QuestionStatus.DISMISSED)
                             || (q.is(QuestionStatus.RESOLVED) && pendingOn.contains(q.id())))
                .toList();
        int open = counts.getOrDefault(QuestionStatus.OPEN.key(), 0);

        Status status;
        if (last == null) {
            status = Status.NOT_RUN;
        } else if (Vocabulary.RunStatus.RUNNING.key().equals(last.status())) {
            status = Status.RUNNING;
        } else if (open > 0) {
            status = Status.WAITING;
        } else if (!inScope.isEmpty()) {
            status = rounds < props.resolveRounds() ? Status.READY : Status.EXHAUSTED;
        } else if (Vocabulary.RunStatus.FAILED.key().equals(last.status())) {
            status = Status.FAILED;
        } else {
            status = Status.DONE;
        }
        return new TableState(schema, relation, status, last == null ? null : last.id(),
                last == null ? null : last.mode(), last == null ? null : last.status(), open,
                counts.getOrDefault(QuestionStatus.ANSWERED.key(), 0),
                counts.getOrDefault(QuestionStatus.DISMISSED.key(), 0),
                counts.getOrDefault(QuestionStatus.RESOLVED.key(), 0), inScope, rounds, props.resolveRounds());
    }
}
