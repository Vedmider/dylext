package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.VcsClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Keeps the static index consistent with the live repo before a read: if the repo's on-disk git
 * HEAD has moved past the stored cursor (new commits), sync first so skeletons/spans match what
 * {@code working_changes}/{@code recent_changes} already report. Cheap when unchanged (one HEAD read),
 * best-effort (never fails a read), and disabled by {@code dylext.freshness.on-read=false}.
 */
@Component
public class FreshnessGate {

    private final DigestStore store;
    private final VcsClient vcs;
    private final SyncUseCase sync;
    private final boolean onRead;
    private final io.micrometer.core.instrument.MeterRegistry metrics;
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(FreshnessGate.class);

    private boolean overlay;
    private long worktreeIntervalNanos = java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
    private final java.util.concurrent.ConcurrentHashMap<String, Long> lastWorktreeCheck =
            new java.util.concurrent.ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOverlay(@Value("${dylext.sync.worktree-overlay:false}") boolean overlay,
                    @Value("${dylext.freshness.worktree-interval:2}") long intervalSeconds) {
        this.overlay = overlay;
        this.worktreeIntervalNanos = java.util.concurrent.TimeUnit.SECONDS.toNanos(Math.max(0, intervalSeconds));
    }

    private IndexActivity activity;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setActivity(IndexActivity activity) {
        this.activity = activity;
    }

    public FreshnessGate(DigestStore store, VcsClient vcs, SyncUseCase sync,
                         @Value("${dylext.freshness.on-read:true}") boolean onRead,
                         io.micrometer.core.instrument.MeterRegistry metrics) {
        this.metrics = metrics;
        this.store = store;
        this.vcs = vcs;
        this.sync = sync;
        this.onRead = onRead;
    }

    private StoreRole role;
    private org.springframework.core.env.Environment env;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRole(StoreRole role, org.springframework.core.env.Environment env) {
        this.role = role;
        this.env = env;
    }

    /** S4.10 reader: never syncs; stale unless a local checkout is at the indexed revision. */
    private void checkReader(String repo) {
        String mapped = env == null ? null : env.getProperty("dylext.reader.root." + repo);
        String local = mapped != null ? mapped : store.repoRoot(repo).orElse(null);
        String head = null;
        try {
            head = local != null && vcs.isRepo(local) ? vcs.headSha(local) : null;
        } catch (RuntimeException e) {
            log.debug("reader checkout of {} unreadable: {}", repo, e.toString());
        }
        if (head != null && head.equals(store.repoCursor(repo).orElse(null))) {
            stale.remove(repo);
        } else {
            stale.add(repo);
        }
    }

    /** Ensure the repo's index reflects HEAD; sync on drift. Safe to call before any static read. */
    public void ensureFresh(String repo) {
        if (role != null && role.reader() && repo != null && !repo.isBlank()) {
            checkReader(repo);
            return;
        }
        if (!onRead || repo == null || repo.isBlank() || (activity != null && activity.isBuilding(repo))) {
            return;   // a running index is already making the repo fresh; a second writer would race it (S2.11)
        }
        Optional<String> root = store.repoRoot(repo);
        if (root.isEmpty()) {
            return;   // never indexed
        }
        if (!vcs.isRepo(root.get())) {
            if (!root.get().isBlank() && !java.nio.file.Files.isDirectory(java.nio.file.Path.of(root.get()))) {
                throw new io.github.vedmider.dylext.domain.analysis.DylextToolException(
                        io.github.vedmider.dylext.domain.analysis.ErrorCode.INVALID_SCOPE,
                        "root not found: " + root.get() + " (repo " + repo + " was moved or deleted) - re-index with "
                                + "index(repo=\"" + repo + "\", root=<new path>)");
            }
            return;   // not a git repo: nothing to reconcile
        }
        String head = vcs.headSha(root.get());
        if (head == null) {
            return;
        }
        if (!head.equals(store.repoCursor(repo).orElse(null))
                || store.indexGeneration(repo) < io.github.vedmider.dylext.domain.model.IndexGeneration.CURRENT
                || worktreeDrifted(repo, root.get())) {
            awaitSync(repo, root.get());
        }
    }

    private long maxWaitMs = 10_000;
    private final java.util.Set<String> stale = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.ConcurrentHashMap<String, Boolean> lastOk = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.CompletableFuture<Void>> inFlight =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ExecutorService syncPool = java.util.concurrent.Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "dylext-freshness-sync");
        t.setDaemon(true);
        return t;
    });

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setMaxWaitMs(@Value("${dylext.freshness.max-wait-ms:10000}") long maxWaitMs) {
        this.maxWaitMs = maxWaitMs;
    }

    /** S1.20: the index may lag HEAD (a sync is still running or the last one failed). */
    public boolean isStale(String repo) {
        return repo != null && stale.contains(repo);
    }

    // Single flight per repo; the reader waits at most maxWaitMs, the sync keeps running past that.
    private void awaitSync(String repo, String root) {
        java.util.concurrent.CompletableFuture<Void> f = inFlight.computeIfAbsent(repo, r ->
                java.util.concurrent.CompletableFuture.runAsync(Mdc.wrap(() -> runSync(r, root)), syncPool)
                        .whenComplete((ok, err) -> inFlight.remove(r)));
        try {
            f.get(maxWaitMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException slow) {
            stale.add(repo);
            if (f.isDone() && Boolean.TRUE.equals(lastOk.get(repo))) {
                stale.remove(repo);   // it finished between the timeout and the flag
            }
            log.info("freshness sync for repo {} still running after {} ms; serving the previous index", repo, maxWaitMs);
        } catch (java.util.concurrent.ExecutionException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void runSync(String repo, String root) {
        try {
            sync.sync(repo, root);
            lastOk.put(repo, true);
            stale.remove(repo);
        } catch (RuntimeException e) {
            lastOk.put(repo, false);
            stale.add(repo);
            // Best-effort: the read proceeds on the old index, but the staleness must be visible.
            metrics.counter("dylext.freshness.sync.failures", "repo", repo).increment();
            log.warn("freshness sync failed for repo {} (index stays at {}): {}", repo,
                    store.repoCursor(repo).orElse("none"), e.toString());
        }
    }

    /** Overlay only: a served file missing on disk bypasses the worktree-check throttle; true when it re-checked. */
    public boolean recheckIfFilesMissing(String repo, java.util.Collection<String> filePaths) {
        if (!overlay || !onRead || repo == null || filePaths.isEmpty() || (role != null && role.reader())) {
            return false;
        }
        String root = store.repoRoot(repo).orElse(null);
        if (root == null || filePaths.stream().allMatch(f -> java.nio.file.Files.exists(java.nio.file.Path.of(root, f)))) {
            return false;
        }
        lastWorktreeCheck.remove(repo);
        ensureFresh(repo);
        return true;
    }

    /** Overlay only: has the working tree changed since the index? Rate-limited per repo (one status read). */
    private boolean worktreeDrifted(String repo, String root) {
        if (!overlay) {
            return false;
        }
        long now = System.nanoTime();
        Long last = lastWorktreeCheck.get(repo);
        if (last != null && now - last < worktreeIntervalNanos) {
            return false;
        }
        lastWorktreeCheck.put(repo, now);
        String fp = new WorktreeFingerprint(vcs).of(root);
        return !java.util.Objects.equals(fp, store.worktreeFingerprint(repo).orElse(null));
    }
}
