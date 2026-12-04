package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.WorkflowRequest;
import io.github.vedmider.dylext.domain.analysis.WorkflowStep;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** S5.37 UC-G37.1: workflow steps run on a bounded dedicated executor, never the common pool. */
class WorkflowConcurrencyFromSpecTest {

    @Test
    void fiftyConcurrentWorkflowsNeverRunMoreStepsAtOnceThanTheBound() throws Exception {
        AnalysisOrchestrator orchestrator = new AnalysisOrchestrator(4);
        AtomicInteger running = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        List<String> threads = new ArrayList<>();
        WorkflowStep step = new WorkflowStep("s", null, () -> {
            peak.accumulateAndGet(running.incrementAndGet(), Math::max);
            synchronized (threads) {
                threads.add(Thread.currentThread().getName());
            }
            Thread.sleep(20);
            running.decrementAndGet();
            return "ok";
        });
        ExecutorService callers = Executors.newFixedThreadPool(50);
        List<Future<AnalysisEnvelope>> calls = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            calls.add(callers.submit(() -> orchestrator.run(new WorkflowRequest("r", "rev",
                    "analyze_impact", 1000, Duration.ofSeconds(30), List.of(step)))));
        }
        for (Future<AnalysisEnvelope> c : calls) {
            assertThat(c.get().status()).isEqualTo(AnalysisStatus.COMPLETE);
        }
        callers.shutdown();
        orchestrator.close();

        assertThat(peak.get()).as("steps running at once").isLessThanOrEqualTo(4);
        assertThat(threads).as("step threads").noneMatch(n -> n.contains("ForkJoinPool.commonPool"));
    }

    @Test
    void productionCodeNeverSchedulesWorkOnTheCommonForkJoinPool() throws Exception {
        Pattern commonPool = Pattern.compile("parallelStream\\(|\\.parallel\\(\\)|ForkJoinPool\\.commonPool");
        Pattern async = Pattern.compile("(supply|run)Async\\(");
        List<String> offenders;
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            offenders = files.filter(p -> p.toString().endsWith(".java")).filter(p -> {
                try {
                    String src = Files.readString(p);
                    return commonPool.matcher(src).find()
                            || async.matcher(src).results().anyMatch(r -> !hasTopLevelComma(src, r.end()));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }).map(Path::toString).toList();
        }
        assertThat(offenders).isEmpty();
    }

    private static boolean hasTopLevelComma(String src, int afterOpenParen) {
        int depth = 0;
        for (int i = afterOpenParen; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '(' || c == '{' || c == '[') {
                depth++;
            } else if (c == ')' || c == '}' || c == ']') {
                if (depth == 0) {
                    return false;
                }
                depth--;
            } else if (c == ',' && depth == 0) {
                return true;
            }
        }
        return false;
    }

    @Test
    void aQueuedStepCountsAgainstItsWorkflowTimeoutAndDegradesToALimitation() throws Exception {
        AnalysisOrchestrator orchestrator = new AnalysisOrchestrator(1);
        WorkflowStep slow = new WorkflowStep("slow", null, () -> {
            Thread.sleep(500);
            return "ok";
        });
        ExecutorService callers = Executors.newSingleThreadExecutor();
        Future<AnalysisEnvelope> blocker = callers.submit(() -> orchestrator.run(new WorkflowRequest("r", "rev",
                "analyze_impact", 1000, Duration.ofSeconds(5), List.of(slow))));
        Thread.sleep(50);
        WorkflowStep queued = new WorkflowStep("queued", Limitation.EXTENDED_ANALYZER_TIMEOUT, () -> "ok");
        AnalysisEnvelope env = orchestrator.run(new WorkflowRequest("r", "rev", "analyze_impact",
                1000, Duration.ofMillis(100), List.of(queued)));
        assertThat(env.status()).isEqualTo(AnalysisStatus.FAILED);
        assertThat(blocker.get().status()).isEqualTo(AnalysisStatus.COMPLETE);
        callers.shutdown();
        orchestrator.close();
    }
}
