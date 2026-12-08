package com.rmrx.delvequery.chat.agent;

import static org.bsc.langgraph4j.StateGraph.END;
import static org.bsc.langgraph4j.StateGraph.START;
import static org.bsc.langgraph4j.action.AsyncEdgeAction.edge_async;
import static org.bsc.langgraph4j.action.AsyncNodeAction.node_async;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.rmrx.delvequery.chat.agent.graph.ChatAgentState;
import com.rmrx.delvequery.chat.agent.graph.ChatAgentState.Route;
import com.rmrx.delvequery.chat.agent.graph.ChatGuardNode;
import com.rmrx.delvequery.chat.agent.graph.ChatLlmNode;
import com.rmrx.delvequery.chat.agent.graph.ChatPrepareNode;
import com.rmrx.delvequery.chat.agent.graph.ChatToolNode;
import com.rmrx.delvequery.chat.agent.graph.ChatValidateNode;
import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.StateGraph;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Answers one business question about a datasource the caller names: finds tables through the embedded documents, reads
 * their cards and column blocks, runs read-only SQL on the target and answers with a structured output. One message
 * in, one answer out; the caller may pass the session's earlier messages as context. Nothing is stored here (the
 * result carries the tool trace).
 * <pre>
 * prepare -> llm -> guard -+- tool calls -> tools -> llm
 *                          \- final answer -> validate -+- ok -> END (done / budget_spent)
 *                                                       +- problems, corrections left -> llm
 *                                                       \- corrections spent -> END (invalid_output)
 * llm: model calls spent -> END (budget_spent); last call or tool budget spent -> called without tools
 *      model call failed for good -> END (failed)
 * </pre>
 */
@Service
public class ChatAgent {

    private static final Logger log = LoggerFactory.getLogger(ChatAgent.class);

    /** Graph steps at most (nodes executed); the budget ends a run long before. */
    static final int RECURSION_LIMIT = 1_000;

    private final ChatAgentProperties props;
    private final CompiledGraph<ChatAgentState> graph;

    public ChatAgent(ChatAgentProperties props, ChatPrepareNode prepare, ChatLlmNode llm, ChatGuardNode guard,
                     ChatToolNode tools, ChatValidateNode validate) throws GraphStateException {
        this.props = props;
        this.graph = new StateGraph<>(ChatAgentState.SCHEMA, ChatAgentState::new)
                .addNode("prepare", node_async(prepare))
                .addNode(Route.LLM, node_async(llm))
                .addNode(Route.GUARD, node_async(guard))
                .addNode(Route.TOOLS, node_async(tools))
                .addNode(Route.VALIDATE, node_async(validate))
                .addEdge(START, "prepare")
                .addEdge("prepare", Route.LLM)
                .addConditionalEdges(Route.LLM, edge_async(ChatAgentState::route),
                        Map.of(Route.GUARD, Route.GUARD, Route.END, END))
                .addConditionalEdges(Route.GUARD, edge_async(ChatAgentState::route),
                        Map.of(Route.TOOLS, Route.TOOLS, Route.VALIDATE, Route.VALIDATE))
                .addEdge(Route.TOOLS, Route.LLM)
                .addConditionalEdges(Route.VALIDATE, edge_async(ChatAgentState::route),
                        Map.of(Route.LLM, Route.LLM, Route.END, END))
                .compile(CompileConfig.builder().recursionLimit(RECURSION_LIMIT).build());
    }

    /**
     * Answers {@code question} about {@code datasource}, synchronously, with the session's earlier messages as context.
     *
     * @param datasource a configured datasource with a finished harvest; every tool reads it
     * @param history    earlier questions and answers, oldest first
     * @param listener   hears each tool call as it starts
     */
    public ChatResult ask(String datasource, List<ChatTurn> history, String question, ChatListener listener) {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("The question is empty");
        }
        String runId = UUID.randomUUID().toString().substring(0, 8);
        long started = System.nanoTime();
        log.info("Chat {} on {}: \"{}\" ({} earlier messages, budget {})", runId, datasource, question.strip(),
                history.size(), props.budget());
        Map<String, Object> input = new HashMap<>();
        input.put(ChatAgentState.RUN_ID, runId);
        input.put(ChatAgentState.QUESTION, question.strip());
        input.put(ChatAgentState.DATASOURCE, datasource);
        input.put(ChatAgentState.HISTORY, List.copyOf(history));
        input.put(ChatAgentState.LISTENER, listener == null ? ChatListener.NONE : listener);
        ChatAgentState state;
        try {
            state = graph.invoke(input, RunnableConfig.builder().disableCloneState().build())
                    .orElseThrow(() -> new IllegalStateException("The graph returned no state"));
        } catch (RuntimeException e) {
            log.error("Chat {} failed", runId, e);
            return new ChatResult(runId, question, ChatRunStatus.FAILED, null, e.toString(), List.of(), 0, 0, 0, 0, 0,
                    0, 0, millis(started), List.of());
        }
        ChatRunStatus status = state.status() == ChatRunStatus.RUNNING ? ChatRunStatus.FAILED : state.status();
        String error = state.status() == ChatRunStatus.RUNNING ? "The graph ended without an outcome" : state.error();
        List<String> violations = state.output() == null ? state.violations() : List.of();
        ChatResult result = new ChatResult(runId, question, status, state.output(), error, violations,
                state.llmCalls(), state.toolCalls(), state.retries(), state.promptTokens(), state.completionTokens(),
                state.cachedTokens(), state.firstPromptTokens(), millis(started), state.trace());
        log.info("Chat {}: {} ({} model calls, {} tool calls {}, {} corrections, {} in / {} cached / {} out tokens, "
                 + "{} ms)", runId, status.key(), result.llmCalls(), result.toolCalls(),
                state.trace().stream().map(TraceEntry::tool).toList(), result.corrections(), result.promptTokens(),
                result.cachedTokens(), result.completionTokens(), result.millis());
        return result;
    }

    private static long millis(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }
}
