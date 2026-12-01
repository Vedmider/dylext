package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.AnalysisMetricsSummary;
import io.github.vedmider.dylext.domain.port.in.AnalysisMetricsUseCase;
import io.github.vedmider.dylext.domain.port.out.AnalysisMetricsStore;
import org.springframework.stereotype.Service;

@Service
public class AnalysisMetricsService implements AnalysisMetricsUseCase {

    private final AnalysisMetricsStore store;

    public AnalysisMetricsService(AnalysisMetricsStore store) {
        this.store = store;
    }

    @Override
    public AnalysisMetricsSummary summary() {
        return store.summary();
    }
}
