package com.rmrx.delvequery.api;

import java.security.Principal;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.rmrx.delvequery.metadata.batch.BatchLock;
import com.rmrx.delvequery.metadata.batch.BatchTables;
import com.rmrx.delvequery.metadata.batch.BatchTables.BatchTable;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.QuestionStatus;
import com.rmrx.delvequery.metadata.question.Answer;
import com.rmrx.delvequery.metadata.question.QuestionService;
import com.rmrx.delvequery.metadata.question.QuestionService.AnswersRejected;
import com.rmrx.delvequery.metadata.question.QuestionStore.Question;
import com.rmrx.delvequery.metadata.question.TableState;
import com.rmrx.delvequery.persistence.Databases;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Escalated questions of the active datasource: list them, answer them, and see where a table stands. Answering is
 * refused (409) while a metadata harvest runs; after answering, the tables touched are refreshed in the batch flow
 * (the last open question answered makes a table {@code ready}).
 */
@RestController
@PreAuthorize("hasRole('ADMIN')")
public class QuestionController {

    private final QuestionService service;
    private final BatchLock lock;
    private final BatchTables tables;
    private final Databases databases;

    public QuestionController(QuestionService service, BatchLock lock, BatchTables tables, Databases databases) {
        this.service = service;
        this.lock = lock;
        this.tables = tables;
        this.databases = databases;
    }

    /** Request body of {@code POST /api/questions/answers}; who answered is the logged-in user. */
    public record AnswersRequest(List<Answer> answers) {
    }

    /** The answers stored, and the tables they are on as the batch flow now sees them. */
    public record AnswersResponse(List<QuestionService.Answered> answered, List<BatchTable> tables) {
    }

    @GetMapping("/api/questions")
    public List<Question> list(@RequestParam(required = false) String schema,
                               @RequestParam(required = false) String relation,
                               @RequestParam(required = false) String status) {
        QuestionStatus s = null;
        if (status != null) {
            for (QuestionStatus x : QuestionStatus.values()) {
                if (x.key().equals(status)) {
                    s = x;
                }
            }
            if (s == null) {
                throw new IllegalArgumentException("Unknown status " + status);
            }
        }
        return service.list(schema, relation, s);
    }

    @PostMapping("/api/questions/answers")
    public AnswersResponse answer(@RequestBody AnswersRequest request, Principal principal) {
        if (lock.current().filter(b -> BatchLock.Busy.HARVEST.equals(b.kind())).isPresent()) {
            throw new IllegalStateException("A metadata harvest is running: answer when it is done.");
        }
        List<QuestionService.Answered> answered =
                service.answer(request.answers() == null ? List.of() : request.answers(), principal.getName());
        String datasource = databases.activeName();
        Set<List<String>> touched = new LinkedHashSet<>();
        answered.forEach(a -> touched.add(List.of(a.schemaName(), a.relationName())));
        List<BatchTable> rows = touched.stream().flatMap(t -> {
            tables.refresh(datasource, t.get(0), t.get(1));
            return tables.get(datasource, t.get(0), t.get(1)).stream();
        }).toList();
        return new AnswersResponse(answered, rows);
    }

    @GetMapping("/api/agent/tables/{schema}/{relation}/state")
    public TableState state(@PathVariable String schema, @PathVariable String relation) {
        return service.state(schema, relation);
    }

    @ExceptionHandler(AnswersRejected.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<Long, List<String>> rejected(AnswersRejected e) {
        return e.problems();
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
