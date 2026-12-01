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

    @Autowired
    public SnapshotParityCheck(SnapshotStore snapshots, DigestStore digests, MeterRegistry meters,
                               @Value("${dylext.snapshots.read:off}") String mode,
                               @Value("${dylext.snapshots.parity-sample:1.0}") double sample) {
        this(snapshots, digests, meters, mode, sample, Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "dylext-snapshot-parity");
            t.setDaemon(true);
            return t;
        }));
    }

    SnapshotParityCheck(SnapshotStore snapshots, DigestStore digests, MeterRegistry meters, String mode,
                        double sample, Executor executor) {
        if (!"off".equals(mode) && !"shadow".equals(mode)) {
            throw new IllegalArgumentException("dylext.snapshots.read must be off|shadow, was: " + mode);
        }
        if (sample < 0 || sample > 1) {
            throw new IllegalArgumentException("dylext.snapshots.parity-sample must be in [0,1], was: " + sample);
        }
        this.snapshots = snapshots;
        this.digests = digests;
        this.meters = meters;
        this.shadow = "shadow".equals(mode);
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
            Optional<Snapshot> ready = snapshots.latestReady(repo);
            Optional<Snapshot> latest = snapshots.latest(repo);
            boolean newerBuilding = latest.isPresent() && latest.get().status() == Snapshot.Status.BUILDING
                    && (ready.isEmpty() || latest.get().updatedAt().isAfter(ready.get().updatedAt()));
            if (ready.isEmpty() || !ready.get().baseRevision().equals(epochCommit) || newerBuilding) {
                return new ParityResult(analysisId, repo, symbolId, ready.map(Snapshot::snapshotId).orElse(null),
                        "lag", 0, 0, null, null);
            }
            String sid = ready.get().snapshotId();
            Set<String> global = new LinkedHashSet<>(digests.callersOf(symbolId));
            Set<String> snap = new LinkedHashSet<>(snapshots.callersOf(sid, symbolId));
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
