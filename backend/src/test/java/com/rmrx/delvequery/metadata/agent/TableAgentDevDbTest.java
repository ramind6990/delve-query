package com.rmrx.delvequery.metadata.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.rmrx.delvequery.metadata.agent.TableAgent.Result;
import com.rmrx.delvequery.metadata.agent.store.AgentRunStore;
import com.rmrx.delvequery.metadata.agent.tool.CompareColumnsTool;
import com.rmrx.delvequery.metadata.agent.tool.EscalateTool;
import com.rmrx.delvequery.metadata.agent.tool.SetEdgeTool;
import com.rmrx.delvequery.metadata.agent.tool.ToolContext;
import com.rmrx.delvequery.metadata.agent.tool.ToolRefusal;
import com.rmrx.delvequery.metadata.agent.tool.ToolResult;
import com.rmrx.delvequery.metadata.agent.llm.LlmTransientException;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunMode;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunStatus;
import com.rmrx.delvequery.persistence.Databases;
import com.rmrx.delvequery.persistence.Db;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The table agent's graph and tools against the dev databases (app :5440, target :5441, harvested from
 * {@code dev/sample-target.sql}), with a scripted model. Skipped when the dev databases are not running.
 * Cleans up what it wrote (agent rows of the tables it touches, its runs and questions).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "delveq.agent.llm-retry.initial-backoff=1ms", "delveq.agent.llm-retry.max-backoff=2ms"})
