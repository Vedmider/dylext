package io.github.vedmider.dylext.domain.model;

import java.util.Objects;

/** One file of a snapshot's manifest (specs/S2.3). */
public record FileRow(String snapshotId, String repoPath, String language, String contentHash, String parseStatus) {

    public FileRow {
        Objects.requireNonNull(snapshotId, "snapshotId");
        Objects.requireNonNull(repoPath, "repoPath");
        Objects.requireNonNull(contentHash, "contentHash");
        Objects.requireNonNull(parseStatus, "parseStatus");
    }
}
