package com.rmrx.delvequery.metadata.agent.output;

import static com.rmrx.delvequery.metadata.edges.EdgeStoreQueries.EDGE;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.rmrx.delvequery.metadata.agent.Citations;
import com.rmrx.delvequery.metadata.agent.RunInfo;
import com.rmrx.delvequery.metadata.agent.output.TableAgentOutput.ColumnItem;
import com.rmrx.delvequery.metadata.agent.output.TableAgentOutput.Pending;
import com.rmrx.delvequery.metadata.agent.output.TableAgentOutput.TableItem;
import com.rmrx.delvequery.metadata.question.QuestionStore;
import com.rmrx.delvequery.metadata.agent.tool.ToolResult.RaisedQuestion;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.ColumnRole;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.EdgeKind;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.EdgeStatus;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Keyed;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.QuestionStatus;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.TableType;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.TimestampRole;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;

/**
 * Checks the agent's final output before anything is stored. Every problem becomes one line the agent can act on;
 * the list goes back to it as feedback while validation retries remain.
 */
@Component
public class OutputValidator {

    private static final String EDGES = """
            SELECT g.id, g.stage, g.kind, g.status, g.child_columns
            FROM %s g WHERE g.child_relation_id = :relationId
            """.formatted(EDGE);

    private final Databases databases;
    private final Citations citations;
    private final QuestionStore questions;

    public OutputValidator(Databases databases, Citations citations, QuestionStore questions) {
        this.databases = databases;
        this.citations = citations;
        this.questions = questions;
    }

    /** An edge from the run's table. */
    public record EdgeRow(long id, String stage, String kind, String status, String[] childColumns) {

        boolean on(String column) {
            return List.of(childColumns).contains(column);
        }

        boolean live() {
            return !EdgeStatus.REJECTED.key().equals(status);
        }
    }

    public List<String> validate(RunInfo run, TableAgentOutput out, Collection<RaisedQuestion> raised) {
        return validate(run, out, raised, List.of());
    }

    /**
     * @param raised   questions raised (or found open) through {@code escalate_to_human} during this run
     * @param resolved questions this (resolve) run already settled through an edge
     */
    public List<String> validate(RunInfo run, TableAgentOutput out, Collection<RaisedQuestion> raised,
                                 Collection<Long> resolved) {
        List<String> v = new ArrayList<>();
        if (out == null || out.table() == null) {
            v.add("The output has no table item.");
            return v;
        }
        List<EdgeRow> edges = databases.app().query(EDGES, Map.of("relationId", run.relationId()),
                Rows.of(EdgeRow.class));

        // questions this item may cite: raised this run, or open on this table from an earlier run
        Map<Long, RaisedQuestion> known = new HashMap<>();
        raised.forEach(q -> known.put(q.id(), q));
        for (QuestionStore.OpenQuestion q : questions.openOfTable(run)) {
            known.putIfAbsent(q.id(), new RaisedQuestion(q.id(), q.columnName(), q.topic()));
        }
        Set<Long> pendingSeen = new HashSet<>();

        Map<Long, QuestionStore.Question> answered = new HashMap<>();
        if (run.resolve() != null) {
            run.resolve().questions().forEach(q -> answered.put(q.id(), q));
        }

        table(v, run, out.table(), known, answered, pendingSeen);

        List<ColumnItem> columns = out.columns() == null ? List.of() : out.columns();
        Set<String> seen = new HashSet<>();
        for (ColumnItem c : columns) {
            if (c.name() == null || !run.columns().contains(c.name())) {
                v.add("Column '" + c.name() + "' is not a column of " + run.qualified() + ".");
                continue;
            }
            if (!run.outputColumns().contains(c.name())) {
                v.add("Column " + c.name() + " is not in scope of this resolve run: leave it out (it keeps what you "
                      + "wrote earlier).");
                continue;
            }
            if (!seen.add(c.name())) {
                v.add("Column " + c.name() + " appears more than once; give one item per column.");
                continue;
            }
            column(v, run, c, edges, known, answered, pendingSeen);
        }
        List<String> missing = run.outputColumns().stream().filter(c -> !seen.contains(c)).toList();
        if (!missing.isEmpty()) {
            v.add("Missing columns (every column needs an item): " + String.join(", ", missing) + ".");
        }

        // every question raised in this run must be pending on its subject
        for (RaisedQuestion q : raised) {
            if (!pendingSeen.contains(q.id())) {
                v.add("You asked q" + q.id() + " about " + (q.column() == null ? "the table" : "column " + q.column())
                      + " but no item lists it as pending: leave the asked field null and add it to that item's "
                      + "pending.");
            }
        }

        if (run.resolve() != null) {
            answersUsed(v, run, out, columns, raised, resolved);
        }
        citationsCheck(v, run, out, columns);
        return v;
    }

