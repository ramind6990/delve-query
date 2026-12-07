package com.rmrx.delvequery.metadata.question;

import static com.rmrx.delvequery.metadata.question.QuestionTables.QUESTION;

import java.util.Collection;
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
 * Lifecycle: {@code open -> answered | dismissed -> resolved}; {@code stale} when the subject is gone.
 */
@Component
public class QuestionStore {

    private static final String COLUMNS = """
            id, datasource, schema_name, relation_name, column_name, topic, form, question, context,
            CAST(options AS text) AS options, allow_other, guess, CAST(guess_confidence AS double precision) AS guess_confidence,
            evidence_ids, status, CAST(answer AS text) AS answer, answered_by, CAST(answered_at AS text) AS answered_at,
            evidence_id, raised_by, resolved_by""";

    private static final String FIND_OPEN = """
            SELECT id, column_name, topic FROM %s
            WHERE datasource = :datasource AND schema_name = :schemaName AND relation_name = :relationName
              AND column_name IS NOT DISTINCT FROM CAST(:columnName AS text) AND topic = :topic AND status = :open
            ORDER BY id LIMIT 1
            """.formatted(QUESTION);

    /** The latest question a human settled on the same subject and topic (answered, dismissed or resolved). */
    private static final String FIND_SETTLED = """
            SELECT id, status, CAST(answer AS text) AS answer FROM %s
            WHERE datasource = :datasource AND schema_name = :schemaName AND relation_name = :relationName
              AND column_name IS NOT DISTINCT FROM CAST(:columnName AS text) AND topic = :topic
              AND status IN (:answered, :dismissed, :resolved)
            ORDER BY id DESC LIMIT 1
            """.formatted(QUESTION);

    private static final String OPEN_OF_TABLE = """
            SELECT id, column_name, topic FROM %s
            WHERE datasource = :datasource AND schema_name = :schemaName AND relation_name = :relationName
              AND status = :open
            ORDER BY id
            """.formatted(QUESTION);

    private static final String BY_IDS = """
            SELECT %s FROM %s WHERE datasource = :datasource AND id = ANY (:ids) ORDER BY id
            """.formatted(COLUMNS, QUESTION);

    private static final String LIST = """
            SELECT %s FROM %s
            WHERE datasource = :datasource
              AND (CAST(:schemaName AS text) IS NULL OR schema_name = :schemaName)
              AND (CAST(:relationName AS text) IS NULL OR relation_name = :relationName)
              AND (CAST(:status AS text) IS NULL OR status = :status)
            ORDER BY schema_name, relation_name, id
            """.formatted(COLUMNS, QUESTION);

    /** Answered, dismissed or resolved questions of a datasource whose human statement is missing. */
    private static final String WITHOUT_EVIDENCE = """
            SELECT %s FROM %s
            WHERE datasource = :datasource AND status IN (:answered, :dismissed, :resolved) AND evidence_id IS NULL
            ORDER BY id
            """.formatted(COLUMNS, QUESTION);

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

    private static final String SAVE_ANSWER = "UPDATE " + QUESTION + """
             SET status = :status, answer = CAST(:answer AS jsonb), answered_by = :answeredBy, answered_at = now(),
                 updated_at = now()
            WHERE id = :id
            """;

    private static final String SET_EVIDENCE = "UPDATE " + QUESTION + """
             SET evidence_id = :evidenceId, updated_at = now() WHERE id = :id
            """;

    private static final String SET_STALE = "UPDATE " + QUESTION + """
             SET status = :stale, evidence_id = NULL, updated_at = now() WHERE id = :id
            """;

    /** Every question of a datasource not stale yet; the answer stays on the row. */
    private static final String STALE_ALL = "UPDATE " + QUESTION + """
             SET status = :stale, evidence_id = NULL, updated_at = now()
            WHERE datasource = :datasource AND status <> :stale
            """;

    /** Only answered or dismissed questions become resolved; a resolved one keeps its first resolving run. */
    private static final String RESOLVE = "UPDATE " + QUESTION + """
             SET status = :resolved, resolved_by = :runId, resolved_at = now(), updated_at = now()
            WHERE id = ANY (:ids) AND status IN (:answered, :dismissed)
            """;

    private final Databases databases;

    public QuestionStore(Databases databases) {
        this.databases = databases;
    }

    /** An open question: its id, subject column (null = the table) and topic. */
    public record OpenQuestion(long id, String columnName, String topic) {
    }

