package com.rmrx.delvequery.api;

import java.util.List;
import java.util.NoSuchElementException;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.rmrx.delvequery.metadata.knowledge.EvidenceSummary;
import com.rmrx.delvequery.metadata.knowledge.KnowledgeStore;
import com.rmrx.delvequery.metadata.knowledge.KnowledgeStore.CitingEdge;
import com.rmrx.delvequery.metadata.knowledge.KnowledgeStore.CitingFact;
import com.rmrx.delvequery.metadata.knowledge.KnowledgeStore.EvidenceRow;
import com.rmrx.delvequery.metadata.knowledge.KnowledgeStore.KnowledgeTable;
import com.rmrx.delvequery.metadata.knowledge.KnowledgeStore.TableFacts;
import com.rmrx.delvequery.persistence.Databases;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the harvest knows about the tables of the active datasource (the Knowledge page): facts per table, the
 * evidence behind them as one-line summaries, and one evidence row in full with the facts and edges citing it.
 */
@RestController
@PreAuthorize("hasRole('ADMIN')")
@RequestMapping("/api/knowledge")
public class KnowledgeController {

    private final KnowledgeStore store;
    private final Databases databases;

    public KnowledgeController(KnowledgeStore store, Databases databases) {
        this.store = store;
        this.databases = databases;
    }

    /** An evidence row in a list: its summary instead of the full result. */
    public record EvidenceItem(long id, String schemaName, String relationName, String columnName, String type,
                               String source, String stage, String summary, String measuredAt, boolean own) {
    }

    /** One evidence row in full: its result JSON, the source's rank, and what cites it. */
    public record EvidenceDetail(long id, String schemaName, String relationName, String columnName, String type,
                                 String source, int sourceRank, String stage, String summary,
                                 @JsonRawValue String result, String measuredAt, List<CitingFact> citedByFacts,
                                 List<CitingEdge> citedByEdges) {
    }

    @GetMapping("/tables")
    public List<KnowledgeTable> tables() {
        return store.tables(databases.activeName());
    }

    @GetMapping("/tables/{schema}/{relation}/facts")
    public TableFacts facts(@PathVariable String schema, @PathVariable String relation) {
        return store.facts(databases.activeName(), schema, relation).orElseThrow(() -> unknown(schema, relation));
    }

    @GetMapping("/tables/{schema}/{relation}/evidence")
    public List<EvidenceItem> evidence(@PathVariable String schema, @PathVariable String relation) {
        return store.evidence(databases.activeName(), schema, relation).orElseThrow(() -> unknown(schema, relation))
                .stream().map(KnowledgeController::item).toList();
    }

    @GetMapping("/evidence/{id}")
    public EvidenceDetail evidence(@PathVariable long id) {
        String ds = databases.activeName();
        EvidenceRow e = store.evidence(ds, id).orElseThrow(() -> new NoSuchElementException("No evidence e" + id));
        return new EvidenceDetail(e.id(), e.schemaName(), e.relationName(), e.columnName(), e.type(), e.source(),
                KnowledgeStore.sourceRank(e.source()), e.stage(), summary(e), e.result(), e.measuredAt(),
                store.citingFacts(ds, id), store.citingEdges(ds, id));
    }

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String notFound(NoSuchElementException e) {
        return e.getMessage();
    }

    private static EvidenceItem item(EvidenceRow e) {
        return new EvidenceItem(e.id(), e.schemaName(), e.relationName(), e.columnName(), e.type(), e.source(),
                e.stage(), summary(e), e.measuredAt(), e.own());
    }

    private static String summary(EvidenceRow e) {
        return EvidenceSummary.of(e.type(), e.relationName(), e.columnName(), e.result());
    }

    private static NoSuchElementException unknown(String schema, String relation) {
        return new NoSuchElementException("No table " + schema + "." + relation + " in the catalog");
    }
}
