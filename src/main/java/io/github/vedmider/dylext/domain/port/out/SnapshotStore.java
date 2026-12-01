package io.github.vedmider.dylext.domain.port.out;

import io.github.vedmider.dylext.domain.model.Snapshot;
import java.util.Optional;

/** Snapshot lifecycle persistence (§13.A); see specs/S2.1. */
public interface SnapshotStore {

    Snapshot begin(String repo, String baseRevision, String worktreeFingerprint);

    /** Deletes snapshots beyond the {@code keep} most recently touched; never BUILDING or the latest READY. */
    int prune(String repo, int keep);

    void markReady(String snapshotId);

    void markFailed(String snapshotId);

    Optional<Snapshot> find(String snapshotId);

    Optional<Snapshot> findByIdentity(String repo, String baseRevision, String worktreeFingerprint);

    Optional<Snapshot> latestReady(String repo);
}
