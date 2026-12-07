package com.rmrx.delvequery.metadata.agent.store;

import static com.rmrx.delvequery.metadata.agent.store.AgentTables.QUESTION;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.rmrx.delvequery.metadata.agent.RunInfo;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.QuestionForm;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.QuestionStatus;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.QuestionTopic;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;

/**
 * Escalated questions: keyed by names (no foreign key to the catalog), so they survive a rebuild.
 * Dedupe rule: an open question on the same subject (table or column) and topic is reused, not repeated.
 */
@Component
public class QuestionStore {

    private static final String FIND_OPEN = """
            SELECT id, column_name, topic FROM %s
            WHERE datasource = :datasource AND schema_name = :schemaName AND relation_name = :relationName
              AND column_name IS NOT DISTINCT FROM CAST(:columnName AS text) AND topic = :topic AND status = :open
            ORDER BY id LIMIT 1
            """.formatted(QUESTION);

    /** The latest answered or dismissed question on the same subject and topic. */
    private static final String FIND_SETTLED = """
            SELECT id, status, CAST(answer AS text) AS answer FROM %s
            WHERE datasource = :datasource AND schema_name = :schemaName AND relation_name = :relationName
              AND column_name IS NOT DISTINCT FROM CAST(:columnName AS text) AND topic = :topic
              AND status IN (:answered, :dismissed)
            ORDER BY id DESC LIMIT 1
            """.formatted(QUESTION);

    private static final String OPEN_OF_TABLE = """
            SELECT id, column_name, topic FROM %s
            WHERE datasource = :datasource AND schema_name = :schemaName AND relation_name = :relationName
              AND status = :open
            ORDER BY id
            """.formatted(QUESTION);

    private static final String INSERT = "INSERT INTO " + QUESTION + """
             (datasource, schema_name, relation_name, column_name, topic, form, question, context, options,
              allow_other, guess, guess_confidence, evidence_ids, status, raised_by)
            VALUES (:datasource, :schemaName, :relationName, :columnName, :topic, :form, :question, :context,
                    CAST(:options AS jsonb), :allowOther, :guess, :guessConfidence, :evidenceIds, :open, :runId)
            RETURNING id
            """;

    private static final String UPDATE_RUN_LIMIT = "UPDATE " + QUESTION + """
             SET question = :question, context = :context, guess = :guess, guess_confidence = :guessConfidence,
                 evidence_ids = :evidenceIds, raised_by = :runId, updated_at = now()
            WHERE id = :id
            """;

    private final Databases databases;

    public QuestionStore(Databases databases) {
        this.databases = databases;
    }

    /** An open question: its id, subject column (null = table) and topic. */
    public record OpenQuestion(long id, String columnName, String topic) {
    }

    /**
     * A question as asked.
     *
     * @param column  null = the table
     * @param options JSON array of {@code {label, implies}} for {@code choice}, else null
     */
    public record Ask(String column, QuestionTopic topic, QuestionForm form, String question, String context,
                      String options, String guess, Double guessConfidence, List<String> evidenceIds) {
    }

    public Optional<OpenQuestion> findOpen(RunInfo run, String column, QuestionTopic topic) {
        Map<String, Object> p = subject(run, column);
        p.put("topic", topic.key());
        return databases.app().query(FIND_OPEN, p, Rows.of(OpenQuestion.class)).stream().findFirst();
    }

    /** A question a human already settled: {@code answered} (with its answer JSON) or {@code dismissed}. */
    public record SettledQuestion(long id, String status, String answer) {
    }

    public Optional<SettledQuestion> findSettled(RunInfo run, String column, QuestionTopic topic) {
        Map<String, Object> p = subject(run, column);
        p.put("topic", topic.key());
        p.put("answered", QuestionStatus.ANSWERED.key());
        p.put("dismissed", QuestionStatus.DISMISSED.key());
        return databases.app().query(FIND_SETTLED, p, Rows.of(SettledQuestion.class)).stream().findFirst();
    }

    /** Every open question of the run's table. */
    public List<OpenQuestion> openOfTable(RunInfo run) {
        return databases.app().query(OPEN_OF_TABLE, subject(run, null), Rows.of(OpenQuestion.class));
    }

    public long insert(RunInfo run, Ask ask) {
        Map<String, Object> p = subject(run, ask.column());
        p.put("topic", ask.topic().key());
        p.put("form", ask.form().key());
        p.put("question", ask.question());
        p.put("context", ask.context());
        p.put("options", ask.options());
        p.put("allowOther", ask.form() == QuestionForm.CHOICE);
        p.put("guess", ask.guess());
        p.put("guessConfidence", ask.guessConfidence());
        p.put("evidenceIds", ask.evidenceIds().toArray(String[]::new));
        p.put("runId", run.runId());
        return databases.app().query(INSERT, p, (rs, n) -> rs.getLong(1)).getFirst();
    }

    /**
     * The table's {@code run_limit} question: an open one is updated with this run's summary, else a new one is
     * created. Exempt from the per-run question limit.
     */
    public long upsertRunLimit(RunInfo run, String question, String context, String guess, Double guessConfidence,
                               List<String> evidenceIds) {
        Optional<OpenQuestion> open = findOpen(run, null, QuestionTopic.RUN_LIMIT);
        if (open.isEmpty()) {
            return insert(run, new Ask(null, QuestionTopic.RUN_LIMIT, QuestionForm.TEXT, question, context, null,
                    guess, guessConfidence, evidenceIds));
        }
        Map<String, Object> p = new HashMap<>();
        p.put("id", open.get().id());
        p.put("question", question);
        p.put("context", context);
        p.put("guess", guess);
        p.put("guessConfidence", guessConfidence);
        p.put("evidenceIds", evidenceIds.toArray(String[]::new));
        p.put("runId", run.runId());
        databases.app().update(UPDATE_RUN_LIMIT, p);
        return open.get().id();
    }

    private static Map<String, Object> subject(RunInfo run, String column) {
        Map<String, Object> p = new HashMap<>();
        p.put("datasource", run.datasource());
        p.put("schemaName", run.schema());
        p.put("relationName", run.relation());
        p.put("columnName", column);
        p.put("open", QuestionStatus.OPEN.key());
        return p;
    }
}
