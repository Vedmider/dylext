package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class MdcPropagationTest {

    @AfterEach
    void clear() {
        MDC.clear();
    }

    @Test
    void aWrappedTaskSeesTheSubmittersTraceAndLeavesTheWorkerClean() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        AtomicReference<String> seen = new AtomicReference<>();
        MDC.put("traceId", "t-1");

        pool.submit(Mdc.wrap(() -> seen.set(MDC.get("traceId")))).get(5, TimeUnit.SECONDS);
        MDC.clear();
        String after = pool.submit(() -> MDC.get("traceId")).get(5, TimeUnit.SECONDS);

        assertThat(seen.get()).isEqualTo("t-1");
        assertThat(after).isNull();
        pool.shutdown();
    }

    @Test
    void aWrappedCallableReturnsItsValueWithTheTrace() throws Exception {
        MDC.put("traceId", "t-2");
        java.util.concurrent.Callable<String> task = Mdc.wrap(() -> MDC.get("traceId"));
        String v = CompletableFuture.supplyAsync(() -> {
            try {
                return task.call();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).get(5, TimeUnit.SECONDS);
        assertThat(v).isEqualTo("t-2");
    }

    @Test
    void theSnapshotRecorderRunsItsBackgroundCaptureUnderTheCallersTrace() throws Exception {
        var store = org.mockito.Mockito.mock(io.github.vedmider.dylext.domain.port.out.SnapshotStore.class);
        AtomicReference<String> seen = new AtomicReference<>();
        org.mockito.Mockito.doAnswer(i -> {
            seen.set(MDC.get("traceId"));
            return null;
        }).when(store).markReady("s1");
        SnapshotRecorder recorder = new SnapshotRecorder(store, 20, true);
        MDC.put("traceId", "t-3");

        recorder.ready(java.util.Optional.of("s1"));

        org.mockito.Mockito.verify(store, org.mockito.Mockito.timeout(3000)).markReady("s1");
        assertThat(seen.get()).isEqualTo("t-3");
        recorder.shutdown();
    }

    @Test
    void theOrchestratorRunsStepsUnderTheCallersTrace() {
        AnalysisOrchestrator orchestrator = new AnalysisOrchestrator();
        MDC.put("traceId", "t-4");
        AtomicReference<String> seen = new AtomicReference<>();

        orchestrator.run(new io.github.vedmider.dylext.domain.analysis.WorkflowRequest("r", "abc", "wf", 0,
                java.time.Duration.ofSeconds(5), java.util.List.of(new io.github.vedmider.dylext.domain.analysis.WorkflowStep(
                        "s", io.github.vedmider.dylext.domain.analysis.Limitation.INDEX_PARTIAL, () -> {
                    seen.set(MDC.get("traceId"));
                    return 1;
                }))));

        assertThat(seen.get()).isEqualTo("t-4");
        orchestrator.close();
    }
}
