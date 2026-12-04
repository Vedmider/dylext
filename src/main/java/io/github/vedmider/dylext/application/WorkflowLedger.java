package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.port.in.LedgerUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import java.util.List;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** One ledger row per workflow call: the response's tokens vs reading the shown rows' files whole. */
final class WorkflowLedger {

    private static final Logger LOG = LoggerFactory.getLogger(WorkflowLedger.class);

    private final Supplier<LedgerUseCase> ledgers;
    private final RetrieveUseCase retrieve;

    WorkflowLedger(Supplier<LedgerUseCase> ledgers, RetrieveUseCase retrieve) {
        this.ledgers = ledgers;
        this.retrieve = retrieve;
    }

    void record(String tool, String repo, int servedTokens, List<Evidence> shown) {
        LedgerUseCase ledger = ledgers.get();
        if (ledger == null) {
            return;
        }
        try {
            int baseline = retrieve.wholeFileTokens(repo, shown.stream().map(Evidence::repoPath).distinct().toList());
            ledger.recordTokens(null, tool, servedTokens, baseline);
        } catch (RuntimeException e) {
            LOG.debug("workflow ledger skipped: {}", e.toString());
        }
    }
}
