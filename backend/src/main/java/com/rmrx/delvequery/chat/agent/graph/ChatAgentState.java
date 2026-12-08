package com.rmrx.delvequery.chat.agent.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.chat.agent.ChatListener;
import com.rmrx.delvequery.chat.agent.ChatRunStatus;
import com.rmrx.delvequery.chat.agent.ChatTurn;
import com.rmrx.delvequery.chat.agent.TraceEntry;
import com.rmrx.delvequery.chat.agent.output.ChatOutput;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;

/**
 * State of one chat agent run in the graph. Appended channels: {@link #MESSAGES}, {@link #TRACE}, {@link #RAN_SQL};
 * every other key is overwritten by the node that returns it.
 */
public class ChatAgentState extends AgentState {

    public static final String RUN_ID = "run_id";
    public static final String QUESTION = "question";
    /** Earlier messages of the session ({@link ChatTurn}), oldest first. */
    public static final String HISTORY = "history";
    /** The datasource the question is about; every tool reads it. */
    public static final String DATASOURCE = "datasource";
    /** Hears tool activity ({@link ChatListener}). */
    public static final String LISTENER = "listener";
    /** Prompt tokens of the first model call: system prompt + history + question. */
    public static final String FIRST_PROMPT_TOKENS = "first_prompt_tokens";
    public static final String MESSAGES = "messages";
    /** Every tool call ({@link TraceEntry}). */
    public static final String TRACE = "trace";
    /** Whitespace-normalized SQL that {@code run_sql} ran successfully. */
    public static final String RAN_SQL = "ran_sql";
    public static final String LLM_CALLS = "llm_calls";
    public static final String TOOL_CALLS = "tool_calls";
    public static final String RETRIES = "validation_retries";
    public static final String PROMPT_TOKENS = "prompt_tokens";
    public static final String COMPLETION_TOKENS = "completion_tokens";
    public static final String CACHED_TOKENS = "cached_tokens";
    /** The budget is spent: the model is offered no tools and must answer. */
    public static final String FINAL_ONLY = "final_only";
    /** The "answer now" note was added to the conversation. */
    public static final String FINAL_NOTED = "final_noted";
    public static final String OUTPUT = "output";
    public static final String VIOLATIONS = "violations";
    /** Where the last node sends the run next (see {@link Route}). */
    public static final String ROUTE = "route";
    public static final String STATUS = "status";
    public static final String ERROR = "error";

    public static final Map<String, Channel<?>> SCHEMA = Map.of(
            MESSAGES, Channels.appenderWithDuplicate(ArrayList::new),
            TRACE, Channels.appenderWithDuplicate(ArrayList::new),
            RAN_SQL, Channels.appender(ArrayList::new));

    /** Routes chosen by nodes. */
    public static final class Route {
        public static final String LLM = "llm";
        public static final String GUARD = "guard";
        public static final String TOOLS = "tools";
        public static final String VALIDATE = "validate";
        public static final String END = "end";

        private Route() {
        }
    }

    public ChatAgentState(Map<String, Object> data) {
        super(data);
    }

    public String runId() {
        return this.<String>value(RUN_ID).orElse("?");
    }

    public String question() {
        return this.<String>value(QUESTION).orElseThrow();
    }

    public String datasource() {
        return this.<String>value(DATASOURCE).orElseThrow();
    }

    public List<ChatTurn> history() {
        return this.<List<ChatTurn>>value(HISTORY).orElse(List.of());
    }

    public ChatListener listener() {
        return this.<ChatListener>value(LISTENER).orElse(ChatListener.NONE);
    }

    public long firstPromptTokens() {
        return this.<Long>value(FIRST_PROMPT_TOKENS).orElse(0L);
    }

    public List<Message> messages() {
        return this.<List<Message>>value(MESSAGES).orElse(List.of());
    }

    /** The last assistant message, if the last message is one. */
    public AssistantMessage lastAssistant() {
        List<Message> m = messages();
        return !m.isEmpty() && m.getLast() instanceof AssistantMessage a ? a : null;
    }

    public List<TraceEntry> trace() {
        return this.<List<TraceEntry>>value(TRACE).orElse(List.of());
    }

    public List<String> ranSql() {
        return this.<List<String>>value(RAN_SQL).orElse(List.of());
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

    public boolean finalOnly() {
        return this.<Boolean>value(FINAL_ONLY).orElse(false);
    }

    public boolean finalNoted() {
        return this.<Boolean>value(FINAL_NOTED).orElse(false);
    }

    public ChatOutput output() {
        return this.<ChatOutput>value(OUTPUT).orElse(null);
    }

    public List<String> violations() {
        return this.<List<String>>value(VIOLATIONS).orElse(List.of());
    }

    public String route() {
        return this.<String>value(ROUTE).orElse(Route.END);
    }

    public ChatRunStatus status() {
        return this.<ChatRunStatus>value(STATUS).orElse(ChatRunStatus.RUNNING);
    }

    public String error() {
        return this.<String>value(ERROR).orElse(null);
    }
}
