package io.github.vedmider.dylext.domain.port.out;

import io.github.vedmider.dylext.domain.model.FileRow;
import io.github.vedmider.dylext.domain.model.ParityResult;
import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.model.SnapshotEdge;
import io.github.vedmider.dylext.domain.model.SnapshotSymbol;
import java.util.List;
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

    /** Copies the repo's current MODULE-symbol manifest into the snapshot's files; BUILDING only; idempotent. */
    void captureFiles(String snapshotId);

    List<FileRow> files(String snapshotId);

    Optional<FileRow> file(String snapshotId, String repoPath);

    /** Creates a READY snapshot with a captured manifest if the repo has none; true when it created one. */
    boolean backfill(String repo, String baseRevision);

    /** Records the repo's current symbols as this snapshot's membership (immutable versions); BUILDING only. */
    void captureSymbols(String snapshotId);

    List<SnapshotSymbol> symbols(String snapshotId);

    Optional<SnapshotSymbol> symbol(String snapshotId, String symbolId);

    /**
     * Captures files and symbols as "parent rows outside changedPaths + current rows for changedPaths"; BUILDING
     * only. Returns false (after doing the full capture) when no usable parent exists.
     */
    boolean captureIncremental(String snapshotId, java.util.Collection<String> changedPaths);

    /** Deletes READY snapshots of a repo that has symbols but no recorded membership (pre-V13 leftovers). */
    int dropReadyWithoutSymbols(String repo);

    /** Records the repo's current (resolved) edges as content-addressed per-file sets; BUILDING only. */
    void captureEdges(String snapshotId);

    List<SnapshotEdge> edges(String snapshotId);

    /** The repo's most recently touched snapshot in any state. */
    Optional<Snapshot> latest(String repo);

    /** Distinct sources of the snapshot's edges resolved to {@code symbolId}, byte-ordered. */
    List<String> callersOf(String snapshotId, String symbolId);

    void recordParity(ParityResult result);

    /** As {@link #captureIncremental(String, java.util.Collection)} against an explicit READY parent (null: full). */
    boolean captureIncremental(String snapshotId, String parentSnapshotId, java.util.Collection<String> changedPaths);
}
