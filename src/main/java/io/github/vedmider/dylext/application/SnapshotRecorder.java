package io.github.vedmider.dylext.application;

import org.springframework.util.function.SingletonSupplier;
import org.springframework.beans.factory.ObjectProvider;
import java.util.function.Supplier;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Shadow-writes snapshots around index/sync; a failing snapshot store is logged and never breaks indexing.
 * With {@code dylext.snapshots.async} the (O(symbols)) capture runs on one background thread, so a READY
 * transition never delays the index/sync that triggered it; the snapshot stays BUILDING until it finishes.
 */
@Component
public class SnapshotRecorder {

    private static final Logger LOG = LoggerFactory.getLogger(SnapshotRecorder.class);
    private static final int DEFAULT_KEEP = 20;
    private static final int SHUTDOWN_WAIT_SECONDS = 5;

    private final SnapshotStore store;
    private final int keep;
    private final ScheduledExecutorService async;
    private int pendingRetryMs = 1000;
    private int pendingMaxRetries = 120;
    private final Supplier<DigestStore> pendingGates;
    private final Supplier<DeferredReopenWorker> drainers;
    private final Supplier<List<SnapshotReadyListener>> readyListeners;

    /** Retry cadence while a deferred reopen is queued (specs/S2.10); default 120 x 1 s. */
    void setPendingRetry(int retryMs, int maxRetries) {
        this.pendingRetryMs = retryMs;
        this.pendingMaxRetries = maxRetries;
    }

    public SnapshotRecorder(SnapshotStore store) {
        this(store, DEFAULT_KEEP, false);
    }

    public SnapshotRecorder(SnapshotStore store, int keep, boolean async) {
        this(store, keep, async, null, null, List.of());
    }

    /** {@code pendingGate}: snapshots must not freeze bindings a deferred reopen is about to change (S2.10). */
    SnapshotRecorder(SnapshotStore store, int keep, boolean async, DigestStore pendingGate,
                     DeferredReopenWorker drainer, List<SnapshotReadyListener> listeners) {
        this(store, keep, async, () -> pendingGate, () -> drainer, () -> listeners);
    }

    @Autowired
    public SnapshotRecorder(SnapshotStore store, @Value("${dylext.snapshots.keep:20}") int keep,
                            @Value("${dylext.snapshots.async:false}") boolean async,
                            ObjectProvider<DigestStore> pendingGate, ObjectProvider<DeferredReopenWorker> drainer,
                            ObjectProvider<SnapshotReadyListener> listeners) {
        this(store, keep, async, SingletonSupplier.of(pendingGate::getIfAvailable),
                SingletonSupplier.of(drainer::getIfAvailable),
                SingletonSupplier.of(() -> listeners.orderedStream().toList()));
    }

