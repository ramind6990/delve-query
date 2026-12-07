package com.rmrx.delvequery.metadata.packet;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import tools.jackson.databind.JsonNode;

/**
 * Renders a packet built by {@link PacketBuilder} as line text: the form the table agent reads. One line per item,
 * citable ids in brackets at the end, a confidence in parentheses only when below 1. Pure: no database.
 * <p>
 * Empty parts are left out, except where the absence is information for the agent: {@code keys: none},
 * {@code out: none declared}, {@code in: none declared}, {@code query joins: none observed},
 * {@code activity: not seen in queries}, {@code usual filters: none}, a column's {@code usage: none} (table queried,
 * column never) and {@code values: hidden} (values exist but exposure withholds them).
 * A fact field without a formatter is still rendered, as compact JSON, so no fact is ever dropped silently.
 */
public final class PacketText {

    /** Most shape masks shown per column. */
    static final int MAX_MASKS = 3;

    private static final Set<String> TABLE_FIELDS = Set.of("comment", "table_keys", "row_count", "write_pattern",
            "query_activity", "usual_filters", "view_filters");

    private static final Set<String> COLUMN_FIELDS = Set.of("comment", "key_membership", "allowed_values",
            "common_values", "example_values", "null_fraction", "distinct_count", "cardinality_class", "value_range",
            "column_usage", "value_formats", "shape_masks", "text_length", "numeric_shape", "json_keys",
            "array_elements", "pii", "exposure");

    private PacketText() {
    }

    /**
     * Lines a caller adds to the rendered packet (the resolve run: the agent's earlier output and the humans'
     * answers). Every method may return nothing.
     */
    public interface Extras {

        /** After the table lines. */
        default List<String> table() {
            return List.of();
        }

        /** The heading of the columns section. */
        default String columnsHeading() {
            return "# COLUMNS";
        }

        /** After the block (or compact line) of a column. */
        default List<String> column(String name) {
            return List.of();
        }

        /** A last section after the columns, preceded by a blank line when not empty. */
        default List<String> tail() {
            return List.of();
        }
    }

    private static final Extras NONE = new Extras() {
    };

    /** The whole packet as text. */
    public static String render(JsonNode packet) {
        return render(packet, NONE);
    }

    /** The whole packet as text, with a caller's extra lines. */
    public static String render(JsonNode packet, Extras extras) {
        Lines out = new Lines();
        JsonNode header = packet.path("header");
        JsonNode table = packet.path("table");
        JsonNode facts = table.path("facts");
        boolean queried = facts.has("query_activity");
        boolean wide = header.path("wide").asBoolean(false);

        out.add("# TABLE %s.%s (%s · %s columns%s)".formatted(header.path("schema").asString(),
                header.path("relation").asString(), table.path("kind").asString(), header.path("columns").asString(),
                wide ? " · wide: compact columns, full block on request" : ""));
        tableLines(out, table, facts, queried);
        extras.table().forEach(out::add);

        out.blank();
        out.add("# RELATIONSHIPS");
        relationshipLines(out, packet.path("relationships"));

        out.blank();
        out.add(extras.columnsHeading());
        for (JsonNode column : packet.path("columns")) {
            if (wide) {
                out.add(compactColumn(column));
            } else {
                columnLines(out, column, queried);
            }
            extras.column(column.path("name").asString()).forEach(out::add);
        }
        List<String> tail = extras.tail();
        if (!tail.isEmpty()) {
            out.blank();
            tail.forEach(out::add);
        }
        return out.toString();
    }

    /**
     * One full column block as text (the wide-table tool). {@code tableQueried}: the table has query activity, so a
     * column without usage gets {@code usage: none}.
     */
    public static String renderColumn(JsonNode column, boolean tableQueried) {
        Lines out = new Lines();
        columnLines(out, column, tableQueried);
        return out.toString();
    }

    // ------------------------------------------------------------------------------------------------ table

