package com.rmrx.delvequery.chat.agent;

import java.util.List;

import com.rmrx.delvequery.chat.agent.output.ChatOutput;

/**
 * The outcome of one chat agent run.
 *
 * @param runId       a short id for the logs (runs are not stored yet)
 * @param output      the validated answer; null when none came (failed, invalid, budget spent before an answer)
 * @param violations  the last rejected answer's problems, when the run ended on them
 * @param corrections rejected answers sent back for a fix
 * @param firstPromptTokens prompt tokens of the first model call: system prompt + history + question, as the
 *                          provider counted them (the size of the context the run started from)
 * @param trace       every tool call, in order
 */
public record ChatResult(String runId, String question, ChatRunStatus status, ChatOutput output, String error,
                         List<String> violations, int llmCalls, int toolCalls, int corrections, long promptTokens,
                         long completionTokens, long cachedTokens, long firstPromptTokens, long millis,
                         List<TraceEntry> trace) {
}
