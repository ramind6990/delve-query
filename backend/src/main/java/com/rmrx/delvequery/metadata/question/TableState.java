package com.rmrx.delvequery.metadata.question;

import java.util.List;

import com.rmrx.delvequery.metadata.question.QuestionStore.Question;

/**
 * Where a table stands with the agent, computed from its runs, questions and pending facts (not stored).
 *
 * @param inScope       questions the next resolve run uses: answered or dismissed, plus resolved ones an agent fact
 *                      is still pending on (a run that resolved them through an edge then failed)
 * @param resolveRounds resolve runs that ended done or escalated since the last harvest run
 */
public record TableState(String schema, String relation, Status status, Long lastRunId, String lastRunMode,
                         String lastRunStatus, int open, int answered, int dismissed, int resolved,
                         List<Question> inScope, int resolveRounds, int maxResolveRounds) {

    public enum Status {
        /** The agent has not run on the table. */
        NOT_RUN,
        /** Some question is still open: nothing runs. */
        WAITING,
        /** No question open, some answers not used yet: a resolve run is due. */
        READY,
        /** The last run failed (and nothing waits on a human). */
        FAILED,
        /** Nothing left for the agent; the table waits for the end steps. */
        DONE
    }

    public boolean roundsLeft() {
        return resolveRounds < maxResolveRounds;
    }
}
