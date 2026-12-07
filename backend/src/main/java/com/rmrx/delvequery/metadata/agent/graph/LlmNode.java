package com.rmrx.delvequery.metadata.agent.graph;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.agent.llm.LlmClient;
import com.rmrx.delvequery.metadata.agent.llm.RetryingLlm;
import com.rmrx.delvequery.metadata.agent.output.OutputSchema;
import com.rmrx.delvequery.metadata.agent.tool.AgentTool;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunStatus;
import org.bsc.langgraph4j.action.NodeAction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * One model call with every tool offered and the output schema as response format. Checks the step budget first:
 * out of steps, the run is force-escalated. A call that fails for good (after transport retries) fails the run.
 */
@Component
public class LlmNode implements NodeAction<TableAgentState> {

    private static final Logger log = LoggerFactory.getLogger(LlmNode.class);

    private final RetryingLlm llm;
    private final List<AgentTool> tools;
    private final String schema;

    public LlmNode(RetryingLlm llm, List<AgentTool> tools, OutputSchema schema) {
        this.llm = llm;
        this.tools = List.copyOf(tools);
        this.schema = schema.json();
    }

    @Override
    public Map<String, Object> apply(TableAgentState state) {
        Map<String, Object> out = new HashMap<>();
        int limit = state.run().limits().llmCalls();
        if (state.llmCalls() >= limit) {
            out.put(TableAgentState.ROUTE, TableAgentState.Route.ESCALATE);
            out.put(TableAgentState.ESCALATE_REASON, "step budget of " + limit + " model calls spent");
            return out;
        }
        LlmClient.Reply reply;
        try {
            reply = llm.call(state.messages(), tools, schema, null);
        } catch (RetryingLlm.LlmFailedException e) {
            out.put(TableAgentState.ROUTE, TableAgentState.Route.END);
            out.put(TableAgentState.STATUS, RunStatus.FAILED);
            out.put(TableAgentState.ERROR, e.getMessage());
            return out;
        }
        var calls = reply.message().getToolCalls();
        log.info("Run {} step {}: {} ({} in, {} cached / {} out tokens)", state.run().runId(), state.llmCalls() + 1,
                calls == null || calls.isEmpty() ? "final answer"
                        : calls.size() + " tool call(s) " + calls.stream().map(c -> c.name()).toList(),
                reply.promptTokens(), reply.cachedTokens(), reply.completionTokens());
        out.put(TableAgentState.MESSAGES, List.of(reply.message()));
        out.put(TableAgentState.LLM_CALLS, state.llmCalls() + 1);
        out.put(TableAgentState.PROMPT_TOKENS, state.promptTokens() + reply.promptTokens());
        out.put(TableAgentState.COMPLETION_TOKENS, state.completionTokens() + reply.completionTokens());
        out.put(TableAgentState.CACHED_TOKENS, state.cachedTokens() + reply.cachedTokens());
        out.put(TableAgentState.ROUTE, TableAgentState.Route.GUARD);
        return out;
    }
}
