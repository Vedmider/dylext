package io.github.vedmider.dylext.domain.analysis;

import java.util.Map;

/** Aggregate sufficiency and overhead over all recorded analyses. */
public record AnalysisMetricsSummary(long analyses, long withFollowups, double sufficiencyRate,
                                     double medianOverhead, double p95Overhead, Map<String, Long> byWorkflow) {
}
