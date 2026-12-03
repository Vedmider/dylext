package io.github.vedmider.dylext.domain.analysis;

import java.util.List;

/** `review_change` payload (S4.2): verified findings, compact rejections, and the rule coverage audit. */
public record ReviewChangePayload(String changesetId, String mode, String baseRevision, String headRevision,
                                  int changedFiles, int affectedSymbols, List<Finding> findings,
                                  List<Rejected> rejected, List<RuleView> rules, List<RuleCoverage> ruleCoverage,
                                  @com.fasterxml.jackson.annotation.JsonInclude(
                                          com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                                  List<PolicyChange> proposedPolicyChanges) {

    public ReviewChangePayload {
        findings = List.copyOf(findings);
        rejected = List.copyOf(rejected);
        rules = List.copyOf(rules);
        proposedPolicyChanges = proposedPolicyChanges == null ? List.of() : List.copyOf(proposedPolicyChanges);
        ruleCoverage = List.copyOf(ruleCoverage);
    }

    public record Rejected(String ruleId, String path, int startLine, String reason) {
    }

    /** A head-branch edit to a review rule: surfaced, never applied (S4.5). */
    public record PolicyChange(String ruleId, String source, String change, String text) {
    }

    /** A prose rule that applies to the change and needs the agent's evaluation (S4.3). */
    public record RuleView(String ruleId, String source, String text, List<String> files,
                           @com.fasterxml.jackson.annotation.JsonInclude(
                                   com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT) boolean truncated,
                           @com.fasterxml.jackson.annotation.JsonInclude(
                                   com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT) boolean localOnly,
                           @com.fasterxml.jackson.annotation.JsonInclude(
                                   com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String linkedText) {
        public RuleView(String ruleId, String source, String text, List<String> files) {
            this(ruleId, source, text, files, false, false, null);
        }
        public RuleView {
            files = List.copyOf(files);
        }
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record RuleCoverage(String ruleId, String status, String reason, int findings) {
        public static final String APPLIED = "applied";
        public static final String NOT_APPLICABLE = "not_applicable";
        public static final String UNABLE = "unable_to_evaluate";
        public static final String CONFLICT = "conflict";
        public static final String MISSING_REFERENCE = "missing_reference";
        public static final String AGENT_REQUIRED = "agent_evaluation_required";
    }
}
