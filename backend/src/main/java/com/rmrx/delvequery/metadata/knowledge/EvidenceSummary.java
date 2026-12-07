package com.rmrx.delvequery.metadata.knowledge;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.EvidenceType;
import com.rmrx.delvequery.metadata.question.AnswerValidator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One line a human reads for an evidence row, from its type and {@code result} JSON (for the Knowledge page).
 * A type without a formatter, or a result that does not parse, falls back to its top-level scalar fields.
 */
public final class EvidenceSummary {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int FALLBACK_FIELDS = 6;

    private EvidenceSummary() {
    }

    /**
     * @param type         stored evidence type ({@code column_stats}, …)
     * @param relationName subject table, null for datasource-level evidence
     * @param columnName   subject column, null for table-level evidence
     * @param result       the {@code result} jsonb as text
     */
    public static String of(String type, String relationName, String columnName, String result) {
        JsonNode r;
        try {
            r = JSON.readTree(result == null ? "null" : result);
        } catch (RuntimeException e) {
            return result == null ? "" : oneLine(result);
        }
        if (!r.isObject()) {
            return r.isNull() ? "" : oneLine(r.toString());
        }
        EvidenceType t = type(type);
        try {
            String line = t == null ? null : switch (t) {
                case TABLE_STATS -> tableStats(r);
                case COLUMN_STATS -> columnStats(r);
                case QUERY_SNAPSHOT -> querySnapshot(r);
                case QUERY_TABLE_USAGE -> tableUsage(r);
                case QUERY_COLUMN_USAGE -> columnUsage(r);
                case QUERY_FILTER, VIEW_FILTER -> filter(r);
                case QUERY_JOIN, VIEW_JOIN -> joinLine(r, relationName);
                case TABLE_SAMPLE -> tableSample(r);
                case COLUMN_PROFILE -> columnProfile(r);
                case TABLE_CATALOG -> tableCatalog(r);
                case COLUMN_CATALOG -> columnCatalog(r);
                case CHECK_CONSTRAINT -> check(r);
                case DECLARED_FK -> declaredFk(r, relationName);
                case LLM_JUDGMENT -> llmJudgment(r);
                case HUMAN_STATEMENT -> humanStatement(r);
                case INCLUSION -> null;
            };
            return line == null || line.isBlank() ? fallback(r) : line;
        } catch (RuntimeException e) {
            return fallback(r);
        }
    }

    private static EvidenceType type(String key) {
        for (EvidenceType t : EvidenceType.values()) {
            if (t.key().equals(key)) {
                return t;
            }
        }
        return null;
    }

    // ---- statistics

    private static String tableStats(JsonNode r) {
        Parts p = new Parts();
        p.add(count(r.path("n_live_tup"), "live row"));
        p.add(join(List.of(count(r.path("n_tup_ins"), "insert"), count(r.path("n_tup_upd"), "update"),
                count(r.path("n_tup_del"), "delete")), ", "));
        p.add(join(List.of(count(r.path("seq_scan"), "seq scan"), count(r.path("idx_scan"), "index scan")), ", "));
        if (has(r, "total_bytes")) {
            p.add(bytes(r.path("total_bytes").asLong()));
        }
        if (r.has("analyzed") && !r.path("analyzed").asBoolean()) {
            p.add("never analyzed");
        }
        return p.toString();
    }

