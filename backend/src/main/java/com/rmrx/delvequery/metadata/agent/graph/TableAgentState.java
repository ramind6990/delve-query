package com.rmrx.delvequery.metadata.agent.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.agent.RunInfo;
import com.rmrx.delvequery.metadata.agent.output.TableAgentOutput;
import com.rmrx.delvequery.metadata.agent.tool.ToolResult.RaisedQuestion;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunStatus;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;

/**
 * State of one table agent run in the graph. Appended channels: {@link #MESSAGES}, {@link #QUESTIONS},
 * {@link #EDGES}, {@link #RESOLVED}; every other key is overwritten by the node that returns it.
 */
public class TableAgentState extends AgentState {

    public static final String RUN = "run";
    public static final String MESSAGES = "messages";
    public static final String QUESTIONS = "questions";
    public static final String EDGES = "edges";
    /** Questions a resolve run settled during the run (an edge resting on their answer). */
    public static final String RESOLVED = "resolved";
    public static final String LLM_CALLS = "llm_calls";
    public static final String TOOL_CALLS = "tool_calls";
    public static final String RETRIES = "validation_retries";
    public static final String PROMPT_TOKENS = "prompt_tokens";
    public static final String COMPLETION_TOKENS = "completion_tokens";
    public static final String CACHED_TOKENS = "cached_tokens";
    public static final String OUTPUT = "output";
    public static final String VIOLATIONS = "violations";
    /** Where the last node sends the run next (see {@link Route}). */
    public static final String ROUTE = "route";
    /** Why the run is being force-escalated. */
    public static final String ESCALATE_REASON = "escalate_reason";
    public static final String STATUS = "status";
    public static final String ERROR = "error";
    public static final String RUN_LIMIT_QUESTION = "run_limit_question";

    public static final Map<String, Channel<?>> SCHEMA = Map.of(
            MESSAGES, Channels.appenderWithDuplicate(ArrayList::new),
            QUESTIONS, Channels.appender(ArrayList::new),
            EDGES, Channels.appender(ArrayList::new),
            RESOLVED, Channels.appender(ArrayList::new));

    /** Routes chosen by nodes. */
    public static final class Route {
        public static final String LLM = "llm";
        public static final String GUARD = "guard";
        public static final String TOOLS = "tools";
        public static final String VALIDATE = "validate";
        public static final String PERSIST = "persist";
        public static final String ESCALATE = "escalate";
        public static final String END = "end";

        private Route() {
        }
    }

    public TableAgentState(Map<String, Object> data) {
        super(data);
    }

    public RunInfo run() {
        return this.<RunInfo>value(RUN).orElseThrow();
    }

    public List<Message> messages() {
        return this.<List<Message>>value(MESSAGES).orElse(List.of());
    }

    /** The last assistant message, if the last message is one. */
    public AssistantMessage lastAssistant() {
        List<Message> m = messages();
        return !m.isEmpty() && m.getLast() instanceof AssistantMessage a ? a : null;
    }

    public List<RaisedQuestion> questions() {
        return this.<List<RaisedQuestion>>value(QUESTIONS).orElse(List.of());
    }

    public List<Long> edges() {
        return this.<List<Long>>value(EDGES).orElse(List.of());
    }

    public List<Long> resolved() {
        return this.<List<Long>>value(RESOLVED).orElse(List.of());
    }

    public int llmCalls() {
        return this.<Integer>value(LLM_CALLS).orElse(0);
    }

    public int toolCalls() {
        return this.<Integer>value(TOOL_CALLS).orElse(0);
    }

    public int retries() {
        return this.<Integer>value(RETRIES).orElse(0);
    }

    public long promptTokens() {
        return this.<Long>value(PROMPT_TOKENS).orElse(0L);
    }

    public long completionTokens() {
        return this.<Long>value(COMPLETION_TOKENS).orElse(0L);
    }

    public long cachedTokens() {
        return this.<Long>value(CACHED_TOKENS).orElse(0L);
    }

    public TableAgentOutput output() {
        return this.<TableAgentOutput>value(OUTPUT).orElse(null);
    }

    public List<String> violations() {
        return this.<List<String>>value(VIOLATIONS).orElse(List.of());
    }

    public String route() {
        return this.<String>value(ROUTE).orElse(Route.END);
    }

    public String escalateReason() {
        return this.<String>value(ESCALATE_REASON).orElse(null);
    }

    public RunStatus status() {
        return this.<RunStatus>value(STATUS).orElse(RunStatus.RUNNING);
    }

    public String error() {
        return this.<String>value(ERROR).orElse(null);
    }

    public Long runLimitQuestion() {
        return this.<Long>value(RUN_LIMIT_QUESTION).orElse(null);
    }
}
