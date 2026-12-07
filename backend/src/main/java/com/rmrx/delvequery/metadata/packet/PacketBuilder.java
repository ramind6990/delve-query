package com.rmrx.delvequery.metadata.packet;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Db;
import com.rmrx.delvequery.persistence.Rows;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Builds the table agent's input for one table: everything collected so far (catalog structure, facts, evidence,
 * declared edges) gathered into one JSON packet. Deterministic, read-only, from our database only.
 * <pre>
 * header         work order type, datasource, table, column count, wide flag
 * table          structure, table facts, indexes, multi-column CHECKs, sample
 * relationships  declared edges out / in, query joins, view joins, views reading it
 * columns        one block per column (compact blocks for a wide table)
 * </pre>
 * Every item that can be cited carries its id ({@code f} fact, {@code e} evidence, {@code g} edge).
 * Column exposure is enforced in {@link PacketQueries#COLUMNS}: no value leaves a column its exposure closes.
 * <p>
 * A table is <b>wide</b> when its full column blocks exceed {@link #WIDE_COLUMNS_CHARS} characters; its packet then
 * holds compact blocks only, and the agent reads a full block with {@link #column}.
 */
@Service
public class PacketBuilder {

    /** Full column blocks above this many characters (≈ 10k tokens) make the table wide. */
    public static final int WIDE_COLUMNS_CHARS = 40_000;

    static final String WORK_ORDER_TYPE = "harvest";

    private final Databases databases;
    private final ObjectMapper json;

    public PacketBuilder(Databases databases, ObjectMapper json) {
        this.databases = databases;
        this.json = json;
    }

    /** The packet of {@code schema.relation} in {@code datasource}; throws when the relation was not collected. */
    public ObjectNode build(String datasource, String schema, String relation) {
        return build(datasource, schema, relation, false);
    }

    /**
     * The packet; {@code compact} forces compact column blocks whatever the table's width (another table seen from
     * an agent's tool).
     */
    public ObjectNode build(String datasource, String schema, String relation, boolean compact) {
        return build(datasource, schema, relation, compact, false);
    }

    /** The packet with full column blocks whatever the table's width (Document Generation renders every column). */
    public ObjectNode buildFull(String datasource, String schema, String relation) {
        return build(datasource, schema, relation, false, true);
    }

    private ObjectNode build(String datasource, String schema, String relation, boolean compact, boolean full) {
        Db app = databases.app();
        Map<String, Object> params = params(datasource, schema, relation);
        Structure structure = structure(app, params);

        ArrayNode columns = (ArrayNode) read(app, PacketQueries.COLUMNS, params);
        int columnsChars = columns.toString().length();
        boolean wide = compact || !full && columnsChars > WIDE_COLUMNS_CHARS;

        ObjectNode packet = json.createObjectNode();
        ObjectNode header = packet.putObject("header");
        header.put("type", WORK_ORDER_TYPE);
        header.put("datasource", datasource);
        header.put("schema", schema);
        header.put("relation", relation);
        header.put("built_at", Instant.now().toString());
        header.put("columns", columns.size());
        header.put("wide", wide);

        ObjectNode table = (ObjectNode) json.readTree(structure.structure());
        table.setAll((ObjectNode) read(app, PacketQueries.TABLE, params));
        packet.set("table", table);
        packet.set("relationships", read(app, PacketQueries.RELATIONSHIPS, params));
        packet.set("columns", wide ? compact(columns) : columns);
        return packet;
    }

    /** The full block of one column (the wide-table tool); throws when the table or column is unknown. */
    public JsonNode column(String datasource, String schema, String relation, String column) {
        Db app = databases.app();
        Map<String, Object> params = params(datasource, schema, relation);
        structure(app, params);
        params.put("columnName", column);
        ArrayNode blocks = (ArrayNode) read(app, PacketQueries.COLUMNS, params);
        if (blocks.isEmpty()) {
            throw new NoSuchElementException("No column " + column + " in " + schema + "." + relation);
        }
        return blocks.get(0);
    }

    /** The packet as line text: the form the agent reads ({@link PacketText}). */
    public String text(String datasource, String schema, String relation) {
        return PacketText.render(build(datasource, schema, relation));
    }

    /** The packet as line text with one-line columns, whatever the table's width. */
    public String compactText(String datasource, String schema, String relation) {
        return PacketText.render(build(datasource, schema, relation, true));
    }

    /** One column's full block as line text (the wide-table tool). */
    public String columnText(String datasource, String schema, String relation, String column) {
        JsonNode block = column(datasource, schema, relation, column);
        Map<String, Object> params = params(datasource, schema, relation);
        structure(databases.app(), params);
        boolean queried = read(databases.app(), PacketQueries.TABLE, params).path("facts").has("query_activity");
        return PacketText.renderColumn(block, queried);
    }

    private static Map<String, Object> params(String datasource, String schema, String relation) {
        Map<String, Object> params = new HashMap<>(Vocabulary.PARAMS);
        params.put("datasource", datasource);
        params.put("schemaName", schema);
        params.put("relationName", relation);
        params.put("columnName", null);
        return params;
    }

    /** Resolves the relation (puts {@code relationId} into params) and returns its structure. */
    private static Structure structure(Db app, Map<String, Object> params) {
        List<Structure> found = app.query(PacketQueries.RELATION_STRUCTURE, params, Rows.of(Structure.class));
        if (found.isEmpty()) {
            throw new NoSuchElementException("No relation " + params.get("schemaName") + "."
                    + params.get("relationName") + " in " + params.get("datasource"));
        }
        params.put("relationId", found.getFirst().id());
        return found.getFirst();
    }

    private JsonNode read(Db app, String sql, Map<String, Object> params) {
        return json.readTree(app.query(sql, params, (rs, n) -> rs.getString(1)).getFirst());
    }

    /**
     * Compact blocks of a wide table: name, position, type, not null, enum, key kinds, cardinality class, null
     * fraction, exposure, PII kinds, top value format, and the edge / join ids. Everything else via {@link #column}.
     */
    private ArrayNode compact(ArrayNode columns) {
        ArrayNode out = json.createArrayNode();
        for (JsonNode c : columns) {
            ObjectNode b = out.addObject();
            copy(c, b, "name", "position", "type", "not_null", "array", "enum");
            JsonNode facts = c.path("facts");
            ArrayNode keys = json.createArrayNode();
            facts.path("key_membership").path("value").path("keys").forEach(k -> keys.add(k.path("kind")));
            if (!keys.isEmpty()) {
                b.set("key", keys);
            }
            putValue(b, "cardinality", facts.path("cardinality_class").path("value"));
            putValue(b, "null_fraction", facts.path("null_fraction").path("value"));
            putValue(b, "exposure", facts.path("exposure").path("value"));
            JsonNode pii = facts.path("pii").path("value");
            if (pii.path("pii").asBoolean(false)) {
                b.set("pii", pii.path("kinds"));
            }
            putValue(b, "format", facts.path("value_formats").path("value").path("formats").path(0).path("format"));
            if (facts.has("allowed_values")) {
                b.put("allowed_values", facts.path("allowed_values").path("value").path("values").size());
            }
            copy(c, b, "edges", "joins");
        }
        return out;
    }

    private static void copy(JsonNode from, ObjectNode to, String... fields) {
        for (String f : fields) {
            if (from.has(f)) {
                to.set(f, from.get(f));
            }
        }
    }

    private static void putValue(ObjectNode to, String field, JsonNode value) {
        if (!value.isMissingNode() && !value.isNull()) {
            to.set(field, value);
        }
    }

    record Structure(long id, String structure) {
    }
}
