package com.rmrx.delvequery.metadata.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.document.DocumentStore;
import com.rmrx.delvequery.document.Documents.ColumnCard;
import com.rmrx.delvequery.document.Documents.DocType;
import com.rmrx.delvequery.document.Documents.SearchDocument;
import com.rmrx.delvequery.document.Documents.TableCard;
import com.rmrx.delvequery.persistence.Databases;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Document Generation against the dev database (app :5440), without the embedding model: rendering reads the real
 * facts of {@code orders}; the store round trip writes under a throwaway datasource name, so the real documents are
 * never touched. Skipped when the dev database is not running.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIf("devDatabaseUp")
class DocumentDevDbTest {

    private static final String FAKE = "test-documents";

    static boolean devDatabaseUp() {
        try (Connection a = DriverManager.getConnection("jdbc:postgresql://localhost:5440/delveq", "delveq", "delveq")) {
            return a.isValid(2);
        } catch (Exception e) {
            return false;
        }
    }

    @Autowired TableSources sources;
    @Autowired DocumentStore store;
    @Autowired Databases databases;

    @AfterEach
    void cleanUp() {
        store.replace(FAKE, run(), List.of(), List.of(), List.of());
        databases.app().update("DELETE FROM delveq.document_run WHERE datasource = :ds", Map.of("ds", FAKE));
    }

    @Test
    void rendersEveryColumnOfARealTable() {
        TableSource s = sources.load(databases.activeName(), "public", "orders");
        String card = CardRenderer.table(s);
        int columns = s.packet().path("columns").size();
        assertThat(card).startsWith("# TABLE public.orders (" + columns + " columns)")
                .contains("# RELATIONSHIPS", "out: customer_id -> public.customers id (N:1, declared)", "# COLUMNS")
                .doesNotContainPattern("\\[[efg]\\d+\\]");
        assertThat(card.lines().filter(l -> l.startsWith("- "))).hasSize(columns);
        assertThat(EmbeddingTexts.table(s)).startsWith("Table orders.");
        assertThat(CardRenderer.column(s, s.packet().path("columns").get(0))).startsWith("## public.orders.");
    }

    @Test
    void storeReplacesAndReads() {
        long run = run();
        store.replace(FAKE, run,
                List.of(new TableCard(FAKE, "public", "t", "# TABLE public.t")),
                List.of(new ColumnCard(FAKE, "public", "t", "b", 2, "## b"), new ColumnCard(FAKE, "public", "t", "a", 1, "## a")),
                List.of(new SearchDocument(FAKE, DocType.TABLE, "public", "t", null, "Table t.", "{}", "m",
                        new float[] {0.5f, -1.25e-3f, 1f})));
        assertThat(store.card(FAKE, "public", "t")).map(TableCard::card).contains("# TABLE public.t");
        assertThat(store.columns(FAKE, "public", "t", null)).extracting(ColumnCard::columnName).containsExactly("a", "b");
        assertThat(store.columns(FAKE, "public", "t", List.of("b"))).extracting(ColumnCard::block).containsExactly("## b");
        String vector = databases.app().query("SELECT CAST(embedding AS text) FROM delveq.search_document "
                + "WHERE datasource = :ds", Map.of("ds", FAKE), (rs, n) -> rs.getString(1)).getFirst();
        assertThat(vector).isEqualTo("[0.5,-0.00125,1]");

        store.replace(FAKE, run, List.of(), List.of(), List.of());
        assertThat(store.card(FAKE, "public", "t")).isEmpty();
    }

    private long run() {
        List<Long> existing = databases.app().query("SELECT id FROM delveq.document_run WHERE datasource = :ds",
                Map.of("ds", FAKE), (rs, n) -> rs.getLong(1));
        return existing.isEmpty() ? databases.app().query("INSERT INTO delveq.document_run (datasource, status) "
                + "VALUES (:ds, 'done') RETURNING id", Map.of("ds", FAKE), (rs, n) -> rs.getLong(1)).getFirst()
                : existing.getFirst();
    }
}
