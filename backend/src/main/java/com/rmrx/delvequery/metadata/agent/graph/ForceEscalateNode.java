package com.rmrx.delvequery.metadata.agent.graph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.agent.Citations;
import com.rmrx.delvequery.metadata.agent.RunInfo;
import com.rmrx.delvequery.metadata.agent.llm.LlmClient;
import com.rmrx.delvequery.metadata.agent.llm.RetryingLlm;
import com.rmrx.delvequery.metadata.agent.prompt.PromptBuilder;
import com.rmrx.delvequery.metadata.agent.store.QuestionStore;
import com.rmrx.delvequery.metadata.agent.tool.EscalateTool;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunStatus;
import org.bsc.langgraph4j.action.NodeAction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The budget is spent: one last model call with only {@code escalate_to_human} offered and forced, asking the model
 * to explain to a human what it finished and what blocked it. Code stores it as the table's {@code run_limit}
 * question (topic, form and subject set here; counters and last problems appended to the context). If even this call
 * yields nothing usable, code writes the question with a generic summary. No facts are stored for the run.
 */
@Component
public class ForceEscalateNode implements NodeAction<TableAgentState> {

    private static final Logger log = LoggerFactory.getLogger(ForceEscalateNode.class);

    private final RetryingLlm llm;
    private final EscalateTool escalate;
    private final PromptBuilder prompts;
    private final QuestionStore questions;
    private final Citations citations;
    private final ObjectMapper json;

    public ForceEscalateNode(RetryingLlm llm, EscalateTool escalate, PromptBuilder prompts, QuestionStore questions,
                             Citations citations, ObjectMapper json) {
        this.llm = llm;
        this.escalate = escalate;
        this.prompts = prompts;
        this.questions = questions;
        this.citations = citations;
        this.json = json;
    }

    @Override
    public Map<String, Object> apply(TableAgentState state) {
        RunInfo run = state.run();
        String reason = state.escalateReason() == null ? "budget spent" : state.escalateReason();
        Map<String, Object> out = new HashMap<>();
        out.put(TableAgentState.ROUTE, TableAgentState.Route.END);
        out.put(TableAgentState.STATUS, RunStatus.ESCALATED);

        String question = "The agent could not finish " + run.qualified() + " within its budget (" + reason
                          + "). What would help it finish?";
        String context = null;
        String guess = null;
        Double confidence = null;
        List<String> evidence = List.of();
        UserMessage ask = new UserMessage(prompts.forceEscalate(reason));
        List<Message> messages = new ArrayList<>(state.messages());
        messages.add(ask);
        try {
            LlmClient.Reply reply = llm.call(messages, List.of(escalate), null, EscalateTool.NAME);
            out.put(TableAgentState.MESSAGES, List.of(ask, reply.message()));
            out.put(TableAgentState.LLM_CALLS, state.llmCalls() + 1);
            out.put(TableAgentState.PROMPT_TOKENS, state.promptTokens() + reply.promptTokens());
            out.put(TableAgentState.COMPLETION_TOKENS, state.completionTokens() + reply.completionTokens());
            out.put(TableAgentState.CACHED_TOKENS, state.cachedTokens() + reply.cachedTokens());
            AssistantMessage.ToolCall call = reply.message().hasToolCalls()
                    ? reply.message().getToolCalls().getFirst() : null;
            if (call != null && EscalateTool.NAME.equals(call.name())) {
                JsonNode args = json.readTree(call.arguments());
                question = text(args, "question", question);
                context = text(args, "context", null);
                guess = text(args, "guess", null);
                confidence = args.path("guess_confidence").isNumber() ? args.path("guess_confidence").asDouble() : null;
                List<String> ids = new ArrayList<>();
                args.path("evidence_ids").forEach(x -> ids.add(x.asString()));
                evidence = List.copyOf(citations.resolve(run.datasource(), ids).refs().keySet());
            } else {
                log.warn("Forced escalation of {} returned no escalate_to_human call", run.qualified());
            }
        } catch (RuntimeException e) {
            log.warn("Forced escalation call of {} failed: {}", run.qualified(), e.getMessage());
        }
        if (confidence != null && (confidence < 0 || confidence > 1)) {
            confidence = null;
        }
        String full = (context == null ? "The agent gave no summary." : context) + "\n\n" + counters(state, reason);
        long id = questions.upsertRunLimit(run, question, full, guess, confidence, evidence);
        out.put(TableAgentState.RUN_LIMIT_QUESTION, id);
        return out;
    }

    private static String counters(TableAgentState state, String reason) {
        AgentLimits l = new AgentLimits(state);
        StringBuilder s = new StringBuilder("[run ").append(state.run().runId()).append(": ").append(reason)
                .append("; ").append(l.text()).append(']');
        List<String> violations = state.violations();
        if (!violations.isEmpty()) {
            s.append("\nLast problems with its output:");
            violations.forEach(v -> s.append("\n- ").append(v));
        }
        return s.toString();
    }

    private static String text(JsonNode args, String field, String fallback) {
        JsonNode v = args.path(field);
        return v.isString() && !v.asString().isBlank() ? v.asString().strip() : fallback;
    }

    /** Budget used against limits, as one line. */
    record AgentLimits(TableAgentState state) {
        String text() {
            var limits = state.run().limits();
            return state.llmCalls() + "/" + limits.llmCalls() + " model calls, " + state.toolCalls() + "/"
                   + limits.toolCalls() + " tool calls, " + state.retries() + "/" + limits.validationRetries()
                   + " output corrections";
        }
    }
}
