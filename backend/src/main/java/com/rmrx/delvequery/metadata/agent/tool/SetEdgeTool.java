package com.rmrx.delvequery.metadata.agent.tool;

import static com.rmrx.delvequery.metadata.knowledge.FactStore.EVIDENCE;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.rmrx.delvequery.metadata.agent.Citations;
import com.rmrx.delvequery.metadata.agent.RunInfo;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Cardinality;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.EdgeKind;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.EdgeStatus;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.EvidenceType;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Stage;
import com.rmrx.delvequery.metadata.question.QuestionStore;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Db;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code set_edge}: writes (or replaces) one of the agent's edges from this table, after checking it. Code computes
 * cardinality and confidence; the agent decides kind and status. Declared and human edges cannot be replaced, nor can
 * the agent's own edge that rests on a human statement unless the new one cites one too. In a resolve run a final edge
 * citing an answer settles that question ({@code resolved}) at once.
 */
@Component
public class SetEdgeTool implements AgentTool {

    public static final String NAME = "set_edge";

    /** Evidence that can make an inferred edge {@code active}; without it the edge must stay unresolved. */
    static final Set<String> PROVING = Set.of(EvidenceType.QUERY_JOIN.key(), EvidenceType.VIEW_JOIN.key(),
            EvidenceType.INCLUSION.key(), EvidenceType.HUMAN_STATEMENT.key());

    /** Highest confidence an agent edge can get; 1.0 is for declared FKs. */
    static final double MAX_CONFIDENCE = 0.95;

    /** An unresolved edge never gets more than this. */
    static final double MAX_UNRESOLVED = 0.5;

    private static final String INCLUSION_RESULTS = """
            SELECT CAST(e.result AS text) FROM %s e WHERE e.id = ANY (:ids) AND e.type = :inclusion
            """.formatted(EVIDENCE);

    private final Databases databases;
    private final CatalogLookup catalog;
    private final Citations citations;
    private final ObjectMapper json;
    private final QuestionStore questions;

    public SetEdgeTool(Databases databases, CatalogLookup catalog, Citations citations, ObjectMapper json,
                       QuestionStore questions) {
        this.questions = questions;
        this.databases = databases;
        this.catalog = catalog;
        this.citations = citations;
        this.json = json;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return """
                Records a reference from columns of THIS table to a key of another table (or the same one), with \
                the evidence you found; returns the edge id (g…) and the confidence code computed, or why it was \
                refused. Never for declared foreign keys (they already are edges). Setting an edge on the same \
                child columns again replaces your own earlier one; status 'rejected' withdraws it and keeps it from \
                being proposed again. kind: inferred | polymorphic (needs condition) | jsonb (needs path) | \
                external (ids of another system: no parent, needs note). status: active (proven by a query/view \
                join, an inclusion test or a human statement) | unresolved (plausible, not proven) | rejected | \
                deprecated (valid for older rows only).""";
    }

    @Override
    public String inputSchema() {
        return """
                {"type": "object",
                 "properties": {
                   "child_columns": {"type": "array", "items": {"type": "string"}, "description": "columns of this table"},
                   "parent_schema": {"type": ["string", "null"]},
                   "parent_relation": {"type": ["string", "null"]},
                   "parent_columns": {"type": ["array", "null"], "items": {"type": "string"}, "description": "exactly a primary or unique key of the parent"},
                   "kind": {"type": "string", "enum": ["inferred", "polymorphic", "jsonb", "external"]},
                   "status": {"type": "string", "enum": ["active", "unresolved", "rejected", "deprecated"]},
                   "condition": {"type": ["object", "null"], "description": "polymorphic: the sibling type column and its value for this parent",
                                 "properties": {"column": {"type": "string"}, "value": {"type": "string"}},
                                 "required": ["column", "value"], "additionalProperties": false},
                   "path": {"type": ["string", "null"], "description": "jsonb: the key inside the child json column, as listed in its json keys (a.b for nested)"},
                   "note": {"type": ["string", "null"], "description": "external: the system the ids belong to"},
                   "evidence_ids": {"type": "array", "items": {"type": "string"}},
                   "rationale": {"type": "string"}},
                 "required": ["child_columns", "kind", "status", "evidence_ids", "rationale"],
                 "additionalProperties": false}""";
    }

