package io.github.vedmider.dylext.domain.analysis;

import java.util.Objects;

/**
 * An atomic, self-contained traceable claim backing an analysis item (§6, AF-11/ST-03). {@code content} is
 * the resolved span text persisted at analysis time, so drill-down survives snapshot pruning and restarts.
 */
public record Evidence(String evidenceId, EvidenceCategory category, String subjectUri, String repoPath,
                       int startLine, int endLine, String revision, String sourceProvider,
                       Freshness freshness, String content, int tokenCost,
                       boolean includedInInitialResponse,
                       @com.fasterxml.jackson.annotation.JsonInclude(
                               com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                       ImpactCertainty certainty) {

    public Evidence(String evidenceId, EvidenceCategory category, String subjectUri, String repoPath,
                    int startLine, int endLine, String revision, String sourceProvider,
                    Freshness freshness, String content, int tokenCost, boolean includedInInitialResponse) {
        this(evidenceId, category, subjectUri, repoPath, startLine, endLine, revision, sourceProvider, freshness,
                content, tokenCost, includedInInitialResponse, null);
    }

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

    /** A persisted reference whose content is read on drill-down (specs/S1.18); real skeletons are never empty. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isDeferred() {
        return content.isEmpty();
    }

    public Evidence withContent(String text, int cost, Freshness f) {
        return new Evidence(evidenceId, category, subjectUri, repoPath, startLine, endLine, revision, sourceProvider,
                f, text, cost, includedInInitialResponse, certainty);
    }

    public Evidence withCertainty(ImpactCertainty c) {
        return new Evidence(evidenceId, category, subjectUri, repoPath, startLine, endLine, revision, sourceProvider,
                freshness, content, tokenCost, includedInInitialResponse, c);
    }
}
