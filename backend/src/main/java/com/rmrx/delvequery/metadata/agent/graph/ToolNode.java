package com.rmrx.delvequery.metadata.agent.graph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.rmrx.delvequery.metadata.agent.RunInfo;
import com.rmrx.delvequery.metadata.agent.tool.AgentTool;
import com.rmrx.delvequery.metadata.agent.tool.ToolContext;
import com.rmrx.delvequery.metadata.agent.tool.ToolRefusal;
import com.rmrx.delvequery.metadata.agent.tool.ToolResult;
import com.rmrx.delvequery.metadata.agent.tool.ToolResult.RaisedQuestion;
import org.bsc.langgraph4j.action.NodeAction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Runs the tool calls of the last model reply, in order, and answers every call id. A refusal or an error goes back
 * as the tool's answer. Every executed call counts against the tool budget (refused ones too); calls past the budget
 * are answered "not run" and the run is force-escalated. Questions and edges returned by tools are tracked in the
 * state for the output validator.
 */
@Component
public class ToolNode implements NodeAction<TableAgentState> {

    private static final Logger log = LoggerFactory.getLogger(ToolNode.class);

    private final Map<String, AgentTool> tools;
    private final ObjectMapper json;

    public ToolNode(List<AgentTool> tools, ObjectMapper json) {
        this.tools = tools.stream().collect(Collectors.toMap(AgentTool::name, Function.identity()));
        this.json = json;
    }

    @Override
    public Map<String, Object> apply(TableAgentState state) {
        RunInfo run = state.run();
        AssistantMessage reply = state.lastAssistant();
        int used = state.toolCalls();
        int limit = run.limits().toolCalls();
        int questions = state.questions().size();
        List<ToolResponseMessage.ToolResponse> responses = new ArrayList<>();
        List<RaisedQuestion> raised = new ArrayList<>();
        List<Long> edges = new ArrayList<>();
        List<Long> resolved = new ArrayList<>();
        boolean outOfBudget = false;

        for (AssistantMessage.ToolCall call : reply == null ? List.<AssistantMessage.ToolCall>of() : reply.getToolCalls()) {
            String answer;
            long started = System.nanoTime();
            if (used >= limit) {
                outOfBudget = true;
                answer = "Not run: the tool budget of " + limit + " calls is spent.";
            } else {
                used++;
                answer = execute(call, new ToolContext(run, questions + raised.size()), raised, edges, resolved);
            }
            log.info("Run {} tool #{} {}({}) -> {} ({} chars, {} ms)", run.runId(), used, call.name(),
                    shorten(call.arguments(), 300), shorten(firstLine(answer), 160), answer.length(),
                    (System.nanoTime() - started) / 1_000_000);
            log.debug("Run {} tool {} full answer:\n{}", run.runId(), call.name(), answer);
            responses.add(new ToolResponseMessage.ToolResponse(call.id(), call.name(), answer));
        }

        Map<String, Object> out = new HashMap<>();
        out.put(TableAgentState.MESSAGES, List.of(ToolResponseMessage.builder().responses(responses).build()));
        out.put(TableAgentState.TOOL_CALLS, used);
        out.put(TableAgentState.QUESTIONS, raised);
        out.put(TableAgentState.EDGES, edges);
        out.put(TableAgentState.RESOLVED, resolved);
        if (outOfBudget) {
            out.put(TableAgentState.ROUTE, TableAgentState.Route.ESCALATE);
            out.put(TableAgentState.ESCALATE_REASON, "tool budget of " + limit + " calls spent");
        } else {
            out.put(TableAgentState.ROUTE, TableAgentState.Route.LLM);
        }
        return out;
    }

    private static String firstLine(String s) {
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl) + " …";
    }

    private static String shorten(String s, int max) {
        if (s == null) {
            return "";
        }
        String flat = s.replaceAll("\\s+", " ").strip();
        return flat.length() <= max ? flat : flat.substring(0, max) + "…";
    }

    private String execute(AssistantMessage.ToolCall call, ToolContext ctx, List<RaisedQuestion> raised,
                           List<Long> edges, List<Long> resolved) {
        AgentTool tool = tools.get(call.name());
        if (tool == null) {
            return "Unknown tool '" + call.name() + "'. Tools: " + String.join(", ", tools.keySet()) + ".";
        }
        JsonNode args;
        try {
            String raw = call.arguments() == null || call.arguments().isBlank() ? "{}" : call.arguments();
            args = json.readTree(raw);
        } catch (JacksonException e) {
            return "Refused: the arguments are not valid JSON.";
        }
        try {
            ToolResult result = tool.execute(args, ctx);
            if (result.question() != null) {
                raised.add(result.question());
            }
            if (result.edgeId() != null) {
                edges.add(result.edgeId());
            }
            resolved.addAll(result.resolved());
            return result.text();
        } catch (ToolRefusal e) {
            return "Refused: " + e.getMessage();
        } catch (RuntimeException e) {
            log.warn("Tool {} failed on {}: {}", call.name(), call.arguments(), e.toString());
            return "Tool error: " + e.getMessage();
        }
    }
}
