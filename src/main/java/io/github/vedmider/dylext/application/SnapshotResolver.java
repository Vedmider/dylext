package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.GraphReader;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Maps (repo, epoch) to the snapshot that may answer it and picks the graph reader (specs/S2.6, S2.6b). */
@Component
public class SnapshotResolver {

    public enum Mode { OFF, SHADOW, ON }

    private final SnapshotStore snapshots;
    private final DigestStore digests;
    private final Mode mode;

    @Autowired
    public SnapshotResolver(SnapshotStore snapshots, DigestStore digests,
                            @Value("${dylext.snapshots.read:off}") String mode) {
        this.snapshots = snapshots;
        this.digests = digests;
        this.mode = parse(mode);
    }

    static Mode parse(String mode) {
        return switch (mode == null ? "" : mode) {
            case "off" -> Mode.OFF;
            case "shadow" -> Mode.SHADOW;
            case "on" -> Mode.ON;
            default -> throw new IllegalArgumentException("dylext.snapshots.read must be off|shadow|on, was: " + mode);
        };
    }

    public Mode mode() {
        return mode;
    }

    /** The latest READY snapshot if it describes exactly the indexed state at {@code epochCommit}. */
    public Optional<Snapshot> comparable(String repo, String epochCommit) {
        Optional<Snapshot> ready = snapshots.latestReady(repo);
        if (ready.isEmpty() || !ready.get().baseRevision().equals(epochCommit)) {
            return Optional.empty();
        }
        Optional<Snapshot> latest = snapshots.latest(repo);
        if (latest.isPresent() && latest.get().status() == Snapshot.Status.BUILDING
                && latest.get().updatedAt().isAfter(ready.get().updatedAt())) {
            return Optional.empty();
        }
        String indexed = digests.worktreeFingerprint(repo).orElse(null);
        if (!Objects.equals(ready.get().worktreeFingerprint(), indexed)) {
            return Optional.empty();
        }
        Long captured = snapshots.graphVersionOf(ready.get().snapshotId());
        if (captured == null || captured != digests.graphVersion(repo)) {
            return Optional.empty();
        }
        return snapshots.isComplete(ready.get().snapshotId()) ? ready : Optional.empty();
    }

    /** Snapshot reader in {@code on} mode when a comparable snapshot exists; the live index otherwise. */
    public GraphReader readerFor(String repo, String epochCommit) {
        if (mode == Mode.ON) {
            try {
                Optional<Snapshot> s = comparable(repo, epochCommit);
                if (s.isPresent()) {
                    return GraphReaders.snapshot(snapshots, s.get().snapshotId());
                }
            } catch (RuntimeException e) {
                return GraphReaders.global(digests);
            }
        }
        return GraphReaders.global(digests);
    }
}
