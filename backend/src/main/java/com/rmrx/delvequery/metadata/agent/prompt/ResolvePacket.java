package com.rmrx.delvequery.metadata.agent.prompt;

import static com.rmrx.delvequery.metadata.catalog.CatalogTables.COLUMN;
import static com.rmrx.delvequery.metadata.knowledge.FactStore.FACT;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.agent.ResolveScope;
import com.rmrx.delvequery.metadata.agent.RunInfo;
import com.rmrx.delvequery.metadata.agent.tool.CatalogLookup;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.FactField;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.QuestionStatus;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.QuestionTopic;
import com.rmrx.delvequery.metadata.packet.PacketBuilder;
import com.rmrx.delvequery.metadata.packet.PacketText;
import com.rmrx.delvequery.metadata.question.AnswerValidator;
import com.rmrx.delvequery.metadata.question.QuestionStore.Question;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The resolve run's packet: the harvest packet's table and relationships sections, the agent's earlier output
 * ({@code earlier} lines, with fact ids) and, after the table and after each column, the questions it asked with the
 * humans' answers ({@code asked} / {@code why} / {@code answer} lines). A scoped run gets full blocks of its columns
 * only and one summary line per other column; a whole-table run (after {@code run_limit}) gets every column.
 */
@Component
public class ResolvePacket {

    /** Longest {@code why} line (the question's context), in characters. */
    static final int MAX_WHY = 600;

    private static final String AGENT_FACTS = """
            SELECT f.id, f.column_name, f.field, CAST(f.value AS text) AS value, f.status, f.confidence
            FROM %s f
            LEFT JOIN %s c ON c.id = f.column_id
            WHERE f.relation_id = :relationId AND f.stage = :agent AND f.status IN (:active, :pending)
            ORDER BY c.ordinal_position NULLS FIRST, f.id
            """.formatted(FACT, COLUMN);

    record AgentFact(long id, String columnName, String field, String value, String status, double confidence) {
    }

    private final PacketBuilder packets;
    private final CatalogLookup catalog;
    private final Databases databases;
    private final ObjectMapper json;

    public ResolvePacket(PacketBuilder packets, CatalogLookup catalog, Databases databases, ObjectMapper json) {
        this.packets = packets;
        this.catalog = catalog;
        this.databases = databases;
        this.json = json;
    }

    public String text(RunInfo run) {
        ResolveScope scope = run.resolve();
        ObjectNode packet = packets.build(run.datasource(), run.schema(), run.relation());
        if (!scope.wholeTable()) {
            ArrayNode blocks = json.createArrayNode();
            for (String c : scope.columns()) {
                blocks.add(packets.column(run.datasource(), run.schema(), run.relation(), c));
            }
            packet.set("columns", blocks);
            ((ObjectNode) packet.path("header")).put("wide", false);
        }
        Map<String, List<AgentFact>> earlier = earlierFacts(run);
        CatalogLookup.Relation relation = catalog.require(run.datasource(), run.schema(), run.relation());

        return PacketText.render(packet, new PacketText.Extras() {
            @Override
            public List<String> table() {
                List<String> out = new ArrayList<>(earlierLines(earlier.get(null)));
                scope.about(null).forEach(q -> out.addAll(questionLines(q)));
                return out;
            }

            @Override
            public String columnsHeading() {
                return scope.wholeTable() ? "# COLUMNS"
                        : "# COLUMNS IN SCOPE (" + scope.columns().size() + " of " + run.columns().size()
                          + "; your output covers these)";
            }

            @Override
            public List<String> column(String name) {
                List<String> out = new ArrayList<>(earlierLines(earlier.get(name)));
                scope.about(name).forEach(q -> out.addAll(questionLines(q)));
                return out;
            }

            @Override
            public List<String> tail() {
                if (scope.wholeTable()) {
                    return List.of();
                }
                List<String> out = new ArrayList<>();
                out.add("# OTHER COLUMNS (settled earlier; not in your output)");
                for (String c : run.columns()) {
                    if (!scope.columns().contains(c)) {
                        out.add(otherColumn(c, relation.columns().get(c), earlier.get(c)));
                    }
                }
                return out;
            }
        });
    }

