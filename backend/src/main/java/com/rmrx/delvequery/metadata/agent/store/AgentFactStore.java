package com.rmrx.delvequery.metadata.agent.store;

import static com.rmrx.delvequery.metadata.catalog.CatalogTables.COLUMN;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.EVIDENCE;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.FACT;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.rmrx.delvequery.metadata.agent.Citations;
import com.rmrx.delvequery.metadata.agent.RunInfo;
import com.rmrx.delvequery.metadata.agent.output.TableAgentOutput;
import com.rmrx.delvequery.metadata.agent.output.TableAgentOutput.ColumnItem;
import com.rmrx.delvequery.metadata.agent.output.TableAgentOutput.Pending;
import com.rmrx.delvequery.metadata.agent.output.TableAgentOutput.TableItem;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.FactField;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.FactStatus;
import com.rmrx.delvequery.metadata.question.QuestionStore;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Db;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Writes a validated output as facts, in one transaction. The table's earlier agent facts and judgments are replaced
 * (the agent overwrites only its own; a scoped resolve run only those of the items in its output); {@code inclusion} evidence stays, since edges cite it. Per item: one
 * {@code llm_judgment} evidence (the item and its rationale), then one fact per field citing that judgment plus the
 * evidence behind the ids the agent cited. A pending field becomes a {@code pending} fact holding the question id.
 * Table fields whose null means "none" (soft delete, history, tenant key) are stored as JSON null.
 */
@Component
public class AgentFactStore {

    /** Agent facts never claim more than this: they rank as LLM judgments. */
    static final double MAX_CONFIDENCE = 0.9;

    /** Table fields stored even when null: null is the answer "none". */
    private static final Set<String> NONE_MEANS_ABSENT = Set.of("soft_delete", "history_pattern", "tenant_key");

    /** {@code :all} true = every item of the table, else the table item and the columns in {@code :columns}. */
    private static final String DELETE_FACTS = """
            DELETE FROM %s WHERE relation_id = :relationId AND stage = :agent
              AND (:all OR column_name IS NULL OR column_name = ANY (:columns))
            """.formatted(FACT);

    private static final String DELETE_JUDGMENTS = """
            DELETE FROM %s WHERE relation_id = :relationId AND stage = :agent AND type = :llm_judgment
              AND (:all OR column_name IS NULL OR column_name = ANY (:columns))
            """.formatted(EVIDENCE);

    private static final String INSERT_JUDGMENT = "INSERT INTO " + EVIDENCE + """
             (relation_id, column_id, datasource, schema_name, relation_name, column_name, stage, type, source, result)
            VALUES (:relationId,
                    (SELECT id FROM %s WHERE relation_id = :relationId AND column_name = CAST(:columnName AS text)),
                    :datasource, :schemaName, :relationName, :columnName, :agent, :llm_judgment, :llm,
                    CAST(:result AS jsonb))
            RETURNING id
            """.formatted(COLUMN);

    private static final String INSERT_FACT = "INSERT INTO " + FACT + """
             (relation_id, column_id, datasource, schema_name, relation_name, column_name,
              stage, field, value, confidence, status, evidence_ids)
            VALUES (:relationId,
                    (SELECT id FROM %s WHERE relation_id = :relationId AND column_name = CAST(:columnName AS text)),
                    :datasource, :schemaName, :relationName, :columnName, :agent, :field, CAST(:value AS jsonb),
                    :confidence, :status, :evidenceIds)
            """.formatted(COLUMN);

    private final Databases databases;
    private final Citations citations;
    private final ObjectMapper json;
    private final QuestionStore questions;

    public AgentFactStore(Databases databases, Citations citations, ObjectMapper json, QuestionStore questions) {
        this.questions = questions;
        this.databases = databases;
        this.citations = citations;
        this.json = json;
    }

    /** What a persisted output changed. */
    public record Persisted(int facts, List<Long> resolved) {
    }

