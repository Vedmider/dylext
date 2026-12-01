package io.github.vedmider.dylext.domain.port.in;

import io.github.vedmider.dylext.domain.analysis.AnalysisMetricsSummary;

/** Reports first-response sufficiency and envelope overhead over all analyses (§10.5/§10.6). */
public interface AnalysisMetricsUseCase {

    AnalysisMetricsSummary summary();
}
