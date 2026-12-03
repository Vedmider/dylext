package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.AnalysisMetric;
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
import io.github.vedmider.dylext.domain.analysis.Verbosity;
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
    private final MetricsRecorder metricsRecorder = new MetricsRecorder();
    private final WorkflowLedger workflowLedger = new WorkflowLedger();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setLedger(io.github.vedmider.dylext.domain.port.in.LedgerUseCase ledger) {
        workflowLedger.use(ledger, retrieve);
    }
    private IndexActivity activity = new IndexActivity();
    private final Tokenizer tokenizer;
    private final AnalysisOrchestrator orchestrator;
    private final EvidenceAssembler assembler;
    private final Duration timeout;
    private final Duration ttl;
    private final int ringSize;
    private final double overheadCeiling;

    public AnalyzeImpactService(RetrieveUseCase retrieve, ImpactUseCase impact, RepoCatalogUseCase catalog,
            AnalysisStore store, Tokenizer tokenizer, AnalysisOrchestrator orchestrator,
            Duration timeout, Duration ttl, int ringSize) {
        this(retrieve, impact, catalog, store, tokenizer, orchestrator, timeout, ttl, ringSize, 1.0);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AnalyzeImpactService(RetrieveUseCase retrieve, ImpactUseCase impact, RepoCatalogUseCase catalog,
            AnalysisStore store, Tokenizer tokenizer, AnalysisOrchestrator orchestrator,
            @Value("${dylext.analysis.timeout:PT10S}") Duration timeout,
            @Value("${dylext.analysis.ttl:PT24H}") Duration ttl,
            @Value("${dylext.analysis.ring-size:1000}") int ringSize,
            @Value("${dylext.analysis.envelope-overhead-ceiling:0.20}") double overheadCeiling) {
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
        this.overheadCeiling = overheadCeiling;
    }

    private long partialWaitMs = 3000;
    private io.github.vedmider.dylext.domain.port.out.DigestStore bindStore;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setBindStore(io.github.vedmider.dylext.domain.port.out.DigestStore store) {
        this.bindStore = store;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPartialWaitMs(@org.springframework.beans.factory.annotation.Value("${dylext.index.partial-wait-ms:3000}")
                          long partialWaitMs) {
        this.partialWaitMs = partialWaitMs;
    }

    private boolean hasDigest(String symbolId) {
        try {
            return retrieve.evidenceDigests(List.of(symbolId)).get(symbolId) != null;   // internal lookup: not a served digest
        } catch (RuntimeException e) {
            return false;
        }
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setActivity(IndexActivity activity) {
        this.activity = activity;
    }

    private SnapshotParityCheck parity;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setParity(SnapshotParityCheck parity) {
        this.parity = parity;
    }

    private SnapshotResolver snapshotReads;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSnapshotReads(SnapshotResolver snapshotReads) {
        this.snapshotReads = snapshotReads;
    }

    private io.github.vedmider.dylext.domain.port.out.GraphReader graphFor(String repo, String commit) {
        return snapshotReads == null ? null : snapshotReads.readerFor(repo, commit);
    }

    private Impact impactVia(io.github.vedmider.dylext.domain.port.out.GraphReader graph, String id, int limit) {
        return impact.workflowImpact(id, limit, graph);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setMetrics(io.github.vedmider.dylext.domain.port.out.AnalysisMetricsStore store) {
        metricsRecorder.use(store);
    }

    @Override
    public AnalysisEnvelope analyze(String symbolId, int limit, int tokenBudget, Verbosity verbosity) {
        if (symbolId == null || symbolId.isBlank()) {
            throw new IllegalArgumentException("missing required argument: symbolId");
        }
        String repo = repoOf(symbolId);
        boolean building = IndexNotReady.awaitTarget(activity, repo, symbolId, () -> hasDigest(symbolId),
                partialWaitMs);
        EpochRef epoch = IndexNotReady.epochOf(activity, repo == null ? null : catalog.epochFor(repo), repo, building);
        if (epoch == null || EpochRef.UNINDEXED.equals(epoch.commit())) {
            throw new DylextToolException(ErrorCode.INVALID_SCOPE, "repo is not indexed: " + repo);
        }
        Digest target = digestOrInvalidScope(symbolId);
        if (building) {
            IndexNotReady.bindTargetCallers(bindStore, symbolId);
        }
        int initial = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        int budget = Math.max(tokenBudget, 0);

        io.github.vedmider.dylext.domain.port.out.GraphReader graph = graphFor(repo, epoch.commit());
        String snapshotId = graph == null ? null : graph.snapshotId();
        Impact im = impactVia(graph, symbolId, 0);
        boolean pendingReopen = impact.pendingReopen(symbolId);
        ImpactProjection proj = ImpactProjection.of(im, pendingReopen, building);
        java.util.Set<String> typeOnly = java.util.Set.copyOf(impact.typeOnlyCallers(symbolId, graph));
        List<String> callers = proj.callers().stream().filter(c -> !typeOnly.contains(c)).toList();
        List<String> typeRefs = proj.callers().stream().filter(typeOnly::contains).toList();   // S5.28
        List<String> tests = proj.tests();
        List<String> via = proj.viaInterface();
        List<String> fanOut = im.ambiguousOverload() ? impact.ambiguousCallers(symbolId, graph) : List.of();
        Set<String> fanOutIds = Set.copyOf(fanOut);
        AnalysisEnvelope ran = orchestrator.run(new WorkflowRequest(repo, epoch.commit(), WORKFLOW, budget,
                timeout, List.of(batch("callers", callers, EvidenceCategory.CALLER, epoch.commit(), im, fanOutIds, initial),
                        batch("tests", tests, EvidenceCategory.TEST_REF, epoch.commit(), im, fanOutIds, initial),
                        batch("type_refs", typeRefs, EvidenceCategory.TYPE_REF, epoch.commit(), im, typeOnly, initial),
                        batch("via_interface", via, EvidenceCategory.VIA_INTERFACE, epoch.commit(), im, null, initial))));

        @SuppressWarnings("unchecked")
        Map<String, Object> byStep = (Map<String, Object>) ran.payload();
        List<Evidence> evidence = new ArrayList<>();
        List<OmittedEntry> unpersisted = new ArrayList<>();
        int n = 1;
        for (EvidenceCategory cat : List.of(EvidenceCategory.CALLER, EvidenceCategory.TEST_REF,
                EvidenceCategory.TYPE_REF, EvidenceCategory.VIA_INTERFACE)) {
            String step = cat == EvidenceCategory.CALLER ? "callers" : cat == EvidenceCategory.TEST_REF ? "tests"
                    : cat == EvidenceCategory.TYPE_REF ? "type_refs" : "via_interface";
            @SuppressWarnings("unchecked")
            List<Evidence> drafts = (List<Evidence>) byStep.getOrDefault(step, List.of());   // ranked in batch()
            int idx = 0;
            for (Evidence d : drafts) {
                evidence.add(EvidenceAssembler.withId(d, "e" + n++, idx++ < initial));
            }
            int total = cat == EvidenceCategory.CALLER ? callers.size()
                    : cat == EvidenceCategory.TEST_REF ? tests.size()
                    : cat == EvidenceCategory.TYPE_REF ? typeRefs.size() : via.size();
            if (byStep.containsKey(step) && total > PERSIST_CAP) {
                unpersisted.add(new OmittedEntry(cat.wire() + "_unpersisted", total - PERSIST_CAP, List.of()));
            }
        }

        List<Evidence> candidates = evidence.stream().filter(Evidence::includedInInitialResponse).toList();
        ImpactCertainty certainty = proj.certainty(im, pendingReopen, impact.worstIncomingCertainty(symbolId, graph));
        String targetUri = SymbolUri.fromId(symbolId);
        Set<Limitation> base = new LinkedHashSet<>(ExplainSymbolService.withParserUnreachable(ran.limitations(),
                catalog, repo));
        base.addAll(proj.limitations());
        java.util.Map<String, Object> detail = im.ambiguousOverload()
                ? ImpactProjection.ambiguityDetail(fanOut) : java.util.Map.of();
        AnalysisEnvelope fitted = EnvelopeFitter.fit(candidates.size(), budget, tokenizer, (k, used) -> {
            List<Evidence> shown = candidates.subList(0, k);
            List<OmittedEntry> omitted = omitted(evidence, shown, unpersisted);
            boolean degraded = !omitted.isEmpty() || proj.degraded() || ran.status() != AnalysisStatus.COMPLETE;
            AnalysisStatus status = ran.status() == AnalysisStatus.FAILED ? AnalysisStatus.FAILED
                    : degraded ? AnalysisStatus.PARTIAL : AnalysisStatus.COMPLETE;
            return AnalysisEnvelope.builder().analysisId(ran.analysisId()).repoId(repo)
                    .repoRevision(epoch.commit()).status(status).snapshotId(snapshotId)
                    .payload(new AnalyzeImpactPayload(verbosity == Verbosity.FULL ? targetUri : null,
                            shown.stream().map(e -> EvidenceView.row(e, verbosity, epoch.commit())).toList(),
                            AnalyzeImpactPayload.wire(certainty), im.ambiguousOverload(), im.capabilityNote()))
                    .tokensUsed(used).tokenBudget(budget).omitted(omitted).limitations(List.copyOf(base))
                    .limitationDetails(detail).build();
        });

        int shownCount = ((AnalyzeImpactPayload) fitted.payload()).evidence().size();
        List<Evidence> shown = candidates.subList(0, shownCount);
        int content = contentOf(shown, verbosity, targetUri);
        AnalysisEnvelope result = shown.isEmpty() ? fitted
                : EnvelopeFitter.flagOverhead(fitted, content, overheadCeiling, tokenizer);
        Set<String> shownIds = shown.stream().map(Evidence::evidenceId).collect(java.util.stream.Collectors.toSet());
        List<Evidence> persisted = evidence.stream().map(e -> EvidenceAssembler.withId(
                e, e.evidenceId(), shownIds.contains(e.evidenceId()))).toList();
        persister.persist(new AnalysisResult(result.analysisId(), repo, epoch.commit(), WORKFLOW, budget,
                result.tokensUsed(), result.omitted(), result.limitations(), Instant.now().plus(ttl), persisted));
        metricsRecorder.record(new AnalysisMetric(result.analysisId(), WORKFLOW, result.tokensUsed(), content,
                shown.size(), result.omitted().stream().mapToInt(io.github.vedmider.dylext.domain.analysis.OmittedEntry::count).sum()));
        workflowLedger.record("analyze_impact", repo, result.tokensUsed(), shown);
        if (parity != null) {
            parity.afterAnalyze(result.analysisId(), repo, epoch.commit(), symbolId);
        }
        return result;
    }

    private int contentOf(List<Evidence> shown, Verbosity v, String targetUri) {
        int content = v == Verbosity.FULL ? tokenizer.count(targetUri) : 0;
        for (Evidence e : shown) {
            content += EvidenceView.contentTokens(e, v, tokenizer);
        }
        return content;
    }

    private static List<OmittedEntry> omitted(List<Evidence> all, List<Evidence> shown,
                                              List<OmittedEntry> unpersisted) {
        Set<String> shownIds = shown.stream().map(Evidence::evidenceId).collect(java.util.stream.Collectors.toSet());
        List<OmittedEntry> out = new ArrayList<>();
        for (EvidenceCategory cat : List.of(EvidenceCategory.CALLER, EvidenceCategory.TEST_REF,
                EvidenceCategory.TYPE_REF, EvidenceCategory.VIA_INTERFACE)) {
            List<String> ids = all.stream().filter(e -> e.category() == cat)
                    .map(Evidence::evidenceId).filter(id -> !shownIds.contains(id)).toList();
            if (!ids.isEmpty()) {
                out.add(new OmittedEntry(cat.wire(), ids.size(), ids));
            }
        }
        out.addAll(unpersisted);
        return out;
    }

    /** Ranks on metadata, reads content only for the {@code shown} first rows; the rest persist deferred (S1.18). */
    private WorkflowStep batch(String name, List<String> ids, EvidenceCategory category, String revision, Impact im,
                               Set<String> fanOut, int shown) {
        return new WorkflowStep(name, Limitation.INDEX_PARTIAL, () -> {
            List<String> capped = ids.size() <= PERSIST_CAP ? ids : ids.subList(0, PERSIST_CAP);
            return assembler.materializeFirst(EvidenceRanker.rankDrafts(assembler.stubs(capped, category, revision),
                    im, fanOut), shown);
        });
    }

    private Digest digestOrInvalidScope(String symbolId) {
        try {
            return retrieve.evidenceDigests(List.of(symbolId)).get(symbolId);
        } catch (NoSuchElementException e) {
            throw new DylextToolException(ErrorCode.INVALID_SCOPE, "symbol not found: " + symbolId);
        }
    }

    private static String repoOf(String symbolId) {
        int i = symbolId.indexOf(':');
        return i > 0 ? symbolId.substring(0, i) : null;
    }
}