    private static String columnStats(JsonNode r) {
        Parts p = new Parts();
        if (has(r, "null_frac")) {
            p.add(pct(r.path("null_frac")) + " null");
        }
        if (has(r, "n_distinct")) {
            double d = r.path("n_distinct").asDouble();
            p.add(d < 0 ? (d == -1 ? "all distinct" : "~" + pct(-d) + " of rows distinct")
                    : num(r.path("n_distinct")) + " distinct");
        }
        if (has(r, "min") || has(r, "max")) {
            p.add("range " + text(r.path("min")) + " … " + text(r.path("max")));
        }
        if (r.path("mcv_withheld").asBoolean(false)) {
            p.add("common values withheld");
        } else if (r.path("mcv").isArray() && !r.path("mcv").isEmpty()) {
            List<String> top = new ArrayList<>();
            JsonNode freqs = r.path("mcv_freqs");
            for (int i = 0; i < Math.min(4, r.path("mcv").size()); i++) {
                top.add(text(r.path("mcv").get(i)) + (freqs.has(i) ? " " + pct(freqs.get(i)) : ""));
            }
            p.add("top " + String.join(", ", top));
        }
        return p.toString();
    }

    // ---- query mining

    private static String querySnapshot(JsonNode r) {
        Parts p = new Parts();
        p.add(num(r.path("statements_kept")) + " of " + num(r.path("statements_read")) + " statements kept");
        p.add(count(r.path("total_calls"), "call"));
        if (has(r, "stats_reset")) {
            p.add("since " + r.path("stats_reset").asString());
        }
        return p.toString();
    }

    private static String tableUsage(JsonNode r) {
        Parts p = new Parts();
        p.add(count(r.path("statements"), "statement") + ", " + count(r.path("calls"), "call"));
        p.add(num(r.path("read_calls")) + " read, " + num(r.path("write_calls")) + " write");
        if (r.path("calls_by_command").isObject()) {
            p.add(join(entries(r.path("calls_by_command")), e -> e.name + " " + num(e.value), ", "));
        }
        return p.toString();
    }

    private static String columnUsage(JsonNode r) {
        return join(entries(r), e -> clause(e.name) + " in " + count(e.value.path("statements"), "statement")
                + " (" + count(e.value.path("calls"), "call") + ")", " · ");
    }

    private static String filter(JsonNode r) {
        String head = has(r, "predicate") ? r.path("predicate").asString().replace('_', ' ') + " filter" : "filter";
        return head + statementsAndCalls(r);
    }

    private static String joinLine(JsonNode r, String relationName) {
        JsonNode with = r.path("with");
        String self = (relationName == null ? "" : relationName + ".") + columns(r.path("columns"));
        String other = qualified(with.path("schema"), with.path("relation")) + "." + columns(with.path("columns"));
        String kinds = r.path("join_types").isObject()
                ? " · " + join(entries(r.path("join_types")), e -> e.name + (e.value.asLong() > 1 ? " ×" + num(e.value) : ""), ", ")
                : "";
        return self + " = " + other + kinds + statementsAndCalls(r);
    }

    private static String statementsAndCalls(JsonNode r) {
        List<String> parts = new ArrayList<>();
        if (has(r, "statements")) {
            parts.add(count(r.path("statements"), "statement"));
        }
        if (has(r, "calls")) {
            parts.add(count(r.path("calls"), "call"));
        }
        return parts.isEmpty() ? "" : " · " + String.join(", ", parts);
    }

    // ---- profiling

    private static String tableSample(JsonNode r) {
        if (has(r, "error")) {
            return "sample failed: " + oneLine(r.path("error").asString());
        }
        String method = r.path("method").asString();
        String rows = num(r.path("rows_sampled")) + " of ~" + num(r.path("row_estimate")) + " rows";
        Parts p = new Parts();
        p.add(switch (method) {
            case "full" -> "whole table, " + rows;
            case "system" -> "TABLESAMPLE SYSTEM, " + rows;
            case "head" -> "first rows, " + num(r.path("rows_sampled")) + " rows";
            default -> method + ", " + rows;
        });
        if (has(r, "duration_ms")) {
            p.add(num(r.path("duration_ms")) + " ms");
        }
        return p.toString();
    }