    @Override
    public ToolResult execute(JsonNode args, ToolContext ctx) {
        RunInfo run = ctx.run();
        CatalogLookup.Relation child = catalog.require(run.datasource(), run.schema(), run.relation());
        List<String> childColumns = distinct(ToolArgs.requiredTexts(args, "child_columns"), "child_columns");
        childColumns.forEach(child::require);
        EdgeKind kind = ToolArgs.vocabulary(args, "kind", EdgeKind.class);
        if (kind == EdgeKind.DECLARED) {
            throw new ToolRefusal("kind 'declared' is for foreign keys of the database only.");
        }
        EdgeStatus status = ToolArgs.vocabulary(args, "status", EdgeStatus.class);
        String rationale = ToolArgs.text(args, "rationale");
        String note = ToolArgs.optText(args, "note");
        String path = ToolArgs.optText(args, "path");
        String condition = condition(args.path("condition"), child, kind);

        CatalogLookup.Relation parent = null;
        List<String> parentColumns = ToolArgs.texts(args, "parent_columns");
        if (kind == EdgeKind.EXTERNAL) {
            if (ToolArgs.optText(args, "parent_relation") != null || !parentColumns.isEmpty()) {
                throw new ToolRefusal("An external edge has no parent: leave parent_* null and name the system in note.");
            }
            if (note == null) {
                throw new ToolRefusal("An external edge needs a note naming the system its ids belong to.");
            }
        } else {
            parent = catalog.require(run.datasource(), ToolArgs.text(args, "parent_schema"),
                    ToolArgs.text(args, "parent_relation"));
            parentColumns = distinct(parentColumns, "parent_columns");
            if (parentColumns.isEmpty()) {
                throw new ToolRefusal("parent_columns are required (a primary or unique key of the parent).");
            }
            parentColumns.forEach(parent::require);
            if (parentColumns.size() != childColumns.size()) {
                throw new ToolRefusal("child_columns and parent_columns must have the same number of columns.");
            }
            if (parent.keyOf(parentColumns).isEmpty()) {
                throw new ToolRefusal(parent.qualified() + " (" + String.join(", ", parentColumns) + ") is not a "
                                      + "primary key, unique constraint or unique index. Keys: " + keys(parent) + ".");
            }
            checkTypes(child, childColumns, parent, parentColumns, kind, path);
        }
        if (kind == EdgeKind.JSONB) {
            checkPath(child, childColumns, path);
        } else if (path != null) {
            throw new ToolRefusal("path is for kind 'jsonb' only.");
        }

        List<String> ids = ToolArgs.requiredTexts(args, "evidence_ids");
        Citations.Resolved cited = citations.resolve(run.datasource(), ids);
        if (!cited.ok()) {
            throw new ToolRefusal("evidence_ids: " + cited.problem() + ".");
        }
        checkCitedSubjects(cited, child, parent);
        if (status == EdgeStatus.ACTIVE && kind != EdgeKind.EXTERNAL
            && cited.types().stream().noneMatch(PROVING::contains)) {
            throw new ToolRefusal("An active edge needs a query or view join, an inclusion test (compare_columns) or "
                                  + "a human statement among its evidence. With names and types only, use status "
                                  + "'unresolved'.");
        }
        if (cited.evidenceIds().isEmpty()) {
            throw new ToolRefusal("The cited ids hold no evidence; cite evidence (e…), facts (f…) or edges (g…).");
        }

        double confidence = confidence(cited, status);
        String cardinality = parent == null ? null
                : (child.holdsKey(childColumns) ? Cardinality.ONE_TO_ONE : Cardinality.MANY_TO_ONE).key();

        Db app = databases.app();
        Map<String, Object> p = new HashMap<>(Vocabulary.PARAMS);
        p.put("relationId", child.id());
        p.put("childRelationId", child.id());
        p.put("childColumns", childColumns.toArray(String[]::new));
        p.put("datasource", run.datasource());
        p.put("schemaName", run.schema());
        p.put("relationName", run.relation());
        p.put("parentRelationId", parent == null ? null : parent.id());
        p.put("parentSchemaName", parent == null ? null : parent.schema());
        p.put("parentRelationName", parent == null ? null : parent.name());
        p.put("parentColumns", parent == null ? null : parentColumns.toArray(String[]::new));
        p.put("kind", kind.key());
        p.put("cardinality", cardinality);
        p.put("condition", condition);
        p.put("path", path);
        p.put("status", status.key());
        p.put("confidence", confidence);
        p.put("evidenceIds", cited.evidenceIds().toArray(Long[]::new));
        p.put("note", note);
        p.put("rationale", rationale);

        long[] replaced = {-1};
        long[] id = {-1};
        app.inTransaction(() -> {
            for (Existing e : app.query(AgentToolQueries.EDGES_ON_COLUMNS, p, Rows.of(Existing.class))) {
                boolean ours = Stage.AGENT.key().equals(e.stage());
                if (!ours && !EdgeStatus.REJECTED.key().equals(e.status())) {
                    throw new ToolRefusal("g" + e.id() + " (" + e.kind() + ", written by " + e.stage() + ") already "
                                          + "covers these columns and cannot be replaced by you. If you think it is "
                                          + "wrong, ask a human (topic conflict).");
                }
                boolean sameCondition = condition == null ? e.condition() == null : condition.equals(e.condition());
                boolean replaces = ours && (kind != EdgeKind.POLYMORPHIC || sameCondition || e.condition() == null);
                if (replaces && e.human() && !cited.types().contains(EvidenceType.HUMAN_STATEMENT.key())) {
                    throw new ToolRefusal("g" + e.id() + " rests on a human statement; replace it only citing a "
                                          + "human statement (an answer e…), or ask a human (topic conflict).");
                }
                if (replaces) {
                    app.update(AgentToolQueries.DELETE_EDGE, Map.of("id", e.id()));
                    replaced[0] = e.id();
                }
            }
            id[0] = app.query(AgentToolQueries.INSERT_EDGE, p, (rs, n) -> rs.getLong(1)).getFirst();
        });

        String target = parent == null ? "external (" + note + ")"
                : parent.qualified() + " " + cols(parentColumns);
        String text = "Edge g" + id[0] + " " + (replaced[0] > 0 ? "replaces g" + replaced[0] + ": " : "set: ")
                      + run.qualified() + " " + cols(childColumns) + " -> " + target + ", "
                      + (cardinality == null ? "" : (cardinality.equals(Cardinality.ONE_TO_ONE.key()) ? "1:1" : "N:1")
                                                    + ", ")
                      + kind.key() + (condition == null ? "" : " [" + condition + "]")
                      + (path == null ? "" : " [path " + path + "]")
                      + ", " + status.key() + ", confidence " + confidence + ".";
        List<Long> resolved = resolveAnswered(run, childColumns, status, cited);
        if (!resolved.isEmpty()) {
            text += " It settles " + String.join(", ", resolved.stream().map(q -> "q" + q).toList()) + ".";
        }
        return new ToolResult(text, null, id[0], resolved);
    }

