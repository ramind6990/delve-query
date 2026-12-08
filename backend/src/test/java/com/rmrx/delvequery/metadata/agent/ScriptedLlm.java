package com.rmrx.delvequery.metadata.agent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import com.rmrx.delvequery.metadata.agent.llm.LlmClient;
import com.rmrx.delvequery.metadata.agent.tool.AgentTool;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;

/** A model that plays a script: each call takes the next step (which may throw). Records what it was sent. */
public class ScriptedLlm implements LlmClient {

    /** What one call received. */
    public record Call(List<Message> messages, List<String> tools, boolean schema, String forcedTool) {
    }

    private final Deque<Function<List<Message>, Reply>> steps = new ArrayDeque<>();
    private final List<Call> calls = new ArrayList<>();
    private final AtomicInteger ids = new AtomicInteger();

    public synchronized void reset() {
        steps.clear();
        calls.clear();
    }

    public synchronized ScriptedLlm then(Function<List<Message>, Reply> step) {
        steps.add(step);
        return this;
    }

    public ScriptedLlm thenTools(String... nameArgPairs) {
        List<AssistantMessage.ToolCall> list = new ArrayList<>();
        for (int i = 0; i < nameArgPairs.length; i += 2) {
            list.add(new AssistantMessage.ToolCall("call_" + ids.incrementAndGet(), "function", nameArgPairs[i],
                    nameArgPairs[i + 1]));
        }
        return then(m -> new Reply(AssistantMessage.builder().toolCalls(list).build(), 100, 10, 0));
    }

    public ScriptedLlm thenAnswer(String content) {
        return then(m -> new Reply(AssistantMessage.builder().content(content).build(), 100, 10, 0));
    }

    /** Builds the answer from what the run has seen so far (e.g. a question id from a tool answer). */
    public ScriptedLlm thenAnswer(Function<List<Message>, String> content) {
        return then(m -> new Reply(AssistantMessage.builder().content(content.apply(m)).build(), 100, 10, 0));
    }

    public ScriptedLlm thenThrow(RuntimeException e) {
        return then(m -> {
            throw e;
        });
    }

    public synchronized List<Call> calls() {
        return List.copyOf(calls);
    }

    public synchronized int remaining() {
        return steps.size();
    }

    @Override
    public synchronized Reply call(List<Message> messages, List<AgentTool> tools, String outputSchema,
                                   String forcedTool) {
        calls.add(new Call(List.copyOf(messages), tools.stream().map(AgentTool::name).toList(), outputSchema != null,
                forcedTool));
        Function<List<Message>, Reply> step = steps.poll();
        if (step == null) {
            throw new IllegalStateException("Script exhausted at call " + calls.size());
        }
        return step.apply(messages);
    }

    @Override
    public String model() {
        return "scripted";
    }
}