    /**
     * Resolve run: every answer is used. An answered or dismissed question is used when an edge already settled it
     * in this run, when its subject's item cites its answer ({@code e…}, or the question {@code q…}), or when that item
     * is pending on a new question (the answer opened another point).
     */
    private static void answersUsed(List<String> v, RunInfo run, TableAgentOutput out, List<ColumnItem> columns,
                                    Collection<RaisedQuestion> raised, Collection<Long> resolved) {
        for (QuestionStore.Question q : run.resolve().questions()) {
            if (q.is(QuestionStatus.RESOLVED) || resolved.contains(q.id())) {
                continue;
            }
            List<String> cited;
            List<Pending> pending;
            if (q.columnName() == null) {
                cited = out.table().evidenceIds();
                pending = out.table().pending();
            } else {
                ColumnItem item = columns.stream().filter(c -> q.columnName().equals(c.name())).findFirst()
                        .orElse(null);
                if (item == null) {
                    continue; // reported as a missing column
                }
                cited = item.evidenceIds();
                pending = item.pending();
            }
            Set<String> ids = new HashSet<>();
            if (cited != null) {
                cited.forEach(id -> ids.add(Citations.normalize(id)));
            }
            boolean citesAnswer = ids.contains(q.ref()) || (q.evidenceId() != null && ids.contains("e" + q.evidenceId()));
            Set<Long> fresh = new HashSet<>();
            raised.forEach(r -> fresh.add(r.id()));
            boolean reasked = pending != null && pending.stream().anyMatch(p -> {
                String id = Citations.normalize(p.questionId());
                return id != null && id.startsWith("q") && fresh.contains(Long.parseLong(id.substring(1)));
            });
            if (!citesAnswer && !reasked) {
                String answer = q.evidenceId() == null ? q.ref() : "e" + q.evidenceId();
                v.add("You were given the human's answer to " + q.ref() + " on " + q.subject() + " (" + answer
                      + ") but your output does not use it: settle what it is about and cite " + answer + " in "
                      + (q.columnName() == null ? "the table item" : "column " + q.columnName())
                      + "'s evidence_ids (or set_edge citing it).");
            }
        }
    }

    private static void table(List<String> v, RunInfo run, TableItem t, Map<Long, RaisedQuestion> known,
                              Map<Long, QuestionStore.Question> answered, Set<Long> pendingSeen) {
        Set<String> pending = pending(v, "table", t.pending(), OutputSchema.TABLE_FIELDS, null, known, answered,
                pendingSeen);
        require(v, "table", "table_type", t.tableType(), pending);
        require(v, "table", "grain", t.grain(), pending);
        require(v, "table", "description", t.description(), pending);
        require(v, "table", "key_columns", t.keyColumns(), pending);
        Map<String, Object> values = new HashMap<>();
        values.put("table_type", t.tableType());
        values.put("grain", t.grain());
        values.put("description", t.description());
        values.put("soft_delete", t.softDelete());
        values.put("history", t.history());
        values.put("tenant_key", t.tenantKey());
        values.put("key_columns", t.keyColumns());
        values.put("synonyms", t.synonyms());
        notGuessed(v, "table", pending, values);
        vocabulary(v, "table", "table_type", t.tableType(), TableType.values());
        columnsOf(v, run, "table key_columns", t.keyColumns());
        if (t.tenantKey() != null) {
            columnsOf(v, run, "table tenant_key", List.of(t.tenantKey()));
        }
        if (t.softDelete() != null) {
            columnsOf(v, run, "table soft_delete.column", List.of(t.softDelete().column()));
        }
        confidence(v, "table", t.confidence());
        if (blank(t.rationale())) {
            v.add("table: rationale is empty.");
        }
    }