    private static void tableLines(Lines out, JsonNode table, JsonNode facts, boolean queried) {
        if (table.has("partition_key")) {
            out.add("partitioned by " + table.path("partition_key").asString());
        }
        if (table.has("view_definition")) {
            out.add("definition: " + oneLine(table.path("view_definition").asString()));
        }
        fact(out, facts, "comment", v -> "comment: " + v.asString());

        Set<String> keyNames = new HashSet<>();
        if (facts.has("table_keys")) {
            JsonNode keys = facts.path("table_keys").path("value").path("keys");
            keys.forEach(k -> keyNames.add(k.path("name").asString()));
            out.add("keys: " + (keys.isEmpty() ? "none" : join(keys, PacketText::key, " · "))
                    + ref(facts.path("table_keys")));
        }

        List<String> size = new ArrayList<>();
        if (facts.has("row_count")) {
            size.add("rows: ~" + num(facts.path("row_count").path("value")) + ref(facts.path("row_count")));
        }
        if (facts.has("write_pattern")) {
            size.add("writes: " + facts.path("write_pattern").path("value").asString()
                     + ref(facts.path("write_pattern")));
        }
        if (!size.isEmpty()) {
            out.add(String.join(" · ", size));
        }

        if (queried) {
            JsonNode f = facts.path("query_activity");
            JsonNode v = f.path("value");
            long reads = v.path("read_calls").asLong();
            long writes = v.path("write_calls").asLong();
            String access = writes == 0 ? "read only" : reads == 0 ? "write only"
                    : reads + " read / " + writes + " write calls";
            out.add("activity: %s, %s (%s of all calls), %s%s".formatted(count(v.path("statements"), "statement"),
                    count(v.path("calls"), "call"), pct(v.path("call_share")), access, ref(f)));
        } else if (!table.path("kind").asString().equals("view")) {
            out.add("activity: not seen in queries");
        }
        fact(out, facts, "usual_filters", v -> v.path("filters").isEmpty()
                ? "usual filters: none (queried, never filtered)"
                : "usual filters (share of statements / calls): " + join(v.path("filters"), x ->
                        x.path("column").asString() + " " + x.path("predicate").asString() + " "
                        + pct(x.path("share_statements")) + " / " + pct(x.path("share_calls")), " · "));
        fact(out, facts, "view_filters", v -> "view filters: " + join(v.path("filters"), x ->
                x.path("relation").asString() + "." + x.path("column").asString() + " "
                + x.path("predicate").asString(), " · "));
        otherFacts(out, facts, TABLE_FIELDS);

        for (JsonNode i : table.path("indexes")) {
            if (keyNames.contains(i.path("name").asString())) {
                continue;
            }
            out.add("index %s %s%s (%s)%s".formatted(i.path("name").asString(), i.path("method").asString(),
                    i.path("unique").asBoolean(false) ? " unique" : "", join(i.path("columns"), JsonNode::asString, ", "),
                    i.has("predicate") ? " WHERE " + i.path("predicate").asString() : ""));
        }
        for (JsonNode c : table.path("checks")) {
            out.add(check(c));
        }
        if (table.has("sample")) {
            JsonNode s = table.path("sample");
            String how = s.has("error") ? "failed: " + oneLine(s.path("error").asString())
                    : switch (s.path("method").asString()) {
                        case "full" -> "whole table, " + num(s.path("rows_sampled")) + " rows";
                        case "head" -> "first " + num(s.path("rows_sampled")) + " rows";
                        default -> s.path("method").asString() + ", " + num(s.path("rows_sampled")) + " of ~"
                                   + num(s.path("row_estimate")) + " rows";
                    };
            out.add("sample: " + how + " [" + s.path("id").asString() + "]");
        }
    }

    private static String key(JsonNode k) {
        String kind = k.path("kind").asString().equals("primary_key") ? "PK" : "UNIQUE";
        return kind + " (" + join(k.path("columns"), JsonNode::asString, ", ") + ")"
               + (k.path("origin").asString().equals("index") ? " index " + k.path("name").asString() : "")
               + (k.path("predicate").isString() ? " WHERE " + k.path("predicate").asString() : "");
    }

    private static String check(JsonNode c) {
        String def = c.path("definition").asString().replaceFirst("^CHECK \\((.*)\\)( NOT VALID)?$", "$1");
        return "check %s: %s%s [%s]".formatted(c.path("constraint").asString(), def,
                c.path("validated").asBoolean(true) ? "" : " (NOT VALID)", c.path("id").asString());
    }

