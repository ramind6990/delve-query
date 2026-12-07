package com.rmrx.delvequery.metadata.agent.graph;

import java.util.Map;

import org.bsc.langgraph4j.action.NodeAction;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.stereotype.Component;

/**
 * Looks at the model's raw reply before anything runs: tool calls go to the tools, a final answer to validation.
 * Malformed tool calls (unknown tool, arguments that are not JSON) are answered by the tool node itself, since every
 * tool call id needs a response.
 * <p>
 * TODO output guardrails: detect duplicated tool calls (same name and normalized arguments as an earlier call of
 * this run) and loops (the same few calls repeating without new information); answer them from the earlier result
 * or route to force-escalation instead of spending the budget.
 */
@Component
public class ResponseGuardNode implements NodeAction<TableAgentState> {

    @Override
    public Map<String, Object> apply(TableAgentState state) {
        AssistantMessage reply = state.lastAssistant();
        String route = reply != null && reply.hasToolCalls() ? TableAgentState.Route.TOOLS
                : TableAgentState.Route.VALIDATE;
        return Map.of(TableAgentState.ROUTE, route);
    }
}
