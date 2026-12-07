package com.rmrx.delvequery.metadata.agent.graph;

import java.util.Map;

import com.rmrx.delvequery.metadata.agent.store.AgentFactStore;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.RunStatus;
import org.bsc.langgraph4j.action.NodeAction;
import org.springframework.stereotype.Component;

/** Last node of a successful run: the validated output becomes facts. */
@Component
public class PersistNode implements NodeAction<TableAgentState> {

    public static final String FACTS = "facts_written";

    private final AgentFactStore facts;

    public PersistNode(AgentFactStore facts) {
        this.facts = facts;
    }

    @Override
    public Map<String, Object> apply(TableAgentState state) {
        int written = facts.persist(state.run(), state.output());
        return Map.of(TableAgentState.STATUS, RunStatus.DONE, FACTS, written,
                TableAgentState.ROUTE, TableAgentState.Route.END);
    }
}
