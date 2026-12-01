package io.github.vedmider.dylext.domain.port.in;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;

/** Preflight workflow: resolve target symbols and their blast radius into one persisted evidence set (§15.A). */
public interface PrepareContextUseCase {

    AnalysisEnvelope prepare(String repo, String query, int topK, int tokenBudget);
}