    private static void column(List<String> v, RunInfo run, ColumnItem c, List<EdgeRow> edges,
                               Map<Long, RaisedQuestion> known, Map<Long, QuestionStore.Question> answered,
                               Set<Long> pendingSeen) {
        String item = "column " + c.name();
        Set<String> pending = pending(v, item, c.pending(), OutputSchema.COLUMN_FIELDS, c.name(), known, answered,
                pendingSeen);
        require(v, item, "role", c.role(), pending);
        require(v, item, "description", c.description(), pending);
        Map<String, Object> values = new HashMap<>();
        values.put("role", c.role());
        values.put("timestamp_role", c.timestampRole());
        values.put("description", c.description());
        values.put("synonyms", c.synonyms());
        values.put("value_aliases", c.valueAliases());
        notGuessed(v, item, pending, values);
        vocabulary(v, item, "role", c.role(), ColumnRole.values());
        vocabulary(v, item, "timestamp_role", c.timestampRole(), TimestampRole.values());
        confidence(v, item, c.confidence());
        if (blank(c.rationale())) {
            v.add(item + ": rationale is empty.");
        }

        ColumnRole role = parse(c.role(), ColumnRole.values());
        if (role == ColumnRole.TIMESTAMP && c.timestampRole() == null && !pending.contains("timestamp_role")) {
            v.add(item + ": role timestamp needs a timestamp_role.");
        }
        if (role != null && role != ColumnRole.TIMESTAMP && c.timestampRole() != null) {
            v.add(item + ": timestamp_role is for role timestamp only.");
        }

        List<EdgeRow> mine = edges.stream().filter(e -> e.on(c.name()) && e.live()).toList();
        List<EdgeRow> declared = mine.stream().filter(e -> EdgeKind.DECLARED.key().equals(e.kind())).toList();
        if (!declared.isEmpty() && role != ColumnRole.FOREIGN_KEY && !pending.contains("role")) {
            v.add(item + ": it is the child of declared edge g" + declared.getFirst().id()
                  + "; its role is foreign_key (ask a human with topic conflict if you disagree).");
        }
        if (role != null && role.reference() && mine.isEmpty() && !pending.contains("role")) {
            v.add(item + ": role " + role.key() + " needs an edge: call set_edge (status unresolved if not proven), "
                  + "or ask a human and mark role pending.");
        }
        boolean activeAgentEdge = mine.stream().anyMatch(e -> e.stage().equals("agent")
                                                              && EdgeStatus.ACTIVE.key().equals(e.status()));
        if (activeAgentEdge && role != null && !role.reference() && role != ColumnRole.POLYMORPHIC_TYPE
            && role != ColumnRole.TENANT_KEY && role != ColumnRole.JSON_DOCUMENT) {
            v.add(item + ": you set an active edge on it but gave it role " + role.key()
                  + "; use a reference role or withdraw the edge (set_edge status rejected).");
        }
    }

