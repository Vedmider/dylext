package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.model.IndexGeneration;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.VcsClient;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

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
    private final MeterRegistry metrics;
    private static final Logger log = LoggerFactory.getLogger(FreshnessGate.class);

    private final boolean overlay;
    private final long worktreeIntervalNanos;
    private final ConcurrentHashMap<String, Long> lastWorktreeCheck = new ConcurrentHashMap<>();
    private final IndexActivity activity;
    private final StoreRole role;
    private final Environment env;
    private final long maxWaitMs;

    /** Tunables; {@link #DEFAULTS} matches the property defaults. */
    public record Settings(boolean overlay, long worktreeIntervalSeconds, long maxWaitMs) {
        public static final Settings DEFAULTS = new Settings(false, 2, 10_000);

        public Settings withMaxWaitMs(long ms) {
            return new Settings(overlay, worktreeIntervalSeconds, ms);
        }
    }

    public FreshnessGate(DigestStore store, VcsClient vcs, SyncUseCase sync, boolean onRead, MeterRegistry metrics) {
        this(store, vcs, sync, onRead, metrics, Settings.DEFAULTS, null, null, null);
    }

    public FreshnessGate(DigestStore store, VcsClient vcs, SyncUseCase sync, boolean onRead, MeterRegistry metrics,
                         Settings settings, IndexActivity activity, StoreRole role, Environment env) {
        this.metrics = metrics;
        this.store = store;
        this.vcs = vcs;
        this.sync = sync;
        this.onRead = onRead;
        this.overlay = settings.overlay();
        this.worktreeIntervalNanos = TimeUnit.SECONDS.toNanos(Math.max(0, settings.worktreeIntervalSeconds()));
        this.maxWaitMs = Math.max(0, settings.maxWaitMs());
        this.activity = activity;
        this.role = role;
        this.env = env;
    }

    @Autowired
    public FreshnessGate(DigestStore store, VcsClient vcs, SyncUseCase sync,
                         @Value("${dylext.freshness.on-read:true}") boolean onRead, MeterRegistry metrics,
                         @Value("${dylext.sync.worktree-overlay:false}") boolean overlay,
                         @Value("${dylext.freshness.worktree-interval:2}") long intervalSeconds,
                         @Value("${dylext.freshness.max-wait-ms:10000}") long maxWaitMs,
                         IndexActivity activity, StoreRole role, Environment env) {
        this(store, vcs, sync, onRead, metrics, new Settings(overlay, intervalSeconds, maxWaitMs), activity, role, env);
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
        String indexedBranch = store.repoBranch(repo).orElse(null);
        String localBranch = null;
        try {
            localBranch = local != null && head != null ? vcs.currentBranch(local) : null;
        } catch (RuntimeException e) {
            log.debug("reader branch of {} unreadable: {}", repo, e.toString());
        }
        if (indexedBranch != null && localBranch != null && !indexedBranch.equals(localBranch)) {
            otherBranch.add(repo);   // S5.30: the owner never indexes this branch, so waiting does not help
        } else {
            otherBranch.remove(repo);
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
            if (!root.get().isBlank() && !Files.isDirectory(Path.of(root.get()))) {
                throw new DylextToolException(
                        ErrorCode.INVALID_SCOPE,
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
                || store.indexGeneration(repo) < IndexGeneration.CURRENT
                || worktreeDrifted(repo, root.get())) {
            awaitSync(repo, root.get());
        }
    }

    private final java.util.Set<String> stale = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String, Boolean> lastOk = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CompletableFuture<Void>> inFlight =
            new ConcurrentHashMap<>();
    private final ExecutorService syncPool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "dylext-freshness-sync");
        t.setDaemon(true);
        return t;
    });

    private final java.util.Set<String> otherBranch = ConcurrentHashMap.newKeySet();

    /** S5.30 UC-G30.6: a reader's checkout is on a branch other than the one the owner indexed. */
    public boolean branchNotIndexed(String repo) {
        return repo != null && otherBranch.contains(repo);
    }

    /** S1.20: the index may lag HEAD (a sync is still running or the last one failed). */
    public boolean isStale(String repo) {
        return repo != null && stale.contains(repo);
    }

    // Single flight per repo; the reader waits at most maxWaitMs, the sync keeps running past that.
    private void awaitSync(String repo, String root) {
        // the entry is removed before completion and outside computeIfAbsent: an instant sync used to finish inside
        // the mapping function, so its remove ran first and the completed future stayed in the map (F-080)
        CompletableFuture<Void> mine = new CompletableFuture<>();
        CompletableFuture<Void> f = inFlight.putIfAbsent(repo, mine);
        if (f == null) {
            f = mine;
            syncPool.execute(Mdc.wrap(() -> {
                try {
                    runSync(repo, root);
                    inFlight.remove(repo, mine);
                    mine.complete(null);
                } catch (Throwable t) {
                    inFlight.remove(repo, mine);
                    mine.completeExceptionally(t);
                }
            }));
        }
        try {
            f.get(maxWaitMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException slow) {
            stale.add(repo);
            if (f.isDone() && Boolean.TRUE.equals(lastOk.get(repo))) {
                stale.remove(repo);   // it finished between the timeout and the flag
            }
            log.info("freshness sync for repo {} still running after {} ms; serving the previous index", repo, maxWaitMs);
        } catch (ExecutionException | InterruptedException e) {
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
        if (root == null || filePaths.stream().allMatch(f -> Files.exists(Path.of(root, f)))) {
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
