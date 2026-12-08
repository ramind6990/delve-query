package com.rmrx.delvequery.chat.agent.graph;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

import com.rmrx.delvequery.chat.agent.ChatAgentProperties;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** The chat agent's prompts, from {@code prompts/chat-agent-*.md} with {@code {placeholders}} filled. */
@Component
public class ChatPrompt {

    static final String SYSTEM = "prompts/chat-agent-system.md";

    /** Added when the budget is spent: the next call has no tools. */
    static final String ANSWER_NOW = """
            You have no tool calls left. Answer now with the structured output, from what you have found so far. \
            If no SQL ran successfully, set sql to null and say in the answer what you could not find out.""";

    private final String system;

    public ChatPrompt(ChatAgentProperties props) {
        this.system = load(SYSTEM).replace("{max_rows}", String.valueOf(props.maxRows()));
    }

    public String system() {
        return system;
    }

    static String load(String path) {
        try {
            return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + path, e);
        }
    }
}