    // ------------------------------------------------------------------------------------------------ relationships

    private static void relationshipLines(Lines out, JsonNode rel) {
        if (rel.path("outgoing").isEmpty()) {
            out.add("out: none declared");
        }
        for (JsonNode g : rel.path("outgoing")) {
            out.add("out: %s -> %s, %s%s".formatted(cols(g.path("columns")), side(g.path("parent")), edgeTail(g),
                    " [" + g.path("id").asString() + "]"));
        }
        if (rel.path("incoming").isEmpty()) {
            out.add("in: none declared");
        }
        for (JsonNode g : rel.path("incoming")) {
            out.add("in: %s -> %s, %s%s".formatted(side(g.path("child")), cols(g.path("columns")), edgeTail(g),
                    " [" + g.path("id").asString() + "]"));
        }
        if (rel.path("query_joins").isEmpty()) {
            out.add("query joins: none observed");
        }
        for (JsonNode j : rel.path("query_joins")) {
            out.add("query join: %s = %s: %s, %s; %s [%s]".formatted(cols(j.path("columns")),
                    side(j.path("other")), count(j.path("statements"), "statement"), count(j.path("calls"), "call"),
                    j.path("join_types").properties().stream()
                            .map(e -> e.getKey() + " " + num(e.getValue())).collect(Collectors.joining(", ")),
                    j.path("id").asString()));
        }
        for (JsonNode j : rel.path("view_joins")) {
            out.add("view join: %s = %s, %s, in view %s.%s [%s]".formatted(cols(j.path("columns")),
                    side(j.path("other")), j.path("join_type").asString(), j.path("view").path("schema").asString(),
                    j.path("view").path("relation").asString(), j.path("id").asString()));
        }
        if (!rel.path("views").isEmpty()) {
            out.add("read by views: " + join(rel.path("views"),
                    v -> v.path("schema").asString() + "." + v.path("relation").asString(), ", "));
        }
    }

    private static String edgeTail(JsonNode g) {
        String cardinality = switch (g.path("cardinality").asString()) {
            case "many_to_one" -> "N:1";
            case "one_to_one" -> "1:1";
            default -> g.path("cardinality").asString();
        };
        List<String> parts = new ArrayList<>(List.of(cardinality, g.path("kind").asString()));
        if (!g.path("status").asString().equals("active")) {
            parts.add(g.path("status").asString());
        }
        if (g.path("confidence").asDouble(1) < 1) {
            parts.add(dec(g.path("confidence")));
        }
        if (g.has("note")) {
            parts.add(g.path("note").asString());
        }
        return String.join(", ", parts);
    }

    private static String side(JsonNode s) {
        return s.path("schema").asString() + "." + s.path("relation").asString() + " " + cols(s.path("columns"));
    }

    private static String cols(JsonNode columns) {
        return columns.size() == 1 ? columns.get(0).asString() : "(" + join(columns, JsonNode::asString, ", ") + ")";
    }

    // ------------------------------------------------------------------------------------------------ columns

