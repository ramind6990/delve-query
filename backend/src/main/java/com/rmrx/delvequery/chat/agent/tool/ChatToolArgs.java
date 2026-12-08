package com.rmrx.delvequery.chat.agent.tool;

import java.util.ArrayList;
import java.util.List;

import com.rmrx.delvequery.metadata.agent.tool.ToolRefusal;
import tools.jackson.databind.JsonNode;

/** Reads a chat tool's arguments; every problem becomes a {@link ToolRefusal} the agent can act on. */
final class ChatToolArgs {

    private ChatToolArgs() {
    }

    /** A table named by {@code schema} + {@code relation}. */
    record TableRef(String schema, String relation) {

        String qualified() {
            return schema + "." + relation;
        }
    }

    static String text(JsonNode args, String name) {
        String value = optText(args, name);
        if (value == null) {
            throw new ToolRefusal("Argument '" + name + "' is required.");
        }
        return value;
    }

    /** Null when missing, null or blank. */
    static String optText(JsonNode args, String name) {
        JsonNode v = args.path(name);
        if (v.isMissingNode() || v.isNull()) {
            return null;
        }
        if (!v.isString() && !v.isNumber() && !v.isBoolean()) {
            throw new ToolRefusal("Argument '" + name + "' must be a string.");
        }
        String s = v.asString().strip();
        return s.isEmpty() ? null : s;
    }

    static int optInt(JsonNode args, String name, int fallback) {
        JsonNode v = args.path(name);
        if (v.isMissingNode() || v.isNull()) {
            return fallback;
        }
        if (!v.canConvertToInt()) {
            throw new ToolRefusal("Argument '" + name + "' must be an integer.");
        }
        return v.asInt();
    }

    /** A list of strings; a single string is accepted as a list of one. Empty when missing. */
    static List<String> texts(JsonNode args, String name) {
        JsonNode v = args.path(name);
        List<String> out = new ArrayList<>();
        if (v.isMissingNode() || v.isNull()) {
            return out;
        }
        if (v.isString()) {
            out.add(v.asString().strip());
            return out;
        }
        if (!v.isArray()) {
            throw new ToolRefusal("Argument '" + name + "' must be a list of strings.");
        }
        for (JsonNode x : v) {
            if (!x.isString() || x.asString().isBlank()) {
                throw new ToolRefusal("Argument '" + name + "' must hold non-empty strings only.");
            }
            out.add(x.asString().strip());
        }
        return out;
    }

    /** The table the arguments name, for a progress message; never throws. */
    static String describe(JsonNode args) {
        String schema = args.path("schema").asString("");
        String relation = args.path("relation").asString("");
        if (relation.isBlank()) {
            return "a table";
        }
        return schema.isBlank() ? relation : schema + "." + relation;
    }

    /**
     * {@code schema} and {@code relation}. Lenient on one common slip: a qualified {@code relation}
     * ({@code public.orders}) without a schema is split.
     */
    static TableRef table(JsonNode args) {
        String schema = optText(args, "schema");
        String relation = text(args, "relation");
        if (schema == null) {
            int dot = relation.indexOf('.');
            if (dot <= 0 || dot == relation.length() - 1) {
                throw new ToolRefusal("Argument 'schema' is required (e.g. schema \"public\", relation \"orders\").");
            }
            schema = relation.substring(0, dot);
            relation = relation.substring(dot + 1);
        }
        return new TableRef(schema, relation);
    }
}
