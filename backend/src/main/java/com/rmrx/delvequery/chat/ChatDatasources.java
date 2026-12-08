package com.rmrx.delvequery.chat;

import java.util.List;

import com.rmrx.delvequery.config.DelveqProperties;
import com.rmrx.delvequery.metadata.batch.DocumentRunStore;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.DocumentStatus;
import org.springframework.stereotype.Service;

/**
 * The datasources the chat can answer about: configured ones whose harvest is finished, i.e. whose latest Document
 * Generation run is {@code done} (the chat agent searches the documents and reads the table cards it writes).
 */
@Service
public class ChatDatasources {

    private final DelveqProperties props;
    private final DocumentRunStore documentRuns;

    public ChatDatasources(DelveqProperties props, DocumentRunStore documentRuns) {
        this.props = props;
        this.documentRuns = documentRuns;
    }

    /** Names of the datasources with a finished harvest, sorted. */
    public List<String> ready() {
        return props.datasources().keySet().stream().filter(this::isReady).sorted().toList();
    }

    public boolean isReady(String datasource) {
        return datasource != null && props.datasources().containsKey(datasource)
               && documentRuns.latest(datasource).map(r -> DocumentStatus.DONE.key().equals(r.status())).orElse(false);
    }
}
