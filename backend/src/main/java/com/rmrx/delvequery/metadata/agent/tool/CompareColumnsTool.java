package com.rmrx.delvequery.metadata.agent.tool;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.rmrx.delvequery.metadata.agent.AgentProperties;
import com.rmrx.delvequery.metadata.agent.RunInfo;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.EdgeKind;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Db;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code compare_columns}: tests whether columns of this table reference a key of another table. Compares the stored
 * facts of both sides, then runs a bounded inclusion test on the target: distinct child values (sampled, at most
 * {@code delveq.agent.compare.sample-values}) looked up in the parent. Read-only, statement timeout, tagged, values
 * passed as parameters, identifiers from the catalog and quoted, counts only: no value leaves the target. Stores one
 * {@code inclusion} evidence on the (first) child column and returns its id.
 */
@Component
public class CompareColumnsTool implements AgentTool {

    /** An integer key spanning at least this many values is distinctive enough for inclusion to mean something. */
    static final double DISTINCTIVE_INTEGER_SPAN = 100_000;

    private final Databases databases;
    private final CatalogLookup catalog;
    private final AgentProperties props;
    private final ObjectMapper json;

    public CompareColumnsTool(Databases databases, CatalogLookup catalog, AgentProperties props, ObjectMapper json) {
        this.databases = databases;
        this.catalog = catalog;
        this.props = props;
        this.json = json;
    }

    @Override
    public String name() {
        return "compare_columns";
    }

    @Override
    public String description() {
        return """
                Tests whether columns of THIS table hold values of a key of another table. Compares stored facts \
                (types, ranges, distinct counts, nulls, formats, common values) and runs a live inclusion test on \
                the database: the share of distinct sampled child values found in the parent, and the orphans. \
                Composite keys are tested as tuples. condition: test only child rows where a sibling type column \
                has this value (polymorphic). path: compare a key inside a json column. Stores an inclusion \
                evidence (e…) you can cite in set_edge. Small integers are found in any table and prove little: \
                the answer says whether the values are distinctive.""";
    }

    @Override
    public String inputSchema() {
        return """
                {"type": "object",
                 "properties": {
                   "child_columns": {"type": "array", "items": {"type": "string"}, "description": "columns of this table"},
                   "parent_schema": {"type": "string"},
                   "parent_relation": {"type": "string"},
                   "parent_columns": {"type": "array", "items": {"type": "string"}},
                   "condition": {"type": ["object", "null"],
                                 "properties": {"column": {"type": "string"}, "value": {"type": "string"}},
                                 "required": ["column", "value"], "additionalProperties": false},
                   "path": {"type": ["string", "null"], "description": "a json key of the child json column"}},
                 "required": ["child_columns", "parent_schema", "parent_relation", "parent_columns"],
                 "additionalProperties": false}""";
    }