    /**
     * Writes the output. A scoped resolve run replaces only the table item and the columns in its output; a resolve
     * run then marks its answered questions {@code resolved}, in the same transaction.
     */
    public Persisted persist(RunInfo run, TableAgentOutput output) {
        Db app = databases.app();
        int[] count = {0};
        List<Long> resolved = new ArrayList<>();
        app.inTransaction(() -> {
            Map<String, Object> p = base(run, null);
            p.put("all", !run.scoped());
            p.put("columns", output.columns().stream().map(ColumnItem::name).toArray(String[]::new));
            app.update(DELETE_FACTS, p);
            app.update(DELETE_JUDGMENTS, p);
            count[0] += item(app, run, null, tableFields(output.table()), output.table().pending(),
                    output.table().confidence(), output.table().evidenceIds(), output.table().rationale(),
                    json.valueToTree(output.table()));
            for (ColumnItem c : output.columns()) {
                count[0] += item(app, run, c.name(), columnFields(c), c.pending(), c.confidence(), c.evidenceIds(),
                        c.rationale(), json.valueToTree(c));
            }
            if (run.resolve() != null) {
                List<Long> ids = run.resolve().questions().stream().map(QuestionStore.Question::id).toList();
                questions.markResolved(ids, run.runId());
                resolved.addAll(ids);
            }
        });
        return new Persisted(count[0], resolved);
    }

    private int item(Db app, RunInfo run, String column, Map<String, Object> fields, List<Pending> pending,
                     double confidence, List<String> cited, String rationale, JsonNode item) {
        ObjectNode judgment = json.createObjectNode();
        judgment.put("run_id", run.runId());
        judgment.put("rationale", rationale);
        judgment.set("item", item);
        Map<String, Object> p = base(run, column);
        p.put("result", judgment.toString());
        long judgmentId = app.query(INSERT_JUDGMENT, p, (rs, n) -> rs.getLong(1)).getFirst();

        Set<Long> evidence = new LinkedHashSet<>();
        evidence.add(judgmentId);
        evidence.addAll(citations.resolve(run.datasource(), cited == null ? List.of() : cited).evidenceIds());
        Long[] evidenceIds = evidence.toArray(Long[]::new);

        Map<String, String> pendingByField = new HashMap<>();
        if (pending != null) {
            pending.forEach(x -> pendingByField.put(factField(x.field()), Citations.normalize(x.questionId())));
        }
        int written = 0;
        for (Map.Entry<String, Object> f : fields.entrySet()) {
            String field = f.getKey();
            Object value = f.getValue();
            String status = FactStatus.ACTIVE.key();
            JsonNode stored;
            if (pendingByField.containsKey(field)) {
                status = FactStatus.PENDING.key();
                stored = json.createObjectNode().put("question", pendingByField.get(field));
            } else if (value == null && !(column == null && NONE_MEANS_ABSENT.contains(field))) {
                continue;
            } else if (value instanceof List<?> list && list.isEmpty()) {
                continue;
            } else {
                stored = json.valueToTree(value);
            }
            Map<String, Object> fp = base(run, column);
            fp.put("field", field);
            fp.put("value", stored.toString());
            fp.put("confidence", Math.max(0, Math.min(MAX_CONFIDENCE, confidence)));
            fp.put("status", status);
            fp.put("evidenceIds", evidenceIds);
            app.update(INSERT_FACT, fp);
            written++;
        }
        return written;
    }

    /** Output field name → fact field key, in output order. */
    static Map<String, Object> tableFields(TableItem t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(FactField.TABLE_TYPE.key(), t.tableType());
        m.put(FactField.GRAIN.key(), t.grain());
        m.put(FactField.DESCRIPTION.key(), t.description());
        m.put(FactField.SYNONYMS.key(), t.synonyms());
        m.put("soft_delete", t.softDelete());
        m.put("history", t.history());
        m.put(FactField.TENANT_KEY.key(), t.tenantKey());
        m.put(FactField.KEY_COLUMNS.key(), t.keyColumns());
        return renameToFacts(m);
    }

    static Map<String, Object> columnFields(ColumnItem c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(FactField.ROLE.key(), c.role());
        m.put(FactField.TIMESTAMP_ROLE.key(), c.timestampRole());
        m.put(FactField.DESCRIPTION.key(), c.description());
        m.put(FactField.SYNONYMS.key(), c.synonyms());
        m.put(FactField.VALUE_ALIASES.key(), c.valueAliases());
        return m;
    }

    /** Output fields named differently from their fact field: {@code history}. */
    private static Map<String, Object> renameToFacts(Map<String, Object> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        m.forEach((k, v) -> out.put(factField(k), v));
        return out;
    }

    /** The fact field an output field is stored under. */
    static String factField(String outputField) {
        return switch (outputField) {
            case "history" -> FactField.HISTORY_PATTERN.key();
            default -> outputField;
        };
    }

    private static Map<String, Object> base(RunInfo run, String column) {
        Map<String, Object> p = new HashMap<>(Vocabulary.PARAMS);
        p.put("relationId", run.relationId());
        p.put("datasource", run.datasource());
        p.put("schemaName", run.schema());
        p.put("relationName", run.relation());
        p.put("columnName", column);
        return p;
    }
}
