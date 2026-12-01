package io.github.vedmider.dylext.domain.port.in;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.Verbosity;

/** Explains one symbol: facts plus callers, covering tests and callees as persisted evidence (§15). */
public interface ExplainSymbolUseCase {

    AnalysisEnvelope explain(String symbolId, int limit, int tokenBudget, Verbosity verbosity);
}
