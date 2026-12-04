package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.WorkflowRequest;
import io.github.vedmider.dylext.domain.analysis.WorkflowStep;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Runs a workflow's steps concurrently and degrades failures into limitations (§15, §17, INV-02/03). */
@Component
public class AnalysisOrchestrator {

    static final int DEFAULT_MAX_CONCURRENT_STEPS = 8;

    private final ExecutorService pool;

    public AnalysisOrchestrator() {
        this(DEFAULT_MAX_CONCURRENT_STEPS);
    }

    // default stays below Hikari's 10 connections so sync/index never wait behind workflow steps (UC-G37.1)
    @Autowired
    public AnalysisOrchestrator(@Value("${dylext.workflow.max-concurrent-steps:8}") int maxConcurrentSteps) {
        AtomicInteger n = new AtomicInteger();
        this.pool = Executors.newFixedThreadPool(Math.max(1, maxConcurrentSteps), r -> {
            Thread t = new Thread(r, "dylext-workflow-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    public AnalysisEnvelope run(WorkflowRequest req) {
        Set<String> names = new HashSet<>();
        for (WorkflowStep s : req.steps()) {
            if (!names.add(s.name())) {
                throw new IllegalArgumentException("duplicate step name: " + s.name());
            }
        }
        List<Future<Object>> futures = new ArrayList<>();
        for (WorkflowStep s : req.steps()) {
            futures.add(pool.submit(Mdc.wrap(s.task())));
        }
        long deadline = System.nanoTime() + req.timeout().toNanos();
        Map<String, Object> payload = new LinkedHashMap<>();
        List<Limitation> limitations = new ArrayList<>();
        int failures = 0;
        for (int i = 0; i < futures.size(); i++) {
            WorkflowStep step = req.steps().get(i);
            Future<Object> f = futures.get(i);
            try {
                long remaining = Math.max(deadline - System.nanoTime(), 0);
                payload.put(step.name(), f.get(remaining, TimeUnit.NANOSECONDS));
            } catch (Exception e) {
                f.cancel(true);
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                if (step.onFailure() == null) {
                    throw new DylextToolException(ErrorCode.INTERNAL_ERROR,
                            "step '" + step.name() + "' failed: " + e.getClass().getSimpleName());
                }
                limitations.add(step.onFailure());
                failures++;
            }
        }
        AnalysisStatus status = failures == 0 ? AnalysisStatus.COMPLETE
                : failures == futures.size() ? AnalysisStatus.FAILED : AnalysisStatus.PARTIAL;
        return AnalysisEnvelope.builder()
                .repoId(req.repoId())
                .repoRevision(req.repoRevision())
                .status(status)
                .payload(payload)
                .tokenBudget(req.tokenBudget())
                .limitations(limitations)
                .build();
    }

    @PreDestroy
    public void close() {
        pool.shutdownNow();
    }
}
