package com.rmrx.delvequery.metadata.document;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import tools.jackson.databind.JsonNode;

/**
 * Renders a table's card and its column blocks as text, for the assistant agent writing SQL. Pure: no database.
 * Unlike the packet, a card holds no evidence ids, confidences or raw statistics internals: only what SQL needs.
 * <pre>
 * # TABLE schema.relation (kind · n columns)   grain, description, type, size, synonyms, keys,
 *                                              soft delete / history / tenant, usual filters, indexes, checks
 * # RELATIONSHIPS                              edges out and in (rejected ones left out), views reading it
 * # COLUMNS                                    one line per column: type, key, role, reference, description
 * </pre>
 * A column block ({@link #column}) adds what filtering and aggregating need: allowed and common values with their
 * aliases, ranges, formats, JSON keys, privacy. Values withheld by exposure are already absent from the packet.
 */
final class CardRenderer {

    private CardRenderer() {
    }

    // ------------------------------------------------------------------------------------------------ table card

    static String table(TableSource source) {
        JsonNode packet = source.packet();
        JsonNode table = packet.path("table");
        JsonNode facts = table.path("facts");
        Map<String, JsonNode> labels = source.labels().table();
        Edges edges = Edges.of(packet.path("relationships"));
        Lines out = new Lines();

        out.add("# %s %s.%s (%s columns)".formatted(source.kind().replace('_', ' ').toUpperCase(java.util.Locale.ROOT),
                source.schema(), source.relation(), packet.path("columns").size()));
        text(labels.get("grain")).ifPresent(v -> out.add("grain: " + v));
        text(labels.get("description")).ifPresent(v -> out.add("description: " + v));
        List<String> size = new ArrayList<>();
        text(labels.get("table_type")).ifPresent(v -> size.add("type " + words(v)));
        if (facts.has("row_count")) {
            size.add("rows ~" + num(value(facts, "row_count")));
        }
        if (facts.has("write_pattern")) {
            String writes = value(facts, "write_pattern").asString();
            size.add(writes.equals("no_writes") ? "no writes seen" : "writes " + words(writes));
        }
        if (!size.isEmpty()) {
            out.add(String.join(" · ", size));
        }
        list(labels.get("synonyms")).ifPresent(v -> out.add("also called: " + v));
        if (facts.has("comment")) {
            out.add("comment: " + oneLine(value(facts, "comment").asString()));
        }
        if (table.has("partition_key")) {
            out.add("partitioned by " + table.path("partition_key").asString());
        }
        if (table.has("view_definition")) {
            out.add("definition: " + oneLine(table.path("view_definition").asString()));
        }

        Set<String> keyNames = new HashSet<>();
        if (facts.has("table_keys")) {
            JsonNode keys = value(facts, "table_keys").path("keys");
            keys.forEach(k -> keyNames.add(k.path("name").asString()));
            out.add("keys: " + (keys.isEmpty() ? "none" : join(keys, CardRenderer::key, " · ")));
        }
        list(labels.get("key_columns")).ifPresent(v -> out.add("identifying columns: " + v));
        if (labels.containsKey("soft_delete")) {
            JsonNode s = labels.get("soft_delete");
            out.add(s.isNull() ? "soft delete: none" : "soft delete: a row is deleted when "
                    + s.path("deleted_when").asString() + " (column " + s.path("column").asString()
                    + "); exclude such rows unless asked");
        }
        if (labels.containsKey("history_pattern")) {
            JsonNode h = labels.get("history_pattern");
            out.add(h.isNull() ? "history: none" : "history: " + h.path("pattern").asString()
                    + (h.hasNonNull("current_row_filter") ? "; current rows: " + h.path("current_row_filter").asString()
                    : ""));
        }
        if (labels.containsKey("tenant_key")) {
            JsonNode t = labels.get("tenant_key");
            out.add("tenant key: " + (t.isNull() ? "none" : t.asString()));
        }
        if (facts.has("usual_filters") && !value(facts, "usual_filters").path("filters").isEmpty()) {
            out.add("usual filters (share of statements): " + join(value(facts, "usual_filters").path("filters"),
                    f -> f.path("column").asString() + " " + f.path("predicate").asString() + " "
                         + pct(f.path("share_statements")), " · "));
        }
        for (JsonNode i : table.path("indexes")) {
            if (!keyNames.contains(i.path("name").asString())) {
                out.add("index %s%s (%s)%s".formatted(i.path("method").asString(),
                        i.path("unique").asBoolean(false) ? " unique" : "",
                        join(i.path("columns"), JsonNode::asString, ", "),
                        i.has("predicate") ? " WHERE " + i.path("predicate").asString() : ""));
            }
        }
        for (JsonNode c : table.path("checks")) {
            out.add("check: " + checkDefinition(c));
        }

        out.blank();
        out.add("# RELATIONSHIPS");
        if (edges.out().isEmpty() && edges.in().isEmpty()) {
            out.add("none");
        }
        edges.out().forEach(g -> out.add("out: " + outgoing(g)));
        edges.in().forEach(g -> out.add("in: " + incoming(g)));
        JsonNode views = packet.path("relationships").path("views");
        if (!views.isEmpty()) {
            out.add("read by views: " + join(views, v -> v.path("schema").asString() + "."
                                                       + v.path("relation").asString(), ", "));
        }

        out.blank();
        out.add("# COLUMNS");
        for (JsonNode c : packet.path("columns")) {
            out.add(columnLine(c, source.labels().column(c.path("name").asString()), edges));
        }
        return out.toString();
    }

