package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.AnalyzeImpactPayload;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.ImpactCertainty;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.OmittedEntry;
import io.github.vedmider.dylext.domain.analysis.SymbolUri;
import io.github.vedmider.dylext.domain.analysis.WorkflowRequest;
import io.github.vedmider.dylext.domain.analysis.WorkflowStep;
import io.github.vedmider.dylext.domain.model.Digest;
import io.github.vedmider.dylext.domain.model.EpochRef;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase.Impact;
import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import io.github.vedmider.dylext.domain.port.out.Tokenizer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Raw-order blast-radius workflow: certainty-labelled, persisted evidence with drillable omissions (S1.7). */
@Service
public class AnalyzeImpactService implements AnalyzeImpactUseCase {

    static final String WORKFLOW = "analyze_impact";
    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 100;
    private static final int PERSIST_CAP = 100;

    private final RetrieveUseCase retrieve;
    private final ImpactUseCase impact;
    private final RepoCatalogUseCase catalog;
    private final AnalysisPersister persister;
    private final Tokenizer tokenizer;
    private final AnalysisOrchestrator orchestrator;
    private final EvidenceAssembler assembler;
    private final Duration timeout;
    private final Duration ttl;
    private final int ringSize;

    public AnalyzeImpactService(RetrieveUseCase retrieve, ImpactUseCase impact, RepoCatalogUseCase catalog,
            AnalysisStore store, Tokenizer tokenizer, AnalysisOrchestrator orchestrator,
            @Value("${dylext.analysis.timeout:PT10S}") Duration timeout,
            @Value("${dylext.analysis.ttl:PT24H}") Duration ttl,
            @Value("${dylext.analysis.ring-size:1000}") int ringSize) {
        this.retrieve = retrieve;
        this.impact = impact;
        this.catalog = catalog;
        this.persister = new AnalysisPersister(store, ringSize);
        this.tokenizer = tokenizer;
        this.orchestrator = orchestrator;
        this.assembler = new EvidenceAssembler(retrieve, tokenizer);
        this.timeout = timeout;
        this.ttl = ttl;
        this.ringSize = ringSize;
    }

    @Override
    public AnalysisEnvelope analyze(String symbolId, int limit, int tokenBudget) {
        if (symbolId == null || symbolId.isBlank()) {
            throw new IllegalArgumentException("missing required argument: symbolId");
        }
        String repo = repoOf(symbolId);
        EpochRef epoch = repo == null ? null : catalog.epochFor(repo);
        if (epoch == null || EpochRef.UNINDEXED.equals(epoch.commit())) {
            throw new DylextToolException(ErrorCode.INVALID_SCOPE, "repo is not indexed: " + repo);
        }
        Digest target = digestOrInvalidScope(symbolId);
        int initial = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);

        Impact im = impact.impactOf(symbolId, 0);
        List<String> callers = im.callers();
        List<String> tests = im.tests();
        List<WorkflowStep> steps = List.of(
                batch("callers", callers, EvidenceCategory.CALLER, epoch.commit()),
                batch("tests", tests, EvidenceCategory.TEST_REF, epoch.commit()));
        AnalysisEnvelope ran = orchestrator.run(new WorkflowRequest(
                repo, epoch.commit(), WORKFLOW, Math.max(tokenBudget, 0), timeout, steps));

        @SuppressWarnings("unchecked")
        Map<String, Object> byStep = (Map<String, Object>) ran.payload();
        List<Evidence> evidence = new ArrayList<>();
        List<OmittedEntry> omitted = new ArrayList<>();
        int n = 1;
        for (EvidenceCategory cat : List.of(EvidenceCategory.CALLER, EvidenceCategory.TEST_REF)) {
            @SuppressWarnings("unchecked")
            List<Evidence> drafts = ranked((List<Evidence>) byStep.getOrDefault(
                    cat == EvidenceCategory.CALLER ? "callers" : "tests", List.of()), im);
            List<String> droppedIds = new ArrayList<>();
            int idx = 0;
            for (Evidence d : drafts) {
                boolean included = idx++ < initial;
                String id = "e" + n++;
                evidence.add(EvidenceAssembler.withId(d, id, included));
                if (!included) {
                    droppedIds.add(id);
                }
            }
            if (!droppedIds.isEmpty()) {
                omitted.add(new OmittedEntry(cat.wire(), droppedIds.size(), droppedIds));
            }
            int total = cat == EvidenceCategory.CALLER ? callers.size() : tests.size();
            if (byStep.containsKey(cat == EvidenceCategory.CALLER ? "callers" : "tests")
                    && total > PERSIST_CAP) {
                omitted.add(new OmittedEntry(cat.wire() + "_unpersisted", total - PERSIST_CAP, List.of()));
            }
        }

