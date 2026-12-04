package io.github.vedmider.dylext.application;

import org.springframework.util.function.SingletonSupplier;
import io.github.vedmider.dylext.domain.port.in.LedgerUseCase;
import io.github.vedmider.dylext.domain.port.out.AnalysisMetricsStore;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Optional collaborators shared by the workflow tools, resolved on use: lazy lookup keeps the bean graph acyclic
 * without setter injection (UC-G29.9). Every accessor may return null except {@link #activity()}.
 */
@Component
public class WorkflowContext {

    private static final IndexActivity IDLE = new IndexActivity();

    private final Supplier<LedgerUseCase> ledger;
    private final Supplier<IndexActivity> activity;
    private final Supplier<SnapshotResolver> snapshotReads;
    private final Supplier<AnalysisMetricsStore> metrics;
    private final Supplier<SnapshotParityCheck> parity;
    private final Supplier<DigestStore> digests;
    private final long partialWaitMs;

    @Autowired
    public WorkflowContext(ObjectProvider<LedgerUseCase> ledger, ObjectProvider<IndexActivity> activity,
                           ObjectProvider<SnapshotResolver> snapshotReads, ObjectProvider<AnalysisMetricsStore> metrics,
                           ObjectProvider<SnapshotParityCheck> parity, ObjectProvider<DigestStore> digests,
                           @Value("${dylext.index.partial-wait-ms:3000}") long partialWaitMs) {
        this(SingletonSupplier.of(ledger::getIfAvailable), SingletonSupplier.of(activity::getIfAvailable),
                SingletonSupplier.of(snapshotReads::getIfAvailable), SingletonSupplier.of(metrics::getIfAvailable),
                SingletonSupplier.of(parity::getIfAvailable), SingletonSupplier.of(digests::getIfAvailable),
                partialWaitMs);
    }

    private WorkflowContext(Supplier<LedgerUseCase> ledger, Supplier<IndexActivity> activity,
                            Supplier<SnapshotResolver> snapshotReads, Supplier<AnalysisMetricsStore> metrics,
                            Supplier<SnapshotParityCheck> parity, Supplier<DigestStore> digests, long partialWaitMs) {
        this.ledger = ledger;
        this.activity = activity;
        this.snapshotReads = snapshotReads;
        this.metrics = metrics;
        this.parity = parity;
        this.digests = digests;
        this.partialWaitMs = partialWaitMs;
    }

    /** No optional collaborators: what a plain unit test gets. */
    public static WorkflowContext none() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    LedgerUseCase ledger() {
        return ledger.get();
    }

    IndexActivity activity() {
        IndexActivity a = activity.get();
        return a == null ? IDLE : a;
    }

    SnapshotResolver snapshotReads() {
        return snapshotReads.get();
    }

    AnalysisMetricsStore metrics() {
        return metrics.get();
    }

    SnapshotParityCheck parity() {
        return parity.get();
    }

    DigestStore digests() {
        return digests.get();
    }

    long partialWaitMs() {
        return partialWaitMs;
    }

    /** Fixed collaborators for tests and hand-wired setups. */
    public static final class Builder {
        private LedgerUseCase ledger;
        private IndexActivity activity;
        private SnapshotResolver snapshotReads;
        private AnalysisMetricsStore metrics;
        private SnapshotParityCheck parity;
        private DigestStore digests;
        private long partialWaitMs = 3000;

        public Builder ledger(LedgerUseCase v) {
            ledger = v;
            return this;
        }

        public Builder activity(IndexActivity v) {
            activity = v;
            return this;
        }

        public Builder snapshotReads(SnapshotResolver v) {
            snapshotReads = v;
            return this;
        }

        public Builder metrics(AnalysisMetricsStore v) {
            metrics = v;
            return this;
        }

        public Builder parity(SnapshotParityCheck v) {
            parity = v;
            return this;
        }

        public Builder digests(DigestStore v) {
            digests = v;
            return this;
        }

        public Builder partialWaitMs(long v) {
            partialWaitMs = v;
            return this;
        }

        public WorkflowContext build() {
            LedgerUseCase l = ledger;
            IndexActivity a = activity;
            SnapshotResolver s = snapshotReads;
            AnalysisMetricsStore m = metrics;
            SnapshotParityCheck p = parity;
            DigestStore d = digests;
            return new WorkflowContext(() -> l, () -> a, () -> s, () -> m, () -> p, () -> d, partialWaitMs);
        }
    }
}
