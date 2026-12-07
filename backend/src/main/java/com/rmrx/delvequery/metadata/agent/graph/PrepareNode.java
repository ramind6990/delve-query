package com.rmrx.delvequery.metadata.agent.graph;

import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.agent.RunInfo;
import com.rmrx.delvequery.metadata.agent.prompt.PromptBuilder;
import com.rmrx.delvequery.metadata.packet.PacketBuilder;
import org.bsc.langgraph4j.action.NodeAction;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;

/** First node: the system prompt and the table's packet as the first user message. */
@Component
public class PrepareNode implements NodeAction<TableAgentState> {

    private final PacketBuilder packets;
    private final PromptBuilder prompts;

    public PrepareNode(PacketBuilder packets, PromptBuilder prompts) {
        this.packets = packets;
        this.prompts = prompts;
    }

    @Override
    public Map<String, Object> apply(TableAgentState state) {
        RunInfo run = state.run();
        String packet = packets.text(run.datasource(), run.schema(), run.relation());
        // resolve mode: human notes (answers to the table's questions) go here; harvest has none
        List<Message> messages = List.of(new SystemMessage(prompts.system(run)),
                new UserMessage(prompts.user(run, packet, null)));
        return Map.of(TableAgentState.MESSAGES, messages, TableAgentState.ROUTE, TableAgentState.Route.LLM);
    }
}
