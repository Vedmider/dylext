package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.WorkflowRequest;
import io.github.vedmider.dylext.domain.analysis.WorkflowStep;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Authored from specs/S1.5-analysis-orchestrator.md, not from any implementation. */
class AnalysisOrchestratorFromSpecTest {

    private final AnalysisOrchestrator orchestrator = new AnalysisOrchestrator();

    @AfterEach
    void close() {
        orchestrator.close();
    }

    @SuppressWarnings("unchecked")
    private static List<String> keys(AnalysisEnvelope e) {
        return List.copyOf(((Map<String, Object>) e.payload()).keySet());
    }

    private static WorkflowRequest req(Duration timeout, WorkflowStep... steps) {
        return new WorkflowRequest("dylext", "r1", "analyze_impact", 1000, timeout, List.of(steps));
    }

    private static WorkflowStep ok(String name, Object v) {
        return new WorkflowStep(name, Limitation.SESTACON_UNAVAILABLE, () -> v);
    }

    private static WorkflowStep failing(String name, Limitation onFailure) {
        return new WorkflowStep(name, onFailure, () -> {
            throw new IllegalStateException("boom " + name);
        });
    }

    @Test
    void allStepsSucceedIsCompleteWithPayloadInStepOrder() {
        AnalysisEnvelope e = orchestrator.run(req(Duration.ofSeconds(5), ok("a", 1), ok("b", 2)));
        assertThat(e.status()).isEqualTo(AnalysisStatus.COMPLETE);
        assertThat(e.limitations()).isEmpty();
        assertThat(keys(e)).containsExactly("a", "b");
    }

    @Test
    void failingStepYieldsPartialWithItsLimitationAndOtherResults() {
        AnalysisEnvelope e = orchestrator.run(req(Duration.ofSeconds(5), ok("a", 1),
                failing("b", Limitation.SESTACON_UNAVAILABLE)));
        assertThat(e.status()).isEqualTo(AnalysisStatus.PARTIAL);
        assertThat(e.limitations()).containsExactly(Limitation.SESTACON_UNAVAILABLE);
        assertThat(keys(e)).containsExactly("a");
    }

    @Test
    void stepExceedingTimeoutIsCancelledAndRecorded() {
        WorkflowStep slow = new WorkflowStep("slow", Limitation.EXTENDED_ANALYZER_TIMEOUT, () -> {
            Thread.sleep(5000);
            return "late";
        });
        AnalysisEnvelope e = orchestrator.run(req(Duration.ofMillis(200), ok("a", 1), slow));
        assertThat(e.status()).isEqualTo(AnalysisStatus.PARTIAL);
        assertThat(e.limitations()).containsExactly(Limitation.EXTENDED_ANALYZER_TIMEOUT);
        assertThat(keys(e)).containsExactly("a");
    }

    @Test
    void allStepsFailingIsFailed() {
        AnalysisEnvelope e = orchestrator.run(req(Duration.ofSeconds(5),
                failing("a", Limitation.INDEX_PARTIAL), failing("b", Limitation.SESTACON_UNAVAILABLE)));
        assertThat(e.status()).isEqualTo(AnalysisStatus.FAILED);
    }

    @Test
    void stepsRunInParallel() {
        WorkflowStep s1 = new WorkflowStep("s1", Limitation.INDEX_PARTIAL, () -> {
            Thread.sleep(200);
            return 1;
        });
        WorkflowStep s2 = new WorkflowStep("s2", Limitation.INDEX_PARTIAL, () -> {
            Thread.sleep(200);
            return 2;
        });
        long t0 = System.nanoTime();
        orchestrator.run(req(Duration.ofSeconds(5), s1, s2));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertThat(ms).isLessThan(380);
    }

    @Test
    void payloadFollowsStepOrderEvenWhenALaterStepFinishesFirst() {
        WorkflowStep slowFirst = new WorkflowStep("first", Limitation.INDEX_PARTIAL, () -> {
            Thread.sleep(150);
            return 1;
        });
        AnalysisEnvelope e = orchestrator.run(req(Duration.ofSeconds(5), slowFirst, ok("second", 2)));
        assertThat(keys(e)).containsExactly("first", "second");
    }

    @Test
    void duplicateLimitationsCollapse() {
        AnalysisEnvelope e = orchestrator.run(req(Duration.ofSeconds(5), ok("a", 1),
                failing("b", Limitation.SESTACON_UNAVAILABLE),
                failing("c", Limitation.SESTACON_UNAVAILABLE)));
        assertThat(e.limitations()).containsExactly(Limitation.SESTACON_UNAVAILABLE);
    }

    @Test
    void failingStepWithoutLimitationIsInternalError() {
        assertThatThrownBy(() -> orchestrator.run(req(Duration.ofSeconds(5), failing("a", null))))
                .isInstanceOf(DylextToolException.class)
                .satisfies(ex -> assertThat(((DylextToolException) ex).errorCode())
                        .isEqualTo(ErrorCode.INTERNAL_ERROR));
    }

    @Test
    void duplicateStepNamesAreRejected() {
        assertThatThrownBy(() -> orchestrator.run(req(Duration.ofSeconds(5), ok("a", 1), ok("a", 2))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void zeroStepsIsCompleteWithEmptyPayload() {
        AnalysisEnvelope e = orchestrator.run(req(Duration.ofSeconds(5)));
        assertThat(e.status()).isEqualTo(AnalysisStatus.COMPLETE);
        assertThat((Map<?, ?>) e.payload()).isEmpty();
    }
}