    /** {@code - name: type, not null, PK · role (sub-role) -> parent · description}. */
    private static String columnLine(JsonNode c, Map<String, JsonNode> labels, Edges edges) {
        List<String> head = new ArrayList<>(definition(c, false));
        JsonNode membership = value(c.path("facts"), "key_membership");
        membership.path("keys").forEach(k -> head.add(keyMembership(k)));
        List<String> parts = new ArrayList<>();
        parts.add(String.join(", ", head));
        String role = role(labels);
        List<String> refs = edges.outOf(c).stream().map(g -> "-> " + side(g.path("parent"))).toList();
        String roleAndRefs = String.join(" ", role == null ? refs : prepend(role, refs));
        if (!roleAndRefs.isEmpty()) {
            parts.add(roleAndRefs);
        }
        text(labels.get("description")).ifPresent(parts::add);
        return "- " + c.path("name").asString() + ": " + String.join(" · ", parts);
    }

    // ------------------------------------------------------------------------------------------------ column block

    static String column(TableSource source, JsonNode c) {
        Map<String, JsonNode> labels = source.labels().column(c.path("name").asString());
        JsonNode facts = c.path("facts");
        Edges edges = Edges.of(source.packet().path("relationships"));
        Lines out = new Lines();

        out.add("## %s.%s.%s: %s".formatted(source.schema(), source.relation(), c.path("name").asString(),
                String.join(", ", definition(c, true))));
        String role = role(labels);
        if (role != null) {
            out.add("role: " + role);
        }
        text(labels.get("description")).ifPresent(v -> out.add("description: " + v));
        list(labels.get("synonyms")).ifPresent(v -> out.add("also called: " + v));
        if (facts.has("comment")) {
            out.add("comment: " + oneLine(value(facts, "comment").asString()));
        }
        if (facts.has("key_membership")) {
            out.add("key: " + join(value(facts, "key_membership").path("keys"), CardRenderer::keyMembership, " · "));
        }
        edges.outOf(c).forEach(g -> out.add("references: " + outgoing(g)));
        edges.inOf(c).forEach(g -> out.add("referenced by: " + incoming(g)));
        if (facts.has("allowed_values")) {
            JsonNode v = value(facts, "allowed_values");
            out.add("allowed values: " + join(v.path("values"), JsonNode::asString, ", ")
                    + (v.path("elements").asBoolean(false) ? " (per array element)" : ""));
        }
        for (JsonNode ch : c.path("checks")) {
            out.add("check: " + checkDefinition(ch));
        }
        if (facts.has("common_values")) {
            JsonNode v = value(facts, "common_values");
            out.add("values: " + valueList(v.path("values"))
                    + (v.path("complete").asBoolean(false) ? " (all values seen)" : " (most common)"));
        }
        if (facts.has("example_values")) {
            out.add("examples: " + join(value(facts, "example_values").path("examples"),
                    x -> x.isString() ? x.asString() : x.toString(), " | "));
        }
        String exposure = value(facts, "exposure").asString("");
        if (!facts.has("common_values") && !facts.has("example_values")
            && (exposure.equals("shape_only") || exposure.equals("examples"))) {
            out.add("values: hidden (privacy)");
        }
        aliases(labels.get("value_aliases")).ifPresent(v -> out.add("value aliases: " + v));
        statsLine(facts).ifPresent(out::add);
        if (facts.has("numeric_shape")) {
            JsonNode v = value(facts, "numeric_shape");
            out.add("numbers: %s .. %s, median %s%s".formatted(num(v.path("min")), num(v.path("max")),
                    num(v.path("median")), v.path("max_decimals").asInt() > 0
                            ? ", up to " + v.path("max_decimals").asInt() + " decimals"
                            : v.path("integer_share").asDouble(0) >= 1 ? ", integers" : ""));
        }
        if (facts.has("text_length")) {
            JsonNode v = value(facts, "text_length");
            out.add("length: " + (num(v.path("min")).equals(num(v.path("max"))) ? num(v.path("min")) + " chars"
                    : num(v.path("min")) + "–" + num(v.path("max")) + " chars")
                    + (v.path("free_text").asBoolean(false) ? ", free text" : ""));
        }
        if (facts.has("value_formats")) {
            out.add("formats: " + join(value(facts, "value_formats").path("formats"),
                    f -> f.path("format").asString() + " " + pct(f.path("share")), ", "));
        }
        if (facts.has("json_keys")) {
            out.add("json keys: " + join(value(facts, "json_keys").path("paths"), p -> p.path("path").asString()
                    + " " + String.join("/", p.path("types").propertyNames())
                    + (p.has("values") ? " {" + valueList(p.path("values")) + "}" : ""), " · "));
        }
        if (facts.has("array_elements")) {
            JsonNode v = value(facts, "array_elements");
            out.add("array elements: %s per row, %s%s".formatted(num(v.path("per_row").path("median")),
                    String.join("/", v.path("types").propertyNames()),
                    v.has("values") ? ", values " + valueList(v.path("values")) : ""));
        }
        if (facts.has("pii") && value(facts, "pii").path("pii").asBoolean(false)) {
            out.add("privacy: PII " + join(value(facts, "pii").path("kinds"), JsonNode::asString, ", "));
        }
        return out.toString();
    }

