package com.rmrx.delvequery.metadata.question;

import java.util.List;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Keyed;
import com.rmrx.delvequery.metadata.question.QuestionStore.Question;

/**
 * Where a table stands with the agent, computed from its runs in the current generation (since the latest done
 * metadata harvest), its questions and its pending facts. The batch flow stores it in {@code batch_table}.
 *
 * @param inScope       questions the next resolve run uses: answered or dismissed, plus resolved ones an agent fact
 *                      is still pending on (a run that resolved them through an edge then failed)
 * @param resolveRounds resolve runs that ended done or escalated since the last harvest run (of the generation)
 */
public record TableState(String schema, String relation, Status status, Long lastRunId, String lastRunMode,
                         String lastRunStatus, int open, int answered, int dismissed, int resolved,
                         List<Question> inScope, int resolveRounds, int maxResolveRounds) {

    public enum Status implements Keyed {
        /** The agent has not run on the table (in this generation). */
        NOT_RUN,
        /** An agent run of the table has started and not ended. */
        RUNNING,
        /** Some question is still open: nothing runs. */
        WAITING,
        /** No question open, some answers not used yet, resolve rounds left: a resolve run is due. */
        READY,
        /** Like {@code READY}, but the resolve rounds are used up: the answers left stay unused. */
        EXHAUSTED,
        /** The last run failed (and nothing waits on a human). */
        FAILED,
        /** Nothing left for the agent; the table waits for the end steps. */
        DONE
    }

    public boolean roundsLeft() {
        return resolveRounds < maxResolveRounds;
    }
}