    @Override
    public ToolResult execute(JsonNode args, ToolContext ctx) {
        RunInfo run = ctx.run();
        CatalogLookup.Relation child = catalog.require(run.datasource(), run.schema(), run.relation());
        CatalogLookup.Relation parent = catalog.require(run.datasource(), ToolArgs.text(args, "parent_schema"),
                ToolArgs.text(args, "parent_relation"));
        List<String> childColumns = ToolArgs.requiredTexts(args, "child_columns");
        List<String> parentColumns = ToolArgs.requiredTexts(args, "parent_columns");
        if (childColumns.size() != parentColumns.size()) {
            throw new ToolRefusal("child_columns and parent_columns must have the same number of columns.");
        }
        List<CatalogLookup.ColumnInfo> cs = childColumns.stream().map(child::require).toList();
        List<CatalogLookup.ColumnInfo> ps = parentColumns.stream().map(parent::require).toList();
        String path = ToolArgs.optText(args, "path");
        if (path != null) {
            SetEdgeTool.checkPath(child, childColumns, path);
        }
        for (CatalogLookup.ColumnInfo c : cs) {
            if (c.array()) {
                throw new ToolRefusal(c.name() + " is an array; array columns cannot be compared yet.");
            }
        }
        JsonNode conditionNode = args.path("condition");
        String conditionColumn = null;
        String conditionValue = null;
        if (conditionNode.isObject()) {
            SetEdgeTool.condition(conditionNode, child, EdgeKind.POLYMORPHIC);
            conditionColumn = ToolArgs.text(conditionNode, "column");
            conditionValue = ToolArgs.text(conditionNode, "value");
        }

        StringBuilder out = new StringBuilder();
        out.append("Compare ").append(run.qualified()).append(' ').append(SetEdgeTool.cols(childColumns))
                .append(path == null ? "" : " ->> '" + path + "'")
                .append(" with ").append(parent.qualified()).append(' ').append(SetEdgeTool.cols(parentColumns))
                .append(conditionColumn == null ? "" : " where " + conditionColumn + " = '" + conditionValue + "'")
                .append('\n');
        if (parent.keyOf(parentColumns).isEmpty()) {
            out.append("warning: the parent columns are not a primary or unique key of ").append(parent.qualified())
                    .append(" (set_edge would refuse them)\n");
        }
        boolean textCompare = path != null;
        for (int i = 0; i < cs.size(); i++) {
            textCompare |= storedComparison(out, cs.get(i), ps.get(i), path != null);
        }
        boolean distinctive = distinctive(cs, path);

        int limit = props.compare().sampleValues();
        String sql = inclusionSql(child, childColumns, parent, parentColumns, path, conditionColumn, textCompare);
        Map<String, Object> p = new HashMap<>();
        p.put("limit", limit);
        p.put("conditionValue", conditionValue);
        long[] counts;
        try {
            counts = run(databases.target(run.datasource()), sql, p);
        } catch (DataAccessException e) {
            String message = e.getMostSpecificCause().getMessage();
            return ToolResult.text(out + "inclusion test failed on the database: " + message
                                   + "\nNo evidence stored.");
        }
        long sampled = counts[0];
        long found = counts[1];
        if (distinctive && sampled < 2 && textCodes(cs)) {
            distinctive = false;  // one matching code proves little
        }
        double rate = sampled == 0 ? 0 : Math.round(10_000.0 * found / sampled) / 10_000.0;

        ObjectNode result = json.createObjectNode();
        result.set("child_columns", json.valueToTree(childColumns));
        ObjectNode parentNode = result.putObject("parent");
        parentNode.put("schema", parent.schema()).put("relation", parent.name());
        parentNode.set("columns", json.valueToTree(parentColumns));
        if (conditionColumn != null) {
            result.putObject("condition").put("column", conditionColumn).put("value", conditionValue);
        }
        if (path != null) {
            result.put("path", path);
        }
        result.put("sampled", sampled).put("found", found).put("orphans", sampled - found).put("rate", rate)
                .put("sample_limit", limit).put("complete", sampled < limit).put("distinctive", distinctive)
                .put("text_compare", textCompare);

        Map<String, Object> e = new HashMap<>(Vocabulary.PARAMS);
        e.put("relationId", child.id());
        e.put("datasource", run.datasource());
        e.put("schemaName", run.schema());
        e.put("relationName", run.relation());
        e.put("columnName", childColumns.getFirst());
        e.put("result", result.toString());
        long id = databases.app().query(AgentToolQueries.INSERT_INCLUSION, e, (rs, n) -> rs.getLong(1)).getFirst();

        if (sampled == 0) {
            out.append("inclusion: no non-null child values").append(conditionColumn == null ? "" : " for this condition")
                    .append(" [e").append(id).append("]\n");
        } else {
            out.append("inclusion: ").append(found).append(" of ").append(sampled).append(" distinct child values found (")
                    .append(Math.round(rate * 1000) / 10.0).append("%), ").append(sampled - found).append(" orphans, ")
                    .append(sampled < limit ? "all distinct values tested" : "sample of " + limit + " distinct values")
                    .append(", values ").append(distinctive ? "distinctive" : "NOT distinctive (small integers, digit "
                                                                              + "strings or one-letter values prove "
                                                                              + "little)")
                    .append(" [e").append(id).append("]\n");
        }
        return ToolResult.text(out.toString());
    }