    // ------------------------------------------------------------------------------------------------ parts

    private static List<String> definition(JsonNode c, boolean full) {
        List<String> def = new ArrayList<>();
        def.add(c.path("type").asString() + (c.has("enum") ? " (enum)" : ""));
        if (c.path("not_null").asBoolean(false)) {
            def.add("not null");
        }
        if (full && c.has("default")) {
            def.add("default " + c.path("default").asString());
        }
        if (c.has("generated")) {
            def.add("generated as " + c.path("generated").asString());
        }
        return def;
    }

    private static String role(Map<String, JsonNode> labels) {
        JsonNode role = labels.get("role");
        if (role == null || !role.isString()) {
            return null;
        }
        JsonNode sub = labels.get("timestamp_role");
        return words(role.asString()) + (sub != null && sub.isString() ? " (" + words(sub.asString()) + ")" : "");
    }

    private static Optional<String> statsLine(JsonNode facts) {
        List<String> parts = new ArrayList<>();
        if (facts.has("null_fraction")) {
            parts.add("nulls " + pct(value(facts, "null_fraction")));
        }
        if (facts.has("distinct_count")) {
            parts.add("distinct ~" + num(value(facts, "distinct_count")));
        }
        if (facts.has("value_range")) {
            JsonNode v = value(facts, "value_range");
            parts.add("range " + scalar(v.path("min")) + " .. " + scalar(v.path("max")));
        }
        return parts.isEmpty() ? Optional.empty() : Optional.of("stats: " + String.join(", ", parts));
    }

    private static Optional<String> aliases(JsonNode valueAliases) {
        if (valueAliases == null || !valueAliases.isArray()) {
            return Optional.empty();
        }
        List<String> parts = new ArrayList<>();
        for (JsonNode a : valueAliases) {
            if (!a.path("aliases").isEmpty()) {
                parts.add(scalar(a.path("value")) + " = " + join(a.path("aliases"), JsonNode::asString, ", "));
            }
        }
        return parts.isEmpty() ? Optional.empty() : Optional.of(String.join("; ", parts));
    }

    private static String key(JsonNode k) {
        return (k.path("kind").asString().equals("primary_key") ? "PK" : "UNIQUE")
               + " (" + join(k.path("columns"), JsonNode::asString, ", ") + ")"
               + (k.path("predicate").isString() ? " WHERE " + k.path("predicate").asString() : "");
    }

    private static String keyMembership(JsonNode k) {
        String kind = k.path("kind").asString().equals("primary_key") ? "PK" : "UNIQUE";
        String where = k.path("predicate").isString() ? " WHERE " + k.path("predicate").asString() : "";
        return k.path("columns").size() == 1 ? kind + where
                : kind + " (" + join(k.path("columns"), JsonNode::asString, ", ") + ")" + where;
    }

    private static String checkDefinition(JsonNode c) {
        return c.path("definition").asString().replaceFirst("^CHECK \\((.*)\\)( NOT VALID)?$", "$1");
    }

    private static String outgoing(JsonNode g) {
        return cols(g.path("columns")) + " -> " + side(g.path("parent")) + edgeTail(g);
    }

    private static String incoming(JsonNode g) {
        return side(g.path("child")) + " -> " + cols(g.path("columns")) + edgeTail(g);
    }

