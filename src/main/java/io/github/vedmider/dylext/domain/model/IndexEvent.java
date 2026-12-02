package io.github.vedmider.dylext.domain.model;

import java.util.List;

/** A `repo.index.updated` outbox event (S4.8); {@code seq} is assigned by the outbox (0 before append). */
public record IndexEvent(long seq, String eventId, String type, String repoId, String snapshotId,
                         String previousSnapshotId, String revision, String previousRevision,
                         List<Rename> renamed, List<String> removed, List<String> changed, boolean truncated) {

    public static final String TYPE = "repo.index.updated";

    public IndexEvent {
        renamed = renamed == null ? List.of() : List.copyOf(renamed);
        removed = removed == null ? List.of() : List.copyOf(removed);
        changed = changed == null ? List.of() : List.copyOf(changed);
    }

    public record Rename(String from, String to) {
    }
}
