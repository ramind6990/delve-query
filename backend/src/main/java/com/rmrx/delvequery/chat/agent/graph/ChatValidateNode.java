package com.rmrx.delvequery.chat.agent.graph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.chat.agent.ChatAgentProperties;
import com.rmrx.delvequery.chat.agent.ChatRunStatus;
import com.rmrx.delvequery.chat.agent.output.ChatOutput;
import com.rmrx.delvequery.chat.agent.tool.ReadOnlySql;
import com.rmrx.delvequery.document.DocumentStore;
import com.rmrx.delvequery.persistence.Databases;
import org.bsc.langgraph4j.action.NodeAction;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Checks the model's final answer: valid JSON of {@link ChatOutput}, a non-empty answer, an SQL (when given) that
 * {@code run_sql} ran successfully in this run, and tables that exist (have a card). Valid: the run ends
 * ({@code done}, or {@code budget_spent} when the answer was forced). Invalid: the problems go back to the model while
 * corrections remain, then the run ends {@code invalid_output}.
 */
@Component
public class ChatValidateNode implements NodeAction<ChatAgentState> {

    private final ObjectMapper json;
    private final DocumentStore documents;
    private final Databases databases;
    private final ChatAgentProperties.Budget budget;

    public ChatValidateNode(ObjectMapper json, DocumentStore documents, Databases databases,
                            ChatAgentProperties props) {
        this.json = json;
        this.documents = documents;
        this.databases = databases;
        this.budget = props.budget();
    }

    @Override
    public Map<String, Object> apply(ChatAgentState state) {
        AssistantMessage reply = state.lastAssistant();
        String text = reply == null ? null : reply.getText();
        List<String> violations = new ArrayList<>();
        ChatOutput output = null;
        if (text == null || text.isBlank()) {
            violations.add("Your answer was empty. Answer with the structured output (or call tools first).");
        } else {
            try {
                output = json.readValue(text, ChatOutput.class);
            } catch (JacksonException e) {
                violations.add("Your answer is not valid output JSON: " + e.getOriginalMessage());
            }
        }
        if (output != null) {
            violations.addAll(check(output, state.ranSql()));
        }

        Map<String, Object> out = new HashMap<>();
        out.put(ChatAgentState.VIOLATIONS, violations);
        if (violations.isEmpty()) {
            out.put(ChatAgentState.OUTPUT, output);
            out.put(ChatAgentState.STATUS, state.finalOnly() ? ChatRunStatus.BUDGET_SPENT : ChatRunStatus.DONE);
            out.put(ChatAgentState.ROUTE, ChatAgentState.Route.END);
            return out;
        }
        int limit = budget.validationRetries();
        if (state.retries() >= limit) {
            out.put(ChatAgentState.STATUS, ChatRunStatus.INVALID_OUTPUT);
            out.put(ChatAgentState.ERROR, "answer still rejected after " + limit + " corrections");
            out.put(ChatAgentState.ROUTE, ChatAgentState.Route.END);
            return out;
        }
        out.put(ChatAgentState.RETRIES, state.retries() + 1);
        out.put(ChatAgentState.MESSAGES, List.of(new UserMessage(feedback(violations, limit - state.retries()))));
        out.put(ChatAgentState.ROUTE, ChatAgentState.Route.LLM);
        return out;
    }

    List<String> check(ChatOutput output, List<String> ranSql) {
        List<String> problems = new ArrayList<>();
        if (output.answer() == null || output.answer().isBlank()) {
            problems.add("'answer' is empty: write the answer for the user.");
        }
        if (output.sql() != null && !output.sql().isBlank()
            && !ranSql.contains(ReadOnlySql.normalize(output.sql()))) {
            problems.add("'sql' was not run successfully with run_sql in this conversation. Give exactly the SQL "
                         + "you ran (and whose rows your answer uses), or run it first.");
        }
        String datasource = databases.activeName();
        for (String table : output.tables()) {
            int dot = table.indexOf('.');
            if (dot <= 0 || dot == table.length() - 1) {
                problems.add("'tables' item '" + table + "' must be schema.relation.");
            } else if (documents.card(datasource, table.substring(0, dot), table.substring(dot + 1)).isEmpty()) {
                problems.add("'tables' item '" + table + "' is not a known table.");
            }
        }
        return problems;
    }

    static String feedback(List<String> violations, int left) {
        StringBuilder s = new StringBuilder("Your answer was rejected. Fix these problems (use tools if needed) and "
                                            + "answer again with the whole output (" + left
                                            + (left == 1 ? " correction" : " corrections") + " left):\n");
        violations.forEach(v -> s.append("- ").append(v).append('\n'));
        return s.toString();
    }
}
