package com.rmrx.delvequery.api;

import java.util.NoSuchElementException;

import com.rmrx.delvequery.metadata.agent.TableAgent;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunMode;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Runs the table agent on one table of the active datasource (synchronously, for now). {@code mode=harvest} (default)
 * is the first run; {@code mode=resolve} uses the humans' answers once the table is ready (409 otherwise).
 */
@RestController
@RequestMapping("/api/agent")
public class AgentController {

    /** Between the messages of a resolve preview. */
    private static final String SEPARATOR = "\n\n==========\n\n";

    private final TableAgent agent;

    public AgentController(TableAgent agent) {
        this.agent = agent;
    }

    @PostMapping("/tables/{schema}/{relation}/run")
    public TableAgent.Result run(@PathVariable String schema, @PathVariable String relation,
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
        return agent.run(schema, relation, m);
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
