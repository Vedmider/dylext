package io.github.vedmider.dylext.domain.port.in;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import java.util.List;

/** Stateless progressive drill-down over a persisted analysis's evidence (§16.B, §22.D). */
public interface GetEvidenceUseCase {

    /** @param maxTokens budget cap; {@code <= 0} means unbounded. */
    AnalysisEnvelope getEvidence(String analysisId, List<String> evidenceIds, int maxTokens);
}