    /** Pending items: known questions, subject matches, field allowed; returns the pending field names. */
    private static Set<String> pending(List<String> v, String item, List<Pending> pending, List<String> fields,
                                       String column, Map<Long, RaisedQuestion> known,
                                       Map<Long, QuestionStore.Question> answered, Set<Long> pendingSeen) {
        Set<String> out = new LinkedHashSet<>();
        if (pending == null) {
            return out;
        }
        for (Pending p : pending) {
            if (p.field() == null || !fields.contains(p.field())) {
                v.add(item + ": pending field '" + p.field() + "' is not one of " + String.join(", ", fields) + ".");
                continue;
            }
            String qid = Citations.normalize(p.questionId());
            Long qnum = qid != null && qid.startsWith("q") ? Long.parseLong(qid.substring(1)) : null;
            if (qnum != null && answered.containsKey(qnum)) {
                QuestionStore.Question a = answered.get(qnum);
                v.add(item + ": " + p.field() + " is pending on " + a.ref() + ", which a human answered"
                      + (a.evidenceId() == null ? "" : " (e" + a.evidenceId() + ")")
                      + ": use the answer and fill the field.");
                continue;
            }
            RaisedQuestion q = qnum != null ? known.get(qnum) : null;
            if (q == null) {
                v.add(item + ": pending " + p.field() + " cites '" + p.questionId() + "', which is not a question you "
                      + "raised (escalate_to_human) nor an open question of this table.");
                continue;
            }
            if (!Objects.equals(q.column(), column)) {
                v.add(item + ": q" + q.id() + " is about " + (q.column() == null ? "the table" : "column " + q.column())
                      + ", not " + item + ".");
                continue;
            }
            out.add(p.field());
            pendingSeen.add(q.id());
        }
        return out;
    }

    private static void require(List<String> v, String item, String field, Object value, Set<String> pending) {
        boolean empty = value == null || (value instanceof String s && s.isBlank());
        if (empty && !pending.contains(field)) {
            v.add(item + ": " + field + " is missing (fill it, or ask a human and list it as pending).");
        }
    }

    /** A pending field must stay null: the guess belongs in the question, not in the output. */
    private static void notGuessed(List<String> v, String item, Set<String> pending, Map<String, Object> values) {
        for (String f : pending) {
            Object value = values.get(f);
            boolean empty = value == null || (value instanceof Collection<?> c && c.isEmpty());
            if (!empty) {
                v.add(item + ": " + f + " is pending but has a value; leave it null until the human answers.");
            }
        }
    }

    private static void vocabulary(List<String> v, String item, String field, String value, Keyed[] allowed) {
        if (value != null && parse(value, allowed) == null) {
            List<String> keys = new ArrayList<>();
            for (Keyed k : allowed) {
                keys.add(k.key());
            }
            v.add(item + ": " + field + " '" + value + "' is not one of " + String.join(", ", keys) + ".");
        }
    }

    private static <E extends Keyed> E parse(String value, E[] allowed) {
        if (value == null) {
            return null;
        }
        for (E e : allowed) {
            if (e.key().equals(value)) {
                return e;
            }
        }
        return null;
    }

    private static void columnsOf(List<String> v, RunInfo run, String what, List<String> columns) {
        if (columns == null) {
            return;
        }
        for (String c : columns) {
            if (!run.columns().contains(c)) {
                v.add(what + ": '" + c + "' is not a column of " + run.qualified() + ".");
            }
        }
    }

    private static void confidence(List<String> v, String item, double c) {
        if (c < 0 || c > 1) {
            v.add(item + ": confidence must be between 0 and 1.");
        }
    }

    private void citationsCheck(List<String> v, RunInfo run, TableAgentOutput out, List<ColumnItem> columns) {
        Set<String> all = new LinkedHashSet<>();
        if (out.table().evidenceIds() != null) {
            all.addAll(out.table().evidenceIds());
        }
        columns.forEach(c -> {
            if (c.evidenceIds() != null) {
                all.addAll(c.evidenceIds());
            }
        });
        Citations.Resolved r = citations.resolve(run.datasource(), all);
        if (!r.ok()) {
            v.add("evidence_ids: " + r.problem() + ".");
        }
        if (out.table().evidenceIds() == null || out.table().evidenceIds().isEmpty()) {
            v.add("table: evidence_ids is empty; cite what the table summary rests on.");
        }
        List<String> uncited = columns.stream()
                .filter(c -> c.evidenceIds() == null || c.evidenceIds().isEmpty())
                .map(ColumnItem::name).toList();
        if (!uncited.isEmpty()) {
            v.add("Columns without evidence_ids (cite at least the column's definition e…): "
                  + String.join(", ", uncited) + ".");
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
