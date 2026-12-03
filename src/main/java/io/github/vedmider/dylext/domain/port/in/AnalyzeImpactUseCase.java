package io.github.vedmider.dylext.domain.port.in;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.Verbosity;

/** Blast-radius workflow for one symbol, persisted for drill-down (§15.B). */
public interface AnalyzeImpactUseCase {

    /** @param depth 1..3: callers of callers up to this distance (S5.36). */
    AnalysisEnvelope analyze(String symbolId, int limit, int tokenBudget, Verbosity verbosity, int depth);

    default AnalysisEnvelope analyze(String symbolId, int limit, int tokenBudget, Verbosity verbosity) {
        return analyze(symbolId, limit, tokenBudget, verbosity, 1);
    }

    default AnalysisEnvelope analyze(String symbolId, int limit, int tokenBudget) {
        return analyze(symbolId, limit, tokenBudget, Verbosity.FULL);
    }
}
