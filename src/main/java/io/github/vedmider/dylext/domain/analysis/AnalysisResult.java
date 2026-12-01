package io.github.vedmider.dylext.domain.analysis;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Immutable persisted analysis record (§6) kept under a TTL/ring retention policy so the gateway stays
 * stateless across {@code get_evidence} drill-down. Carries its self-contained {@link Evidence} rows.
 */
public record AnalysisResult(String analysisId, String repoId, String repoRevision, String workflow,
                             int tokenBudget, int tokensUsed, List<OmittedEntry> omitted,
                             List<Limitation> limitations, Instant expiresAt, List<Evidence> evidence) {

    public AnalysisResult {
        Objects.requireNonNull(analysisId, "analysisId");
        Objects.requireNonNull(repoId, "repoId");
        Objects.requireNonNull(repoRevision, "repoRevision");
        Objects.requireNonNull(workflow, "workflow");
        Objects.requireNonNull(expiresAt, "expiresAt");
        omitted = omitted == null ? List.of() : List.copyOf(omitted);
        limitations = limitations == null ? List.of() : List.copyOf(limitations);
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }

    public List<String> evidenceIds() {
        return evidence.stream().map(Evidence::evidenceId).toList();
    }
}
