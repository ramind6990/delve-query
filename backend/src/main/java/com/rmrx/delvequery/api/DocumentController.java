package com.rmrx.delvequery.api;

import java.util.NoSuchElementException;

import com.rmrx.delvequery.metadata.batch.DocumentGenerationRunner;
import com.rmrx.delvequery.metadata.batch.DocumentRunStore;
import com.rmrx.delvequery.metadata.batch.DocumentRunStore.DocumentRun;
import com.rmrx.delvequery.persistence.Databases;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Document Generation (the flow's last step) of the active datasource, in the background: 202 with the run id, then
 * poll {@code GET /api/documents/runs/{id}} (or {@code latest}). It covers the tables the agent is finished with and
 * replaces the datasource's cards and search documents. 409 when something else runs or no table is finished.
 */
@RestController
@PreAuthorize("hasRole('ADMIN')")
@RequestMapping("/api/documents")
public class DocumentController {

    /** A document generation started in the background. */
    public record Started(long documentRunId) {
    }

    private final DocumentGenerationRunner runner;
    private final DocumentRunStore runs;
    private final Databases databases;

    public DocumentController(DocumentGenerationRunner runner, DocumentRunStore runs, Databases databases) {
        this.runner = runner;
        this.runs = runs;
        this.databases = databases;
    }

    @PostMapping
    public ResponseEntity<Started> generate() {
        return ResponseEntity.accepted().body(new Started(runner.start()));
    }

    @GetMapping("/runs/latest")
    public DocumentRun latest() {
        return runs.latest(databases.activeName())
                .orElseThrow(() -> new NoSuchElementException("No document generation of " + databases.activeName()));
    }

    @GetMapping("/runs/{id}")
    public DocumentRun get(@PathVariable long id) {
        return runs.get(id).orElseThrow(() -> new NoSuchElementException("No document generation run " + id));
    }

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String notFound(NoSuchElementException e) {
        return e.getMessage();
    }

    @ExceptionHandler(IllegalStateException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public String conflict(IllegalStateException e) {
        return e.getMessage();
    }
}
