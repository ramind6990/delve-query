package com.rmrx.delvequery.metadata.document;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import tools.jackson.databind.JsonNode;

/**
 * The text embedded for a table and for a column: short labelled sentences in a fixed order, one per line; a line
 * whose fact is missing is left out. Natural sentences match natural-language questions better than key/value text.
 * Both the raw identifier and its words appear. Not embedded: role (noise in the vector, kept as metadata), column
 * lists (each column has its own document), statistics and values.
 * <pre>
 * Table order_items (order items).                  View … / schema shown when not public
 * One row per product line of an order.             grain
 * Each line holds the product, quantity and price…  description
 * Also called: order lines, line items.             synonyms
 *
 * Column amount_cents (amount cents) of table payments.
 * Amount paid, in cents of the payment currency.    description (the table's own stays out)
 * Also called: payment amount, paid amount.         synonyms
 * </pre>
 */
final class EmbeddingTexts {

    private EmbeddingTexts() {
    }

    static String table(TableSource source) {
        Map<String, JsonNode> labels = source.labels().table();
        List<String> lines = new ArrayList<>();
        lines.add(sentence(kindWord(source.kind()) + " " + qualified(source.schema(), source.relation())));
        add(lines, labels.get("grain"));
        add(lines, labels.get("description"));
        synonyms(lines, labels.get("synonyms"));
        return String.join("\n", lines);
    }

    static String column(TableSource source, String column) {
        Map<String, JsonNode> labels = source.labels().column(column);
        List<String> lines = new ArrayList<>();
        String of = kindWord(source.kind()).toLowerCase(Locale.ROOT);
        lines.add(sentence("Column " + Identifiers.withWords(column) + " of " + of + " "
                           + qualified(source.schema(), source.relation())));
        add(lines, labels.get("description"));
        synonyms(lines, labels.get("synonyms"));
        return String.join("\n", lines);
    }

    private static String kindWord(String kind) {
        return switch (kind) {
            case "view" -> "View";
            case "materialized_view" -> "Materialized view";
            default -> "Table";
        };
    }

    /** {@code orders}, or {@code billing.invoices} when the schema is not {@code public}: a schema name says something. */
    private static String qualified(String schema, String relation) {
        String name = "public".equals(schema) ? relation : schema + "." + relation;
        return Identifiers.withWords(name);
    }

    private static void add(List<String> lines, JsonNode text) {
        if (text != null && text.isString() && !text.asString().isBlank()) {
            lines.add(sentence(text.asString().strip().replaceAll("\\s+", " ")));
        }
    }

    private static void synonyms(List<String> lines, JsonNode synonyms) {
        if (synonyms == null || !synonyms.isArray() || synonyms.isEmpty()) {
            return;
        }
        List<String> words = new ArrayList<>();
        synonyms.forEach(s -> words.add(s.asString()));
        lines.add("Also called: " + String.join(", ", words) + ".");
    }

    private static String sentence(String s) {
        return s.endsWith(".") || s.endsWith("!") || s.endsWith("?") ? s : s + ".";
    }
}
