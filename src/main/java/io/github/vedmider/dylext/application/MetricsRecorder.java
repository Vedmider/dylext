package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.AnalysisMetric;
import io.github.vedmider.dylext.domain.port.out.AnalysisMetricsStore;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Best-effort KPI sink: a metrics failure is logged and never reaches the analysis it describes. */
final class MetricsRecorder {

    private static final Logger LOG = LoggerFactory.getLogger(MetricsRecorder.class);

    private final Supplier<AnalysisMetricsStore> stores;

    MetricsRecorder(Supplier<AnalysisMetricsStore> stores) {
        this.stores = stores;
    }

    void record(AnalysisMetric metric) {
        AnalysisMetricsStore store = stores.get();
        if (store == null) {
            return;
        }
        try {
            store.record(metric);
        } catch (RuntimeException e) {
            LOG.warn("analysis metric not recorded: {}", e.toString());
        }
    }

    void followup(String analysisId) {
        AnalysisMetricsStore store = stores.get();
        if (store == null) {
            return;
        }
        try {
            store.followup(analysisId);
        } catch (RuntimeException e) {
            LOG.warn("analysis follow-up not recorded: {}", e.toString());
        }
    }
}