    /**
     * In a resolve run, an edge that is final ({@code active}, {@code rejected} or {@code deprecated}) and cites the
     * answer of a question about the table or one of its child columns settles that question at once.
     */
    private List<Long> resolveAnswered(RunInfo run, List<String> childColumns, EdgeStatus status,
                                       Citations.Resolved cited) {
        if (run.resolve() == null || status == EdgeStatus.UNRESOLVED) {
            return List.of();
        }
        Set<Long> evidence = new HashSet<>(cited.evidenceIds());
        List<Long> settled = run.resolve().questions().stream()
                .filter(q -> q.evidenceId() != null && evidence.contains(q.evidenceId()))
                .filter(q -> q.columnName() == null || childColumns.contains(q.columnName()))
                .map(QuestionStore.Question::id).toList();
        questions.markResolved(settled, run.runId());
        return settled;
    }

    /** Confidence from the strongest evidence cited (code decides, never the agent). */
    double confidence(Citations.Resolved cited, EdgeStatus status) {
        Set<String> types = cited.types();
        boolean join = types.contains(EvidenceType.QUERY_JOIN.key()) || types.contains(EvidenceType.VIEW_JOIN.key());
        double inclusion = types.contains(EvidenceType.INCLUSION.key()) ? inclusionStrength(cited.evidenceIds()) : 0;
        double c;
        if (types.contains(EvidenceType.HUMAN_STATEMENT.key())) {
            c = MAX_CONFIDENCE;
        } else if (join) {
            c = inclusion >= 0.7 ? 0.95 : 0.9;
        } else if (inclusion > 0) {
            c = inclusion;
        } else {
            c = 0.4;
        }
        if (status == EdgeStatus.UNRESOLVED) {
            c = Math.min(c, MAX_UNRESOLVED);
        }
        return Math.min(c, MAX_CONFIDENCE);
    }

