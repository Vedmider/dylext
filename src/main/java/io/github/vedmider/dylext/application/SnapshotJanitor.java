package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Finishes or fails BUILDING snapshots whose capture died with its instance (S5.35 UC-G35.5): a snapshot of the repo's
 * current (cursor, worktree) state is captured again, an older one is marked FAILED.
 */
@Component
public class SnapshotJanitor {

    private static final Logger LOG = LoggerFactory.getLogger(SnapshotJanitor.class);

    private final SnapshotStore snapshots;
    private final SnapshotRecorder recorder;
    private final DigestStore digests;
    private final StoreRole role;
    private final Duration abandonedAfter;

    public SnapshotJanitor(SnapshotStore snapshots, SnapshotRecorder recorder, DigestStore digests, StoreRole role,
                           @Value("${dylext.snapshots.abandoned-after:PT60S}") Duration abandonedAfter) {
        this.snapshots = snapshots;
        this.recorder = recorder;
        this.digests = digests;
        this.role = role;
        this.abandonedAfter = abandonedAfter;
    }

    @Scheduled(fixedDelayString = "${dylext.snapshots.janitor-ms:30000}",
            initialDelayString = "${dylext.snapshots.janitor-initial-ms:5000}")
    void scheduled() {
        sweep();
    }

    /** Returns how many abandoned snapshots were handled. */
    public int sweep() {
        if (role != null && role.reader()) {
            return 0;
        }
        int handled = 0;
        try {
            for (Snapshot s : snapshots.buildingSince(Instant.now().minus(abandonedAfter))) {
                boolean current = s.baseRevision().equals(digests.repoCursor(s.repo()).orElse(null))
                        && Objects.equals(blank(s.worktreeFingerprint()),
                        blank(digests.worktreeFingerprint(s.repo()).orElse(null)));
                if (current) {
                    recorder.ready(Optional.of(s.snapshotId()), null, () -> true);
                } else {
                    snapshots.markFailed(s.snapshotId());
                }
                handled++;
                LOG.info("abandoned snapshot {} of {} {}", s.snapshotId(), s.repo(), current ? "re-captured" : "failed");
            }
        } catch (RuntimeException e) {
            LOG.warn("snapshot janitor sweep failed: {}", e.toString());
        }
        return handled;
    }

    private static String blank(String s) {
        return s == null || s.isEmpty() ? null : s;
    }
}
