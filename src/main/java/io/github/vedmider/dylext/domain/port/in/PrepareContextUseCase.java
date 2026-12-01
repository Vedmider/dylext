package io.github.vedmider.dylext.domain.port.in;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.Verbosity;

/** Preflight workflow: resolve target symbols and their blast radius into one persisted evidence set (§15.A). */
public interface PrepareContextUseCase {

    AnalysisEnvelope prepare(String repo, String query, int topK, int tokenBudget, Verbosity verbosity);

    default AnalysisEnvelope prepare(String repo, String query, int topK, int tokenBudget) {
        return prepare(repo, query, topK, tokenBudget, Verbosity.FULL);
    }
}
