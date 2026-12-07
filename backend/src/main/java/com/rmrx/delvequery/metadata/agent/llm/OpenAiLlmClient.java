package com.rmrx.delvequery.metadata.agent.llm;

import java.util.List;

import com.openai.errors.InternalServerException;
import com.openai.errors.OpenAIIoException;
import com.openai.errors.OpenAIRetryableException;
import com.openai.errors.RateLimitException;
import com.openai.errors.UnexpectedStatusCodeException;
import com.rmrx.delvequery.metadata.agent.AgentProperties;
import com.rmrx.delvequery.metadata.agent.tool.AgentTool;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.responses.OpenAiResponsesChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.stereotype.Component;

/**
 * {@link LlmClient} over Spring AI's OpenAI chat model, called directly: tools are passed as definitions only
 * (Spring AI never runs them), the final answer as a strict JSON schema response format. Works with the Responses API
 * model ({@code spring.ai.openai.chat.api: responses}, needed for function tools with reasoning effort on newer
 * models; reasoning items stay on the assistant messages and are sent back) and with Chat Completions.
 */
@Component
public class OpenAiLlmClient implements LlmClient {

    private final ChatModel chatModel;
    private final AgentProperties props;

    public OpenAiLlmClient(ChatModel chatModel, AgentProperties props) {
        this.chatModel = chatModel;
        this.props = props;
    }

    @Override
    public String model() {
        return chatModel.getDefaultOptions() == null ? null : chatModel.getDefaultOptions().getModel();
    }

    @Override
    public Reply call(List<Message> messages, List<AgentTool> tools, String outputSchema, String forcedTool) {
        List<ToolCallback> callbacks = tools.stream().<ToolCallback>map(DefinitionOnly::new).toList();
        OpenAiChatModel.ResponseFormat format = outputSchema == null ? null : OpenAiChatModel.ResponseFormat.builder()
                .type(OpenAiChatModel.ResponseFormat.Type.JSON_SCHEMA)
                .jsonSchema(outputSchema)
                .strict(true)
                .build();
        // accepted by both APIs; the Responses API also takes {"type": "function", "name": …}
        String toolChoice = forcedTool == null ? null
                : "{\"type\": \"function\", \"function\": {\"name\": \"" + forcedTool + "\"}}";
        String effort = props.reasoningEffort() == null || props.reasoningEffort().isBlank()
                ? null : props.reasoningEffort().strip();
        // options passed with a prompt replace the defaults, so start from them (model, timeouts, …)
        ChatOptions options;
        if (chatModel.getDefaultOptions() instanceof OpenAiResponsesChatOptions defaults) {
            OpenAiResponsesChatOptions.Builder b = defaults.mutate();
            b.toolCallbacks(callbacks);
            b.strict(false);
            if (props.temperature() != null) {
                b.temperature(props.temperature());
            }
            if (effort != null) {
                b.reasoningEffort(effort);
            }
            if (format != null) {
                b.responseFormat(format);
            }
            if (toolChoice != null) {
                b.toolChoice(toolChoice);
            }
            options = b.build();
        } else {
            OpenAiChatOptions.Builder b = chatModel.getDefaultOptions() instanceof OpenAiChatOptions defaults
                    ? defaults.mutate() : OpenAiChatOptions.builder();
            b.toolCallbacks(callbacks);
            b.strict(false);
            if (props.temperature() != null) {
                b.temperature(props.temperature());
            }
            if (effort != null) {
                b.reasoningEffort(effort);
            }
            if (format != null) {
                b.responseFormat(format);
            }
            if (toolChoice != null) {
                b.toolChoice(toolChoice);
            }
            options = b.build();
        }
        ChatResponse response;
        try {
            response = chatModel.call(new Prompt(messages, options));
        } catch (RateLimitException | InternalServerException | OpenAIIoException | OpenAIRetryableException e) {
            throw new LlmTransientException(e.getMessage(), e);
        } catch (UnexpectedStatusCodeException e) {
            if (e.statusCode() >= 500 || e.statusCode() == 408 || e.statusCode() == 409) {
                throw new LlmTransientException(e.getMessage(), e);
            }
            throw e;
        }
        if (response == null || response.getResult() == null) {
            throw new LlmTransientException("The model returned no choice", null);
        }
        Usage usage = response.getMetadata() == null ? null : response.getMetadata().getUsage();
        long in = usage == null || usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
        long out = usage == null || usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
        long cached = usage == null || usage.getCacheReadInputTokens() == null ? 0 : usage.getCacheReadInputTokens();
        AssistantMessage message = response.getResult().getOutput();
        return new Reply(message, in, out, cached);
    }

    /** A tool as the model sees it; calling it through Spring AI is a bug, since the graph runs the tools. */
    record DefinitionOnly(AgentTool tool) implements ToolCallback {

        @Override
        public ToolDefinition getToolDefinition() {
            return ToolDefinition.builder()
                    .name(tool.name())
                    .description(tool.description())
                    .inputSchema(tool.inputSchema())
                    .build();
        }

        @Override
        public String call(String toolInput) {
            throw new UnsupportedOperationException("Agent tools run in the graph, not in Spring AI: " + tool.name());
        }
    }
}