    private SnapshotRecorder(SnapshotStore store, int keep, boolean async, Supplier<DigestStore> pendingGates,
                             Supplier<DeferredReopenWorker> drainers,
                             Supplier<List<SnapshotReadyListener>> readyListeners) {
        this.store = store;
        this.keep = keep;
        this.pendingGates = pendingGates;
        this.drainers = drainers;
        this.readyListeners = readyListeners;
        if (async) {
            var pool = new java.util.concurrent.ScheduledThreadPoolExecutor(1, r -> {
                Thread t = new Thread(r, "dylext-snapshot-capture");
                t.setDaemon(true);
                return t;
            });
            pool.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);   // pending retries die with the context
            this.async = pool;
        } else {
            this.async = null;
        }
    }

    /** Snapshot id to finish later; empty when there is no revision, recording failed, or it is already finished. */
    public Optional<String> begin(String repo, String head, String worktreeFingerprint) {
        if (head == null || store == null) {
            return Optional.empty();
        }
        try {
            Snapshot s = store.begin(repo, head, worktreeFingerprint);
            if (s.status() == Snapshot.Status.READY && pendingGate() != null) {
                Long captured = store.graphVersionOf(s.snapshotId());
                if (captured == null || captured != pendingGate().graphVersion(repo)) {
                    store.retire(s.snapshotId());
                    s = store.begin(repo, head, worktreeFingerprint);
                }
            }
            store.prune(repo, keep);
            return s.status() == Snapshot.Status.BUILDING ? Optional.of(s.snapshotId()) : Optional.empty();
        } catch (RuntimeException e) {
            LOG.warn("snapshot begin failed for {}: {}", repo, e.toString());
            return Optional.empty();
        }
    }

    public void ready(Optional<String> id) {
        ready(id, null, () -> true);
    }

    /** Ready after an incremental sync: only {@code changedPaths} need re-capturing (full capture if no parent). */
    public void ready(Optional<String> id, List<String> changedPaths) {
        ready(id, changedPaths, () -> true);
    }

    /**
     * Captures and publishes. {@code stillCurrent} is checked before and after the capture: if the repo moved on
     * meanwhile the snapshot would contain a later state, so it is marked FAILED instead of READY.
     */
    public void ready(Optional<String> id, List<String> changedPaths, BooleanSupplier stillCurrent) {
        ready(id, changedPaths, null, stillCurrent);
    }

    /** With an explicit READY parent snapshot id the capture is incremental against it (specs/S2.9). */
    public void ready(Optional<String> id, List<String> changedPaths, String parentSnapshotId,
                      BooleanSupplier stillCurrent) {
        id.ifPresent(s -> {
            if (async == null) {
                if (drainer() != null) {
                    repoOf(s).ifPresent(r -> drainer().drainAll(r));
                }
                publish(s, changedPaths, parentSnapshotId, stillCurrent);
            } else {
                async.execute(Mdc.wrap(() -> publishWhenSettled(s, changedPaths, parentSnapshotId, stillCurrent, 0)));
            }
        });
    }

    /** Id of the READY snapshot with this identity, if any. */
    public Optional<String> readySnapshotOf(String repo, String base, String fingerprint) {
        if (store == null || base == null) {
            return Optional.empty();
        }
        try {
            return store.findByIdentity(repo, base, fingerprint).filter(s -> s.status() == Snapshot.Status.READY)
                    .map(Snapshot::snapshotId);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private void publishWhenSettled(String snapshotId, List<String> changedPaths, String parentSnapshotId,
                                    BooleanSupplier stillCurrent, int attempt) {
        boolean pending = pendingGate() != null && repoOf(snapshotId).map(pendingGate()::hasPendingReopen).orElse(false);
        if (!pending) {
            publish(snapshotId, changedPaths, parentSnapshotId, stillCurrent);
        } else if (attempt >= pendingMaxRetries || !stillCurrent.getAsBoolean()) {
            markFailed(snapshotId);
        } else {
            async.schedule(Mdc.wrap(() -> publishWhenSettled(snapshotId, changedPaths, parentSnapshotId, stillCurrent,
                    attempt + 1)), pendingRetryMs, TimeUnit.MILLISECONDS);
        }
    }

    private Optional<String> repoOf(String snapshotId) {
        try {
            return store.find(snapshotId).map(Snapshot::repo);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    public void failed(Optional<String> id) {
        id.ifPresent(this::markFailed);
    }

    private void publish(String snapshotId, List<String> changedPaths, String parentSnapshotId,
                         BooleanSupplier stillCurrent) {
        try {
            Optional<Snapshot> current = store.find(snapshotId);
            if (current.isPresent() && current.get().status() != Snapshot.Status.BUILDING) {
                LOG.debug("snapshot {} already {}; duplicate publish skipped", snapshotId, current.get().status());
                return;   // F-043: another sync sharing this snapshot published it first
            }
            if (!stillCurrent.getAsBoolean()) {
                discard(snapshotId);   // a newer commit's sync captures the current state
                return;
            }
            String repo = current.map(Snapshot::repo).orElse(null);
            long graphBefore = pendingGate() == null || repo == null ? 0L : pendingGate().graphVersion(repo);
            if (changedPaths == null) {
                store.captureFiles(snapshotId);
                store.captureSymbols(snapshotId);
                store.captureEdges(snapshotId);
            } else if (parentSnapshotId != null) {
                store.captureIncremental(snapshotId, parentSnapshotId, changedPaths);
            } else {
                store.captureIncremental(snapshotId, changedPaths);
            }
            boolean graphStable = pendingGate() == null || repo == null || pendingGate().graphVersion(repo) == graphBefore;
            if (stillCurrent.getAsBoolean() && graphStable) {
                store.setGraphVersion(snapshotId, graphBefore);
                store.markReady(snapshotId);
                notifyReady(snapshotId);
            } else if (!stillCurrent.getAsBoolean()) {
                discard(snapshotId);
            } else {
                markFailed(snapshotId);
            }
        } catch (RuntimeException e) {
            LOG.warn("snapshot publish failed for {}: {}", snapshotId, e.toString());
            markFailed(snapshotId);
        }
    }

    private void notifyReady(String snapshotId) {
        List<SnapshotReadyListener> listeners = readyListeners.get();
        if (listeners.isEmpty()) {
            return;
        }
        store.find(snapshotId).ifPresent(s -> listeners.forEach(l -> {
            try {
                l.onReady(s);
            } catch (RuntimeException e) {
                LOG.warn("snapshot ready listener failed for {}: {}", snapshotId, e.toString());
            }
        }));
    }

    private void discard(String snapshotId) {
        try {
            store.discard(snapshotId);
        } catch (RuntimeException e) {
            LOG.warn("snapshot discard failed for {}: {}", snapshotId, e.toString());
        }
    }

    private void markFailed(String snapshotId) {
        try {
            store.markFailed(snapshotId);
        } catch (RuntimeException e) {
            LOG.warn("snapshot markFailed failed for {}: {}", snapshotId, e.toString());
        }
    }

    @PreDestroy
    void shutdown() {
        if (async != null) {
            async.shutdown();
            try {
                async.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private DigestStore pendingGate() {
        return pendingGates.get();
    }

    private DeferredReopenWorker drainer() {
        return drainers.get();
    }
}
