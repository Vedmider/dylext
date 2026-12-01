package io.github.vedmider.dylext.domain.analysis;

/** What one analysis cost and delivered: the unit of the sufficiency and overhead KPIs (§10.5/§10.6). */
public record AnalysisMetric(String analysisId, String workflow, int tokensUsed, int contentTokens,
                             int rowsIncluded, int rowsOmitted) {

    public double overheadRatio() {
        return tokensUsed <= 0 ? 0.0 : Math.max(0.0, (tokensUsed - contentTokens) / (double) tokensUsed);
    }
}
