package com.rmrx.delvequery.metadata.agent.llm;

/** A model call that failed for a reason worth retrying: timeout, connection, rate limit, server error. */
public class LlmTransientException extends RuntimeException {

    public LlmTransientException(String message, Throwable cause) {
        super(message, cause);
    }
}
