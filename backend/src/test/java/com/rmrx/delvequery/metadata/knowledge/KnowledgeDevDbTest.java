package com.rmrx.delvequery.metadata.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.NoSuchElementException;

import com.rmrx.delvequery.api.KnowledgeController;
import com.rmrx.delvequery.api.KnowledgeController.EvidenceDetail;
import com.rmrx.delvequery.api.KnowledgeController.EvidenceItem;
import com.rmrx.delvequery.metadata.knowledge.KnowledgeStore.FactRow;
import com.rmrx.delvequery.metadata.knowledge.KnowledgeStore.KnowledgeTable;
import com.rmrx.delvequery.metadata.knowledge.KnowledgeStore.TableFacts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * The Knowledge endpoints against the harvested dev database (app :5440, table {@code orders}). Read-only.
 * Calls the controller as an ADMIN (its methods are admin-only). Skipped when the dev database is not running.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIf("devDatabaseUp")
class KnowledgeDevDbTest {

    static boolean devDatabaseUp() {
        try (Connection a = DriverManager.getConnection("jdbc:postgresql://localhost:5440/delveq", "delveq", "delveq")) {
            return a.isValid(2);
        } catch (Exception e) {
            return false;
        }
    }

    @Autowired KnowledgeController controller;

    @BeforeEach
    void asAdmin() {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("admin", null, "ROLE_ADMIN"));
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void listsTablesWithCounts() {
        List<KnowledgeTable> tables = controller.tables();
        assertThat(tables).extracting(KnowledgeTable::relationName).contains("orders");
        KnowledgeTable orders = tables.stream().filter(t -> t.relationName().equals("orders")).findFirst().orElseThrow();
        assertThat(orders.factCount()).isPositive();
        assertThat(orders.evidenceCount()).isPositive();
    }

    @Test
    void factsComeTableFirstThenColumnsInOrder() {
        TableFacts facts = controller.facts("public", "orders");
        assertThat(facts.columns()).isNotEmpty();
        assertThat(facts.facts()).isNotEmpty().allSatisfy(f -> assertThat(f.evidenceIds()).isNotEmpty());
        List<String> subjects = facts.facts().stream().map(FactRow::columnName).distinct().toList();
        assertThat(subjects.getFirst()).isNull();
        List<String> order = facts.columns().stream().map(KnowledgeStore.KnowledgeColumn::name).toList();
        List<String> columnSubjects = subjects.stream().skip(1).toList();
        assertThat(columnSubjects).isSortedAccordingTo((a, b) -> order.indexOf(a) - order.indexOf(b));
    }

    @Test
    void evidenceCoversEveryCitedRowWithASummary() {
        List<EvidenceItem> evidence = controller.evidence("public", "orders");
        assertThat(evidence).isNotEmpty().allSatisfy(e -> assertThat(e.summary()).isNotBlank());
        List<Long> ids = evidence.stream().map(EvidenceItem::id).toList();
        controller.facts("public", "orders").facts()
                .forEach(f -> assertThat(ids).contains(f.evidenceIds()));
    }

    @Test
    void oneEvidenceWithItsCitations() {
        FactRow fact = controller.facts("public", "orders").facts().getFirst();
        EvidenceDetail e = controller.evidence(fact.evidenceIds()[0]);
        assertThat(e.result()).startsWith("{");
        assertThat(e.sourceRank()).isPositive();
        assertThat(e.citedByFacts()).extracting(KnowledgeStore.CitingFact::id).contains(fact.id());
    }

    @Test
    void unknownSubjectsAre404s() {
        assertThatThrownBy(() -> controller.facts("public", "no_such_table")).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> controller.evidence(Long.MAX_VALUE)).isInstanceOf(NoSuchElementException.class);
    }
}