    private Map<String, List<AgentFact>> earlierFacts(RunInfo run) {
        Map<String, Object> p = new HashMap<>(Vocabulary.PARAMS);
        p.put("relationId", run.relationId());
        Map<String, List<AgentFact>> out = new LinkedHashMap<>();
        for (AgentFact f : databases.app().query(AGENT_FACTS, p, Rows.of(AgentFact.class))) {
            out.computeIfAbsent(f.columnName(), k -> new ArrayList<>()).add(f);
        }
        return out;
    }

    /** {@code earlier role: foreign_key (0.6) [f12]}; a pending field: {@code earlier role: pending on q14 [f12]}. */
    List<String> earlierLines(List<AgentFact> facts) {
        List<String> out = new ArrayList<>();
        if (facts == null) {
            return out;
        }
        for (AgentFact f : facts) {
            String value;
            if (Vocabulary.FactStatus.PENDING.key().equals(f.status())) {
                value = "pending on " + json.readTree(f.value()).path("question").asString();
            } else {
                value = plain(json.readTree(f.value()));
            }
            String confidence = f.confidence() < 1 ? " (" + round(f.confidence()) + ")" : "";
            out.add("earlier " + f.field().replace('_', ' ') + ": " + value + confidence + " [f" + f.id() + "]");
        }
        return out;
    }

    /**
     * {@code asked q14 (edge, choice): …}, its options and the agent's guess, {@code why: …} (what the agent had
     * checked), then {@code answer q14 [e901]: …}.
     */
    List<String> questionLines(Question q) {
        List<String> out = new ArrayList<>();
        StringBuilder asked = new StringBuilder("asked ").append(q.ref()).append(" (").append(q.topic()).append(", ")
                .append(q.form()).append("): ").append(oneLine(q.question()));
        if (q.options() != null) {
            List<String> options = new ArrayList<>();
            json.readTree(q.options()).forEach(o -> options.add(o.path("label").asString()));
            if (q.allowOther()) {
                options.add("other");
            }
            asked.append(" Options: ").append(String.join(" | ", options)).append('.');
        }
        if (q.guess() != null) {
            asked.append(" You guessed: ").append(oneLine(q.guess()))
                    .append(q.guessConfidence() == null ? "" : " (" + round(q.guessConfidence()) + ")").append('.');
        }
        out.add(asked.toString());
        if (q.context() != null && !q.context().isBlank()) {
            String why = oneLine(q.context());
            out.add("why: " + (why.length() > MAX_WHY ? why.substring(0, MAX_WHY) + " …" : why));
        }
        String answer = AnswerValidator.describe(q.answer() == null ? null : json.readTree(q.answer()));
        String by = q.answeredBy() == null ? "a human" : q.answeredBy();
        String ref = q.evidenceId() == null ? "" : " [e" + q.evidenceId() + "]";
        String done = q.is(QuestionStatus.RESOLVED) ? " (already used for an edge; settle the rest)" : "";
        String head = q.is(QuestionTopic.RUN_LIMIT) ? "answer " + q.ref() + " (notes for this whole run)"
                : "answer " + q.ref();
        out.add(head + ref + " by " + by + done + ": " + answer);
        return out;
    }

    /** {@code - name: type · role · description} from the agent's earlier facts. */
    private String otherColumn(String name, CatalogLookup.ColumnInfo info, List<AgentFact> facts) {
        List<String> parts = new ArrayList<>();
        parts.add(info == null ? "?" : info.type() + (info.array() ? "[]" : ""));
        String role = null;
        String description = null;
        List<String> ids = new ArrayList<>();
        if (facts != null) {
            for (AgentFact f : facts) {
                if (FactField.ROLE.key().equals(f.field())) {
                    role = plain(json.readTree(f.value()));
                    ids.add("f" + f.id());
                } else if (FactField.DESCRIPTION.key().equals(f.field())) {
                    description = plain(json.readTree(f.value()));
                    ids.add("f" + f.id());
                }
            }
        }
        if (role != null) {
            parts.add(role);
        }
        if (description != null) {
            parts.add(description);
        }
        return "- " + name + ": " + String.join(" · ", parts) + (ids.isEmpty() ? "" : " [" + String.join(", ", ids)
                                                                                       + "]");
    }

    private static String plain(JsonNode v) {
        return v.isString() ? oneLine(v.asString()) : v.toString();
    }

    private static String round(double d) {
        double r = Math.round(d * 100) / 100.0;
        return r == Math.rint(r) ? String.valueOf((long) r) : String.valueOf(r);
    }

    private static String oneLine(String s) {
        return s.strip().replaceAll("\\s+", " ");
    }
}
