package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Freshness;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.PrepareContextPayload;
import io.github.vedmider.dylext.domain.analysis.SymbolUri;
import io.github.vedmider.dylext.domain.analysis.WorkflowRequest;
import io.github.vedmider.dylext.domain.analysis.WorkflowStep;
import io.github.vedmider.dylext.domain.model.Digest;
import io.github.vedmider.dylext.domain.model.EpochRef;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.PrepareContextUseCase;
import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase.SymbolDigest;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import io.github.vedmider.dylext.domain.port.out.Tokenizer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Raw (pre-ranking) preflight workflow: targets + callers/tests evidence, persisted for drill-down (S1.6). */
@Service
public class PrepareImplementationContextService implements PrepareContextUseCase {

    static final String WORKFLOW = "prepare_implementation_context";
    private static final int DEFAULT_TOP_K = 5;
    private static final int MAX_TOP_K = 20;
    private static final int PER_TARGET_LIMIT = 10;

    private final RetrieveUseCase retrieve;
    private final ImpactUseCase impact;
    private final RepoCatalogUseCase catalog;
    private final AnalysisStore store;
    private final Tokenizer tokenizer;
    private final AnalysisOrchestrator orchestrator;
    private final Duration timeout;
    private final Duration ttl;
    private final int ringSize;

    public PrepareImplementationContextService(RetrieveUseCase retrieve, ImpactUseCase impact,
            RepoCatalogUseCase catalog, AnalysisStore store, Tokenizer tokenizer,
            AnalysisOrchestrator orchestrator,
            @Value("${dylext.analysis.timeout:PT10S}") Duration timeout,
            @Value("${dylext.analysis.ttl:PT24H}") Duration ttl,
            @Value("${dylext.analysis.ring-size:1000}") int ringSize) {
        this.retrieve = retrieve;
        this.impact = impact;
        this.catalog = catalog;
        this.store = store;
        this.tokenizer = tokenizer;
        this.orchestrator = orchestrator;
        this.timeout = timeout;
        this.ttl = ttl;
        this.ringSize = ringSize;
    }

    @Override
    public AnalysisEnvelope prepare(String repo, String query, int topK, int tokenBudget) {
        if (repo == null || repo.isBlank()) {
            throw new IllegalArgumentException("missing required argument: repo");
        }
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("missing required argument: query");
        }
        EpochRef epoch = catalog.epochFor(repo);
        if (epoch == null || EpochRef.UNINDEXED.equals(epoch.commit())) {
            throw new DylextToolException(ErrorCode.INVALID_SCOPE, "repo is not indexed: " + repo);
        }
        int k = topK <= 0 ? DEFAULT_TOP_K : Math.min(topK, MAX_TOP_K);
        List<SymbolDigest> targets = retrieve.searchSymbols(repo, query, k);

        List<WorkflowStep> steps = new ArrayList<>();
        for (SymbolDigest t : targets) {
            steps.add(new WorkflowStep("impact:" + t.id(), Limitation.INDEX_PARTIAL,
                    () -> impactEvidence(t.id(), epoch.commit())));
        }
        AnalysisEnvelope ran = orchestrator.run(new WorkflowRequest(
                repo, epoch.commit(), WORKFLOW, Math.max(tokenBudget, 0), timeout, steps));

        List<Evidence> evidence = numbered(ran.payload());
        int used = evidence.stream().mapToInt(Evidence::tokenCost).sum()
                + targets.stream().mapToInt(t -> tokenizer.count(t.signature())).sum();

        store.save(new AnalysisResult(ran.analysisId(), repo, epoch.commit(), WORKFLOW,
                Math.max(tokenBudget, 0), used, List.of(), ran.limitations(),
                Instant.now().plus(ttl), evidence));
        store.enforceRing(ringSize);

        return AnalysisEnvelope.builder()
                .analysisId(ran.analysisId())
                .repoId(repo)
                .repoRevision(epoch.commit())
                .status(ran.status())
                .payload(new PrepareContextPayload(targets, evidence))
                .tokensUsed(used)
                .tokenBudget(Math.max(tokenBudget, 0))
                .limitations(ran.limitations())
                .build();
    }

    private List<Evidence> impactEvidence(String targetId, String revision) {
        ImpactUseCase.Impact im = impact.impactOf(targetId, PER_TARGET_LIMIT);
        List<Evidence> out = new ArrayList<>();
        for (String id : cap(im.callers())) {
            out.add(draft(id, EvidenceCategory.CALLER, revision));
        }
        for (String id : cap(im.tests())) {
            out.add(draft(id, EvidenceCategory.TEST_REF, revision));
        }
        return out;
    }

    private static List<String> cap(List<String> ids) {
        return ids.size() <= PER_TARGET_LIMIT ? ids : ids.subList(0, PER_TARGET_LIMIT);
    }

    private Evidence draft(String symbolId, EvidenceCategory category, String revision) {
        Digest d = retrieve.getDigest(symbolId);
        String content = d.skeleton().text();
        return new Evidence("pending", category, SymbolUri.fromId(symbolId), d.symbol().filePath(),
                d.symbol().startLine(), d.symbol().endLine(), revision, "dylext_ast",
                Freshness.VERIFIED, content, tokenizer.count(content), true);
    }

    @SuppressWarnings("unchecked")
    private static List<Evidence> numbered(Object payload) {
        Map<String, Object> byStep = (Map<String, Object>) payload;
        Map<String, Evidence> bySubject = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (Object stepResult : byStep.values()) {
            for (Evidence e : (List<Evidence>) stepResult) {
                if (seen.add(e.subjectUri() + "|" + e.category())) {
                    bySubject.put(e.subjectUri() + "|" + e.category(), e);
                }
            }
        }
        List<Evidence> out = new ArrayList<>();
        int n = 1;
        for (Evidence e : bySubject.values()) {
            out.add(new Evidence("e" + n++, e.category(), e.subjectUri(), e.repoPath(), e.startLine(),
                    e.endLine(), e.revision(), e.sourceProvider(), e.freshness(), e.content(),
                    e.tokenCost(), e.includedInInitialResponse()));
        }
        return out;
    }
}