    /**
     * Best inclusion result cited: rate ≥ 98 % on distinctive values → 0.85, ≥ 90 % → 0.7; non-distinctive values
     * (small integers) prove little → at most 0.5.
     */
    private double inclusionStrength(List<Long> evidenceIds) {
        double best = 0;
        Map<String, Object> p = new HashMap<>(Vocabulary.PARAMS);
        p.put("ids", evidenceIds.toArray(Long[]::new));
        for (String r : databases.app().query(INCLUSION_RESULTS, p, (rs, n) -> rs.getString(1))) {
            JsonNode result = json.readTree(r);
            double rate = result.path("rate").asDouble(0);
            double s = rate >= 0.98 ? 0.85 : rate >= 0.9 ? 0.7 : 0.4;
            if (!result.path("distinctive").asBoolean(false)) {
                s = Math.min(s, 0.5);
            }
            best = Math.max(best, s);
        }
        return best;
    }

    private static void checkTypes(CatalogLookup.Relation child, List<String> childColumns,
                                   CatalogLookup.Relation parent, List<String> parentColumns, EdgeKind kind,
                                   String path) {
        if (kind == EdgeKind.JSONB) {
            return;  // a json value is compared as text
        }
        for (int i = 0; i < childColumns.size(); i++) {
            CatalogLookup.ColumnInfo c = child.require(childColumns.get(i));
            CatalogLookup.ColumnInfo p = parent.require(parentColumns.get(i));
            if (c.array()) {
                throw new ToolRefusal(c.name() + " is an array; array references are not supported as edges yet.");
            }
            if (!TypeFamily.compatible(c, p)) {
                throw new ToolRefusal("Types do not match: " + c.name() + " " + c.type() + " vs " + parent.qualified()
                                      + "." + p.name() + " " + p.type() + ".");
            }
        }
    }

    static void checkPath(CatalogLookup.Relation child, List<String> childColumns, String path) {
        if (path == null) {
            throw new ToolRefusal("A jsonb edge needs a path (a key listed in the column's json keys).");
        }
        if (childColumns.size() != 1) {
            throw new ToolRefusal("A jsonb edge has exactly one child column (the json column).");
        }
        CatalogLookup.ColumnInfo c = child.require(childColumns.getFirst());
        if (TypeFamily.of(c.type()) != TypeFamily.JSON) {
            throw new ToolRefusal(c.name() + " is " + c.type() + ", not json/jsonb.");
        }
        List<String> paths = new ArrayList<>();
        c.fact("json_keys").path("paths").forEach(x -> paths.add(x.path("path").asString()));
        if (!paths.contains(path)) {
            throw new ToolRefusal("Path '" + path + "' is not among " + c.name() + "'s json keys"
                                  + (paths.isEmpty() ? " (none recorded)" : ": " + String.join(", ", paths)) + ".");
        }
    }

