package com.rmrx.delvequery.document;

import static com.rmrx.delvequery.document.Documents.SEARCH_DOCUMENT;
import static com.rmrx.delvequery.document.Documents.VECTOR;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.persistence.Databases;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Manual smoke test of vector search over the generated documents (not the assistant's tool, which comes later):
 * embeds questions with the real embedding model and prints, per question, the top documents and the tables they
 * roll up to (a table scores its best document). Calls OpenAI, so it runs only with
 * {@code DELVEQ_RETRIEVAL_SMOKE=1}, after Document Generation ran on the dev database. Read the output; it asserts
 * nothing about ranking.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "DELVEQ_RETRIEVAL_SMOKE", matches = "1")
class RetrievalSmokeDevTest {

    private static final String SEARCH = """
            SELECT doc_type, relation_name, column_name,
                   1 - (embedding OPERATOR(delveq.<=>) CAST(:q AS %s)) AS score
            FROM %s WHERE datasource = :ds
            ORDER BY embedding OPERATOR(delveq.<=>) CAST(:q AS %s) LIMIT 15
            """.formatted(VECTOR, SEARCH_DOCUMENT, VECTOR);

    record Hit(String docType, String relationName, String columnName, double score) {
    }

    @Autowired Embedder embedder;
    @Autowired Databases databases;

    @Test
    void printsTopHits() {
        String questions = System.getenv().getOrDefault("DELVEQ_RETRIEVAL_QUESTIONS", "");
        List<String> qs = questions.isBlank() ? List.of(
                "total revenue in the last 6 months",
                "customer email addresses",
                "when was each order shipped",
                "how many units of each product were sold",
                "history of order status changes",
                "current price of a product",
                "which customers are active",
                "how long is the warranty of a product",
                "orders paid with paypal",
                "customers from Germany",
                "average basket size",
                "customer_id",
                "sku")
                : List.of(questions.split("\\|"));
        StringBuilder out = new StringBuilder();
        for (String q : qs) {
            String vector = Embedder.literal(embedder.embed(q));
            List<Hit> hits = databases.app().query(SEARCH, Map.of("q", vector, "ds", databases.activeName()),
                    (rs, n) -> new Hit(rs.getString(1), rs.getString(2), rs.getString(3), rs.getDouble(4)));
            Map<String, List<String>> tables = new LinkedHashMap<>();
            for (Hit h : hits) {
                tables.computeIfAbsent(h.relationName(), t -> new ArrayList<>())
                        .add((h.columnName() == null ? "(table)" : h.columnName()) + " " + "%.3f".formatted(h.score()));
            }
            out.append("\nQ: ").append(q).append('\n');
            tables.entrySet().stream().limit(5).forEach(e ->
                    out.append("   ").append(e.getKey()).append(": ").append(String.join(", ", e.getValue()))
                            .append('\n'));
        }
        System.out.println(out);
    }
}
