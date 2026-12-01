package io.github.vedmider.dylext.adapter.out.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.github.vedmider.dylext.domain.analysis.AnalysisMetric;
import io.github.vedmider.dylext.domain.analysis.AnalysisMetricsSummary;
import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.port.out.AnalysisMetricsStore;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** Authored from specs/S1.12-analysis-metrics.md, not from any implementation. */
@Testcontainers
@SpringBootTest
class PgAnalysisMetricsStoreFromSpecIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    @Autowired
    private AnalysisMetricsStore metrics;
    @Autowired
    private AnalysisStore analyses;
    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    private String record(String workflow, int used, int content) {
        String id = UUID.randomUUID().toString();
        metrics.record(new AnalysisMetric(id, workflow, used, content, 5, 1));
        return id;
    }

    @Test
    void summaryCountsSufficiencyAcrossAnalysesAndCountsFollowupsOncePerAnalysis() {
        jdbc.update("DELETE FROM analysis_metrics");
        String a = record("analyze_impact", 100, 60);
        record("analyze_impact", 100, 60);
        record("explain_symbol", 100, 60);
        metrics.followup(a);
        metrics.followup(a);

        AnalysisMetricsSummary s = metrics.summary();

        assertThat(s.analyses()).isEqualTo(3);
        assertThat(s.withFollowups()).isEqualTo(1);
        assertThat(s.sufficiencyRate()).isCloseTo(0.67, within(0.01));
        assertThat(s.byWorkflow()).containsEntry("analyze_impact", 2L).containsEntry("explain_symbol", 1L);
    }

    @Test
    void emptySummaryIsFullySufficient() {
        jdbc.update("DELETE FROM analysis_metrics");
        AnalysisMetricsSummary s = metrics.summary();
        assertThat(s.analyses()).isZero();
        assertThat(s.sufficiencyRate()).isEqualTo(1.0);
    }

    @Test
    void overheadMedianAndP95AreComputedOverRecordedRatios() {
        jdbc.update("DELETE FROM analysis_metrics");
        for (int content : new int[] {90, 80, 70, 60, 50}) {
            record("analyze_impact", 100, content);
        }
        AnalysisMetricsSummary s = metrics.summary();
        assertThat(s.medianOverhead()).isCloseTo(0.30, within(0.001));
        assertThat(s.p95Overhead()).isCloseTo(0.49, within(0.01));
    }

    @Test
    void followupForAnUnknownAnalysisChangesNothing() {
        jdbc.update("DELETE FROM analysis_metrics");
        record("analyze_impact", 100, 60);
        metrics.followup(UUID.randomUUID().toString());
        assertThat(metrics.summary().withFollowups()).isZero();
    }

    @Test
    void metricsOutliveTheSweptAnalysis() {
        jdbc.update("DELETE FROM analysis_metrics");
        String id = UUID.randomUUID().toString();
        analyses.save(new AnalysisResult(id, "r", "rev", "analyze_impact", 0, 10, List.of(), List.of(),
                Instant.now().minusSeconds(5), List.of()));
        metrics.record(new AnalysisMetric(id, "analyze_impact", 100, 60, 1, 0));
        analyses.sweepExpired(Instant.now());
        assertThat(analyses.find(id, Instant.now())).isEmpty();
        assertThat(metrics.summary().analyses()).isEqualTo(1);
    }
}