@EnabledIf("devDatabasesUp")
class TableAgentDevDbTest {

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
    }

    private static final List<String> TOUCHED = List.of("order_items", "cat_heads", "profile_cases");
    private static final Pattern QUESTION = Pattern.compile("\\bq(\\d+)\\b");

    @Autowired TableAgent agent;
    @Autowired ScriptedLlm llm;
    @Autowired Databases databases;
    @Autowired ObjectMapper json;
    @Autowired AgentRunStore runs;
    @Autowired SetEdgeTool setEdge;
    @Autowired CompareColumnsTool compare;
    @Autowired EscalateTool escalate;

    private final List<Long> runIds = new ArrayList<>();

    @BeforeEach
    void reset() {
        llm.reset();
        cleanup();
    }

    @AfterEach
    void cleanup() {
        Db app = databases.app();
        Map<String, Object> p = Map.of("ds", databases.activeName(), "rels", TOUCHED.toArray(String[]::new));
        app.update("DELETE FROM delveq.edge WHERE datasource = :ds AND stage = 'agent' AND relation_name = ANY (:rels)", p);
        app.update("DELETE FROM delveq.fact WHERE datasource = :ds AND stage = 'agent' AND relation_name = ANY (:rels)", p);
        app.update("DELETE FROM delveq.evidence WHERE datasource = :ds AND stage = 'agent' AND relation_name = ANY (:rels)", p);
        app.update("DELETE FROM delveq.escalated_question WHERE datasource = :ds AND relation_name = ANY (:rels)", p);
        if (!runIds.isEmpty()) {
            app.update("DELETE FROM delveq.agent_run WHERE id = ANY (:ids)", Map.of("ids", runIds.toArray(Long[]::new)));
        }
    }

    private Result run(String relation) {
        return run(relation, null);
    }

    private Result run(String relation, AgentProperties.Limits limits) {
        Result r = agent.run("public", relation, RunMode.HARVEST, limits);
        runIds.add(r.runId());
        return r;
    }

    // ------------------------------------------------------------------------------------------------ graph

    @Test
    void toolsThenValidOutputIsPersisted() {
        llm.thenTools("list_tables", "{\"schema\": \"public\"}",
                        "get_column", "{\"schema\": \"public\", \"relation\": \"orders\", \"column\": \"id\"}",
                        "compare_columns", """
                                {"child_columns": ["order_id"], "parent_schema": "public", "parent_relation": "orders",
                                 "parent_columns": ["id"]}""")
                .thenAnswer(validOutput("order_items", Map.of()));

        Result r = run("order_items");

        assertThat(r.status()).isEqualTo(RunStatus.DONE);
        assertThat(r.llmCalls()).isEqualTo(2);
        assertThat(r.toolCalls()).isEqualTo(3);
        assertThat(r.factsWritten()).isGreaterThan(7);
        String tools = toolAnswers(llm.calls().get(1).messages());
        assertThat(tools).contains("- public.orders: table", "PK (id bigint)", "## id: bigint",
                "inclusion: ", "distinct child values found (100.0%), 0 orphans");
        assertThat(scalar("SELECT value #>> '{}' FROM delveq.fact WHERE stage = 'agent' AND relation_name = 'order_items' "
                          + "AND column_name = 'order_id' AND field = 'role'")).isEqualTo("foreign_key");
        assertThat(scalar("SELECT status FROM delveq.agent_run WHERE id = " + r.runId())).isEqualTo("done");
        // the model saw the system prompt and the packet, every tool and the output schema
        ScriptedLlm.Call first = llm.calls().getFirst();
        assertThat(first.schema()).isTrue();
        assertThat(first.tools()).contains("list_tables", "get_table", "get_column", "get_queries", "compare_columns",
                "set_edge", "escalate_to_human");
        assertThat(first.messages().get(1).getText()).contains("# TABLE public.order_items");
    }

    @Test
    void rejectedOutputIsFedBackThenEscalatedWhenCorrectionsRunOut() {
        String incomplete = "{\"table\": " + tableItem("cat_heads").toString() + ", \"columns\": []}";
        llm.thenAnswer(incomplete).thenAnswer(incomplete).thenAnswer(incomplete)
                .thenTools("escalate_to_human", """
                        {"topic": "other", "form": "text", "question": "Which columns matter?",
                         "context": "I kept leaving columns out.", "evidence_ids": [], "guess": "all of them"}""");

        Result r = run("cat_heads");

        assertThat(r.status()).isEqualTo(RunStatus.ESCALATED);
        assertThat(r.retries()).isEqualTo(2);
        assertThat(r.factsWritten()).isZero();
        assertThat(llm.calls().get(1).messages().getLast()).isInstanceOf(UserMessage.class);
        assertThat(llm.calls().get(1).messages().getLast().getText()).contains("Missing columns");
        ScriptedLlm.Call forced = llm.calls().getLast();
        assertThat(forced.forcedTool()).isEqualTo("escalate_to_human");
        assertThat(forced.tools()).containsExactly("escalate_to_human");
        assertThat(forced.schema()).isFalse();
        Map<String, Object> q = databases.app().query(
                "SELECT topic, form, question, context, column_name FROM delveq.escalated_question WHERE id = :id",
                Map.of("id", r.runLimitQuestion()), (rs, n) -> {
                    Map<String, Object> m = new HashMap<>();
                    for (String c : List.of("topic", "form", "question", "context", "column_name")) {
                        m.put(c, rs.getString(c));
                    }
                    return m;
                }).getFirst();
        assertThat(q).containsEntry("topic", "run_limit").containsEntry("form", "text")
                .containsEntry("question", "Which columns matter?").containsEntry("column_name", null);
        assertThat((String) q.get("context")).contains("I kept leaving columns out.", "3/", "Missing columns");
        assertThat(count("SELECT count(*) FROM delveq.fact WHERE stage = 'agent' AND relation_name = 'cat_heads'"))
                .isZero();
    }

    @Test
    void toolBudgetSpentEscalatesWithGenericQuestionWhenModelGivesNone() {
        llm.thenTools("list_tables", "{}", "list_tables", "{\"schema\": \"public\"}")
                .thenAnswer("I refuse to call the tool");

        Result r = run("cat_heads", new AgentProperties.Limits(10, 1, 2, 5));

        assertThat(r.status()).isEqualTo(RunStatus.ESCALATED);
        assertThat(r.toolCalls()).isEqualTo(1);
        assertThat(toolAnswers(llm.calls().getLast().messages())).contains("Not run: the tool budget of 1 calls is spent");
        assertThat(scalar("SELECT context FROM delveq.escalated_question WHERE id = " + r.runLimitQuestion()))
                .contains("The agent gave no summary", "tool budget of 1 calls spent");
        // a second exhausted run updates the open run_limit question instead of adding one
        llm.thenTools("list_tables", "{}", "list_tables", "{}").thenAnswer("no");
        Result again = run("cat_heads", new AgentProperties.Limits(10, 1, 2, 5));
        assertThat(again.runLimitQuestion()).isEqualTo(r.runLimitQuestion());
    }

    @Test
    void stepBudgetSpentEscalates() {
        llm.thenTools("list_tables", "{}").thenTools("list_tables", "{}").thenAnswer("no");

        Result r = run("cat_heads", new AgentProperties.Limits(2, 50, 2, 5));

        assertThat(r.status()).isEqualTo(RunStatus.ESCALATED);
        assertThat(scalar("SELECT context FROM delveq.escalated_question WHERE id = " + r.runLimitQuestion()))
                .contains("step budget of 2 model calls spent");
    }

    @Test
    void pendingWithoutQuestionIsRejectedThenFixed() {
        llm.thenAnswer(validOutput("order_items", Map.of("quantity", "q999999999")))
                .thenAnswer(validOutput("order_items", Map.of()));

        Result r = run("order_items");

        assertThat(r.status()).isEqualTo(RunStatus.DONE);
        assertThat(r.retries()).isEqualTo(1);
        assertThat(llm.calls().get(1).messages().getLast().getText())
                .contains("q999999999", "not a question you raised");
    }

    @Test
    void raisedQuestionMustBePendingAndIsStoredAsPendingFact() {
        llm.thenTools("escalate_to_human", """
                        {"column": "quantity", "topic": "unit", "form": "choice",
                         "question": "Is quantity counted in pieces or in boxes?",
                         "context": "Values 1..10, no comment, no query shows a unit.",
                         "evidence_ids": ["%s"],
                         "options": [{"label": "pieces", "implies": "unit pieces"},
                                     {"label": "boxes", "implies": "unit boxes"}],
                         "guess": "pieces", "guess_confidence": 0.6}""".formatted(columnEvidence("order_items").get("quantity")))
                .thenAnswer(validOutput("order_items", Map.of()))
                .thenAnswer(m -> validOutput("order_items", Map.of("quantity", "q" + lastQuestion(m))));

        Result r = run("order_items");

        assertThat(r.status()).isEqualTo(RunStatus.DONE);
        assertThat(r.retries()).isEqualTo(1);
        assertThat(r.questions()).hasSize(1);
        assertThat(llm.calls().get(2).messages().getLast().getText()).contains("You asked " + r.questions().getFirst());
        assertThat(scalar("SELECT status || ' ' || (value ->> 'question') FROM delveq.fact WHERE stage = 'agent' "
                          + "AND relation_name = 'order_items' AND column_name = 'quantity' AND field = 'role'"))
                .isEqualTo("pending " + r.questions().getFirst());
        assertThat(scalar("SELECT options::text FROM delveq.escalated_question WHERE id = "
                          + r.questions().getFirst().substring(1))).contains("boxes");
    }

    @Test
    void transientFailuresAreRetriedWithoutCountingSteps() {
        llm.thenThrow(new LlmTransientException("rate limited", null))
                .thenThrow(new LlmTransientException("timeout", null))
                .thenAnswer(validOutput("cat_heads", Map.of()));

        Result r = run("cat_heads");

        assertThat(r.status()).isEqualTo(RunStatus.DONE);
        assertThat(r.llmCalls()).isEqualTo(1);
    }

    @Test
    void permanentFailureFailsTheRunWithoutQuestion() {
        llm.thenThrow(new IllegalArgumentException("401 invalid api key"));

        Result r = run("cat_heads");

        assertThat(r.status()).isEqualTo(RunStatus.FAILED);
        assertThat(r.error()).contains("401 invalid api key");
        assertThat(r.runLimitQuestion()).isNull();
        assertThat(scalar("SELECT status || ' ' || error FROM delveq.agent_run WHERE id = " + r.runId()))
                .startsWith("failed").contains("401");
    }

    // ------------------------------------------------------------------------------------------------ tools

    @Test
    void setEdgeChecks() {
        ToolContext ctx = context("profile_cases");
        String payRef = columnEvidence("profile_cases").get("pay_ref");
        String stripe = columnEvidence("profile_cases").get("stripe_customer_id");

        assertRefused(setEdge, ctx, """
                {"child_columns": ["pay_ref"], "parent_schema": "public", "parent_relation": "orders",
                 "parent_columns": ["id"], "kind": "inferred", "status": "unresolved", "evidence_ids": ["%s"],
                 "rationale": "r"}""".formatted(payRef), "Types do not match");
        assertRefused(setEdge, ctx, """
                {"child_columns": ["pay_ref"], "parent_schema": "public", "parent_relation": "orders",
                 "parent_columns": ["status"], "kind": "inferred", "status": "unresolved", "evidence_ids": ["%s"],
                 "rationale": "r"}""".formatted(payRef), "is not a primary key");
        assertRefused(setEdge, ctx, """
                {"child_columns": ["pay_ref"], "parent_schema": "public", "parent_relation": "nope",
                 "parent_columns": ["id"], "kind": "inferred", "status": "unresolved", "evidence_ids": ["%s"],
                 "rationale": "r"}""".formatted(payRef), "No relation public.nope");
        assertRefused(setEdge, ctx, """
                {"child_columns": ["stripe_customer_id"], "kind": "external", "status": "active",
                 "evidence_ids": ["e999999999"], "rationale": "r", "note": "Stripe"}""", "unknown ids: e999999999");
        assertRefused(setEdge, ctx, """
                {"child_columns": ["stripe_customer_id"], "kind": "external", "status": "active",
                 "evidence_ids": ["%s"], "rationale": "r"}""".formatted(stripe), "needs a note");

        ToolResult first = setEdge.execute(read("""
                {"child_columns": ["stripe_customer_id"], "kind": "external", "status": "active",
                 "evidence_ids": ["%s"], "rationale": "cus_ prefixed ids", "note": "Stripe customers"}"""
                .formatted(stripe)), ctx);
        assertThat(first.text()).contains("set:", "external (Stripe customers)", "active");
        ToolResult second = setEdge.execute(read("""
                {"child_columns": ["stripe_customer_id"], "kind": "external", "status": "unresolved",
                 "evidence_ids": ["%s"], "rationale": "not sure", "note": "Stripe"}""".formatted(stripe)), ctx);
        assertThat(second.text()).contains("replaces g" + first.edgeId(), "confidence 0.4");

        // a declared edge cannot be replaced; an inferred active edge needs proof
        ToolContext items = context("order_items");
        String orderId = columnEvidence("order_items").get("order_id");
        assertRefused(setEdge, items, """
                {"child_columns": ["order_id"], "parent_schema": "public", "parent_relation": "orders",
                 "parent_columns": ["id"], "kind": "inferred", "status": "active", "evidence_ids": ["%s"],
                 "rationale": "r"}""".formatted(orderId), "An active edge needs");
    }

    @Test
    void compareThenSetEdgeOnDeclaredColumnsIsRefused() {
        ToolContext items = context("order_items");
        ToolResult cmp = compare.execute(read("""
                {"child_columns": ["order_id"], "parent_schema": "public", "parent_relation": "orders",
                 "parent_columns": ["id"]}"""), items);
        assertThat(cmp.text()).contains("types bigint / bigint (compatible)", "0 orphans");
        Matcher m = Pattern.compile("\\[(e\\d+)]").matcher(cmp.text());
        assertThat(m.find()).isTrue();
        String inclusion = m.group(1);
        assertRefused(setEdge, items, """
                {"child_columns": ["order_id"], "parent_schema": "public", "parent_relation": "orders",
                 "parent_columns": ["id"], "kind": "inferred", "status": "active", "evidence_ids": ["%s"],
                 "rationale": "r"}""".formatted(inclusion), "cannot be replaced by you");
    }

    /**
     * The implicit references of the dev seed (no foreign key): a text code and a uuid are distinctive, so a full
     * inclusion makes a confident edge; small bigint ids also match other tables by chance and stay capped.
     */
    @Test
    void inclusionOfImplicitReferencesSetsEdgeConfidence() {
        ToolContext items = context("order_items");
        assertThat(compareThenSetEdge(items, "wrt_pd_code", "warranty_terms", "code"))
                .contains("4 of 4 distinct child values found (100.0%)", "values distinctive", "confidence 0.85");
        assertThat(compareThenSetEdge(items, "fgk_id", "fulfillment_groups", "id"))
                .contains("(100.0%)", "values distinctive", "confidence 0.85");
        assertThat(compareThenSetEdge(items, "pq2_id", "price_quotes", "id"))
                .contains("(100.0%)", "values NOT distinctive", "confidence 0.5");
    }

    /** compare_columns, then set_edge citing its inclusion evidence; returns both answers. */
    private String compareThenSetEdge(ToolContext ctx, String column, String parent, String parentColumn) {
        String args = """
                {"child_columns": ["%s"], "parent_schema": "public", "parent_relation": "%s",
                 "parent_columns": ["%s"]""".formatted(column, parent, parentColumn);
        ToolResult cmp = compare.execute(read(args + "}"), ctx);
        Matcher m = Pattern.compile("\\[(e\\d+)]").matcher(cmp.text());
        assertThat(m.find()).as(cmp.text()).isTrue();
        ToolResult edge = setEdge.execute(read(args + """
                , "kind": "inferred", "status": "active", "evidence_ids": ["%s"], "rationale": "inclusion"}"""
                .formatted(m.group(1))), ctx);
        return cmp.text() + "\n" + edge.text();
    }

    @Test
    void escalateDedupesAndChecksForms() {
        ToolContext ctx = context("cat_heads");
        String col = columnEvidence("cat_heads").keySet().iterator().next();
        String ev = columnEvidence("cat_heads").get(col);
        String ask = """
                {"column": "%s", "topic": "meaning", "form": "yes_no", "question": "Is it a code?",
                 "context": "short values", "evidence_ids": ["%s"], "guess": "yes", "guess_confidence": 0.6}""".formatted(col, ev);
        ToolResult a = escalate.execute(read(ask), ctx);
        ToolResult b = escalate.execute(read(ask), ctx);
        assertThat(b.question().id()).isEqualTo(a.question().id());
        assertThat(b.text()).contains("already open");
        assertRefused(escalate, ctx, """
                {"topic": "meaning", "form": "choice", "question": "q", "context": "c", "evidence_ids": ["%s"],
                 "guess": "g", "guess_confidence": 0.5, "options": [{"label": "a", "implies": "x"}]}""".formatted(ev),
                "needs 2 to 6 options");
        assertRefused(escalate, ctx, """
                {"topic": "meaning", "form": "text", "question": "q", "context": "c", "evidence_ids": ["%s"],
                 "guess": "g"}""".formatted(ev), "guess_confidence is required");
        assertRefused(escalate, ctx, """
                {"topic": "run_limit", "form": "text", "question": "q", "context": "c", "evidence_ids": ["%s"],
                 "guess": "g", "guess_confidence": 0.5}""".formatted(ev), "reserved");
        assertRefused(escalate, new ToolContext(ctx.run(), 99), """
                {"topic": "grain", "form": "text", "question": "q", "context": "c", "evidence_ids": ["%s"],
                 "guess": "g", "guess_confidence": 0.5}""".formatted(ev), "Question limit reached");
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private ToolContext context(String relation) {
        long runId = runs.open(databases.activeName(), "public", relation, RunMode.HARVEST, "test");
        runIds.add(runId);
        long relationId = Long.parseLong(scalar("SELECT id FROM delveq.catalog_relation WHERE schema_name = 'public' "
                                                + "AND relation_name = '" + relation + "'"));
        List<String> columns = new ArrayList<>(columnEvidence(relation).keySet());
        return new ToolContext(new RunInfo(runId, databases.activeName(), "public", relation, relationId, "table",
                RunMode.HARVEST, columns, new AgentProperties.Limits(10, 10, 2, 5)), 0);
    }

    private void assertRefused(com.rmrx.delvequery.metadata.agent.tool.AgentTool tool, ToolContext ctx, String args,
                               String message) {
        assertThatThrownBy(() -> tool.execute(read(args), ctx)).isInstanceOf(ToolRefusal.class)
                .hasMessageContaining(message);
    }

    private JsonNode read(String s) {
        return json.readTree(s);
    }

    /** column → its column_catalog evidence id ({@code e…}), in ordinal order. */
    private Map<String, String> columnEvidence(String relation) {
        Map<String, String> out = new LinkedHashMap<>();
        databases.app().query("""
                SELECT c.column_name, 'e' || e.id FROM delveq.catalog_column c
                JOIN delveq.evidence e ON e.column_id = c.id AND e.type = 'column_catalog'
                WHERE c.schema_name = 'public' AND c.relation_name = :r ORDER BY c.ordinal_position""",
                Map.of("r", relation), (rs, n) -> out.put(rs.getString(1), rs.getString(2)));
        return out;
    }

    /** A valid output: declared FK columns as foreign_key citing their edge, the rest attributes. */
    private String validOutput(String relation, Map<String, String> pendingRole) {
        Map<String, String> declared = new HashMap<>();
        databases.app().query("""
                SELECT unnest(child_columns), 'g' || id FROM delveq.edge
                WHERE schema_name = 'public' AND relation_name = :r AND kind = 'declared'""",
                Map.of("r", relation), (rs, n) -> declared.put(rs.getString(1), rs.getString(2)));
        ObjectNode root = json.createObjectNode();
        root.set("table", tableItem(relation));
        ArrayNode cols = root.putArray("columns");
        columnEvidence(relation).forEach((name, ev) -> {
            ObjectNode c = cols.addObject();
            c.put("name", name);
            String q = pendingRole.get(name);
            if (q != null) {
                c.putNull("role");
            } else {
                c.put("role", declared.containsKey(name) ? "foreign_key" : "attribute");
            }
            c.putNull("timestamp_role");
            c.put("description", "test description of " + name);
            c.putArray("synonyms");
            c.putNull("value_aliases");
            c.put("confidence", 0.7);
            ArrayNode ids = c.putArray("evidence_ids").add(ev);
            if (declared.containsKey(name)) {
                ids.add(declared.get(name));
            }
            c.put("rationale", "test");
            ArrayNode pending = c.putArray("pending");
            if (q != null) {
                pending.addObject().put("field", "role").put("question_id", q);
            }
        });
        return root.toString();
    }

    private ObjectNode tableItem(String relation) {
        ObjectNode t = json.createObjectNode();
        t.put("table_type", "current_state");
        t.put("grain", "one row per test item");
        t.put("description", "test table " + relation);
        t.putArray("synonyms");
        t.putNull("soft_delete");
        t.putNull("history");
        t.putNull("tenant_key");
        t.putArray("key_columns").add(columnEvidence(relation).keySet().iterator().next());
        t.put("confidence", 0.8);
        t.putArray("evidence_ids").add(scalar("SELECT 'e' || e.id FROM delveq.evidence e WHERE e.type = 'table_catalog' "
                                              + "AND e.schema_name = 'public' AND e.relation_name = '" + relation + "'"));
        t.put("rationale", "test");
        t.putArray("pending");
        return t;
    }

    private static String toolAnswers(List<Message> messages) {
        StringBuilder s = new StringBuilder();
        for (Message m : messages) {
            if (m instanceof ToolResponseMessage t) {
                t.getResponses().forEach(r -> s.append(r.responseData()).append('\n'));
            }
        }
        return s.toString();
    }

    private static long lastQuestion(List<Message> messages) {
        Matcher m = QUESTION.matcher(toolAnswers(messages));
        long id = -1;
        while (m.find()) {
            id = Long.parseLong(m.group(1));
        }
        return id;
    }

    private String scalar(String sql) {
        return databases.app().query(sql, Map.of(), (rs, n) -> rs.getString(1)).stream().findFirst().orElse(null);
    }

    private long count(String sql) {
        return Long.parseLong(scalar(sql));
    }
}
