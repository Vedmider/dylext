package io.github.vedmider.dylext.domain.analysis;

import java.util.Objects;

/**
 * An atomic, self-contained traceable claim backing an analysis item (§6, AF-11/ST-03). {@code content} is
 * the resolved span text persisted at analysis time, so drill-down survives snapshot pruning and restarts.
 */
public record Evidence(String evidenceId, EvidenceCategory category, String subjectUri, String repoPath,
                       int startLine, int endLine, String revision, String sourceProvider,
                       Freshness freshness, String content, int tokenCost,
                       boolean includedInInitialResponse) {

    public Evidence {
        Objects.requireNonNull(evidenceId, "evidenceId");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(subjectUri, "subjectUri");
        Objects.requireNonNull(repoPath, "repoPath");
        Objects.requireNonNull(revision, "revision");
        Objects.requireNonNull(sourceProvider, "sourceProvider");
        Objects.requireNonNull(freshness, "freshness");
        Objects.requireNonNull(content, "content");
    }
}
