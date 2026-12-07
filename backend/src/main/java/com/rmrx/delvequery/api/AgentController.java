package com.rmrx.delvequery.api;

import java.util.NoSuchElementException;

import com.rmrx.delvequery.metadata.agent.TableAgent;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunMode;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Runs the table agent on one table of the active datasource (synchronously, for now). */
@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private final TableAgent agent;

    public AgentController(TableAgent agent) {
        this.agent = agent;
    }

    @PostMapping("/tables/{schema}/{relation}/run")
    public TableAgent.Result run(@PathVariable String schema, @PathVariable String relation) {
        return agent.run(schema, relation, RunMode.HARVEST);
    }

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String notFound(NoSuchElementException e) {
        return e.getMessage();
    }
}
