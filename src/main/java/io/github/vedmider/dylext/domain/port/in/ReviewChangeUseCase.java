package io.github.vedmider.dylext.domain.port.in;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.Finding;
import java.util.List;

/**
 * Post-edit review of a commit or the working tree (S4.2/S4.3): {@code candidates} are caller-submitted findings,
 * {@code checkedRules} the prose rules the caller evaluated without a finding.
 */
public interface ReviewChangeUseCase {

    default AnalysisEnvelope review(String repo, String mode, String commit, List<Finding> candidates,
                                    List<String> checkedRules, int limit) {
        return review(new Request(repo, mode, commit, candidates, checkedRules, null, false, limit));
    }

    AnalysisEnvelope review(Request request);

    /**
     * {@code sarif} = an inline SARIF 2.1.0 log; {@code extended} also runs the configured analyzer (S4.4);
     * a non-null {@code baseRef} makes it a pull-request review of merge-base..headRef (S4.5).
     */
    record Request(String repo, String mode, String commit, List<Finding> findings, List<String> checkedRules,
                   String sarif, boolean extended, int limit, String baseRef, String headRef, String changesetId) {

        public Request(String repo, String mode, String commit, List<Finding> findings, List<String> checkedRules,
                       String sarif, boolean extended, int limit, String baseRef, String headRef) {
            this(repo, mode, commit, findings, checkedRules, sarif, extended, limit, baseRef, headRef, null);
        }

        public Request(String repo, String mode, String commit, List<Finding> findings, List<String> checkedRules,
                       String sarif, boolean extended, int limit) {
            this(repo, mode, commit, findings, checkedRules, sarif, extended, limit, null, null, null);
        }

        public boolean pullRequest() {
            return baseRef != null && !baseRef.isBlank();
        }
    }
}
