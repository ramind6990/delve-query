package com.rmrx.delvequery.api;

import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.QuestionStatus;
import com.rmrx.delvequery.metadata.question.Answer;
import com.rmrx.delvequery.metadata.question.QuestionService;
import com.rmrx.delvequery.metadata.question.QuestionService.AnswersRejected;
import com.rmrx.delvequery.metadata.question.QuestionStore.Question;
import com.rmrx.delvequery.metadata.question.TableState;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Escalated questions of the active datasource: list them, answer them, and see where a table stands. */
@RestController
public class QuestionController {

    private final QuestionService service;

    public QuestionController(QuestionService service) {
        this.service = service;
    }

    /** Request body of {@code POST /api/questions/answers}. */
    public record AnswersRequest(String answeredBy, List<Answer> answers) {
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
    public List<QuestionService.Answered> answer(@RequestBody AnswersRequest request) {
        return service.answer(request.answers() == null ? List.of() : request.answers(), request.answeredBy());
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

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public String badRequest(IllegalArgumentException e) {
        return e.getMessage();
    }
}
