package io.github.vedmider.dylext.application;

import org.springframework.util.function.SingletonSupplier;
import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.out.AnalysisMetricsStore;
import io.github.vedmider.dylext.domain.port.out.Tokenizer;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.Freshness;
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
    private final MetricsRecorder metricsRecorder;
    private final Supplier<RepoCatalogUseCase> catalogs;
    private final EvidenceAssembler assembler;

    public GetEvidenceService(AnalysisStore store) {
        this(store, () -> null, null, null, () -> null);
    }

    @Autowired
    public GetEvidenceService(AnalysisStore store, ObjectProvider<RepoCatalogUseCase> catalog, RetrieveUseCase retrieve,
                              Tokenizer tokenizer, WorkflowContext context) {
        this(store, SingletonSupplier.of(catalog::getIfAvailable), retrieve, tokenizer, context::metrics);
    }

    /** {@code retrieve} null = deferred rows are not materialized. */
    GetEvidenceService(AnalysisStore store, Supplier<RepoCatalogUseCase> catalogs, RetrieveUseCase retrieve,
                       Tokenizer tokenizer, Supplier<AnalysisMetricsStore> metrics) {
        this.store = store;
        this.catalogs = catalogs;
        this.assembler = retrieve == null ? null : new EvidenceAssembler(retrieve, tokenizer);
        this.metricsRecorder = new MetricsRecorder(metrics);
    }

    @Override
    public AnalysisEnvelope getEvidence(String analysisId, List<String> requestedIds, int maxTokens) {
        List<String> evidenceIds = expandRanges(requestedIds);
        Instant now = Instant.now();
        AnalysisResult result = store.find(analysisId, now).orElseThrow(() -> new DylextToolException(
                ErrorCode.ANALYSIS_EXPIRED, "analysis_id is unknown or expired: " + analysisId));

        metricsRecorder.followup(analysisId);
        String newer = supersededBy(result);
        List<Evidence> found = materialize(analysisId, store.findEvidence(analysisId, evidenceIds, now),
                newer == null ? Freshness.VERIFIED : Freshness.POTENTIALLY_STALE);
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

    private static final int MAX_RANGE = 100;

    /** S5.36: {@code "eA..eB"} stands for eA, eA+1, ..., eB (at most {@value #MAX_RANGE} ids). */
    static List<String> expandRanges(List<String> ids) {
        List<String> out = new ArrayList<>();
        for (String id : ids) {
            int dots = id.indexOf("..");
            if (dots < 0) {
                out.add(id);
                continue;
            }
            int from = parseOrdinal(id, id.substring(0, dots));
            int to = parseOrdinal(id, id.substring(dots + 2));
            if (to < from || to - from + 1 > MAX_RANGE) {
                throw new IllegalArgumentException("evidence id range " + id + " must be ascending and hold at most "
                        + MAX_RANGE + " ids");
            }
            for (int n = from; n <= to; n++) {
                out.add("e" + n);
            }
        }
        return out;
    }

    private static int parseOrdinal(String range, String id) {
        try {
            if (id.startsWith("e")) {
                return Integer.parseInt(id.substring(1));
            }
        } catch (NumberFormatException ignored) {
            // falls through to the error below
        }
        throw new IllegalArgumentException("evidence id range must look like e21..e40: " + range);
    }

    /** Deferred rows get their content now (one read, written back); rows whose symbol is gone are dropped. */
    private List<Evidence> materialize(String analysisId, List<Evidence> found, Freshness freshness) {
        if (assembler == null || found.stream().noneMatch(Evidence::isDeferred)) {
            return found.stream().filter(e -> !e.isDeferred()).toList();
        }
        List<Evidence> out;
        try {
            out = assembler.materialize(found, freshness);
        } catch (java.util.NoSuchElementException gone) {
            out = new ArrayList<>();
            for (Evidence e : found) {
                try {
                    out.add(assembler.materialize(List.of(e), freshness).get(0));
                } catch (java.util.NoSuchElementException missing) {
                    // the symbol left the index: reported in `missing`
                }
            }
        }
        Set<String> deferred = new HashSet<>();
        found.stream().filter(Evidence::isDeferred).forEach(e -> deferred.add(e.evidenceId()));
        List<Evidence> filled = out.stream().filter(e -> deferred.contains(e.evidenceId())).toList();
        if (!filled.isEmpty()) {
            store.materialize(analysisId, filled);
        }
        return out;
    }

    /** The current commit when HEAD moved since the analysis; null when unchanged or not determinable. */
    private String supersededBy(AnalysisResult result) {
        RepoCatalogUseCase catalog = catalogs.get();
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
