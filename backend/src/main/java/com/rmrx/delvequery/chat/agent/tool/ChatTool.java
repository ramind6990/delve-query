package com.rmrx.delvequery.chat.agent.tool;

import com.rmrx.delvequery.metadata.agent.tool.AgentTool;
import com.rmrx.delvequery.metadata.agent.tool.ToolContext;
import com.rmrx.delvequery.metadata.agent.tool.ToolRefusal;
import com.rmrx.delvequery.metadata.agent.tool.ToolResult;
import tools.jackson.databind.JsonNode;

/**
 * One function the chat agent can call. Deliberately not an {@link AgentTool}: the table agent's nodes take every
 * {@code AgentTool} bean, and chat tools must not be offered to it. The shared model client takes tool definitions as
 * {@code AgentTool}s, so {@link #definition()} wraps a chat tool into one that only describes it. Throws
 * {@link ToolRefusal} for input the agent can fix; the message goes back to it as the tool's answer.
 */
public interface ChatTool {

    String name();

    /** What the model reads about the tool. */
    String description();

    /** JSON schema of the arguments (an object). */
    String inputSchema();

    /** Runs the tool on {@code datasource}, the database the user asks about. */
    ChatToolResult execute(JsonNode args, String datasource);

    /** What the tool does with these arguments, for the user while it runs ("Running query"). Never throws. */
    default String activity(JsonNode args) {
        return "Working";
    }

    /** The tool as the model client sees it: name, description and schema; running it that way is a bug. */
    default AgentTool definition() {
        return new Definition(this);
    }

    /** A chat tool's description for the model client. */
    record Definition(ChatTool tool) implements AgentTool {

        @Override
        public String name() {
            return tool.name();
        }

        @Override
        public String description() {
            return tool.description();
        }

        @Override
        public String inputSchema() {
            return tool.inputSchema();
        }

        @Override
        public ToolResult execute(JsonNode args, ToolContext ctx) {
            throw new UnsupportedOperationException("Chat tools run in the chat graph: " + tool.name());
        }
    }
}
