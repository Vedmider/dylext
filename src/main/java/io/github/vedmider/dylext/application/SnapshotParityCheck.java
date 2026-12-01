package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.model.ParityResult;
import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Shadow dual-read: compares global vs snapshot callers off the request thread (specs/S2.6). */
@Component
public class SnapshotParityCheck {

    private static final Logger LOG = LoggerFactory.getLogger(SnapshotParityCheck.class);
    private static final int SAMPLE_IDS = 5;

    private final SnapshotStore snapshots;
    private final DigestStore digests;
    private final MeterRegistry meters;
    private final boolean shadow;
    private final double sample;
    private final Executor executor;
    private final SnapshotResolver resolver;
    private final java.util.function.BiFunction<String, io.github.vedmider.dylext.domain.port.out.GraphReader,
            Set<String>> blastRadius;

    @Autowired
    public SnapshotParityCheck(SnapshotStore snapshots, DigestStore digests, MeterRegistry meters,
                               ImpactService impact,
                               @Value("${dylext.snapshots.read:off}") String mode,
                               @Value("${dylext.snapshots.parity-sample:1.0}") double sample) {
        this(snapshots, digests, meters, mode, sample, Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "dylext-snapshot-parity");
            t.setDaemon(true);
            return t;
        }), impact::blastRadius);
    }

    SnapshotParityCheck(SnapshotStore snapshots, DigestStore digests, MeterRegistry meters, String mode,
                        double sample, Executor executor) {
        this(snapshots, digests, meters, mode, sample, executor, (id, graph) -> new LinkedHashSet<>(graph.callersOf(id)));
    }

    SnapshotParityCheck(SnapshotStore snapshots, DigestStore digests, MeterRegistry meters, String mode,
                        double sample, Executor executor,
                        java.util.function.BiFunction<String, io.github.vedmider.dylext.domain.port.out.GraphReader,
                                Set<String>> blastRadius) {
        this.blastRadius = blastRadius;
        SnapshotResolver.Mode parsed = SnapshotResolver.parse(mode);
        if (sample < 0 || sample > 1) {
            throw new IllegalArgumentException("dylext.snapshots.parity-sample must be in [0,1], was: " + sample);
        }
        this.snapshots = snapshots;
        this.digests = digests;
        this.meters = meters;
        this.shadow = parsed != SnapshotResolver.Mode.OFF;
        this.resolver = new SnapshotResolver(snapshots, digests, mode);
        this.sample = sample;
        this.executor = executor;
    }

    public void afterAnalyze(String analysisId, String repo, String epochCommit, String symbolId) {
        if (!shadow || sample == 0 || ThreadLocalRandom.current().nextDouble() >= sample) {
            return;
        }
        executor.execute(Mdc.wrap(() -> record(compare(analysisId, repo, epochCommit, symbolId))));
    }

    private ParityResult compare(String analysisId, String repo, String epochCommit, String symbolId) {
        try {
            Optional<Snapshot> ready = resolver.comparable(repo, epochCommit);
            if (ready.isEmpty()) {
                return new ParityResult(analysisId, repo, symbolId, snapshots.latestReady(repo)
                        .map(Snapshot::snapshotId).orElse(null), "lag", 0, 0, null, null);
            }
            String sid = ready.get().snapshotId();
            Set<String> global = blastRadius.apply(symbolId, GraphReaders.global(digests));
            Set<String> snap = blastRadius.apply(symbolId, GraphReaders.snapshot(snapshots, sid));
            List<String> missing = diff(global, snap);
            List<String> extra = diff(snap, global);
            String outcome = missing.isEmpty() && extra.isEmpty() ? "match" : "mismatch";
            if ("mismatch".equals(outcome)) {
                LOG.warn("snapshot parity mismatch repo={} symbol={} snapshot={} global={} snapshotCount={} "
                        + "missing={} extra={}", repo, symbolId, sid, global.size(), snap.size(), missing, extra);
            }
            return new ParityResult(analysisId, repo, symbolId, sid, outcome, global.size(), snap.size(), missing,
                    extra);
        } catch (RuntimeException e) {
            LOG.warn("snapshot parity check failed repo={} symbol={}: {}", repo, symbolId, e.toString());
            return new ParityResult(analysisId, repo, symbolId, null, "error", 0, 0, null, null);
        }
    }

    private static List<String> diff(Set<String> a, Set<String> b) {
        List<String> out = new ArrayList<>();
        for (String x : a) {
            if (!b.contains(x) && out.size() < SAMPLE_IDS) {
                out.add(x);
            }
        }
        return out;
    }

    private void record(ParityResult r) {
        meters.counter("dylext.snapshot.parity", "outcome", r.outcome()).increment();
        try {
            snapshots.recordParity(r);
        } catch (RuntimeException e) {
            LOG.warn("snapshot parity record failed: {}", e.toString());
        }
    }
}