    /** {@code  (N:1, declared)}, plus the status when not active and a polymorphic condition / jsonb path / note. */
    private static String edgeTail(JsonNode g) {
        List<String> parts = new ArrayList<>();
        parts.add(switch (g.path("cardinality").asString()) {
            case "many_to_one" -> "N:1";
            case "one_to_one" -> "1:1";
            default -> g.path("cardinality").asString("");
        });
        parts.add(g.path("kind").asString());
        if (!g.path("status").asString().equals("active")) {
            parts.add(g.path("status").asString());
        }
        if (g.has("note")) {
            parts.add(g.path("note").asString());
        }
        parts.removeIf(String::isEmpty);
        return " (" + String.join(", ", parts) + ")";
    }

    private static String side(JsonNode s) {
        if (!s.hasNonNull("relation")) {
            return "(outside the database)";
        }
        return s.path("schema").asString() + "." + s.path("relation").asString() + " " + cols(s.path("columns"));
    }

    private static String cols(JsonNode columns) {
        return columns.size() == 1 ? columns.get(0).asString() : "(" + join(columns, JsonNode::asString, ", ") + ")";
    }

    /**
     * The edges of a table, rejected ones left out. A column takes part in an outgoing edge as one of its child
     * columns, in an incoming edge as one of its parent columns (a self-reference is both, on different columns).
     */
    record Edges(List<JsonNode> out, List<JsonNode> in) {

        static Edges of(JsonNode relationships) {
            List<JsonNode> out = new ArrayList<>();
            List<JsonNode> in = new ArrayList<>();
            relationships.path("outgoing").forEach(g -> {
                if (!g.path("status").asString().equals("rejected")) {
                    out.add(g);
                }
            });
            relationships.path("incoming").forEach(g -> {
                if (!g.path("status").asString().equals("rejected")) {
                    in.add(g);
                }
            });
            return new Edges(out, in);
        }

        List<JsonNode> outOf(JsonNode column) {
            return on(out, column);
        }

        List<JsonNode> inOf(JsonNode column) {
            return on(in, column);
        }

        private static List<JsonNode> on(List<JsonNode> edges, JsonNode column) {
            String name = column.path("name").asString();
            return edges.stream().filter(g -> {
                for (JsonNode c : g.path("columns")) {
                    if (c.asString().equals(name)) {
                        return true;
                    }
                }
                return false;
            }).toList();
        }
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private static JsonNode value(JsonNode facts, String field) {
        return facts.path(field).path("value");
    }

    private static Optional<String> text(JsonNode v) {
        return v != null && v.isString() && !v.asString().isBlank() ? Optional.of(oneLine(v.asString()))
                : Optional.empty();
    }

    private static Optional<String> list(JsonNode v) {
        if (v == null || !v.isArray() || v.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(join(v, JsonNode::asString, ", "));
    }

    private static List<String> prepend(String first, List<String> rest) {
        List<String> all = new ArrayList<>();
        all.add(first);
        all.addAll(rest);
        return all;
    }

    private static String words(String key) {
        return key.replace('_', ' ');
    }

    private static String valueList(JsonNode pairs) {
        return join(pairs, p -> scalar(p.get(0)) + " " + pct(p.get(1)), ", ");
    }

    private static String scalar(JsonNode v) {
        if (v == null || v.isNull() || v.isMissingNode()) {
            return "null";
        }
        return v.isString() ? v.asString() : v.isNumber() ? num(v) : v.toString();
    }

    private static String num(JsonNode v) {
        if (v.isIntegralNumber()) {
            return Long.toString(v.asLong());
        }
        if (v.isNumber()) {
            return plain(v.asDouble());
        }
        return v.asString();
    }

    private static String plain(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) {
            return Double.toString(d);
        }
        return new BigDecimal(Double.toString(d)).stripTrailingZeros().toPlainString();
    }

    private static String pct(JsonNode share) {
        double p = share.asDouble(0) * 100;
        if (p == 0 || p >= 1) {
            return Math.round(p) + "%";
        }
        return plain(Math.round(p * 10) / 10.0) + "%";
    }

    private static String oneLine(String s) {
        return s.strip().replaceAll("\\s+", " ");
    }

    private static <T> String join(Iterable<T> items, Function<T, String> f, String sep) {
        List<String> parts = new ArrayList<>();
        items.forEach(i -> parts.add(f.apply(i)));
        return String.join(sep, parts);
    }

    private static final class Lines {
        private final StringBuilder sb = new StringBuilder();

        void add(String line) {
            sb.append(line).append('\n');
        }

        void blank() {
            sb.append('\n');
        }

        @Override
        public String toString() {
            return sb.toString();
        }
    }
}