    private static String columnProfile(JsonNode r) {
        Parts p = new Parts();
        p.add(r.path("kind").asString());
        p.add(num(r.path("non_null")) + " of " + num(r.path("rows")) + " non-null");
        JsonNode cell = r.path("cell");
        if (has(cell, "distinct")) {
            p.add(num(cell.path("distinct")) + " distinct");
        }
        JsonNode formats = cell.path("strings").path("formats");
        if (formats.isObject() && !formats.isEmpty()) {
            p.add("formats " + join(entries(formats), e -> e.name + " " + pct(e.value), ", "));
        }
        if (has(r, "hint")) {
            p.add("hint " + r.path("hint").asString());
        }
        if (r.path("values_withheld").asBoolean(false)) {
            p.add("values withheld");
        } else if (r.path("examples").isArray() && !r.path("examples").isEmpty()) {
            List<String> ex = new ArrayList<>();
            for (int i = 0; i < Math.min(5, r.path("examples").size()); i++) {
                ex.add(text(r.path("examples").get(i)));
            }
            p.add("e.g. " + String.join(", ", ex));
        }
        return p.toString();
    }

    // ---- catalog

    private static String tableCatalog(JsonNode r) {
        Parts p = new Parts();
        p.add(r.path("kind").asString().replace('_', ' '));
        for (JsonNode k : r.path("keys")) {
            p.add((k.path("kind").asString().equals("primary_key") ? "PK" : "UNIQUE")
                    + " (" + columns(k.path("columns")) + ")");
        }
        if (has(r, "partition_key")) {
            p.add("partitioned by " + r.path("partition_key").asString());
        }
        if (has(r, "comment")) {
            p.add("“" + oneLine(r.path("comment").asString()) + "”");
        }
        return p.toString();
    }

    private static String columnCatalog(JsonNode r) {
        Parts p = new Parts();
        p.add(r.path("data_type").asString() + (r.path("is_array").asBoolean(false) ? "[]" : ""));
        p.add(r.path("not_null").asBoolean(false) ? "not null" : "nullable");
        if (r.path("is_identity").asBoolean(false)) {
            p.add("identity");
        }
        if (has(r, "default_expr")) {
            p.add("default " + r.path("default_expr").asString());
        }
        if (has(r, "generated_expr")) {
            p.add("generated " + r.path("generated_expr").asString());
        }
        if (r.path("enum").isObject() || r.path("enum").isArray()) {
            p.add("enum");
        }
        int indexes = r.path("indexes").size();
        if (indexes > 0) {
            p.add(indexes + (indexes == 1 ? " index" : " indexes"));
        }
        if (has(r, "comment")) {
            p.add("“" + oneLine(r.path("comment").asString()) + "”");
        }
        return p.toString();
    }

    private static String check(JsonNode r) {
        String def = oneLine(r.path("definition").asString());
        return r.path("validated").asBoolean(true) ? def : def + " (not validated)";
    }

    private static String declaredFk(JsonNode r, String relationName) {
        JsonNode ref = r.path("ref");
        String line = (relationName == null ? "" : relationName + " ") + "(" + columns(r.path("columns")) + ") → "
                + qualified(ref.path("schema"), ref.path("relation")) + " (" + columns(ref.path("columns")) + ")";
        String onDelete = r.path("on_delete").asString("");
        return line + (onDelete.isEmpty() || onDelete.equals("no_action") ? "" : " · on delete " + onDelete.replace('_', ' '));
    }

    // ---- agent and humans

    private static String llmJudgment(JsonNode r) {
        JsonNode item = r.path("item");
        Parts p = new Parts();
        if (has(r, "run_id")) {
            p.add("agent run " + num(r.path("run_id")));
        }
        String kind = has(item, "table_type") ? item.path("table_type").asString()
                : has(item, "role") ? item.path("role").asString() : null;
        if (kind != null) {
            p.add(kind.replace('_', ' '));
        }
        String about = has(item, "description") ? item.path("description").asString()
                : has(r, "rationale") ? r.path("rationale").asString() : null;
        if (about != null) {
            p.add(oneLine(about));
        }
        return p.toString();
    }

