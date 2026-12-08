package com.rmrx.delvequery.chat.agent.tool;

import static com.rmrx.delvequery.document.Documents.SEARCH_DOCUMENT;
import static com.rmrx.delvequery.document.Documents.VECTOR;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.chat.agent.ChatAgentProperties;
import com.rmrx.delvequery.document.Documents.DocType;
import com.rmrx.delvequery.document.Embedder;
import com.rmrx.delvequery.persistence.Databases;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * {@code search_tables}: vector search over the embedded table and column documents of the active datasource, rolled
 * up to tables. A table ranks by its best document (its own or one of its columns'), so a question naming an
 * attribute finds the table holding it. Each table comes with its own embedded text (name, grain, description,
 * synonyms) so the agent can choose without reading every card.
 */
@Component
public class SearchTablesTool implements ChatTool {

    static final String NAME = "search_tables";

    /** Below this cosine similarity a match is weak (seen on the dev seed: right tables score ~0.35–0.6). */
    static final double WEAK = 0.3;

    /** Matched columns shown per table at most. */
    static final int MAX_COLUMNS = 5;

    private static final String NEAREST = """
            SELECT doc_type, schema_name, relation_name, column_name,
                   1 - (embedding OPERATOR(delveq.<=>) CAST(:q AS %1$s)) AS score
            FROM %2$s WHERE datasource = :datasource
            ORDER BY embedding OPERATOR(delveq.<=>) CAST(:q AS %1$s)
            LIMIT :limit
            """.formatted(VECTOR, SEARCH_DOCUMENT);

    private static final String TABLE_TEXTS = """
            SELECT schema_name, relation_name, embedding_text FROM %s
            WHERE datasource = :datasource AND doc_type = :table
              AND schema_name || '.' || relation_name = ANY (:tables)
            """.formatted(SEARCH_DOCUMENT);

    private final Databases databases;
    private final Embedder embedder;
    private final ChatAgentProperties.Search props;

    public SearchTablesTool(Databases databases, Embedder embedder, ChatAgentProperties props) {
        this.databases = databases;
        this.embedder = embedder;
        this.props = props.search();
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return """
                Finds the tables that can answer a question, by meaning (vector search). Searches one document per \
                table (name, grain, description, synonyms) and one per column (name, description, synonyms); \
                column matches are rolled up to their table, so a question naming an attribute ("shipping date", \
                "payment method") finds the table holding it. Returns tables best first with their similarity \
                score, the columns that matched, and the table's short description. Scores below %s are weak \
                matches. Start every question here; search again with other words (business terms, synonyms, the \
                entity rather than the measure) when nothing fits.""".formatted(WEAK);
    }

    @Override
    public String inputSchema() {
        return """
                {"type": "object",
                 "properties": {"query": {"type": "string",
                                          "description": "what to look for, in words: an entity, a measure, an attribute or the question itself"},
                                "k": {"type": "integer", "minimum": 1, "maximum": %d,
                                      "description": "tables to return, default %d"}},
                 "required": ["query"], "additionalProperties": false}""".formatted(props.maxK(), props.defaultK());
    }

    @Override
    public String activity(JsonNode args) {
        String q = args.path("query").asString("");
        return q.isBlank() ? "Searching tables" : "Searching tables for “" + q + "”";
    }

    @Override
    public ChatToolResult execute(JsonNode args) {
        String query = ChatToolArgs.text(args, "query");
        int k = Math.max(1, Math.min(props.maxK(), ChatToolArgs.optInt(args, "k", props.defaultK())));
        String datasource = databases.activeName();
        String vector = Embedder.literal(embedder.embed(query));
        List<Hit> hits = databases.app().query(NEAREST,
                Map.of("q", vector, "datasource", datasource, "limit", Math.max(k, props.documents())),
                (rs, n) -> new Hit(rs.getString("doc_type"), rs.getString("schema_name"),
                        rs.getString("relation_name"), rs.getString("column_name"), rs.getDouble("score")));
        if (hits.isEmpty()) {
            return ChatToolResult.text("No documents to search: Document Generation has not run for this database.");
        }

        Map<String, Table> tables = new LinkedHashMap<>();
        for (Hit h : hits) {
            Table t = tables.computeIfAbsent(h.schema() + "." + h.relation(), q -> new Table(q, h.score()));
            if (DocType.TABLE.key().equals(h.docType())) {
                t.tableScore = h.score();
            } else if (t.columns.size() < MAX_COLUMNS) {
                t.columns.add(h.column() + " " + score(h.score()));
            }
        }
        List<Table> top = tables.values().stream().limit(k).toList();
        Map<String, String> texts = new LinkedHashMap<>();
        databases.app().query(TABLE_TEXTS, Map.of("datasource", datasource, "table", DocType.TABLE.key(),
                        "tables", top.stream().map(Table::qualified).toArray(String[]::new)),
                (rs, n) -> texts.put(rs.getString("schema_name") + "." + rs.getString("relation_name"),
                        rs.getString("embedding_text")));

        StringBuilder out = new StringBuilder("Tables for \"" + query + "\" (best first; score = cosine similarity, "
                                              + "below " + WEAK + " is weak):\n");
        int i = 1;
        for (Table t : top) {
            List<String> matched = new ArrayList<>();
            if (t.tableScore != null) {
                matched.add("table " + score(t.tableScore));
            }
            if (!t.columns.isEmpty()) {
                matched.add("columns " + String.join(", ", t.columns));
            }
            out.append(i++).append(". ").append(t.qualified()).append("  ").append(score(t.best()))
                    .append(t.best() < WEAK ? " (weak)" : "").append("  · matched: ").append(String.join("; ", matched))
                    .append('\n');
            String text = texts.get(t.qualified());
            if (text != null) {
                text.lines().skip(1).filter(l -> !l.isBlank()).forEach(l -> out.append("   ").append(l).append('\n'));
            }
        }
        return ChatToolResult.text(out.toString());
    }

    private static String score(double s) {
        return "%.2f".formatted(s);
    }

    record Hit(String docType, String schema, String relation, String column, double score) {
    }

    /** One table of the roll-up; ranked by its first (best) document. */
    private static final class Table {
        private final String qualified;
        private final double best;
        private Double tableScore;
        private final List<String> columns = new ArrayList<>();

        Table(String qualified, double best) {
            this.qualified = qualified;
            this.best = best;
        }

        String qualified() {
            return qualified;
        }

        double best() {
            return best;
        }
    }
}
