package com.rmrx.delvequery.metadata.agent;

import static org.bsc.langgraph4j.StateGraph.END;
import static org.bsc.langgraph4j.StateGraph.START;
import static org.bsc.langgraph4j.action.AsyncEdgeAction.edge_async;
import static org.bsc.langgraph4j.action.AsyncNodeAction.node_async;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import com.rmrx.delvequery.metadata.agent.graph.ForceEscalateNode;
import com.rmrx.delvequery.metadata.agent.graph.LlmNode;
import com.rmrx.delvequery.metadata.agent.graph.PersistNode;
import com.rmrx.delvequery.metadata.agent.graph.PrepareNode;
import com.rmrx.delvequery.metadata.agent.graph.ResponseGuardNode;
import com.rmrx.delvequery.metadata.agent.graph.TableAgentState;
import com.rmrx.delvequery.metadata.agent.graph.TableAgentState.Route;
import com.rmrx.delvequery.metadata.agent.graph.ToolNode;
import com.rmrx.delvequery.metadata.agent.graph.ValidateNode;
import com.rmrx.delvequery.metadata.agent.llm.RetryingLlm;
import com.rmrx.delvequery.metadata.agent.store.AgentRunStore;
import com.rmrx.delvequery.metadata.agent.tool.CatalogLookup;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunMode;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunStatus;
import com.rmrx.delvequery.persistence.Databases;
import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.StateGraph;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Runs the table agent on one table: a langgraph4j graph over the nodes of {@code agent.graph}.
 * <pre>
 * prepare -> llm -> guard -+- tool calls -> tools -+- budget left -> llm
 *                          |                       \- budget spent -> escalate
 *                          \- final answer -> validate -+- ok -> persist -> END
 *                                                       +- problems, corrections left -> llm
 *                                                       \- corrections spent -> escalate
 * llm: step budget spent -> escalate; model call failed for good -> END (failed)
 * escalate -> END (escalated, run_limit question)
 * </pre>
 * The run is recorded in {@code agent_run}. Only the harvest mode is wired so far; the state and prompt carry the
 * mode for the resolve run.
 */
@Service
public class TableAgent {

    private static final Logger log = LoggerFactory.getLogger(TableAgent.class);

    /** Graph steps at most (nodes executed); the agent budget ends a run long before. */
    static final int RECURSION_LIMIT = 10_000;

    private final Databases databases;
    private final CatalogLookup catalog;
    private final AgentProperties props;
    private final AgentRunStore runs;
    private final RetryingLlm llm;
    private final CompiledGraph<TableAgentState> graph;

    public TableAgent(Databases databases, CatalogLookup catalog, AgentProperties props, AgentRunStore runs,
                      RetryingLlm llm, PrepareNode prepare, LlmNode llmNode, ResponseGuardNode guard,
                      ToolNode tools, ValidateNode validate, ForceEscalateNode escalate, PersistNode persist)
            throws GraphStateException {
        this.databases = databases;
        this.catalog = catalog;
        this.props = props;
        this.runs = runs;
        this.llm = llm;
        this.graph = build(prepare, llmNode, guard, tools, validate, escalate, persist);
    }

    static CompiledGraph<TableAgentState> build(PrepareNode prepare, LlmNode llmNode, ResponseGuardNode guard,
                                                ToolNode tools, ValidateNode validate, ForceEscalateNode escalate,
                                                PersistNode persist) throws GraphStateException {
        return new StateGraph<>(TableAgentState.SCHEMA, TableAgentState::new)
                .addNode("prepare", node_async(prepare))
                .addNode(Route.LLM, node_async(llmNode))
                .addNode(Route.GUARD, node_async(guard))
                .addNode(Route.TOOLS, node_async(tools))
                .addNode(Route.VALIDATE, node_async(validate))
                .addNode(Route.ESCALATE, node_async(escalate))
                .addNode(Route.PERSIST, node_async(persist))
                .addEdge(START, "prepare")
                .addEdge("prepare", Route.LLM)
                .addConditionalEdges(Route.LLM, edge_async(TableAgentState::route),
                        Map.of(Route.GUARD, Route.GUARD, Route.ESCALATE, Route.ESCALATE, Route.END, END))
                .addConditionalEdges(Route.GUARD, edge_async(TableAgentState::route),
                        Map.of(Route.TOOLS, Route.TOOLS, Route.VALIDATE, Route.VALIDATE))
                .addConditionalEdges(Route.TOOLS, edge_async(TableAgentState::route),
                        Map.of(Route.LLM, Route.LLM, Route.ESCALATE, Route.ESCALATE))
                .addConditionalEdges(Route.VALIDATE, edge_async(TableAgentState::route),
                        Map.of(Route.LLM, Route.LLM, Route.PERSIST, Route.PERSIST, Route.ESCALATE, Route.ESCALATE))
                .addEdge(Route.ESCALATE, END)
                .addEdge(Route.PERSIST, END)
                .compile(CompileConfig.builder().recursionLimit(RECURSION_LIMIT).build());
    }

