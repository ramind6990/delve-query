package com.rmrx.delvequery.api;

import java.util.List;

import com.rmrx.delvequery.metadata.batch.BatchOverview;
import com.rmrx.delvequery.metadata.batch.BatchOverview.StepStatus;
import com.rmrx.delvequery.metadata.graph.GraphStore;
import com.rmrx.delvequery.metadata.graph.GraphStore.GraphEdge;
import com.rmrx.delvequery.metadata.graph.GraphStore.GraphTable;
import com.rmrx.delvequery.persistence.Databases;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The Data map: the tables of the active datasource and the edges between them ({@code active} and
 * {@code unresolved}). 409 until the metadata harvest of the datasource is done.
 */
@RestController
@PreAuthorize("hasRole('ADMIN')")
public class GraphController {

    public record Graph(String datasource, List<GraphTable> tables, List<GraphEdge> edges) {
    }

    private final GraphStore store;
    private final BatchOverview overview;
    private final Databases databases;

    public GraphController(GraphStore store, BatchOverview overview, Databases databases) {
        this.store = store;
        this.overview = overview;
        this.databases = databases;
    }

    @GetMapping("/api/graph")
    public Graph graph() {
        if (!StepStatus.DONE.key().equals(overview.get().metadata().status())) {
            throw new IllegalStateException("The metadata harvest of " + databases.activeName()
                                            + " is not done yet.");
        }
        String ds = databases.activeName();
        return new Graph(ds, store.tables(ds), store.edges(ds));
    }

    @ExceptionHandler(IllegalStateException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public String conflict(IllegalStateException e) {
        return e.getMessage();
    }
}
