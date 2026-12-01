package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Shadow-writes snapshots around index/sync; a failing snapshot store is logged and never breaks indexing. */
@Component
public class SnapshotRecorder {

    private static final Logger LOG = LoggerFactory.getLogger(SnapshotRecorder.class);

    private final SnapshotStore store;

    public SnapshotRecorder(SnapshotStore store) {
        this.store = store;
    }

    /** Snapshot id to finish later; empty when there is no revision, recording failed, or it is already finished. */
    public Optional<String> begin(String repo, String head, String worktreeFingerprint) {
        if (head == null || store == null) {
            return Optional.empty();
        }
        try {
            String parent = store.latestReady(repo).map(Snapshot::baseRevision)
                    .filter(base -> !base.equals(head)).orElse(null);
            Snapshot s = store.begin(repo, head, parent, worktreeFingerprint);
            return s.status() == Snapshot.Status.BUILDING ? Optional.of(s.snapshotId()) : Optional.empty();
        } catch (RuntimeException e) {
            LOG.warn("snapshot begin failed for {}: {}", repo, e.toString());
            return Optional.empty();
        }
    }

    public void ready(Optional<String> id) {
        finish(id, true);
    }

    public void failed(Optional<String> id) {
        finish(id, false);
    }

    private void finish(Optional<String> id, boolean ok) {
        id.ifPresent(s -> {
            try {
                if (ok) {
                    store.markReady(s);
                } else {
                    store.markFailed(s);
                }
            } catch (RuntimeException e) {
                LOG.warn("snapshot finish failed for {}: {}", s, e.toString());
            }
        });
    }
}
