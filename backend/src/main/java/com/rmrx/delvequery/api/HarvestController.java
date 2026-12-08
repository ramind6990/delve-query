package com.rmrx.delvequery.api;

import java.util.NoSuchElementException;

import com.rmrx.delvequery.metadata.batch.HarvestRunStore;
import com.rmrx.delvequery.metadata.batch.HarvestRunStore.HarvestRun;
import com.rmrx.delvequery.metadata.batch.HarvestRunner;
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
 * The metadata harvest (every deterministic stage) of the active datasource, in the background: 202 with the run id,
 * then poll {@code GET /api/harvest/runs/{id}} (or {@code latest}). A full rebuild: it wipes what the agent wrote and
 * makes every question stale. 409 when something else runs or the target misses a prerequisite.
 */
@RestController
@PreAuthorize("hasRole('ADMIN')")
@RequestMapping("/api/harvest")
public class HarvestController {

    /** A metadata harvest started in the background. */
    public record Started(long harvestRunId) {
    }

    private final HarvestRunner runner;
    private final HarvestRunStore runs;
    private final Databases databases;

    public HarvestController(HarvestRunner runner, HarvestRunStore runs, Databases databases) {
        this.runner = runner;
        this.runs = runs;
        this.databases = databases;
    }

    @PostMapping
    public ResponseEntity<Started> harvest() {
        return ResponseEntity.accepted().body(new Started(runner.start()));
    }

    @GetMapping("/runs/latest")
    public HarvestRun latest() {
        return runs.latest(databases.activeName())
                .orElseThrow(() -> new NoSuchElementException("No metadata harvest of " + databases.activeName()));
    }

    @GetMapping("/runs/{id}")
    public HarvestRun get(@PathVariable long id) {
        return runs.get(id).orElseThrow(() -> new NoSuchElementException("No metadata harvest run " + id));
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
