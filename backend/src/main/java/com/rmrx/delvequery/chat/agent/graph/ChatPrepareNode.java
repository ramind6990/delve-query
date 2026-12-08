package com.rmrx.delvequery.chat.agent.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.chat.agent.ChatTurn;
import org.bsc.langgraph4j.action.NodeAction;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;

/**
 * First node: the system prompt, the session's earlier messages (questions as user messages, answers with their SQL,
 * tables and assumptions as assistant messages), then the user's question.
 */
@Component
public class ChatPrepareNode implements NodeAction<ChatAgentState> {

    private final ChatPrompt prompt;

    public ChatPrepareNode(ChatPrompt prompt) {
        this.prompt = prompt;
    }

    @Override
    public Map<String, Object> apply(ChatAgentState state) {
        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(prompt.system() + "\n\nDatabase: " + state.datasource()));
        for (ChatTurn turn : state.history()) {
            messages.add(turn.role() == ChatTurn.Role.USER ? new UserMessage(turn.render())
                    : AssistantMessage.builder().content(turn.render()).build());
        }
        messages.add(new UserMessage(state.question()));
        return Map.of(ChatAgentState.MESSAGES, messages, ChatAgentState.ROUTE, ChatAgentState.Route.LLM);
    }
}
