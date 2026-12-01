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

    /** Ensure the repo's index reflects HEAD; sync on drift. Safe to call before any static read. */
    public void ensureFresh(String repo) {
        if (!onRead || repo == null || repo.isBlank() || (activity != null && activity.isBuilding(repo))) {
            return;   // a running index is already making the repo fresh; a second writer would race it (S2.11)
        }
        Optional<String> root = store.repoRoot(repo);
        if (root.isEmpty() || !vcs.isRepo(root.get())) {
            return;   // not a git repo (or never indexed) — nothing to reconcile
        }
        String head = vcs.headSha(root.get());
        if (head == null) {
            return;
        }
        if (!head.equals(store.repoCursor(repo).orElse(null))
                || store.indexGeneration(repo) < io.github.vedmider.dylext.domain.model.IndexGeneration.CURRENT
                || worktreeDrifted(repo, root.get())) {
            try {
                sync.sync(repo, root.get());
            } catch (RuntimeException e) {
                // Best-effort: the read proceeds on the old index, but the staleness must be visible.
                metrics.counter("dylext.freshness.sync.failures", "repo", repo).increment();
                log.warn("freshness sync failed for repo {} (index stays at {}): {}", repo,
                        store.repoCursor(repo).orElse("none"), e.toString());
            }
        }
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
