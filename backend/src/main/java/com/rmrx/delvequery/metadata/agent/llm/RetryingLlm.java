package com.rmrx.delvequery.metadata.agent.llm;

import java.time.Duration;
import java.util.List;

import com.rmrx.delvequery.metadata.agent.AgentProperties;
import com.rmrx.delvequery.metadata.agent.tool.AgentTool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Transport retry around {@link LlmClient}: a transient failure is retried with exponential backoff
 * ({@code delveq.agent.llm-retry}); retries are not counted in the agent's budget. Anything else, or the last
 * attempt's failure, ends the call with {@link LlmFailedException}.
 */
@Component
public class RetryingLlm {

    private static final Logger log = LoggerFactory.getLogger(RetryingLlm.class);

    private final LlmClient client;
    private final AgentProperties.LlmRetry retry;
    private final Sleeper sleeper;

    @Autowired
    public RetryingLlm(LlmClient client, AgentProperties props) {
        this(client, props.llmRetry(), Sleeper.THREAD);
    }

    RetryingLlm(LlmClient client, AgentProperties.LlmRetry retry, Sleeper sleeper) {
        this.client = client;
        this.retry = retry;
        this.sleeper = sleeper;
    }

    /** Waits between attempts (replaced in tests). */
    public interface Sleeper {
        Sleeper THREAD = d -> Thread.sleep(d.toMillis());

        void sleep(Duration d) throws InterruptedException;
    }

    /** The model call failed for good (not retryable, or out of attempts). */
    public static class LlmFailedException extends RuntimeException {
        public LlmFailedException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public String model() {
        return client.model();
    }

    public LlmClient.Reply call(List<Message> messages, List<AgentTool> tools, String outputSchema,
                                String forcedTool) {
        int attempts = Math.max(1, retry.attempts());
        Duration backoff = retry.initialBackoff();
        for (int attempt = 1; ; attempt++) {
            try {
                return client.call(messages, tools, outputSchema, forcedTool);
            } catch (LlmTransientException e) {
                if (attempt >= attempts) {
                    throw new LlmFailedException("Model call failed after " + attempts + " attempts: "
                                                 + e.getMessage(), e);
                }
                log.warn("Model call failed (attempt {} of {}), retrying in {}: {}", attempt, attempts, backoff,
                        e.getMessage());
                try {
                    sleeper.sleep(backoff);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new LlmFailedException("Interrupted while waiting to retry the model call", ie);
                }
                backoff = backoff.multipliedBy(2);
                if (backoff.compareTo(retry.maxBackoff()) > 0) {
                    backoff = retry.maxBackoff();
                }
            } catch (RuntimeException e) {
                throw new LlmFailedException("Model call failed: " + e.getMessage(), e);
            }
        }
    }
}
