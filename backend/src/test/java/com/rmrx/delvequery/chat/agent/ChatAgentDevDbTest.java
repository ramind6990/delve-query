package com.rmrx.delvequery.chat.agent;

import static com.rmrx.delvequery.document.Documents.COLUMN_CARD;
import static com.rmrx.delvequery.document.Documents.SEARCH_DOCUMENT;
import static com.rmrx.delvequery.document.Documents.TABLE_CARD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.document.DocumentProperties;
import com.rmrx.delvequery.document.Embedder;
import com.rmrx.delvequery.metadata.agent.ScriptedLlm;
import com.rmrx.delvequery.persistence.Databases;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * The chat agent's graph and tools on the dev databases with a scripted model. Needs Document Generation to have run
 * on the dev seed (cards and search documents). Search runs without OpenAI: the fake embedder returns the stored
 * vector of the table document named by the query, so {@code search_tables("<relation>")} finds that table first.
 * Reads only: nothing is written to either database.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "delveq.agent.llm-retry.initial-backoff=1ms", "delveq.agent.llm-retry.max-backoff=2ms",
        "delveq.chat.agent.budget.llm-calls=6", "delveq.chat.agent.budget.tool-calls=5",
        "delveq.chat.agent.budget.validation-retries=2", "delveq.chat.agent.max-rows=50"})
@EnabledIf("devDatabasesUp")
class ChatAgentDevDbTest {

    static boolean devDatabasesUp() {
        try (Connection a = DriverManager.getConnection("jdbc:postgresql://localhost:5440/delveq", "delveq", "delveq");
             Connection t = DriverManager.getConnection("jdbc:postgresql://localhost:5441/delveq-ds", "delveq-ds",
                     "delveq-ds")) {
            return a.isValid(2) && t.isValid(2);
        } catch (Exception e) {
            return false;
        }
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        ScriptedLlm scriptedLlm() {
            return new ScriptedLlm();
        }

        /** Embeds a relation name as that relation's stored table document vector (no model call). */
        @Bean
        @Primary
        Embedder storedVectorEmbedder(EmbeddingModel model, DocumentProperties props, Databases databases) {
            return new Embedder(model, props) {
                @Override
                public float[] embed(String text) {
                    String literal = databases.app().query("SELECT embedding::text FROM " + SEARCH_DOCUMENT
                                    + " WHERE datasource = :ds AND doc_type = 'table' AND relation_name = :r LIMIT 1",
                            Map.of("ds", databases.activeName(), "r", text), (rs, n) -> rs.getString(1))
                            .stream().findFirst()
                            .orElseThrow(() -> new IllegalStateException("No table document for " + text));
                    String[] parts = literal.substring(1, literal.length() - 1).split(",");
                    float[] v = new float[parts.length];
                    for (int i = 0; i < parts.length; i++) {
                        v[i] = Float.parseFloat(parts[i]);
                    }
                    return v;
                }
            };
        }
    }

    @Autowired ChatAgent agent;
    @Autowired ScriptedLlm llm;
    @Autowired Databases databases;

    String schema;
    String relation;
    String column;

    @BeforeEach
    void setUp() {
        llm.reset();
        List<String[]> tables = databases.app().query("SELECT c.schema_name, c.relation_name, k.column_name FROM "
                        + TABLE_CARD + " c JOIN " + COLUMN_CARD + " k USING (datasource, schema_name, relation_name)"
                        + " WHERE c.datasource = :ds ORDER BY c.relation_name, k.ordinal_position LIMIT 1",
                Map.of("ds", databases.activeName()),
                (rs, n) -> new String[]{rs.getString(1), rs.getString(2), rs.getString(3)});
        assumeTrue(!tables.isEmpty(), "Document Generation has not run on the dev database");
        schema = tables.getFirst()[0];
        relation = tables.getFirst()[1];
        column = tables.getFirst()[2];
    }

    private String table() {
        return "{\"schema\": \"" + schema + "\", \"relation\": \"" + relation + "\"}";
    }

