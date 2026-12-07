package com.rmrx.delvequery.metadata.agent.tool;

import com.rmrx.delvequery.metadata.agent.RunInfo;

/**
 * What a tool knows about the run calling it.
 *
 * @param questionsRaised questions this run has raised so far (against {@code limits.questions})
 */
public record ToolContext(RunInfo run, int questionsRaised) {
}
