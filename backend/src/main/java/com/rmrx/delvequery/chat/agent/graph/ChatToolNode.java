package com.rmrx.delvequery.chat.agent.graph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.rmrx.delvequery.chat.agent.ChatAgentProperties;
import com.rmrx.delvequery.chat.agent.TraceEntry;
import com.rmrx.delvequery.chat.agent.tool.ChatTool;
import com.rmrx.delvequery.chat.agent.tool.ChatToolResult;
import com.rmrx.delvequery.chat.agent.tool.ReadOnlySql;
import com.rmrx.delvequery.metadata.agent.tool.ToolRefusal;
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
 * as the tool's answer. Every executed call counts against the tool budget (refused ones too); calls past it are
 * answered "not run", and from then on the model is offered no tools ({@link ChatAgentState#FINAL_ONLY}). Every call
 * lands in the trace; SQL that ran is remembered for the output check.
 */
@Component
public class ChatToolNode implements NodeAction<ChatAgentState> {

    private static final Logger log = LoggerFactory.getLogger(ChatToolNode.class);

    private final Map<String, ChatTool> tools;
    private final ObjectMapper json;
    private final ChatAgentProperties.Budget budget;

    public ChatToolNode(List<ChatTool> tools, ObjectMapper json, ChatAgentProperties props) {
        this.tools = tools.stream().collect(Collectors.toMap(ChatTool::name, Function.identity()));
        this.json = json;
        this.budget = props.budget();
    }

    @Override
    public Map<String, Object> apply(ChatAgentState state) {
        AssistantMessage reply = state.lastAssistant();
        int used = state.toolCalls();
        int limit = budget.toolCalls();
        boolean closed = state.finalOnly();
        List<ToolResponseMessage.ToolResponse> responses = new ArrayList<>();
        List<TraceEntry> trace = new ArrayList<>();
        List<String> ran = new ArrayList<>();

        for (AssistantMessage.ToolCall call : reply == null ? List.<AssistantMessage.ToolCall>of() : reply.getToolCalls()) {
            long started = System.nanoTime();
            Outcome o;
            if (closed || used >= limit) {
                o = new Outcome(TraceEntry.NOT_RUN, "Not run: no tool calls are left (budget of " + limit
                                                    + "). Answer now with the structured output.");
            } else {
                used++;
                announce(state, call);
                o = execute(state, call, ran);
            }
            long ms = (System.nanoTime() - started) / 1_000_000;
            log.info("Chat {} tool #{} {}({}) -> {} {} ({} chars, {} ms)", state.runId(), used, call.name(),
                    shorten(call.arguments(), 300), o.outcome(), shorten(firstLine(o.text()), 160), o.text().length(),
                    ms);
            log.debug("Chat {} tool {} full answer:\n{}", state.runId(), call.name(), o.text());
            trace.add(new TraceEntry(state.llmCalls(), call.name(), call.arguments(), o.outcome(), o.text().length(),
                    ms, shorten(firstLine(o.text()), 200)));
            responses.add(new ToolResponseMessage.ToolResponse(call.id(), call.name(), o.text()));
        }

        Map<String, Object> out = new HashMap<>();
        out.put(ChatAgentState.MESSAGES, List.of(ToolResponseMessage.builder().responses(responses).build()));
        out.put(ChatAgentState.TOOL_CALLS, used);
        out.put(ChatAgentState.TRACE, trace);
        out.put(ChatAgentState.RAN_SQL, ran);
        if (used >= limit) {
            out.put(ChatAgentState.FINAL_ONLY, true);
        }
        out.put(ChatAgentState.ROUTE, ChatAgentState.Route.LLM);
        return out;
    }

    /** Tells the run's listener what the tool is about to do; a listener failure never stops the run. */
    private void announce(ChatAgentState state, AssistantMessage.ToolCall call) {
        ChatTool tool = tools.get(call.name());
        String text = "Working";
        if (tool != null) {
            try {
                String raw = call.arguments() == null || call.arguments().isBlank() ? "{}" : call.arguments();
                text = tool.activity(json.readTree(raw));
            } catch (RuntimeException e) {
                text = tool.activity(json.createObjectNode());
            }
        }
        try {
            state.listener().onActivity(call.name(), text);
        } catch (RuntimeException e) {
            log.warn("Chat {} listener failed: {}", state.runId(), e.toString());
        }
    }

    private Outcome execute(ChatAgentState state, AssistantMessage.ToolCall call, List<String> ran) {
        ChatTool tool = tools.get(call.name());
        if (tool == null) {
            return new Outcome(TraceEntry.UNKNOWN_TOOL, "Unknown tool '" + call.name() + "'. Tools: "
                                                         + String.join(", ", tools.keySet()) + ".");
        }
        JsonNode args;
        try {
            String raw = call.arguments() == null || call.arguments().isBlank() ? "{}" : call.arguments();
            args = json.readTree(raw);
        } catch (JacksonException e) {
            return new Outcome(TraceEntry.REFUSED, "Refused: the arguments are not valid JSON.");
        }
        try {
            ChatToolResult result = tool.execute(args, state.datasource());
            if (result.ranSql() != null) {
                ran.add(ReadOnlySql.normalize(result.ranSql()));
            }
            return new Outcome(TraceEntry.OK, result.text());
        } catch (ToolRefusal e) {
            return new Outcome(TraceEntry.REFUSED, "Refused: " + e.getMessage());
        } catch (RuntimeException e) {
            log.warn("Chat tool {} failed on {}: {}", call.name(), call.arguments(), e.toString());
            return new Outcome(TraceEntry.ERROR, "Tool error: " + e.getMessage());
        }
    }

    private record Outcome(String outcome, String text) {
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
}
