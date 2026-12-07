package com.rmrx.delvequery.metadata.agent.tool;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Keyed;
import tools.jackson.databind.JsonNode;

/** Reads a tool's arguments; every problem becomes a {@link ToolRefusal} the agent can act on. */
final class ToolArgs {

    private ToolArgs() {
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

    static Double optDouble(JsonNode args, String name) {
        JsonNode v = args.path(name);
        if (v.isMissingNode() || v.isNull()) {
            return null;
        }
        if (!v.isNumber()) {
            throw new ToolRefusal("Argument '" + name + "' must be a number.");
        }
        return v.asDouble();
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

    static List<String> requiredTexts(JsonNode args, String name) {
        List<String> out = texts(args, name);
        if (out.isEmpty()) {
            throw new ToolRefusal("Argument '" + name + "' must name at least one item.");
        }
        return out;
    }

    /** A vocabulary value given in its stored form ({@code polymorphic}); the refusal lists the allowed ones. */
    static <E extends Enum<E> & Keyed> E vocabulary(JsonNode args, String name, Class<E> type) {
        String value = text(args, name);
        for (E e : type.getEnumConstants()) {
            if (e.key().equals(value.toLowerCase(Locale.ROOT))) {
                return e;
            }
        }
        throw new ToolRefusal("Argument '" + name + "' must be one of " + keys(type) + ", not '" + value + "'.");
    }

    static <E extends Enum<E> & Keyed> List<String> keys(Class<E> type) {
        List<String> out = new ArrayList<>();
        for (E e : type.getEnumConstants()) {
            out.add(e.key());
        }
        return out;
    }
}
