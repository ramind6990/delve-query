package com.rmrx.delvequery.metadata.agent.output;

import java.util.List;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.ColumnRole;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Keyed;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.TableType;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.TimestampRole;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * JSON schema of {@link TableAgentOutput}, in the strict form OpenAI structured outputs require: every property
 * required, no additional properties, optional values as nullable types. Vocabularies come from the Java enums, so
 * the schema follows them.
 */
@Component
public class OutputSchema {

    /** Table fields that can be pending (asked a human). */
    public static final List<String> TABLE_FIELDS = List.of("table_type", "grain", "description", "synonyms",
            "soft_delete", "history", "tenant_key", "key_columns");

    /** Column fields that can be pending. */
    public static final List<String> COLUMN_FIELDS = List.of("role", "timestamp_role", "description", "synonyms",
            "value_aliases");

    private final ObjectMapper json;

    public OutputSchema(ObjectMapper json) {
        this.json = json;
    }

    public String json() {
        ObjectNode root = object();
        ObjectNode props = (ObjectNode) root.get("properties");
        props.set("table", table());
        props.set("columns", array(column(), "one item per column of the table, each column exactly once"));
        return required(root).toString();
    }

    private ObjectNode table() {
        ObjectNode t = object();
        ObjectNode p = (ObjectNode) t.get("properties");
        p.set("table_type", nullable(enumOf(TableType.values()), "what kind of table"));
        p.set("grain", nullable(text(), "what one row represents, e.g. 'one row per subscription; a user may have many'"));
        p.set("description", nullable(text(), "what the table holds, in business terms"));
        p.set("synonyms", nullable(array(text(), "other names people use for it"), null));
        ObjectNode soft = object();
        ((ObjectNode) soft.get("properties")).set("column", text());
        ((ObjectNode) soft.get("properties")).set("deleted_when", text("condition of a deleted row, e.g. deleted_at IS NOT NULL"));
        p.set("soft_delete", nullable(required(soft), "null = no soft-delete marker"));
        ObjectNode history = object();
        ((ObjectNode) history.get("properties")).set("pattern", text("e.g. validity period, version number, snapshots, latest event per entity"));
        ((ObjectNode) history.get("properties")).set("current_row_filter", text("filter selecting current rows, e.g. valid_to IS NULL"));
        p.set("history", nullable(required(history), "null = no history or versioning pattern"));
        p.set("tenant_key", nullable(text(), "the tenant column; null = none"));
        p.set("key_columns", nullable(array(text(), "the columns that identify a row (usually the primary key)"), null));
        common(p);
        return required(t);
    }

    private ObjectNode column() {
        ObjectNode c = object();
        ObjectNode p = (ObjectNode) c.get("properties");
        p.set("name", text());
        p.set("role", nullable(enumOf(ColumnRole.values()), null));
        p.set("timestamp_role", nullable(enumOf(TimestampRole.values()), "for role timestamp only, else null"));
        p.set("description", nullable(text(), "what the column means and anything needed to use it correctly in SQL, from evidence"));
        p.set("synonyms", nullable(array(text(), "only where meaningful"), null));
        ObjectNode alias = object();
        ((ObjectNode) alias.get("properties")).set("value", text());
        ((ObjectNode) alias.get("properties")).set("aliases", array(text(), null));
        p.set("value_aliases", nullable(array(required(alias), "categorical columns with visible values"), null));
        common(p);
        return required(c);
    }

    private void common(ObjectNode p) {
        ObjectNode conf = json.createObjectNode();
        conf.put("type", "number");
        conf.put("description", "0 to 1, honest");
        p.set("confidence", conf);
        p.set("evidence_ids", array(text(), "ids this item rests on (e…, f…, g…, q…)"));
        p.set("rationale", text("short: why, from which evidence"));
        ObjectNode pending = object();
        ((ObjectNode) pending.get("properties")).set("field", text("the field left null"));
        ((ObjectNode) pending.get("properties")).set("question_id", text("q… returned by escalate_to_human"));
        p.set("pending", array(required(pending), "fields asked to a human, left null"));
    }

    private ObjectNode object() {
        ObjectNode o = json.createObjectNode();
        o.put("type", "object");
        o.putObject("properties");
        o.put("additionalProperties", false);
        return o;
    }

    /** Marks every property required (strict mode). */
    private static ObjectNode required(ObjectNode o) {
        ArrayNode req = o.putArray("required");
        o.get("properties").propertyNames().forEach(req::add);
        return o;
    }

    private ObjectNode text() {
        return text(null);
    }

    private ObjectNode text(String description) {
        ObjectNode t = json.createObjectNode();
        t.put("type", "string");
        if (description != null) {
            t.put("description", description);
        }
        return t;
    }

    private ObjectNode array(ObjectNode items, String description) {
        ObjectNode a = json.createObjectNode();
        a.put("type", "array");
        a.set("items", items);
        if (description != null) {
            a.put("description", description);
        }
        return a;
    }

    private ObjectNode enumOf(Keyed[] values) {
        ObjectNode e = json.createObjectNode();
        e.put("type", "string");
        ArrayNode list = e.putArray("enum");
        for (Keyed v : values) {
            list.add(v.key());
        }
        return e;
    }

    /** Allows null: {@code "type": [t, "null"]}, and null in an enum. */
    private ObjectNode nullable(ObjectNode schema, String description) {
        String type = schema.get("type").asString();
        ArrayNode types = json.createArrayNode().add(type).add("null");
        schema.set("type", types);
        if (schema.has("enum")) {
            ((ArrayNode) schema.get("enum")).addNull();
        }
        if (description != null) {
            schema.put("description", description);
        }
        return schema;
    }
}