    /** One line per column pair from stored facts; returns true when the pair must be compared as text. */
    private static boolean storedComparison(StringBuilder out, CatalogLookup.ColumnInfo c, CatalogLookup.ColumnInfo p,
                                            boolean json) {
        boolean compatible = json || TypeFamily.compatible(c, p);
        boolean sameFamily = !json && TypeFamily.of(c.type()) == TypeFamily.of(p.type())
                             && (TypeFamily.of(c.type()) != TypeFamily.OTHER || c.type().equals(p.type()));
        List<String> parts = new ArrayList<>();
        parts.add("types " + c.type() + " / " + p.type() + (compatible ? " (compatible)" : " (NOT compatible)"));
        JsonNode cr = c.fact("value_range");
        JsonNode pr = p.fact("value_range");
        if (!cr.isMissingNode() && !pr.isMissingNode()) {
            Boolean contained = contained(cr, pr);
            parts.add("range " + scalar(cr.path("min")) + " .. " + scalar(cr.path("max")) + " / "
                      + scalar(pr.path("min")) + " .. " + scalar(pr.path("max"))
                      + (contained == null ? "" : contained ? " (contained)" : " (NOT contained)"));
        }
        JsonNode cd = c.fact("distinct_count");
        JsonNode pd = p.fact("distinct_count");
        if (!cd.isMissingNode() || !pd.isMissingNode()) {
            parts.add("distinct " + scalar(cd) + " / " + scalar(pd));
        }
        if (!c.fact("null_fraction").isMissingNode()) {
            parts.add("child nulls " + Math.round(c.fact("null_fraction").asDouble() * 100) + "%");
        }
        String cf = c.fact("value_formats").path("formats").path(0).path("format").asString("");
        String pf = p.fact("value_formats").path("formats").path(0).path("format").asString("");
        if (!cf.isEmpty() || !pf.isEmpty()) {
            parts.add("formats " + (cf.isEmpty() ? "-" : cf) + " / " + (pf.isEmpty() ? "-" : pf));
        }
        Set<String> cv = SetEdgeTool.knownValues(c);
        Set<String> pv = SetEdgeTool.knownValues(p);
        if (!cv.isEmpty() && !pv.isEmpty()) {
            long common = cv.stream().filter(pv::contains).count();
            parts.add("listed values in common " + common + " of " + cv.size());
        }
        out.append("- ").append(c.name()).append(" vs ").append(p.name()).append(": ")
                .append(String.join(", ", parts)).append('\n');
        return !sameFamily;
    }

    /** Null when the ranges cannot be compared (different kinds of values). */
    private static Boolean contained(JsonNode child, JsonNode parent) {
        JsonNode cmin = child.path("min");
        JsonNode cmax = child.path("max");
        JsonNode pmin = parent.path("min");
        JsonNode pmax = parent.path("max");
        if (cmin.isNumber() && cmax.isNumber() && pmin.isNumber() && pmax.isNumber()) {
            return cmin.asDouble() >= pmin.asDouble() && cmax.asDouble() <= pmax.asDouble();
        }
        if (cmin.isString() && cmax.isString() && pmin.isString() && pmax.isString()) {
            return cmin.asString().compareTo(pmin.asString()) >= 0 && cmax.asString().compareTo(pmax.asString()) <= 0;
        }
        return null;
    }

    /**
     * Whether finding the values in the parent means much: uuids, prefixed ids, json values, wide integer ranges
     * and text codes with letters (at least two characters, e.g. {@code W12}) do; small integers, digit strings and
     * one-letter values do not, since they match many tables by chance.
     */
    private static boolean distinctive(List<CatalogLookup.ColumnInfo> cs, String path) {
        if (path != null) {
            return true;
        }
        for (CatalogLookup.ColumnInfo c : cs) {
            TypeFamily f = TypeFamily.of(c.type());
            String format = c.fact("value_formats").path("formats").path(0).path("format").asString("");
            if (f == TypeFamily.UUID || format.equals("uuid") || format.equals("prefixed_id")) {
                return true;
            }
            JsonNode range = c.fact("value_range");
            if (f == TypeFamily.INTEGER && range.path("min").isNumber() && range.path("max").isNumber()
                && range.path("max").asDouble() - range.path("min").asDouble() >= DISTINCTIVE_INTEGER_SPAN) {
                return true;
            }
            if (textCode(c)) {
                return true;
            }
        }
        return cs.size() > 1;
    }

