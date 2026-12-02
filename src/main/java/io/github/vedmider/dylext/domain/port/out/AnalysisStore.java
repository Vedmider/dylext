package io.github.vedmider.dylext.domain.port.out;

import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Persists immutable {@link AnalysisResult}s + self-contained {@link Evidence} under TTL/ring retention (§13). */
public interface AnalysisStore {

    void save(AnalysisResult result);

    /** Writes drilled-down content into deferred rows so later drill-downs are stable (specs/S1.18). */
    default void materialize(String analysisId, List<Evidence> rows) {
    }

    /** The result with all its evidence, or empty when unknown or expired ({@code now >= expiresAt}). */
    Optional<AnalysisResult> find(String analysisId, Instant now);

    /** Requested evidence in request order, skipping unknown ids; empty when the analysis is unknown/expired. */
    List<Evidence> findEvidence(String analysisId, List<String> evidenceIds, Instant now);

    /** Delete analyses with {@code expiresAt <= now} (cascades evidence); returns the count deleted. */
    int sweepExpired(Instant now);

    /** Keep the newest {@code maxAnalyses} by creation order, delete the rest; returns the count deleted. */
    int enforceRing(int maxAnalyses);
}