    private static void columnLines(Lines out, JsonNode c, boolean tableQueried) {
        JsonNode facts = c.path("facts");
        List<String> def = new ArrayList<>();
        def.add(c.path("type").asString() + (c.has("enum") ? " (enum)" : ""));
        if (c.path("not_null").asBoolean(false)) {
            def.add("not null");
        }
        if (c.has("identity")) {
            def.add("identity");
        }
        if (c.has("default")) {
            def.add("default " + c.path("default").asString());
        }
        if (c.has("generated")) {
            def.add("generated as " + c.path("generated").asString());
        }
        out.add("## %s: %s%s".formatted(c.path("name").asString(), String.join(", ", def), idRef(c)));

        fact(out, facts, "comment", v -> "comment: " + v.asString());
        Set<String> keyNames = new HashSet<>();
        fact(out, facts, "key_membership", v -> {
            v.path("keys").forEach(k -> keyNames.add(k.path("name").asString()));
            return "key: " + join(v.path("keys"), PacketText::keyMembership, " · ");
        });
        List<String> indexes = new ArrayList<>();
        for (JsonNode i : c.path("indexes")) {
            if (!keyNames.contains(i.path("name").asString())) {
                indexes.add(i.path("name").asString() + (i.path("position").asInt() > 1 ? " #" + i.path("position").asInt() : "")
                            + (i.path("partial").asBoolean(false) ? " partial" : ""));
            }
        }
        if (!indexes.isEmpty()) {
            out.add("indexes: " + String.join(", ", indexes));
        }
        fact(out, facts, "allowed_values", v -> "allowed: " + join(v.path("values"), JsonNode::asString, ", ")
                + " (" + v.path("source").asString().replace('_', '+')
                + (v.path("elements").asBoolean(false) ? ", per element" : "") + ")");
        for (JsonNode ch : c.path("checks")) {
            out.add(check(ch));
        }
        valueLines(out, facts);
        statsLine(out, facts);
        if (facts.has("column_usage")) {
            fact(out, facts, "column_usage", PacketText::usage);
        } else if (tableQueried) {
            out.add("usage: none");
        }
        fact(out, facts, "value_formats", v -> "formats: " + join(v.path("formats"),
                f -> f.path("format").asString() + " " + pct(f.path("share")), ", "));
        fact(out, facts, "shape_masks", v -> {
            List<String> masks = new ArrayList<>();
            v.path("masks").forEach(m -> masks.add(m.path("mask").asString() + " " + pct(m.path("share"))));
            String shown = String.join(", ", masks.subList(0, Math.min(MAX_MASKS, masks.size())));
            return "masks: " + shown + (masks.size() > MAX_MASKS ? ", …" : "")
                   + " (" + num(v.path("distinct")) + " distinct)";
        });
        fact(out, facts, "text_length", v -> "length: %s, median %s%s".formatted(
                num(v.path("min")).equals(num(v.path("max"))) ? num(v.path("min")) + " chars"
                        : num(v.path("min")) + "–" + num(v.path("max")) + " chars, median " + num(v.path("median")),
                count(v.path("median_words"), "word"), v.path("free_text").asBoolean(false) ? ", free text" : ""));
        fact(out, facts, "numeric_shape", PacketText::numbers);
        fact(out, facts, "json_keys", PacketText::jsonKeys);
        fact(out, facts, "array_elements", v -> "array elements: %s per row (%s–%s), %s%s distinct%s".formatted(
                num(v.path("per_row").path("median")), num(v.path("per_row").path("min")),
                num(v.path("per_row").path("max")), types(v.path("types")), num(v.path("distinct")),
                v.has("values") ? ", values " + valueList(v.path("values")) : ""));
        privacyLine(out, facts);
        otherFacts(out, facts, COLUMN_FIELDS);
        List<String> links = new ArrayList<>();
        c.path("edges").forEach(x -> links.add(x.asString()));
        c.path("joins").forEach(x -> links.add(x.asString()));
        if (!links.isEmpty()) {
            out.add("links: " + String.join(" ", links));
        }
    }

    private static String keyMembership(JsonNode k) {
        String kind = k.path("kind").asString().equals("primary_key") ? "PK" : "UNIQUE";
        String where = k.path("predicate").isString() ? " WHERE " + k.path("predicate").asString() : "";
        return k.path("columns").size() == 1 ? kind + where
                : kind + " #" + k.path("position").asInt() + " of " + cols(k.path("columns")) + where;
    }

    private static void valueLines(Lines out, JsonNode facts) {
        String exposure = facts.path("exposure").path("value").asString("");
        boolean shown = false;
        if (facts.has("common_values")) {
            fact(out, facts, "common_values", v -> "values: " + valueList(v.path("values"))
                    + (v.path("complete").asBoolean(false) ? " (complete)" : " (most common)"));
            shown = true;
        }
        if (facts.has("example_values")) {
            fact(out, facts, "example_values", v -> "examples: " + join(v.path("examples"),
                    x -> x.isString() ? x.asString() : x.toString(), " | "));
            shown = true;
        }
        if (!shown && (exposure.equals("shape_only") || exposure.equals("examples"))) {
            out.add("values: hidden (exposure " + exposure + ")");
        }
    }

