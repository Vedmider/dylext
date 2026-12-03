package io.github.vedmider.dylext.domain.analysis;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Objects;

/**
 * An atomic, self-contained traceable claim backing an analysis item (§6, AF-11/ST-03). {@code content} is
 * the resolved span text persisted at analysis time, so drill-down survives snapshot pruning and restarts.
 */
public record Evidence(String evidenceId, EvidenceCategory category, String subjectUri, String repoPath,
                       int startLine, int endLine, String revision, String sourceProvider,
                       Freshness freshness, String content, int tokenCost,
                       boolean includedInInitialResponse,
                       @JsonInclude(JsonInclude.Include.NON_NULL)
                       ImpactCertainty certainty,
                       @JsonInclude(value = JsonInclude.Include.CUSTOM, valueFilter = DirectOnly.class)
                       int distance) {

    /** Jackson value filter: a distance of 1 (a direct relationship) is not written. */
    static final class DirectOnly {
        @Override
        public boolean equals(Object o) {
            return o instanceof Integer d && d == 1;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    public Evidence(String evidenceId, EvidenceCategory category, String subjectUri, String repoPath,
                    int startLine, int endLine, String revision, String sourceProvider,
                    Freshness freshness, String content, int tokenCost, boolean includedInInitialResponse,
                    ImpactCertainty certainty) {
        this(evidenceId, category, subjectUri, repoPath, startLine, endLine, revision, sourceProvider, freshness,
                content, tokenCost, includedInInitialResponse, certainty, 1);
    }

    public Evidence(String evidenceId, EvidenceCategory category, String subjectUri, String repoPath,
                    int startLine, int endLine, String revision, String sourceProvider,
                    Freshness freshness, String content, int tokenCost, boolean includedInInitialResponse) {
        this(evidenceId, category, subjectUri, repoPath, startLine, endLine, revision, sourceProvider, freshness,
                content, tokenCost, includedInInitialResponse, null, 1);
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
        distance = Math.max(distance, 1);
    }

    /** A persisted reference whose content is read on drill-down (specs/S1.18); real skeletons are never empty. */
    @JsonIgnore
    public boolean isDeferred() {
        return content.isEmpty();
    }

    public Evidence withContent(String text, int cost, Freshness f) {
        return new Evidence(evidenceId, category, subjectUri, repoPath, startLine, endLine, revision, sourceProvider,
                f, text, cost, includedInInitialResponse, certainty, distance);
    }

    public Evidence withCertainty(ImpactCertainty c) {
        return new Evidence(evidenceId, category, subjectUri, repoPath, startLine, endLine, revision, sourceProvider,
                freshness, content, tokenCost, includedInInitialResponse, c, distance);
    }

    public Evidence withDistance(int d) {
        return new Evidence(evidenceId, category, subjectUri, repoPath, startLine, endLine, revision, sourceProvider,
                freshness, content, tokenCost, includedInInitialResponse, certainty, d);
    }
}