    private static String humanStatement(JsonNode r) {
        String q = has(r, "question_id") ? r.path("question_id").asString() + ": " : "";
        String question = has(r, "question") ? oneLine(r.path("question").asString()) : "";
        return q + question + " → " + AnswerValidator.describe(r.path("answer"));
    }

    // ---- fallback and helpers

    private static String fallback(JsonNode r) {
        List<String> parts = new ArrayList<>();
        for (Entry e : entries(r)) {
            if (parts.size() == FALLBACK_FIELDS) {
                break;
            }
            if (e.value.isValueNode() && !e.value.isNull()) {
                parts.add(e.name + "=" + text(e.value));
            }
        }
        return String.join(" · ", parts);
    }

    private record Entry(String name, JsonNode value) {
    }

    private static List<Entry> entries(JsonNode object) {
        List<Entry> out = new ArrayList<>();
        object.properties().forEach(e -> out.add(new Entry(e.getKey(), e.getValue())));
        return out;
    }

    private static boolean has(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return !v.isMissingNode() && !v.isNull() && !(v.isString() && v.asString().isBlank());
    }

    private static String clause(String key) {
        return key.replace('_', ' ');
    }

    private static String columns(JsonNode list) {
        if (!list.isArray()) {
            return list.isMissingNode() || list.isNull() ? "?" : list.asString();
        }
        return join(list, JsonNode::asString, ", ");
    }

    private static String qualified(JsonNode schema, JsonNode relation) {
        String s = schema.asString("");
        return (s.isEmpty() || s.equals("public") ? "" : s + ".") + relation.asString("?");
    }

    private static String text(JsonNode v) {
        if (v == null || v.isMissingNode() || v.isNull()) {
            return "null";
        }
        return v.isNumber() ? num(v) : v.isValueNode() ? v.asString() : v.toString();
    }

    private static String num(JsonNode v) {
        if (v.isIntegralNumber()) {
            return String.format(Locale.ROOT, "%,d", v.asLong());
        }
        if (v.isNumber()) {
            return plain(v.asDouble());
        }
        return v.isMissingNode() || v.isNull() ? "?" : v.asString();
    }

    private static String count(JsonNode n, String word) {
        return num(n) + " " + word + (n.asLong() == 1 ? "" : "s");
    }

    private static String pct(JsonNode share) {
        return pct(share.asDouble(0));
    }

    private static String pct(double share) {
        double p = share * 100;
        if (p == 0 || p >= 1) {
            return Math.round(p) + "%";
        }
        return plain(Math.round(p * 10) / 10.0) + "%";
    }

    private static String plain(double d) {
        if (d == Math.rint(d) && Math.abs(d) < 1e15) {
            return Long.toString((long) d);
        }
        return String.format(Locale.ROOT, "%.3f", d).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    private static String bytes(long b) {
        if (b < 1024) {
            return b + " B";
        }
        String[] units = {"kB", "MB", "GB", "TB"};
        double v = b;
        int i = -1;
        while (v >= 1024 && i < units.length - 1) {
            v /= 1024;
            i++;
        }
        return (v >= 10 ? Long.toString(Math.round(v)) : plain(Math.round(v * 10) / 10.0)) + " " + units[i];
    }

    private static String oneLine(String s) {
        return s.strip().replaceAll("\\s+", " ");
    }

    private static <T> String join(Iterable<T> items, Function<T, String> f, String sep) {
        List<String> parts = new ArrayList<>();
        items.forEach(i -> parts.add(f.apply(i)));
        return String.join(sep, parts);
    }

    private static String join(List<String> items, String sep) {
        return String.join(sep, items);
    }

    /** Non-blank parts joined by {@code " · "}. */
    private static final class Parts {
        private final List<String> parts = new ArrayList<>();

        void add(String part) {
            if (part != null && !part.isBlank()) {
                parts.add(part);
            }
        }

        @Override
        public String toString() {
            return String.join(" · ", parts);
        }
    }
}
