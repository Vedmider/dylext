package io.github.vedmider.dylext.domain.port.out;

import io.github.vedmider.dylext.domain.analysis.AnalysisMetric;
import io.github.vedmider.dylext.domain.analysis.AnalysisMetricsSummary;

/** Records per-analysis metrics and counts follow-up drill-downs against them (§29). */
public interface AnalysisMetricsStore {

    void record(AnalysisMetric metric);

    /** One follow-up for a recorded analysis; unknown ids are ignored. */
    void followup(String analysisId);

    AnalysisMetricsSummary summary();
}