    private String countSql() {
        return "SELECT count(*) AS n FROM \\\"" + schema + "\\\".\\\"" + relation + "\\\" LIMIT 1";
    }

    private String answer(String sql) {
        return """
                {"answer": "There are N rows.", "sql": %s,
                 "tables": ["%s.%s"], "assumptions": ["counted every row"]}"""
                .formatted(sql == null ? "null" : "\"" + sql + "\"", schema, relation);
    }

    private static String lastToolText(List<Message> messages) {
        return messages.stream().filter(m -> m instanceof ToolResponseMessage).reduce((a, b) -> b)
                .map(m -> ((ToolResponseMessage) m).getResponses().stream()
                        .map(ToolResponseMessage.ToolResponse::responseData).reduce("", String::concat))
                .orElse("");
    }

    @Test
    void searchesReadsRunsAndAnswers() {
        llm.thenTools("search_tables", "{\"query\": \"" + relation + "\"}",
                        "get_table_card", table(),
                        "get_table_columns", "{\"schema\": \"" + schema + "\", \"relation\": \"" + relation
                                             + "\", \"columns\": [\"" + column + "\", \"no_such_column\"]}")
                .thenTools("run_sql", "{\"sql\": \"" + countSql() + "\"}")
                .thenAnswer(answer(countSql()));

        ChatResult result = agent.ask("how many " + relation + " are there?");

        assertThat(result.status()).isEqualTo(ChatRunStatus.DONE);
        assertThat(result.output().answer()).isEqualTo("There are N rows.");
        assertThat(result.output().tables()).containsExactly(schema + "." + relation);
        assertThat(result.llmCalls()).isEqualTo(3);
        assertThat(result.toolCalls()).isEqualTo(4);
        assertThat(result.trace()).extracting(TraceEntry::tool)
                .containsExactly("search_tables", "get_table_card", "get_table_columns", "run_sql");
        assertThat(result.trace()).extracting(TraceEntry::outcome).containsOnly(TraceEntry.OK);
        assertThat(result.trace()).extracting(TraceEntry::step).containsExactly(1, 1, 1, 2);

        List<Message> second = llm.calls().get(1).messages();
        String tools = ((ToolResponseMessage) second.getLast()).getResponses().stream()
                .map(ToolResponseMessage.ToolResponse::responseData).reduce("", (a, b) -> a + "\n---\n" + b);
        assertThat(tools).contains("1. " + schema + "." + relation + "  1.00");
        assertThat(tools).contains("## " + schema + "." + relation + "." + column);
        assertThat(tools).contains("Not columns of " + schema + "." + relation + ": no_such_column");
        assertThat(lastToolText(llm.calls().get(2).messages())).startsWith("1 row, ").contains("\nn\n");
        assertThat(llm.calls().getFirst().tools()).containsExactlyInAnyOrder("search_tables", "get_table_card",
                "get_table_columns", "get_table_queries", "run_sql");
        assertThat(llm.calls().getFirst().schema()).isTrue();
    }

    @Test
    void refusedSqlGoesBackToTheModel() {
        String noLimit = "SELECT count(*) FROM \\\"" + schema + "\\\".\\\"" + relation + "\\\"";
        llm.thenTools("run_sql", "{\"sql\": \"" + noLimit + "\"}",
                        "run_sql", "{\"sql\": \"DELETE FROM \\\"" + schema + "\\\".\\\"" + relation + "\\\"\"}",
                        "run_sql", "{\"sql\": \"SELECT no_such_column FROM \\\"" + schema + "\\\".\\\"" + relation
                                   + "\\\" LIMIT 1\"}")
                .thenTools("run_sql", "{\"sql\": \"" + countSql() + "\"}")
                .thenAnswer(answer(countSql()));

        ChatResult result = agent.ask("how many?");

        assertThat(result.status()).isEqualTo(ChatRunStatus.DONE);
        assertThat(result.trace()).extracting(TraceEntry::outcome)
                .containsExactly(TraceEntry.REFUSED, TraceEntry.REFUSED, TraceEntry.REFUSED, TraceEntry.OK);
        String refusals = lastToolText(llm.calls().get(1).messages());
        assertThat(refusals).contains("Add a top-level LIMIT").contains("Only a SELECT")
                .contains("The database refused the query").contains("no_such_column");
    }

