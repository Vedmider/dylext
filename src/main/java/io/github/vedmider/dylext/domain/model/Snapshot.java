package io.github.vedmider.dylext.domain.model;

import java.time.Instant;
import java.util.Objects;

/** An indexed repository state; identity is (repo, baseRevision, worktreeFingerprint). */
public record Snapshot(String snapshotId, String repo, String baseRevision, String parentRevision,
                       String worktreeFingerprint, Status status, Instant createdAt, Instant updatedAt) {

    public enum Status { BUILDING, READY, FAILED }

    public Snapshot {
        Objects.requireNonNull(snapshotId, "snapshotId");
        Objects.requireNonNull(repo, "repo");
        Objects.requireNonNull(baseRevision, "baseRevision");
        Objects.requireNonNull(status, "status");
    }

    public boolean isDirty() {
        return worktreeFingerprint != null;
    }
}
