package com.rmrx.delvequery.chat.agent.graph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.chat.agent.ChatAgentProperties;
import com.rmrx.delvequery.chat.agent.ChatRunStatus;
import com.rmrx.delvequery.chat.agent.output.ChatOutputSchema;
import com.rmrx.delvequery.chat.agent.tool.ChatTool;
import com.rmrx.delvequery.metadata.agent.llm.LlmClient;
import com.rmrx.delvequery.metadata.agent.llm.RetryingLlm;
import com.rmrx.delvequery.metadata.agent.tool.AgentTool;
import org.bsc.langgraph4j.action.NodeAction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;

/**
 * One model call with the chat tools and the output schema. Budget: with every model call spent the run ends
 * ({@code budget_spent}, no answer); the last allowed call, and any call after the tool budget is spent, is offered no
 * tools and preceded once by an "answer now" note, so the run ends with an answer when it can. A call that fails for
 * good (after transport retries) fails the run.
 */
@Component
public class ChatLlmNode implements NodeAction<ChatAgentState> {

    private static final Logger log = LoggerFactory.getLogger(ChatLlmNode.class);

    private final RetryingLlm llm;
    private final List<AgentTool> tools;
    private final ChatAgentProperties.Budget budget;

    public ChatLlmNode(RetryingLlm llm, List<ChatTool> tools, ChatAgentProperties props) {
        this.llm = llm;
        this.tools = tools.stream().map(ChatTool::definition).toList();
        this.budget = props.budget();
    }

    @Override
    public Map<String, Object> apply(ChatAgentState state) {
        Map<String, Object> out = new HashMap<>();
        int limit = budget.llmCalls();
        if (state.llmCalls() >= limit) {
            out.put(ChatAgentState.ROUTE, ChatAgentState.Route.END);
            out.put(ChatAgentState.STATUS, ChatRunStatus.BUDGET_SPENT);
            out.put(ChatAgentState.ERROR, "the budget of " + limit + " model calls was spent before a valid answer");
            return out;
        }
        boolean finalOnly = state.finalOnly() || state.llmCalls() + 1 >= limit;
        List<Message> messages = new ArrayList<>(state.messages());
        List<Message> added = new ArrayList<>();
        if (finalOnly && !state.finalNoted()) {
            UserMessage note = new UserMessage(ChatPrompt.ANSWER_NOW);
            messages.add(note);
            added.add(note);
            out.put(ChatAgentState.FINAL_NOTED, true);
            out.put(ChatAgentState.FINAL_ONLY, true);
        }
        LlmClient.Reply reply;
        try {
            reply = llm.call(messages, finalOnly ? List.of() : tools, ChatOutputSchema.JSON, null);
        } catch (RetryingLlm.LlmFailedException e) {
            out.put(ChatAgentState.ROUTE, ChatAgentState.Route.END);
            out.put(ChatAgentState.STATUS, ChatRunStatus.FAILED);
            out.put(ChatAgentState.ERROR, e.getMessage());
            return out;
        }
        var calls = reply.message().getToolCalls();
        log.info("Chat {} step {}{}: {} ({} in, {} cached / {} out tokens)", state.runId(), state.llmCalls() + 1,
                finalOnly ? " (no tools)" : "",
                calls == null || calls.isEmpty() ? "final answer"
                        : calls.size() + " tool call(s) " + calls.stream().map(c -> c.name()).toList(),
                reply.promptTokens(), reply.cachedTokens(), reply.completionTokens());
        added.add(reply.message());
        out.put(ChatAgentState.MESSAGES, added);
        if (state.llmCalls() == 0) {
            out.put(ChatAgentState.FIRST_PROMPT_TOKENS, reply.promptTokens());
        }
        out.put(ChatAgentState.LLM_CALLS, state.llmCalls() + 1);
        out.put(ChatAgentState.PROMPT_TOKENS, state.promptTokens() + reply.promptTokens());
        out.put(ChatAgentState.COMPLETION_TOKENS, state.completionTokens() + reply.completionTokens());
        out.put(ChatAgentState.CACHED_TOKENS, state.cachedTokens() + reply.cachedTokens());
        out.put(ChatAgentState.ROUTE, ChatAgentState.Route.GUARD);
        return out;
    }
}
