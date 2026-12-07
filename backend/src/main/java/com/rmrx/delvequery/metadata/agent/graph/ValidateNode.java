package com.rmrx.delvequery.metadata.agent.graph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.agent.output.OutputValidator;
import com.rmrx.delvequery.metadata.agent.output.TableAgentOutput;
import org.bsc.langgraph4j.action.NodeAction;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Checks the model's final answer. Valid: on to persistence. Invalid: the problems go back to the model as a user
 * message while validation retries remain, then the run is force-escalated.
 */
@Component
public class ValidateNode implements NodeAction<TableAgentState> {

    private final OutputValidator validator;
    private final ObjectMapper json;

    public ValidateNode(OutputValidator validator, ObjectMapper json) {
        this.validator = validator;
        this.json = json;
    }

    @Override
    public Map<String, Object> apply(TableAgentState state) {
        AssistantMessage reply = state.lastAssistant();
        String text = reply == null ? null : reply.getText();
        List<String> violations = new ArrayList<>();
        TableAgentOutput output = null;
        if (text == null || text.isBlank()) {
            violations.add("Your answer was empty. Answer with the structured output (or call tools first).");
        } else {
            try {
                output = json.readValue(text, TableAgentOutput.class);
            } catch (JacksonException e) {
                violations.add("Your answer is not valid output JSON: " + e.getOriginalMessage());
            }
        }
        if (output != null) {
            violations.addAll(validator.validate(state.run(), output, state.questions(), state.resolved()));
        }

        Map<String, Object> out = new HashMap<>();
        out.put(TableAgentState.VIOLATIONS, violations);
        if (violations.isEmpty()) {
            out.put(TableAgentState.OUTPUT, output);
            out.put(TableAgentState.ROUTE, TableAgentState.Route.PERSIST);
            return out;
        }
        int limit = state.run().limits().validationRetries();
        if (state.retries() >= limit) {
            out.put(TableAgentState.ROUTE, TableAgentState.Route.ESCALATE);
            out.put(TableAgentState.ESCALATE_REASON, "output still rejected after " + limit + " corrections");
            return out;
        }
        out.put(TableAgentState.RETRIES, state.retries() + 1);
        out.put(TableAgentState.MESSAGES, List.of(new UserMessage(feedback(violations, limit - state.retries()))));
        out.put(TableAgentState.ROUTE, TableAgentState.Route.LLM);
        return out;
    }

    static String feedback(List<String> violations, int left) {
        StringBuilder s = new StringBuilder("Your output was rejected. Fix these problems (use tools if needed) and "
                                            + "answer again with the whole output (" + left
                                            + (left == 1 ? " correction" : " corrections") + " left):\n");
        violations.forEach(v -> s.append("- ").append(v).append('\n'));
        return s.toString();
    }
}
