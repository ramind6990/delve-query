package com.rmrx.delvequery.metadata.agent.tool;

import java.util.List;
import java.util.Optional;

import com.rmrx.delvequery.metadata.agent.Citations;
import com.rmrx.delvequery.metadata.agent.RunInfo;
import com.rmrx.delvequery.metadata.question.QuestionStore;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.QuestionForm;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.QuestionTopic;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

/**
 * {@code escalate_to_human}: puts a genuinely ambiguous point to a human and returns the question id. Limits: the
 * run's question budget; an open question on the same subject and topic is returned instead of a new one; a point a
 * human already settled is not asked again; none in the last resolve round.
 */
@Component
public class EscalateTool implements AgentTool {

    public static final String NAME = "escalate_to_human";
    static final int MIN_OPTIONS = 2;
    static final int MAX_OPTIONS = 6;

    private final QuestionStore questions;
    private final Citations citations;
    private final ObjectMapper json;

    public EscalateTool(QuestionStore questions, Citations citations, ObjectMapper json) {
        this.questions = questions;
        this.citations = citations;
        this.json = json;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return """
                Asks a human about a point that stays ambiguous after you investigated it with the other tools, \
                when the difference matters for querying. Returns the question id (q…). The human answers later; \
                meanwhile leave the asked field null in your output and list it under the item's `pending` with \
                this id. Forms: yes_no (one claim), choice (2-6 concrete options, each with what it implies; an \
                "other" answer is always added), text (open answer). Cite the evidence you checked.""";
    }

    @Override
    public String inputSchema() {
        return """
                {"type": "object",
                 "properties": {
                   "column": {"type": ["string", "null"], "description": "the column asked about; null = the table"},
                   "topic": {"type": "string", "enum": ["edge", "role", "meaning", "unit", "grain", "key", "conflict", "other"]},
                   "form": {"type": "string", "enum": ["yes_no", "choice", "text"]},
                   "question": {"type": "string", "description": "short and concrete"},
                   "context": {"type": "string", "description": "what you checked and found, and why it is still ambiguous, naming the ids"},
                   "evidence_ids": {"type": "array", "items": {"type": "string"}, "description": "ids you looked at (e…, f…, g…)"},
                   "options": {"type": ["array", "null"], "description": "choice only",
                               "items": {"type": "object",
                                         "properties": {"label": {"type": "string"}, "implies": {"type": "string"}},
                                         "required": ["label", "implies"], "additionalProperties": false}},
                   "guess": {"type": "string", "description": "your best answer; shown to the human, never stored as a fact"},
                   "guess_confidence": {"type": "number", "minimum": 0, "maximum": 1, "description": "your confidence in the guess"}},
                 "required": ["topic", "form", "question", "context", "evidence_ids", "guess", "guess_confidence"],
                 "additionalProperties": false}""";
    }

    @Override
    public ToolResult execute(JsonNode args, ToolContext ctx) {
        RunInfo run = ctx.run();
        if (run.resolve() != null && run.resolve().lastRound()) {
            throw new ToolRefusal("This is the last resolve round: no more questions. Decide with an honest "
                                  + "confidence, or leave the reference unresolved.");
        }
        String column = ToolArgs.optText(args, "column");
        if (column != null && !run.columns().contains(column)) {
            throw new ToolRefusal("No column '" + column + "' in " + run.qualified() + ". Ask about one of its columns "
                                  + "or the table (column null).");
        }
        QuestionTopic topic = ToolArgs.vocabulary(args, "topic", QuestionTopic.class);
        if (topic == QuestionTopic.RUN_LIMIT) {
            throw new ToolRefusal("Topic 'run_limit' is reserved.");
        }
        QuestionForm form = ToolArgs.vocabulary(args, "form", QuestionForm.class);
        String question = ToolArgs.text(args, "question");
        String context = ToolArgs.text(args, "context");
        String guess = ToolArgs.text(args, "guess");
        Double confidence = ToolArgs.optDouble(args, "guess_confidence");
        if (confidence == null) {
            throw new ToolRefusal("guess_confidence is required: your confidence in the guess (0-1).");
        }
        if (confidence < 0 || confidence > 1) {
            throw new ToolRefusal("guess_confidence must be between 0 and 1.");
        }
        String options = options(args.path("options"), form);
        List<String> ids = ToolArgs.requiredTexts(args, "evidence_ids");
        Citations.Resolved cited = citations.resolve(run.datasource(), ids);
        if (!cited.ok()) {
            throw new ToolRefusal("evidence_ids: " + cited.problem() + ".");
        }

        String subject = column == null ? "the table" : "column " + column;
        Optional<QuestionStore.OpenQuestion> open = questions.findOpen(run, column, topic);
        if (open.isPresent()) {
            long id = open.get().id();
            return new ToolResult("q" + id + " is already open on " + subject + " (topic " + topic.key()
                                  + "); no new question was created. Mark the item pending with q" + id + ".",
                    new ToolResult.RaisedQuestion(id, column, topic.key()), null);
        }
        Optional<QuestionStore.SettledQuestion> settled = questions.findSettled(run, column, topic);
        if (settled.isPresent()) {
            QuestionStore.SettledQuestion s = settled.get();
            throw new ToolRefusal("A human already " + s.status() + " q" + s.id() + " on " + subject + " (topic "
                                  + topic.key() + ")" + (s.answer() == null ? "" : ": " + s.answer())
                                  + ". Do not ask again: use the answer, or set the item unresolved if dismissed.");
        }
        if (ctx.questionsRaised() >= run.limits().questions()) {
            throw new ToolRefusal("Question limit reached (" + run.limits().questions() + " per run). Decide with an "
                                  + "honest confidence, or leave the edge unresolved.");
        }
        long id = questions.insert(run, new QuestionStore.Ask(column, topic, form, question, context, options, guess,
                confidence, List.copyOf(cited.refs().keySet())));
        return new ToolResult("Question q" + id + " raised on " + subject + ". Leave the asked field null and list it "
                              + "under the item's pending with q" + id + ".",
                new ToolResult.RaisedQuestion(id, column, topic.key()), null);
    }

    private String options(JsonNode node, QuestionForm form) {
        boolean given = node.isArray() && !node.isEmpty();
        if (form != QuestionForm.CHOICE) {
            if (given) {
                throw new ToolRefusal("options are for form 'choice' only.");
            }
            return null;
        }
        if (!given || node.size() < MIN_OPTIONS || node.size() > MAX_OPTIONS) {
            throw new ToolRefusal("Form 'choice' needs " + MIN_OPTIONS + " to " + MAX_OPTIONS + " options.");
        }
        ArrayNode out = json.createArrayNode();
        for (JsonNode o : node) {
            String label = ToolArgs.optText(o, "label");
            String implies = ToolArgs.optText(o, "implies");
            if (label == null || implies == null) {
                throw new ToolRefusal("Every option needs a label and what it implies.");
            }
            out.addObject().put("label", label).put("implies", implies);
        }
        return out.toString();
    }
}
