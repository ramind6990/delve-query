package com.rmrx.delvequery.chat.agent.graph;

import java.util.Map;

import org.bsc.langgraph4j.action.NodeAction;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.stereotype.Component;

/**
 * Looks at the model's reply: tool calls go to the tools, anything else to validation. Malformed tool calls are
 * answered by the tool node itself, since every tool call id needs a response.
 * <p>
 * TODO like the table agent: detect repeated tool calls (same name and arguments) and loops.
 */
@Component
public class ChatGuardNode implements NodeAction<ChatAgentState> {

    @Override
    public Map<String, Object> apply(ChatAgentState state) {
        AssistantMessage reply = state.lastAssistant();
        String route = reply != null && reply.hasToolCalls() ? ChatAgentState.Route.TOOLS
                : ChatAgentState.Route.VALIDATE;
        return Map.of(ChatAgentState.ROUTE, route);
    }
}