    private static void statsLine(Lines out, JsonNode facts) {
        List<String> parts = new ArrayList<>();
        List<JsonNode> used = new ArrayList<>();
        Map<String, Function<JsonNode, String>> stats = new LinkedHashMap<>();
        stats.put("null_fraction", v -> "nulls " + pct(v));
        stats.put("distinct_count", v -> "distinct " + num(v));
        stats.put("cardinality_class", v -> v.asString() + " cardinality");
        stats.put("value_range", v -> "range " + scalar(v.path("min")) + " .. " + scalar(v.path("max")));
        stats.forEach((field, format) -> {
            if (facts.has(field)) {
                parts.add(format.apply(facts.path(field).path("value")));
                used.add(facts.path(field));
            }
        });
        if (!parts.isEmpty()) {
            out.add("stats: " + String.join(", ", parts) + confidenceSpan(used) + ids(used));
        }
    }

    private static String usage(JsonNode v) {
        List<String> parts = new ArrayList<>();
        for (String clause : List.of("filter", "join", "group_by", "order_by")) {
            JsonNode u = v.path(clause);
            if (u.path("statements").asLong() > 0) {
                parts.add(clause.replace('_', ' ') + " " + num(u.path("statements")) + " st / "
                          + num(u.path("calls")) + " calls"
                          + (clause.equals("filter") ? " (" + pct(v.path("filter_share")) + " of statements)" : ""));
            }
        }
        return "usage: " + (parts.isEmpty() ? "none" : String.join(", ", parts));
    }

    private static String numbers(JsonNode v) {
        List<String> parts = new ArrayList<>();
        parts.add(num(v.path("min")) + " .. " + num(v.path("max")) + ", median " + num(v.path("median"))
                  + ", p95 " + num(v.path("p95")));
        double integers = v.path("integer_share").asDouble(0);
        parts.add(integers >= 1 ? "integers" : "integers " + pct(v.path("integer_share")));
        if (v.path("max_decimals").asInt() > 0) {
            parts.add("max " + v.path("max_decimals").asInt() + " decimals");
        }
        share(parts, v, "negative_share", "negative");
        share(parts, v, "zero_share", "zero");
        share(parts, v, "multiple_of_100_share", "multiples of 100");
        return "numbers: " + String.join(", ", parts);
    }

    private static void share(List<String> parts, JsonNode v, String field, String label) {
        if (v.path(field).asDouble(0) > 0) {
            parts.add(label + " " + pct(v.path(field)));
        }
    }

    private static String jsonKeys(JsonNode v) {
        List<String> paths = new ArrayList<>();
        for (JsonNode p : v.path("paths")) {
            StringBuilder s = new StringBuilder(p.path("path").asString()).append(' ').append(types(p.path("types")));
            p.path("formats").propertyNames().forEach(f -> s.append(' ').append(f));
            if (p.has("pii")) {
                s.append(" PII ").append(p.path("pii").asString());
            }
            s.append(' ').append(pct(p.path("share")));
            if (p.has("values")) {
                s.append(" {").append(valueList(p.path("values"))).append('}');
            }
            paths.add(s.toString());
        }
        long hidden = v.path("hidden_paths").asLong(0);
        return "json keys: " + String.join(" · ", paths) + (hidden > 0 ? " · +" + hidden + " dynamic keys hidden" : "");
    }

    private static void privacyLine(Lines out, JsonNode facts) {
        if (!facts.has("pii") && !facts.has("exposure")) {
            return;
        }
        List<JsonNode> used = new ArrayList<>();
        List<String> parts = new ArrayList<>();
        if (facts.has("pii")) {
            JsonNode v = facts.path("pii").path("value");
            parts.add(v.path("pii").asBoolean(false) ? "PII " + join(v.path("kinds"), JsonNode::asString, ", ") : "no PII");
            used.add(facts.path("pii"));
        }
        if (facts.has("exposure")) {
            parts.add("exposure " + facts.path("exposure").path("value").asString());
            used.add(facts.path("exposure"));
        }
        out.add("privacy: " + String.join(", ", parts) + confidenceSpan(used) + ids(used));
    }

