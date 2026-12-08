package com.rmrx.delvequery.api;

import java.util.NoSuchElementException;

import com.rmrx.delvequery.metadata.agent.TableAgent;
import com.rmrx.delvequery.metadata.batch.AgentRunner;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunMode;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Runs the table agent on one table of the active datasource, in the background: 202 with the run id, then poll
 * {@code GET /api/agent/runs/{id}}. {@code mode=harvest} (default) is the first run; {@code mode=resolve} uses the
 * humans' answers once the table is ready. 409 when something else runs, the table is not ready, or no metadata
 * harvest is done.
 */
@RestController
@PreAuthorize("hasRole('ADMIN')")
@RequestMapping("/api/agent")
public class AgentController {

    /** Between the messages of a resolve preview. */
    private static final String SEPARATOR = "\n\n==========\n\n";

    /** A run started in the background. */
    public record Started(long runId) {
    }

    private final TableAgent agent;
    private final AgentRunner runner;

    public AgentController(TableAgent agent, AgentRunner runner) {
        this.agent = agent;
        this.runner = runner;
    }

    @PostMapping("/tables/{schema}/{relation}/run")
    public ResponseEntity<Started> run(@PathVariable String schema, @PathVariable String relation,
                                       @RequestParam(defaultValue = "harvest") String mode) {
        RunMode m = null;
        for (RunMode x : RunMode.values()) {
            if (x.key().equals(mode)) {
                m = x;
            }
        }
        if (m == null) {
            throw new IllegalArgumentException("Unknown mode " + mode + " (harvest or resolve)");
        }
        return ResponseEntity.accepted().body(new Started(runner.start(schema, relation, m)));
    }

    /** What a resolve run of the table would be given (system prompt, then the packet), without running it. */
    @GetMapping(value = "/tables/{schema}/{relation}/resolve-preview", produces = "text/plain")
    public String resolvePreview(@PathVariable String schema, @PathVariable String relation) {
        return String.join(SEPARATOR, agent.resolvePreview(schema, relation));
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

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public String badRequest(IllegalArgumentException e) {
        return e.getMessage();
    }
}
