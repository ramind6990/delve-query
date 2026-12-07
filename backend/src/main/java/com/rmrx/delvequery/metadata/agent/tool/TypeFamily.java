package com.rmrx.delvequery.metadata.agent.tool;

import java.util.Locale;

import tools.jackson.databind.JsonNode;

/** Comparable families of column types, for reference checks ({@code set_edge}, {@code compare_columns}). */
enum TypeFamily {
    INTEGER, DECIMAL, UUID, TEXT, TIME, BOOL, JSON, OTHER;

    /** Share of a text column's values in uuid format from which it counts as uuid. */
    static final double UUID_TEXT_SHARE = 0.9;

    /** The family of a type as {@code format_type} prints it. */
    static TypeFamily of(String type) {
        String t = type.toLowerCase(Locale.ROOT);
        if (t.matches("smallint|integer|bigint|int[248]?|smallserial|serial|bigserial")) {
            return INTEGER;
        }
        if (t.startsWith("numeric") || t.startsWith("decimal") || t.equals("real") || t.equals("double precision")) {
            return DECIMAL;
        }
        if (t.equals("uuid")) {
            return UUID;
        }
        if (t.equals("text") || t.startsWith("character") || t.startsWith("varchar") || t.startsWith("char")
            || t.equals("citext") || t.equals("name")) {
            return TEXT;
        }
        if (t.startsWith("timestamp") || t.equals("date") || t.startsWith("time")) {
            return TIME;
        }
        if (t.equals("boolean")) {
            return BOOL;
        }
        if (t.equals("json") || t.equals("jsonb")) {
            return JSON;
        }
        return OTHER;
    }

    /** True when a text column holds uuids (its top format is uuid for most values). */
    static boolean textHoldsUuid(CatalogLookup.ColumnInfo c) {
        JsonNode top = c.fact("value_formats").path("formats").path(0);
        return "uuid".equals(top.path("format").asString("")) && top.path("share").asDouble(0) >= UUID_TEXT_SHARE;
    }

    /**
     * Whether a child column can reference a parent column: same family (same type for {@code OTHER}, such as
     * enums), or uuid ↔ text when the text column's values are uuids.
     */
    static boolean compatible(CatalogLookup.ColumnInfo child, CatalogLookup.ColumnInfo parent) {
        TypeFamily a = of(child.type());
        TypeFamily b = of(parent.type());
        if (a == OTHER || b == OTHER) {
            return child.type().equals(parent.type());
        }
        if (a == b) {
            return true;
        }
        return (a == UUID && b == TEXT && textHoldsUuid(parent)) || (a == TEXT && b == UUID && textHoldsUuid(child));
    }
}
