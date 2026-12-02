package io.github.vedmider.dylext.domain.analysis;

import java.util.List;

/** `review_change` payload (S4.2): verified findings, compact rejections, and the rule coverage audit. */
public record ReviewChangePayload(String changesetId, String mode, String baseRevision, String headRevision,
                                  int changedFiles, int affectedSymbols, List<Finding> findings,
                                  List<Rejected> rejected, List<RuleCoverage> ruleCoverage) {

    public ReviewChangePayload {
        findings = List.copyOf(findings);
        rejected = List.copyOf(rejected);
        ruleCoverage = List.copyOf(ruleCoverage);
    }

    public record Rejected(String ruleId, String path, int startLine, String reason) {
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record RuleCoverage(String ruleId, String status, String reason, int findings) {
        public static final String APPLIED = "applied";
        public static final String NOT_APPLICABLE = "not_applicable";
        public static final String UNABLE = "unable_to_evaluate";
    }
}