    @Test
    void answerWithSqlThatDidNotRunIsSentBack() {
        llm.thenTools("run_sql", "{\"sql\": \"" + countSql() + "\"}")
                .thenAnswer(answer("SELECT 42 LIMIT 1"))
                .thenAnswer(answer(countSql()));

        ChatResult result = agent.ask("how many?");

        assertThat(result.status()).isEqualTo(ChatRunStatus.DONE);
        assertThat(result.corrections()).isEqualTo(1);
        assertThat(llm.calls().get(2).messages().getLast()).isInstanceOf(UserMessage.class);
        assertThat(llm.calls().get(2).messages().getLast().getText())
                .contains("'sql' was not run successfully with run_sql");
    }

    @Test
    void unknownTablesAndEmptyAnswerAreRejectedUntilCorrectionsRunOut() {
        llm.thenAnswer("{\"answer\": \"\", \"sql\": null, \"tables\": [\"public.no_such_table\"], \"assumptions\": []}")
                .thenAnswer("not json")
                .thenAnswer("{\"answer\": \"x\", \"sql\": null, \"tables\": [\"no_schema\"], \"assumptions\": []}");

        ChatResult result = agent.ask("anything");

        assertThat(result.status()).isEqualTo(ChatRunStatus.INVALID_OUTPUT);
        assertThat(result.output()).isNull();
        assertThat(result.corrections()).isEqualTo(2);
        assertThat(result.violations()).singleElement().asString().contains("must be schema.relation");
        assertThat(llm.calls().get(1).messages().getLast().getText())
                .contains("'answer' is empty").contains("'public.no_such_table' is not a known table");
    }

    @Test
    void spentToolBudgetForcesAnAnswerWithoutTools() {
        llm.thenTools("get_table_card", table(), "get_table_card", table(), "get_table_card", table(),
                        "get_table_card", table(), "get_table_card", table(), "get_table_card", table())
                .thenAnswer(answer(null));

        ChatResult result = agent.ask("anything");

        assertThat(result.status()).isEqualTo(ChatRunStatus.BUDGET_SPENT);
        assertThat(result.output()).isNotNull();
        assertThat(result.toolCalls()).isEqualTo(5);
        assertThat(result.trace()).extracting(TraceEntry::outcome).containsExactly(TraceEntry.OK, TraceEntry.OK,
                TraceEntry.OK, TraceEntry.OK, TraceEntry.OK, TraceEntry.NOT_RUN);
        assertThat(llm.calls().get(1).tools()).isEmpty();
        assertThat(llm.calls().get(1).messages().getLast().getText()).contains("You have no tool calls left");
    }

    @Test
    void lastModelCallIsOfferedNoTools() {
        // four tool calls (one left), one rejected answer, then the sixth and last model call
        llm.thenTools("get_table_card", table())
                .thenTools("get_table_card", table())
                .thenTools("get_table_card", table())
                .thenTools("get_table_card", table())
                .thenAnswer("not json")
                .thenAnswer(answer(null));

        ChatResult result = agent.ask("anything");

        assertThat(result.status()).isEqualTo(ChatRunStatus.BUDGET_SPENT);
        assertThat(result.output()).isNotNull();
        assertThat(result.llmCalls()).isEqualTo(6);
        assertThat(result.toolCalls()).isEqualTo(4);
        assertThat(llm.calls().get(4).tools()).hasSize(5);
        assertThat(llm.calls().get(5).tools()).isEmpty();
        assertThat(llm.calls().get(5).messages().getLast().getText()).contains("You have no tool calls left");
    }

    @Test
    void modelFailureFailsTheRun() {
        llm.thenThrow(new IllegalArgumentException("bad request"));

        ChatResult result = agent.ask("anything");

        assertThat(result.status()).isEqualTo(ChatRunStatus.FAILED);
        assertThat(result.error()).contains("bad request");
    }
}
