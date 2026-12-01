package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.GetEvidencePayload;
import io.github.vedmider.dylext.domain.analysis.OmittedEntry;
import io.github.vedmider.dylext.domain.port.in.GetEvidenceUseCase;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;

/** Loads persisted evidence by id under a token budget; partial/over-budget are reported, not errors (§22.D). */
@Service
public class GetEvidenceService implements GetEvidenceUseCase {

    private final AnalysisStore store;
    private final MetricsRecorder metricsRecorder = new MetricsRecorder();
    private io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase catalog;

    public GetEvidenceService(AnalysisStore store) {
        this.store = store;
    }


    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCatalog(io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase catalog) {
        this.catalog = catalog;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setMetrics(io.github.vedmider.dylext.domain.port.out.AnalysisMetricsStore store) {
        metricsRecorder.use(store);
    }

    @Override
    public AnalysisEnvelope getEvidence(String analysisId, List<String> evidenceIds, int maxTokens) {
        Instant now = Instant.now();
        AnalysisResult result = store.find(analysisId, now).orElseThrow(() -> new DylextToolException(
                ErrorCode.ANALYSIS_EXPIRED, "analysis_id is unknown or expired: " + analysisId));

        metricsRecorder.followup(analysisId);
        List<Evidence> found = store.findEvidence(analysisId, evidenceIds, now);
        Set<String> foundIds = new HashSet<>();
        found.forEach(e -> foundIds.add(e.evidenceId()));
        List<String> missing = evidenceIds.stream().filter(id -> !foundIds.contains(id)).toList();

        List<Evidence> included = new ArrayList<>();
        List<String> omittedIds = new ArrayList<>();
        int used = 0;
        for (Evidence e : found) {
            if (maxTokens <= 0 || used + e.tokenCost() <= maxTokens) {
                included.add(e);
                used += e.tokenCost();
            } else {
                omittedIds.add(e.evidenceId());
            }
        }

        List<OmittedEntry> omitted = omittedIds.isEmpty() ? List.of()
                : List.of(new OmittedEntry("budget", omittedIds.size(), omittedIds));
        AnalysisStatus status = missing.isEmpty() && omittedIds.isEmpty()
                ? AnalysisStatus.COMPLETE : AnalysisStatus.PARTIAL;

        String newer = supersededBy(result);
        return AnalysisEnvelope.builder()
                .analysisId(result.analysisId())
                .repoId(result.repoId())
                .repoRevision(result.repoRevision())
                .status(status)
                .payload(new GetEvidencePayload(included, missing, newer))
                .tokensUsed(used)
                .tokenBudget(Math.max(maxTokens, 0))
                .omitted(omitted)
                .limitations(newer == null ? List.of() : List.of(io.github.vedmider.dylext.domain.analysis.Limitation.REVISION_SUPERSEDED))
                .build();
    }

    /** The current commit when HEAD moved since the analysis; null when unchanged or not determinable. */
    private String supersededBy(AnalysisResult result) {
        if (catalog == null) {
            return null;
        }
        try {
            String head = catalog.epochFor(result.repoId()).commit();
            return head == null || io.github.vedmider.dylext.domain.model.EpochRef.UNINDEXED.equals(head)
                    || head.equals(result.repoRevision()) ? null : head;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