        List<Evidence> included = evidence.stream().filter(Evidence::includedInInitialResponse).toList();
        ImpactCertainty certainty = im.ambiguousOverload()
                ? ImpactCertainty.POTENTIAL_IMPACT : ImpactCertainty.CONFIRMED;
        Map<String, ImpactCertainty> labels = new LinkedHashMap<>();
        included.forEach(e -> labels.put(e.evidenceId(), certainty));
        int used = included.stream().mapToInt(Evidence::tokenCost).sum()
                + tokenizer.count(target.symbol().signature());

        Set<Limitation> limitations = new LinkedHashSet<>(ran.limitations());
        if (im.ambiguousOverload()) {
            limitations.add(Limitation.UNRESOLVED_DYNAMIC_EDGES);
        }
        boolean degraded = !omitted.isEmpty() || im.ambiguousOverload() || im.capabilityNote() != null
                || ran.status() != AnalysisStatus.COMPLETE;
        AnalysisStatus status = ran.status() == AnalysisStatus.FAILED ? AnalysisStatus.FAILED
                : degraded ? AnalysisStatus.PARTIAL : AnalysisStatus.COMPLETE;

        persister.persist(new AnalysisResult(ran.analysisId(), repo, epoch.commit(), WORKFLOW,
                Math.max(tokenBudget, 0), used, omitted, List.copyOf(limitations),
                Instant.now().plus(ttl), evidence));

        return AnalysisEnvelope.builder()
                .analysisId(ran.analysisId())
                .repoId(repo)
                .repoRevision(epoch.commit())
                .status(status)
                .payload(new AnalyzeImpactPayload(SymbolUri.fromId(symbolId), included, labels,
                        im.ambiguousOverload(), im.capabilityNote()))
                .tokensUsed(used)
                .tokenBudget(Math.max(tokenBudget, 0))
                .omitted(omitted)
                .limitations(List.copyOf(limitations))
                .build();
    }

    private static List<Evidence> ranked(List<Evidence> drafts, Impact im) {
        Map<String, Double> weight = new java.util.HashMap<>();
        if (im.signalRanking() != null) {
            im.signalRanking().forEach(r -> weight.put(SymbolUri.fromId(r.id()), r.weight()));
        }
        ImpactCertainty certainty = im.ambiguousOverload()
                ? ImpactCertainty.POTENTIAL_IMPACT : ImpactCertainty.CONFIRMED;
        List<io.github.vedmider.dylext.domain.analysis.RankItem> items = drafts.stream()
                .map(d -> new io.github.vedmider.dylext.domain.analysis.RankItem(
                        d.subjectUri(), 1, certainty, weight.getOrDefault(d.subjectUri(), 0.0), d.tokenCost()))
                .toList();
        Map<String, Evidence> byUri = new LinkedHashMap<>();
        drafts.forEach(d -> byUri.putIfAbsent(d.subjectUri(), d));
        return EvidenceRanker.rank(items).stream().map(i -> byUri.get(i.id())).toList();
    }

    private WorkflowStep batch(String name, List<String> ids, EvidenceCategory category, String revision) {
        return new WorkflowStep(name, Limitation.INDEX_PARTIAL, () -> {
            List<Evidence> out = new ArrayList<>();
            for (String id : ids.size() <= PERSIST_CAP ? ids : ids.subList(0, PERSIST_CAP)) {
                out.add(assembler.draft(id, category, revision));
            }
            return out;
        });
    }

    private Digest digestOrInvalidScope(String symbolId) {
        try {
            return retrieve.getDigest(symbolId);
        } catch (NoSuchElementException e) {
            throw new DylextToolException(ErrorCode.INVALID_SCOPE, "symbol not found: " + symbolId);
        }
    }

    private static String repoOf(String symbolId) {
        int i = symbolId.indexOf(':');
        return i > 0 ? symbolId.substring(0, i) : null;
    }
}
