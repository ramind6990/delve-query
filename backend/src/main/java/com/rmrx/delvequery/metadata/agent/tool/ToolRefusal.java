package com.rmrx.delvequery.metadata.agent.tool;

/** A tool call the agent can fix: the message goes back to it as the tool's answer. */
public class ToolRefusal extends RuntimeException {

    public ToolRefusal(String message) {
        super(message);
    }
}
