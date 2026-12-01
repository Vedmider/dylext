package io.github.vedmider.dylext.domain.port.out;

import io.github.vedmider.dylext.domain.model.Snapshot;
import java.util.Optional;

/** Snapshot lifecycle persistence (§13.A); see specs/S2.1. */
public interface SnapshotStore {

    Snapshot begin(String repo, String baseRevision, String parentRevision, String worktreeFingerprint);

    void markReady(String snapshotId);

    void markFailed(String snapshotId);

    Optional<Snapshot> find(String snapshotId);

    Optional<Snapshot> findByIdentity(String repo, String baseRevision, String worktreeFingerprint);

    Optional<Snapshot> latestReady(String repo);
}
