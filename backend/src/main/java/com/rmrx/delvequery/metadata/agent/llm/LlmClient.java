package com.rmrx.delvequery.metadata.agent.llm;

import java.util.List;

import com.rmrx.delvequery.metadata.agent.tool.AgentTool;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;

/**
 * One model call of the table agent. The model only <em>requests</em> tool calls; the graph executes them and
 * counts the budget. Implementations throw {@link LlmTransientException} for failures worth retrying (timeouts, rate
 * limits, server errors) and any other exception for failures that are not.
 */
public interface LlmClient {

    /**
     * @param outputSchema JSON schema of the final answer (structured output), or null for none
     * @param forcedTool   name of a tool the model must call, or null to let it choose
     */
    Reply call(List<Message> messages, List<AgentTool> tools, String outputSchema, String forcedTool);

    /** The model's name, recorded on the run. */
    String model();

    /** @param cachedTokens the part of {@code promptTokens} served from the provider's prompt cache */
    record Reply(AssistantMessage message, long promptTokens, long completionTokens, long cachedTokens) {
    }
}