    /**
     * A question as stored. {@code options} and {@code answer} are JSON text; {@code evidenceId} is its
     * {@code human_statement} evidence (null while open, or after a rebuild until re-created).
     */
    public record Question(long id, String datasource, String schemaName, String relationName, String columnName,
                           String topic, String form, String question, String context, String options,
                           boolean allowOther, String guess, Double guessConfidence, String[] evidenceIds,
                           String status, String answer, String answeredBy, String answeredAt, Long evidenceId,
                           Long raisedBy, Long resolvedBy) {

        public String ref() {
            return "q" + id;
        }

        public String subject() {
            return columnName == null ? "the table" : "column " + columnName;
        }

        public boolean is(QuestionStatus s) {
            return s.key().equals(status);
        }

        public boolean is(QuestionTopic t) {
            return t.key().equals(topic);
        }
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

    /** A question a human already settled: {@code answered} (with its answer JSON), {@code dismissed} or resolved. */
    public record SettledQuestion(long id, String status, String answer) {
    }

    public Optional<SettledQuestion> findSettled(RunInfo run, String column, QuestionTopic topic) {
        Map<String, Object> p = subject(run, column);
        p.put("topic", topic.key());
        statuses(p);
        return databases.app().query(FIND_SETTLED, p, Rows.of(SettledQuestion.class)).stream().findFirst();
    }

    /** Every open question of the run's table. */
    public List<OpenQuestion> openOfTable(RunInfo run) {
        return databases.app().query(OPEN_OF_TABLE, subject(run, null), Rows.of(OpenQuestion.class));
    }

    public List<Question> byIds(String datasource, Collection<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return databases.app().query(BY_IDS, Map.of("datasource", datasource, "ids", ids.toArray(Long[]::new)),
                Rows.of(Question.class));
    }

    /** Questions of a datasource; null filters match everything. */
    public List<Question> list(String datasource, String schema, String relation, QuestionStatus status) {
        Map<String, Object> p = new HashMap<>();
        p.put("datasource", datasource);
        p.put("schemaName", schema);
        p.put("relationName", relation);
        p.put("status", status == null ? null : status.key());
        return databases.app().query(LIST, p, Rows.of(Question.class));
    }

    public List<Question> withoutEvidence(String datasource) {
        Map<String, Object> p = new HashMap<>();
        p.put("datasource", datasource);
        statuses(p);
        return databases.app().query(WITHOUT_EVIDENCE, p, Rows.of(Question.class));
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

    /** Stores a human's answer ({@code answered}) or dismissal ({@code dismissed}). */
    public void saveAnswer(long id, QuestionStatus status, String answerJson, String answeredBy) {
        Map<String, Object> p = new HashMap<>();
        p.put("id", id);
        p.put("status", status.key());
        p.put("answer", answerJson);
        p.put("answeredBy", answeredBy);
        databases.app().update(SAVE_ANSWER, p);
    }

    public void setEvidence(long id, Long evidenceId) {
        Map<String, Object> p = new HashMap<>();
        p.put("id", id);
        p.put("evidenceId", evidenceId);
        databases.app().update(SET_EVIDENCE, p);
    }

    public void markStale(long id) {
        databases.app().update(SET_STALE, Map.of("id", id, "stale", QuestionStatus.STALE.key()));
    }

    /**
     * A metadata re-harvest wipes what the agent wrote: every question of the datasource becomes {@code stale}
     * (answers kept on the rows). Returns how many changed.
     */
    public int markAllStale(String datasource) {
        return databases.app().update(STALE_ALL, Map.of("datasource", datasource,
                "stale", QuestionStatus.STALE.key()));
    }

    /** Marks answered or dismissed questions {@code resolved} by a run; returns how many changed. */
    public int markResolved(Collection<Long> ids, long runId) {
        if (ids.isEmpty()) {
            return 0;
        }
        Map<String, Object> p = new HashMap<>();
        p.put("ids", ids.toArray(Long[]::new));
        p.put("runId", runId);
        statuses(p);
        return databases.app().update(RESOLVE, p);
    }

    private static void statuses(Map<String, Object> p) {
        p.put("answered", QuestionStatus.ANSWERED.key());
        p.put("dismissed", QuestionStatus.DISMISSED.key());
        p.put("resolved", QuestionStatus.RESOLVED.key());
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
