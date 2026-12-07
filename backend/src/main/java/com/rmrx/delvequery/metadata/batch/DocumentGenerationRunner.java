package com.rmrx.delvequery.metadata.batch;

import java.util.ArrayList;
import java.util.List;

import com.rmrx.delvequery.metadata.batch.BatchLock.Busy;
import com.rmrx.delvequery.metadata.batch.BatchTables.BatchTable;
import com.rmrx.delvequery.metadata.document.DocumentGenerator;
import com.rmrx.delvequery.metadata.document.DocumentGenerator.Generated;
import com.rmrx.delvequery.metadata.document.DocumentGenerator.TableRef;
import com.rmrx.delvequery.metadata.knowledge.Vocabulary.DocumentStatus;
import com.rmrx.delvequery.metadata.question.TableState.Status;
import com.rmrx.delvequery.persistence.Databases;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The last step of the flow, Document Generation, in the background: returns its {@code document_run} id at once;
 * the caller polls the run. It covers the tables the agent is finished with ({@code done}, or {@code exhausted}:
 * no resolve round left); the others are listed as skipped. Its documents replace the datasource's previous ones.
 */
@Component
public class DocumentGenerationRunner {

    private static final Logger log = LoggerFactory.getLogger(DocumentGenerationRunner.class);

    /** Table states whose facts are final for this generation. */
    static final List<Status> FINISHED = List.of(Status.DONE, Status.EXHAUSTED);

    private final Databases databases;
    private final HarvestRunStore harvests;
    private final BatchTables tables;
    private final BatchLock lock;
    private final DocumentRunStore runs;
    private final DocumentGenerator generator;

    public DocumentGenerationRunner(Databases databases, HarvestRunStore harvests, BatchTables tables, BatchLock lock,
                                    DocumentRunStore runs, DocumentGenerator generator) {
        this.databases = databases;
        this.harvests = harvests;
        this.tables = tables;
        this.lock = lock;
        this.runs = runs;
        this.generator = generator;
    }

    public long start() {
        String datasource = databases.activeName();
        Long generation = harvests.generation(datasource);
        if (generation == null) {
            throw new IllegalStateException("No metadata harvest of " + datasource + " is done yet: run it first.");
        }
        List<TableRef> finished = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (BatchTable t : tables.list(datasource, null)) {
            if (FINISHED.stream().anyMatch(t::is)) {
                finished.add(new TableRef(t.schemaName(), t.relationName()));
            } else {
                skipped.add(t.schemaName() + "." + t.relationName());
            }
        }
        if (finished.isEmpty()) {
            throw new IllegalStateException("No table of " + datasource + " is labeled yet: run the agent first.");
        }
        long[] id = new long[1];
        lock.start(() -> {
            id[0] = runs.open(datasource, generation, skipped);
            return new Busy(Busy.DOCUMENTS, id[0], null, null, null);
        }, () -> run(datasource, id[0], finished));
        return id[0];
    }

    private void run(String datasource, long id, List<TableRef> finished) {
        try {
            Generated g = generator.generate(datasource, id, finished);
            runs.finish(id, DocumentStatus.DONE, g.model(), g.tables(), g.columns(), g.promptTokens(), null);
        } catch (RuntimeException e) {
            log.error("Document generation run {} of '{}' failed", id, datasource, e);
            runs.finish(id, DocumentStatus.FAILED, null, 0, 0, 0, e.toString());
        }
    }
}