    /** A text column whose stored shapes show codes with a letter, at least two characters long. */
    static boolean textCode(CatalogLookup.ColumnInfo c) {
        if (TypeFamily.of(c.type()) != TypeFamily.TEXT) {
            return false;
        }
        JsonNode min = c.fact("text_length").path("min");
        if (!min.isNumber() || min.asInt() < 2) {
            return false;
        }
        for (JsonNode m : c.fact("shape_masks").path("masks")) {
            String mask = m.path("mask").asString("");
            if (mask.indexOf('A') >= 0 || mask.indexOf('a') >= 0) {
                return true;
            }
        }
        return false;
    }

    /** Whether the columns are distinctive only as text codes (so a single sampled value is not enough). */
    private static boolean textCodes(List<CatalogLookup.ColumnInfo> cs) {
        if (cs.size() != 1 || !textCode(cs.getFirst())) {
            return false;
        }
        String format = cs.getFirst().fact("value_formats").path("formats").path(0).path("format").asString("");
        return !format.equals("uuid") && !format.equals("prefixed_id");
    }

    /**
     * {@code (child tuple) IN (SELECT parent tuple …)} over distinct sampled child values. Mixed types are compared
     * as text; a json path is read with {@code #>>}.
     */
    static String inclusionSql(CatalogLookup.Relation child, List<String> childColumns, CatalogLookup.Relation parent,
                               List<String> parentColumns, String path, String conditionColumn, boolean asText) {
        List<String> childExprs = new ArrayList<>();
        for (int i = 0; i < childColumns.size(); i++) {
            String col = quote(childColumns.get(i));
            String expr = path != null ? col + " #>> " + literalPath(path) : col;
            childExprs.add((asText && path == null ? "CAST(" + expr + " AS text)" : expr) + " AS v" + (i + 1));
        }
        List<String> vs = new ArrayList<>();
        List<String> notNull = new ArrayList<>();
        List<String> parentExprs = new ArrayList<>();
        for (int i = 0; i < parentColumns.size(); i++) {
            vs.add("c.v" + (i + 1));
            notNull.add("v" + (i + 1) + " IS NOT NULL");
            String col = "p." + quote(parentColumns.get(i));
            parentExprs.add(asText ? "CAST(" + col + " AS text)" : col);
        }
        String where = conditionColumn == null ? "" : " WHERE CAST(" + quote(conditionColumn) + " AS text) = :conditionValue";
        return Databases.HARVEST_TAG + "\n"
               + "WITH c AS (SELECT DISTINCT * FROM (SELECT " + String.join(", ", childExprs)
               + " FROM " + quote(child.schema()) + "." + quote(child.name()) + where + ") x"
               + " WHERE " + String.join(" AND ", notNull) + " LIMIT :limit)\n"
               + "SELECT count(*) AS sampled, count(*) FILTER (WHERE (" + String.join(", ", vs) + ") IN (SELECT "
               + String.join(", ", parentExprs) + " FROM " + quote(parent.schema()) + "." + quote(parent.name())
               + " p)) AS found FROM c";
    }

    private long[] run(Db target, String sql, Map<String, Object> params) {
        long[] counts = new long[2];
        target.inTransaction(() -> {
            target.update("SET LOCAL statement_timeout = " + props.compare().timeout().toMillis(), Map.of());
            target.query(sql, params, (rs, n) -> {
                counts[0] = rs.getLong("sampled");
                counts[1] = rs.getLong("found");
                return null;
            });
        });
        return counts;
    }

    /** A json path {@code a.b} as a text-array literal {@code '{a,b}'}; keys come from the profile, quoted safely. */
    private static String literalPath(String path) {
        List<String> quoted = new ArrayList<>();
        for (String k : path.split("\\.")) {
            quoted.add("\"" + k.replace("\\", "\\\\").replace("\"", "\\\"") + "\"");
        }
        return "'{" + String.join(",", quoted).replace("'", "''") + "}'";
    }

    static String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    private static String scalar(JsonNode v) {
        if (v == null || v.isMissingNode() || v.isNull()) {
            return "?";
        }
        return v.isString() ? v.asString() : v.toString();
    }
}
