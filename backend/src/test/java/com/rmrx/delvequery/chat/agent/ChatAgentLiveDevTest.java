package com.rmrx.delvequery.chat.agent;

import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Manual run of the chat agent with the real model on one question: prints the answer, the SQL, the assumptions,
 * the usage and the tool trace. Calls OpenAI, so it runs only with {@code DELVEQ_CHAT_LIVE=1}, after Document
 * Generation ran on the dev database. The question comes from {@code DELVEQ_CHAT_QUESTION}. Asserts nothing: read
 * the output.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "DELVEQ_CHAT_LIVE", matches = "1")
class ChatAgentLiveDevTest {

    @Autowired ChatAgent agent;

    @Test
    void answersOneQuestion() {
        String question = System.getenv().getOrDefault("DELVEQ_CHAT_QUESTION",
                "How many orders were paid with PayPal in the last 6 months?");
        ChatResult r = agent.ask(question);
        StringBuilder out = new StringBuilder("\n=== Chat ").append(r.runId()).append(": ").append(question)
                .append("\nstatus: ").append(r.status().key());
        if (r.error() != null) {
            out.append("\nerror: ").append(r.error());
        }
        if (!r.violations().isEmpty()) {
            out.append("\nviolations: ").append(r.violations());
        }
        if (r.output() != null) {
            out.append("\n\nanswer: ").append(r.output().answer())
                    .append("\n\nsql: ").append(r.output().sql())
                    .append("\ntables: ").append(r.output().tables())
                    .append("\nassumptions:\n").append(r.output().assumptions().stream().map(a -> "  - " + a)
                            .collect(Collectors.joining("\n")));
        }
        out.append("\n\nusage: %d model calls, %d tool calls, %d corrections, %d in (%d cached) / %d out tokens, %d ms"
                .formatted(r.llmCalls(), r.toolCalls(), r.corrections(), r.promptTokens(), r.cachedTokens(),
                        r.completionTokens(), r.millis()));
        out.append("\ntrace:");
        r.trace().forEach(t -> out.append("\n  [%d] %s %s -> %s (%d chars, %d ms) %s".formatted(t.step(), t.tool(),
                t.arguments(), t.outcome(), t.resultChars(), t.millis(), t.summary())));
        System.out.println(out);
    }
}