    /** One line per column of a wide table, from its compact block. */
    private static String compactColumn(JsonNode c) {
        List<String> parts = new ArrayList<>();
        parts.add(c.path("type").asString() + (c.has("enum") ? " (enum)" : ""));
        if (c.path("not_null").asBoolean(false)) {
            parts.add("not null");
        }
        if (c.has("key")) {
            parts.add(join(c.path("key"), k -> k.asString().equals("primary_key") ? "PK" : "UNIQUE", "+"));
        }
        if (c.has("cardinality")) {
            parts.add(c.path("cardinality").asString() + " cardinality");
        }
        if (c.has("null_fraction")) {
            parts.add("nulls " + pct(c.path("null_fraction")));
        }
        if (c.has("allowed_values")) {
            parts.add(num(c.path("allowed_values")) + " allowed values");
        }
        if (c.has("format")) {
            parts.add("format " + c.path("format").asString());
        }
        if (c.has("pii")) {
            parts.add("PII " + join(c.path("pii"), JsonNode::asString, ", "));
        }
        if (c.has("exposure")) {
            parts.add("exposure " + c.path("exposure").asString());
        }
        List<String> links = new ArrayList<>();
        c.path("edges").forEach(x -> links.add(x.asString()));
        c.path("joins").forEach(x -> links.add(x.asString()));
        if (!links.isEmpty()) {
            parts.add("links " + String.join(" ", links));
        }
        return "- %s: %s".formatted(c.path("name").asString(), String.join(", ", parts));
    }

    // ------------------------------------------------------------------------------------------------ helpers

    /** Adds one line for fact {@code field} when present: the formatted value, its confidence and id. */
    private static void fact(Lines out, JsonNode facts, String field, Function<JsonNode, String> format) {
        if (facts.has(field)) {
            out.add(format.apply(facts.path(field).path("value")) + ref(facts.path(field)));
        }
    }

    /** Facts without a formatter: {@code field: <compact JSON>}. */
    private static void otherFacts(Lines out, JsonNode facts, Set<String> known) {
        for (String field : facts.propertyNames()) {
            if (!known.contains(field)) {
                out.add(field.replace('_', ' ') + ": " + facts.path(field).path("value").toString()
                        + ref(facts.path(field)));
            }
        }
    }

    /** {@code " (0.8) [f12]"}: confidence only when present (below 1). */
    private static String ref(JsonNode fact) {
        return (fact.has("confidence") ? " (" + dec(fact.path("confidence")) + ")" : "")
               + " [" + fact.path("id").asString() + "]";
    }

    private static String idRef(JsonNode node) {
        return node.has("id") ? " [" + node.path("id").asString() + "]" : "";
    }

    private static String ids(List<JsonNode> facts) {
        return " [" + facts.stream().map(f -> f.path("id").asString()).collect(Collectors.joining(" ")) + "]";
    }

    /** {@code " (0.7)"} or {@code " (0.7–0.9)"} over the facts' confidences; empty when all are 1. */
    private static String confidenceSpan(List<JsonNode> facts) {
        double min = 1;
        double max = 0;
        for (JsonNode f : facts) {
            double c = f.path("confidence").asDouble(1);
            min = Math.min(min, c);
            max = Math.max(max, c);
        }
        if (min >= 1) {
            return "";
        }
        return min == max ? " (" + plain(min) + ")" : " (" + plain(min) + "–" + plain(max) + ")";
    }

    private static String valueList(JsonNode pairs) {
        return join(pairs, p -> scalar(p.get(0)) + " " + pct(p.get(1)), ", ");
    }

    private static String types(JsonNode types) {
        return String.join("/", types.propertyNames());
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

    /** {@code "1 call"}, {@code "61 calls"}. */
    private static String count(JsonNode n, String word) {
        return num(n) + " " + word + (n.asLong() == 1 ? "" : "s");
    }

    private static String dec(JsonNode v) {
        return plain(v.asDouble());
    }

    private static String plain(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) {
            return Double.toString(d);
        }
        return new BigDecimal(Double.toString(d)).stripTrailingZeros().toPlainString();
    }

    /** A 0..1 share as a percentage: whole percent, one decimal below 1 %. */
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

    /** Lines with single blank separators. */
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
