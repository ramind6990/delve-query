package com.rmrx.delvequery.metadata.agent.tool;

import tools.jackson.databind.JsonNode;

/**
 * One function the table agent can call. Tools take names (never SQL), answer in the packet's text notation with
 * citable ids, and refuse bad input with a reason ({@link ToolRefusal}) so the agent can retry.
 */
public interface AgentTool {

    String name();

    /** What the model reads about the tool. */
    String description();

    /** JSON schema of the arguments (an object). */
    String inputSchema();

    /** Runs the tool; throws {@link ToolRefusal} for input the agent can fix. */
    ToolResult execute(JsonNode args, ToolContext ctx);
}
