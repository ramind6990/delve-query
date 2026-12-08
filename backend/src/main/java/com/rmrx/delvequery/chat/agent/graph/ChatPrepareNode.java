package com.rmrx.delvequery.chat.agent.graph;

import java.util.List;
import java.util.Map;

import org.bsc.langgraph4j.action.NodeAction;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;

/** First node: the system prompt, then the user's question as the first user message. */
@Component
public class ChatPrepareNode implements NodeAction<ChatAgentState> {

    private final ChatPrompt prompt;

    public ChatPrepareNode(ChatPrompt prompt) {
        this.prompt = prompt;
    }

    @Override
    public Map<String, Object> apply(ChatAgentState state) {
        List<Message> messages = List.of(new SystemMessage(prompt.system()), new UserMessage(state.question()));
        return Map.of(ChatAgentState.MESSAGES, messages, ChatAgentState.ROUTE, ChatAgentState.Route.LLM);
    }
}
