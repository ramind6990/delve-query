package com.rmrx.delvequery.metadata.agent.graph;

import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.agent.RunInfo;
import com.rmrx.delvequery.metadata.agent.prompt.PromptBuilder;
import com.rmrx.delvequery.metadata.agent.prompt.ResolvePacket;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunMode;
import com.rmrx.delvequery.metadata.packet.PacketBuilder;
import org.bsc.langgraph4j.action.NodeAction;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;

/**
 * First node: the system prompt and the table's packet as the first user message. A resolve run gets the resolve
 * packet (earlier output and the humans' answers) and the resolve section of the prompt.
 */
@Component
public class PrepareNode implements NodeAction<TableAgentState> {

    private final PacketBuilder packets;
    private final ResolvePacket resolvePackets;
    private final PromptBuilder prompts;

    public PrepareNode(PacketBuilder packets, ResolvePacket resolvePackets, PromptBuilder prompts) {
        this.packets = packets;
        this.resolvePackets = resolvePackets;
        this.prompts = prompts;
    }

    @Override
    public Map<String, Object> apply(TableAgentState state) {
        RunInfo run = state.run();
        String packet = run.mode() == RunMode.RESOLVE ? resolvePackets.text(run)
                : packets.text(run.datasource(), run.schema(), run.relation());
        List<Message> messages = List.of(new SystemMessage(prompts.system(run)),
                new UserMessage(prompts.user(run, packet)));
        return Map.of(TableAgentState.MESSAGES, messages, TableAgentState.ROUTE, TableAgentState.Route.LLM);
    }
}
