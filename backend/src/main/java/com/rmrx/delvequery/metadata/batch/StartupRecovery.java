package com.rmrx.delvequery.metadata.batch;

import java.util.List;

import com.rmrx.delvequery.metadata.agent.store.AgentRunStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Runs left {@code running} when the application stopped can never end: at startup they become {@code failed}, and
 * the tables of failed agent runs are refreshed (so they can be run again).
 */
@Component
public class StartupRecovery {

    private static final Logger log = LoggerFactory.getLogger(StartupRecovery.class);
    private static final String INTERRUPTED = "Interrupted: the application stopped during the run";

    private final AgentRunStore agentRuns;
    private final HarvestRunStore harvestRuns;
    private final DocumentRunStore documentRuns;
    private final BatchTables tables;

    public StartupRecovery(AgentRunStore agentRuns, HarvestRunStore harvestRuns, DocumentRunStore documentRuns,
                           BatchTables tables) {
        this.agentRuns = agentRuns;
        this.harvestRuns = harvestRuns;
        this.documentRuns = documentRuns;
        this.tables = tables;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recover() {
        int harvests = harvestRuns.failRunning(INTERRUPTED);
        int documents = documentRuns.failRunning(INTERRUPTED);
        List<AgentRunStore.Subject> failed = agentRuns.failRunning(INTERRUPTED);
        failed.forEach(s -> tables.refresh(s.datasource(), s.schemaName(), s.relationName()));
        if (harvests + documents + failed.size() > 0) {
            log.warn("Marked {} metadata harvest runs, {} agent runs and {} document generation runs failed "
                     + "(interrupted)", harvests, failed.size(), documents);
        }
    }
}
