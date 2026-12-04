package io.github.vedmider.dylext.domain.model;

import java.util.Objects;

/** One file of a snapshot's manifest (specs/S2.3); {@code kind} per specs/S5.35b. */
public record FileRow(String snapshotId, String repoPath, String language, String contentHash, String parseStatus,
                      String kind) {

    public FileRow {
        Objects.requireNonNull(snapshotId, "snapshotId");
        Objects.requireNonNull(repoPath, "repoPath");
        Objects.requireNonNull(contentHash, "contentHash");
        Objects.requireNonNull(parseStatus, "parseStatus");
        kind = kind == null ? "source" : kind;
    }

    public FileRow(String snapshotId, String repoPath, String language, String contentHash, String parseStatus) {
        this(snapshotId, repoPath, language, contentHash, parseStatus, "source");
    }
}
