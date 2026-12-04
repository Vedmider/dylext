package io.github.vedmider.dylext.application;

import org.springframework.beans.factory.annotation.Autowired;
import io.github.vedmider.dylext.domain.port.out.Embedder;
import io.github.vedmider.dylext.domain.port.out.EmbeddingStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/** Embeds symbols in the background, types and public members first (specs/S5.11b); never on the index path. */
@Component
public class SemanticIndexer {

    private static final Logger LOG = LoggerFactory.getLogger(SemanticIndexer.class);

    private final EmbeddingStore store;
    private final ObjectProvider<Embedder> embedder;
    private final int batch;
    private final long gcIntervalMs;
    private volatile boolean failing;
    private volatile long lastGc;
    private final StoreRole role;
    private final InteractiveActivity interactive;
    private final long quietMs;

    private boolean yielding() {
        return interactive != null && !interactive.idleFor(quietMs);
    }

    public SemanticIndexer(EmbeddingStore store, ObjectProvider<Embedder> embedder, int batch, long gcIntervalMs) {
        this(store, embedder, batch, gcIntervalMs, null, null, 3000);
    }

    @Autowired
    public SemanticIndexer(EmbeddingStore store, ObjectProvider<Embedder> embedder,
                           @Value("${dylext.embedder.batch:32}") int batch,
                           @Value("${dylext.embedder.gc-interval-ms:600000}") long gcIntervalMs,
                           StoreRole role, InteractiveActivity interactive,
                           @Value("${dylext.embedder.quiet-ms:3000}") long quietMs) {
        this.store = store;
        this.embedder = embedder;
        this.batch = Math.max(1, batch);
        this.gcIntervalMs = gcIntervalMs;
        this.role = role;
        this.interactive = interactive;
        this.quietMs = quietMs;
    }

    private final java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.ExecutorService worker = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "dylext-semantic-indexer");
        t.setDaemon(true);
        return t;
    });

    // Own thread: a batch takes seconds and must not hold the shared scheduler; full batches run back to back.
    @Scheduled(fixedDelayString = "${dylext.embedder.interval-ms:2000}",
            initialDelayString = "${dylext.embedder.interval-ms:2000}")
    void scheduled() {
        // F-078: under tool traffic only repos an agent is waiting on are embedded; polling must not starve them
        if (embedder.getIfAvailable() == null || yielding() && wanted().isEmpty()
                || !running.compareAndSet(false, true)) {
            return;
        }
        worker.execute(() -> {
            try {
                long until = System.currentTimeMillis() + 60_000;
                int n;
                boolean busy;
                do {
                    busy = yielding();
                    n = runOnce(busy);   // busy: one wanted-only batch per tick
                } while (!busy && n >= batch && !yielding() && System.currentTimeMillis() < until);
                if (!busy && n == 0 && System.currentTimeMillis() - lastGc > gcIntervalMs) {
                    collectGarbage();
                }
            } finally {
                running.set(false);
            }
        });
    }

    @jakarta.annotation.PreDestroy
    void stop() {
        worker.shutdownNow();
    }

    /** One batch: backfill keys, embed the most useful missing keys; returns how many were embedded. */
    public int runOnce() {
        return runOnce(false);
    }

    /** {@code wantedOnly}: embed only symbols of repos asked for recently. */
    int runOnce(boolean wantedOnly) {
        Embedder e = embedder.getIfAvailable();
        if (e == null || (role != null && role.reader())) {
            return 0;
        }
        try {
            store.backfillKeys(1000);
            List<String> wanted = wanted();
            List<EmbeddingStore.Pending> todo = store.missing(e.model(), batch, wanted);
            if (wantedOnly) {
                todo = todo.stream().filter(EmbeddingStore.Pending::preferred).toList();
            }
            if (todo.isEmpty()) {
                recovered();
                return 0;
            }
            Embedder.Batch out = e.embed(todo.stream().map(EmbeddingStore.Pending::text).toList());
            store.save(out.model(), out.dims(), todo.stream().map(EmbeddingStore.Pending::embedKey).toList(),
                    out.vectors());
            recovered();
            return todo.size();
        } catch (RuntimeException ex) {
            if (!failing) {
                failing = true;
                LOG.warn("background embedding stopped (retrying, silenced until it recovers): {}", ex.toString());
            } else {
                LOG.debug("background embedding still failing: {}", ex.toString());
            }
            return 0;
        }
    }

    private static final long WANTED_NANOS = java.util.concurrent.TimeUnit.MINUTES.toNanos(30);
    private final java.util.concurrent.ConcurrentHashMap<String, Long> wanted = new java.util.concurrent.ConcurrentHashMap<>();

    /** A semantic search on {@code repo}: its symbols are embedded before other repos' for the next 30 minutes. */
    public void want(String repo) {
        if (repo != null) {
            wanted.put(repo, System.nanoTime());
        }
    }

    private List<String> wanted() {
        long now = System.nanoTime();
        wanted.entrySet().removeIf(x -> now - x.getValue() > WANTED_NANOS);
        return wanted.entrySet().stream().sorted(java.util.Map.Entry.<String, Long>comparingByValue().reversed())
                .map(java.util.Map.Entry::getKey).toList();
    }

    /** Drops other models' rows and rows no live symbol uses; returns rows deleted. */
    public int collectGarbage() {
        Embedder e = embedder.getIfAvailable();
        if (e == null || (role != null && role.reader())) {
            return 0;
        }
        lastGc = System.currentTimeMillis();
        try {
            int dropped = store.collectGarbage(e.model());
            store.ensureAnnIndex(e.model());   // built once, when the backlog is empty
            return dropped;
        } catch (RuntimeException ex) {
            LOG.debug("embedding garbage collection failed: {}", ex.toString());
            return 0;
        }
    }

    private void recovered() {
        if (failing) {
            failing = false;
            LOG.info("background embedding recovered");
        }
    }
}
