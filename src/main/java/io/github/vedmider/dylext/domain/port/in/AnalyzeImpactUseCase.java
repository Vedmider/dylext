package io.github.vedmider.dylext.domain.port.in;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;

/** Blast-radius workflow for one symbol, persisted for drill-down (§15.B). */
public interface AnalyzeImpactUseCase {

    AnalysisEnvelope analyze(String symbolId, int limit, int tokenBudget);
}
