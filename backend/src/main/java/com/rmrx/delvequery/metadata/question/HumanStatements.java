package com.rmrx.delvequery.metadata.question;

import static com.rmrx.delvequery.metadata.catalog.CatalogTables.COLUMN;
import static com.rmrx.delvequery.metadata.catalog.CatalogTables.RELATION;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.EVIDENCE;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.metadata.question.QuestionStore.Question;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Writes the {@code human_statement} evidence of an answered (or dismissed) question on its subject, and keeps its
 * id on the question. Idempotent and derived from the question alone, so the same call re-creates the evidence after
 * a full rebuild deleted it ({@link #rematerialize}); a question whose subject is gone becomes {@code stale}.
 */
@Component
public class HumanStatements {

    private static final String SUBJECT = """
            SELECT r.id AS relation_id, c.id AS column_id
            FROM %s r
            LEFT JOIN %s c ON c.relation_id = r.id AND c.column_name = CAST(:columnName AS text)
            WHERE r.datasource = :datasource AND r.schema_name = :schemaName AND r.relation_name = :relationName
            """.formatted(RELATION, COLUMN);

    private static final String INSERT = "INSERT INTO " + EVIDENCE + """
             (relation_id, column_id, datasource, schema_name, relation_name, column_name, stage, type, source, result)
            VALUES (:relationId, :columnId, :datasource, :schemaName, :relationName, :columnName, :human,
                    :human_statement, :human_statement, CAST(:result AS jsonb))
            RETURNING id
            """;

    private static final String DELETE = "DELETE FROM " + EVIDENCE + " WHERE id = :id AND type = :human_statement";

    private final Databases databases;
    private final QuestionStore questions;
    private final ObjectMapper json;

    public HumanStatements(Databases databases, QuestionStore questions, ObjectMapper json) {
        this.databases = databases;
        this.questions = questions;
        this.json = json;
    }

    record Subject(Long relationId, Long columnId) {
    }

    /**
     * (Re)writes the question's human statement and returns its evidence id; null when the subject no longer exists
     * (the question is then marked {@code stale}). Call inside the caller's transaction.
     */
    public Long write(Question q) {
        Map<String, Object> p = new HashMap<>(Vocabulary.PARAMS);
        p.put("datasource", q.datasource());
        p.put("schemaName", q.schemaName());
        p.put("relationName", q.relationName());
        p.put("columnName", q.columnName());
        if (q.evidenceId() != null) {
            databases.app().update(DELETE, Map.of("id", q.evidenceId(), "human_statement",
                    Vocabulary.EvidenceType.HUMAN_STATEMENT.key()));
        }
        List<Subject> found = databases.app().query(SUBJECT, p, Rows.of(Subject.class));
        if (found.isEmpty() || (q.columnName() != null && found.getFirst().columnId() == null)) {
            questions.markStale(q.id());
            return null;
        }
        p.put("relationId", found.getFirst().relationId());
        p.put("columnId", found.getFirst().columnId());
        p.put("result", result(q).toString());
        long id = databases.app().query(INSERT, p, (rs, n) -> rs.getLong(1)).getFirst();
        questions.setEvidence(q.id(), id);
        return id;
    }

    /** Re-creates the missing human statements of a datasource (after a rebuild); returns how many were written. */
    public int rematerialize(String datasource) {
        int[] written = {0};
        databases.app().inTransaction(() -> questions.withoutEvidence(datasource).forEach(q -> {
            if (write(q) != null) {
                written[0]++;
            }
        }));
        return written[0];
    }

    /** What the evidence holds: the question as asked and the human's answer. */
    ObjectNode result(Question q) {
        ObjectNode r = json.createObjectNode();
        r.put("question_id", q.ref());
        r.put("topic", q.topic());
        r.put("form", q.form());
        r.put("question", q.question());
        if (q.options() != null) {
            r.set("options", json.readTree(q.options()));
        }
        r.put("guess", q.guess());
        if (q.guessConfidence() != null) {
            r.put("guess_confidence", q.guessConfidence());
        }
        r.set("answer", q.answer() == null ? json.nullNode() : json.readTree(q.answer()));
        r.put("answered_by", q.answeredBy());
        r.put("answered_at", q.answeredAt());
        return r;
    }
}