    /**
     * The polymorphic condition as stored ({@code commentable_type = 'Post'}): the column must be a sibling and the
     * value one of its allowed or common values.
     */
    static String condition(JsonNode node, CatalogLookup.Relation child, EdgeKind kind) {
        boolean given = node.isObject();
        if (kind != EdgeKind.POLYMORPHIC) {
            if (given) {
                throw new ToolRefusal("condition is for kind 'polymorphic' only.");
            }
            return null;
        }
        if (!given) {
            throw new ToolRefusal("A polymorphic edge needs a condition: the type column and its value for this parent.");
        }
        String column = ToolArgs.text(node, "column");
        String value = ToolArgs.text(node, "value");
        CatalogLookup.ColumnInfo c = child.require(column);
        Set<String> known = knownValues(c);
        if (known.isEmpty()) {
            throw new ToolRefusal(column + " has no visible values (allowed or common), so the condition cannot be "
                                  + "checked. Ask a human instead.");
        }
        if (!known.contains(value)) {
            throw new ToolRefusal("'" + value + "' is not a known value of " + column + ": " + String.join(", ", known)
                                  + ".");
        }
        return column + " = '" + value.replace("'", "''") + "'";
    }

    static Set<String> knownValues(CatalogLookup.ColumnInfo c) {
        Set<String> out = new LinkedHashSet<>();
        c.fact("allowed_values").path("values").forEach(v -> out.add(v.asString()));
        c.fact("common_values").path("values").forEach(pair -> out.add(pair.path(0).asString()));
        return out;
    }

    /** Every citation must be about the child or the parent table, or be a human statement. */
    private static void checkCitedSubjects(Citations.Resolved cited, CatalogLookup.Relation child,
                                           CatalogLookup.Relation parent) {
        List<String> foreign = new ArrayList<>();
        for (Citations.Ref r : cited.refs().values()) {
            boolean ok = r.id().startsWith("q") || r.types().contains(EvidenceType.HUMAN_STATEMENT.key())
                         || r.relations().contains(child.id()) || r.relationNames().contains(child.qualified())
                         || (parent != null && (r.relations().contains(parent.id())
                                                || r.relationNames().contains(parent.qualified())));
            if (!ok) {
                foreign.add(r.id());
            }
        }
        if (!foreign.isEmpty()) {
            throw new ToolRefusal("These ids are not about " + child.qualified()
                                  + (parent == null ? "" : " or " + parent.qualified()) + ": "
                                  + String.join(", ", foreign) + ".");
        }
    }

    private static List<String> distinct(List<String> columns, String arg) {
        if (new LinkedHashSet<>(columns).size() != columns.size()) {
            throw new ToolRefusal(arg + " lists a column twice.");
        }
        return columns;
    }

    private static String keys(CatalogLookup.Relation r) {
        if (r.keys().isEmpty()) {
            return "none";
        }
        List<String> out = new ArrayList<>();
        r.keys().forEach(k -> out.add((k.kind().equals("primary_key") ? "PK " : "UNIQUE ") + cols(k.columns())
                                      + (k.predicate() == null ? "" : " WHERE " + k.predicate() + " (partial)")));
        return String.join(" · ", out);
    }

    static String cols(List<String> columns) {
        return columns.size() == 1 ? columns.getFirst() : "(" + String.join(", ", columns) + ")";
    }

    record Existing(long id, String stage, String kind, String status, String condition, boolean human) {
    }
}
