package com.rmrx.delvequery.metadata.graph;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;

import com.rmrx.delvequery.metadata.graph.GraphStore.GraphEdge;
import com.rmrx.delvequery.metadata.graph.GraphStore.GraphTable;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.security.TokenService;
import com.rmrx.delvequery.user.UserStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The Data map's data on the harvested dev database (the dev seed: five tables, declared FKs, one external edge
 * from the agent), and {@code GET /api/graph} for ADMIN (200) and STAFF (403). Read-only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIf("devDatabasesUp")
class GraphDevDbTest {

    static boolean devDatabasesUp() {
        try (Connection a = DriverManager.getConnection("jdbc:postgresql://localhost:5440/delveq", "delveq", "delveq");
             Connection t = DriverManager.getConnection("jdbc:postgresql://localhost:5441/delveq-ds", "delveq-ds",
                     "delveq-ds")) {
            return a.isValid(2) && t.isValid(2);
        } catch (Exception e) {
            return false;
        }
    }

    @LocalServerPort int port;
    @Autowired GraphStore store;
    @Autowired Databases databases;
    @Autowired TokenService tokens;
    @Autowired UserStore users;
    @Autowired ObjectMapper json;

    @Test
    void tablesCarryTheirFacts() {
        List<GraphTable> tables = store.tables(databases.activeName());
        assertThat(tables).extracting(GraphTable::relationName).contains("orders", "order_items", "customers");
        assertThat(tables).allSatisfy(t -> {
            assertThat(t.kind()).isIn("table", "partitioned_table");
            assertThat(t.columns()).isPositive();
        });
        GraphTable orders = tables.stream().filter(t -> t.relationName().equals("orders")).findFirst().orElseThrow();
        assertThat(orders.rows()).isNotNull();
    }

    @Test
    void edgesAreActiveOrUnresolvedAndNameBothEnds() {
        List<GraphEdge> edges = store.edges(databases.activeName());
        assertThat(edges).isNotEmpty();
        assertThat(edges).extracting(GraphEdge::status).allMatch(s -> s.equals("active") || s.equals("unresolved"));
        assertThat(edges).filteredOn(e -> e.kind().equals("declared")).allSatisfy(e -> {
            assertThat(e.parentRelationName()).isNotNull();
            assertThat(e.childColumns()).isNotEmpty();
            assertThat(e.parentColumns()).hasSameSizeAs(e.childColumns());
        });
        assertThat(edges).filteredOn(e -> e.kind().equals("external"))
                .allSatisfy(e -> assertThat(e.parentRelationName()).isNull());
    }

    @Test
    void apiIsAdminOnly() throws Exception {
        HttpResponse<String> admin = get("admin");
        assertThat(admin.statusCode()).isEqualTo(200);
        JsonNode body = json.readTree(admin.body());
        assertThat(body.path("datasource").asString()).isEqualTo(databases.activeName());
        assertThat(body.path("tables").size()).isPositive();
        assertThat(body.path("edges").size()).isPositive();
        assertThat(get("staff").statusCode()).isEqualTo(403);
    }

    private HttpResponse<String> get(String username) throws Exception {
        String token = tokens.issue(users.byUsername(username).orElseThrow()).token();
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/graph"))
                        .header("Authorization", "Bearer " + token).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