    /** The outcome of one run. */
    public record Result(long runId, String table, RunStatus status, int llmCalls, int toolCalls, int retries,
                         long promptTokens, long completionTokens, long cachedTokens, List<Long> edges, List<String> questions,
                         Long runLimitQuestion, int factsWritten, List<String> violations, String error) {
    }

    /** Runs the agent on a table of the active datasource. */
    public Result run(String schema, String relation, RunMode mode) {
        return run(schema, relation, mode, null);
    }

    /** {@code limits} null = the configured budget for the table's width. */
    Result run(String schema, String relation, RunMode mode, AgentProperties.Limits limits) {
        if (mode != RunMode.HARVEST) {
            throw new UnsupportedOperationException("Only the harvest run is built so far");
        }
        String datasource = databases.activeName();
        CatalogLookup.Relation r = catalog.find(datasource, schema, relation)
                .orElseThrow(() -> new NoSuchElementException("No relation " + schema + "." + relation + " in "
                                                              + datasource));
        List<String> columns = List.copyOf(r.columns().keySet());
        long runId = runs.open(datasource, schema, relation, mode, llm.model());
        RunInfo run = new RunInfo(runId, datasource, schema, relation, r.id(), r.kind(), mode, columns,
                limits != null ? limits : props.budget().forColumns(columns.size()));
        log.info("Agent run {} on {} ({} columns, budget {})", runId, run.qualified(), columns.size(), run.limits());

        Map<String, Object> input = new HashMap<>();
        input.put(TableAgentState.RUN, run);
        TableAgentState state;
        try {
            state = graph.invoke(input, RunnableConfig.builder().disableCloneState().build())
                    .orElseThrow(() -> new IllegalStateException("The graph returned no state"));
        } catch (RuntimeException e) {
            log.error("Agent run {} on {} failed", runId, run.qualified(), e);
            runs.finish(runId, RunStatus.FAILED, new AgentRunStore.Usage(0, 0, 0, 0, 0, 0), List.of(), e.toString());
            return new Result(runId, run.qualified(), RunStatus.FAILED, 0, 0, 0, 0, 0, 0, List.of(), List.of(), null, 0,
                    List.of(), e.toString());
        }
        RunStatus status = state.status() == RunStatus.RUNNING ? RunStatus.FAILED : state.status();
        String error = state.status() == RunStatus.RUNNING ? "The graph ended without an outcome" : state.error();
        runs.finish(runId, status, new AgentRunStore.Usage(state.llmCalls(), state.toolCalls(), state.retries(),
                state.promptTokens(), state.completionTokens(), state.cachedTokens()), state.violations(), error);
        int facts = state.<Integer>value(PersistNode.FACTS).orElse(0);
        log.info("Agent run {} on {}: {} ({} model calls, {} tool calls, {} corrections, {} facts)", runId,
                run.qualified(), status.key(), state.llmCalls(), state.toolCalls(), state.retries(), facts);
        return new Result(runId, run.qualified(), status, state.llmCalls(), state.toolCalls(), state.retries(),
                state.promptTokens(), state.completionTokens(), state.cachedTokens(), state.edges(),
                state.questions().stream().map(q -> q.ref()).distinct().toList(), state.runLimitQuestion(), facts,
                state.violations(), error);
    }
}
