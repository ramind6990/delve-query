package com.rmrx.delvequery.metadata.batch;

import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;

/**
 * One thing runs at a time in the application: a metadata harvest or one agent run (table agents run one at a
 * time). {@link #start} takes the slot, opens the run while holding it, and runs the work on a background thread;
 * the slot is freed when the work ends. In memory: one application instance.
 */
@Component
public class BatchLock {

    private static final Logger log = LoggerFactory.getLogger(BatchLock.class);

    /** What runs now. {@code kind}: {@code harvest} or {@code agent}; table and mode only for an agent run. */
    public record Busy(String kind, long runId, String schema, String relation, String mode) {

        public static final String HARVEST = "harvest";
        public static final String AGENT = "agent";
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "batch-worker");
        t.setDaemon(true);
        return t;
    });

    private Busy busy;

    public synchronized Optional<Busy> current() {
        return Optional.ofNullable(busy);
    }

    /**
     * Takes the slot ({@link IllegalStateException} when taken), calls {@code open} while holding it (when it throws,
     * the slot stays free), then runs {@code work} in the background and frees the slot after it.
     */
    public synchronized Busy start(Supplier<Busy> open, Runnable work) {
        if (busy != null) {
            throw new IllegalStateException("Busy: " + describe(busy) + " is running.");
        }
        Busy started = open.get();
        busy = started;
        try {
            executor.submit(() -> {
                try {
                    work.run();
                } catch (Throwable t) {
                    log.error("Batch work {} failed", describe(started), t);
                } finally {
                    release(started);
                }
            });
        } catch (RuntimeException e) {
            busy = null;
            throw e;
        }
        return started;
    }

    private synchronized void release(Busy done) {
        if (busy == done) {
            busy = null;
        }
    }

    private static String describe(Busy b) {
        return Busy.HARVEST.equals(b.kind()) ? "metadata harvest run " + b.runId()
                : "agent run " + b.runId() + " (" + b.mode() + ") on " + b.schema() + "." + b.relation();
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
