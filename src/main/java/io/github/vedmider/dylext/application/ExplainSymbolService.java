package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.AnalysisMetric;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.ExplainSymbolPayload;
import io.github.vedmider.dylext.domain.analysis.ExplainSymbolPayload.SymbolFacts;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.OmittedEntry;
import io.github.vedmider.dylext.domain.analysis.SymbolUri;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.analysis.WorkflowRequest;
import io.github.vedmider.dylext.domain.analysis.WorkflowStep;
import io.github.vedmider.dylext.domain.model.Digest;
import io.github.vedmider.dylext.domain.model.EpochRef;
import io.github.vedmider.dylext.domain.port.in.ExplainSymbolUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase.Impact;
import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.Tokenizer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Explains one symbol: facts, callers, tests and callees as persisted, budget-fitted evidence (S1.8). */
@Service
public class ExplainSymbolService implements ExplainSymbolUseCase {

    static final String WORKFLOW = "explain_symbol";
    private static final int DEFAULT_LIMIT = 10;
    private static final int MAX_LIMIT = 50;
    private static final int PERSIST_CAP = 50;

    private final RetrieveUseCase retrieve;
    private final ImpactUseCase impact;
    private final DigestStore digests;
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
    private final double overheadCeiling;

    @Autowired
    public ExplainSymbolService(RetrieveUseCase retrieve, ImpactUseCase impact, DigestStore digests,
            RepoCatalogUseCase catalog, AnalysisStore store, Tokenizer tokenizer, AnalysisOrchestrator orchestrator,
            @Value("${dylext.analysis.timeout:PT10S}") Duration timeout,
            @Value("${dylext.analysis.ttl:PT24H}") Duration ttl,
            @Value("${dylext.analysis.ring-size:1000}") int ringSize,
            @Value("${dylext.analysis.envelope-overhead-ceiling:0.20}") double overheadCeiling) {
        this.retrieve = retrieve;
        this.impact = impact;
        this.digests = digests;
        this.catalog = catalog;
        this.persister = new AnalysisPersister(store, ringSize);
        this.tokenizer = tokenizer;
        this.orchestrator = orchestrator;
        this.assembler = new EvidenceAssembler(retrieve, tokenizer);
        this.timeout = timeout;
        this.ttl = ttl;
        this.overheadCeiling = overheadCeiling;
    }

    private long partialWaitMs = 3000;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPartialWaitMs(@org.springframework.beans.factory.annotation.Value("${dylext.index.partial-wait-ms:3000}")
                          long partialWaitMs) {
        this.partialWaitMs = partialWaitMs;
    }

    /** INV-07 (S1.19): files of this repo were skipped because their parser was unreachable. */
    static List<Limitation> withParserUnreachable(List<Limitation> base,
                                                  io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase catalog,
                                                  String repo) {
        if (catalog == null || repo == null) {
            return base;
        }
        List<Limitation> out = new java.util.ArrayList<>(base);
        if (!out.contains(Limitation.PARSER_UNREACHABLE) && !catalog.unreachableLanguages(repo).isEmpty()) {
            out.add(Limitation.PARSER_UNREACHABLE);
        }
        if (!out.contains(Limitation.STALENESS_UNVERIFIED) && catalog.stale(repo)) {
            out.add(Limitation.STALENESS_UNVERIFIED);   // S1.20: the previous index answered
        }
        return out.size() == base.size() ? base : out;
    }

    static List<Limitation> withAll(List<Limitation> base, java.util.Collection<Limitation> extra) {
        java.util.Set<Limitation> out = new java.util.LinkedHashSet<>(base);
        out.addAll(extra);
        return List.copyOf(out);
    }

    static List<Limitation> withIndexPartial(List<Limitation> base, boolean building) {
        if (!building) {
            return base;
        }
        List<Limitation> out = new java.util.ArrayList<>(base);
        out.add(Limitation.INDEX_PARTIAL);
        return out;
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
    public AnalysisEnvelope explain(String symbolId, int limit, int tokenBudget, Verbosity verbosity) {
        if (symbolId == null || symbolId.isBlank()) {
            throw new IllegalArgumentException("missing required argument: symbolId");
        }
        int colon = symbolId.indexOf(':');
        String repo = colon > 0 ? symbolId.substring(0, colon) : null;
        boolean building = IndexNotReady.awaitTarget(activity, repo, symbolId, () -> hasDigest(symbolId),
                partialWaitMs);
        EpochRef epoch = IndexNotReady.epochOf(activity, repo == null ? null : catalog.epochFor(repo), repo, building);
        if (epoch == null || EpochRef.UNINDEXED.equals(epoch.commit())) {
            throw new DylextToolException(ErrorCode.INVALID_SCOPE, "repo is not indexed: " + repo);
        }
        Digest target = digestOrInvalidScope(symbolId);
        if (building) {
            IndexNotReady.bindTargetCallers(digests, symbolId);
        }
        int initial = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        int budget = Math.max(tokenBudget, 0);

        io.github.vedmider.dylext.domain.port.out.GraphReader graph = graphFor(repo, epoch.commit());
        String snapshotId = graph == null ? null : graph.snapshotId();
        Impact im = impactVia(graph, symbolId, 0);
        ImpactProjection proj = ImpactProjection.of(im, impact.pendingReopen(symbolId), building);
        List<String> fanOut = im.ambiguousOverload() ? impact.ambiguousCallers(symbolId, graph) : List.of();
        java.util.Set<String> fanOutIds = java.util.Set.copyOf(fanOut);
        java.util.Map<String, Object> detail = im.ambiguousOverload()
                ? ImpactProjection.ambiguityDetail(fanOut) : java.util.Map.of();
        java.util.Set<String> typeOnly = java.util.Set.copyOf(impact.typeOnlyCallers(symbolId, graph));
        List<String> callers = proj.callers().stream().filter(c -> !typeOnly.contains(c)).toList();
        List<String> typeRefs = proj.callers().stream().filter(typeOnly::contains).toList();   // S5.28
        List<String> tests = proj.tests();
        List<String> via = proj.viaInterface();
        List<String> callees = digests.calleesOf(symbolId);

        AnalysisEnvelope ran = orchestrator.run(new WorkflowRequest(repo, epoch.commit(), WORKFLOW, budget, timeout,
                List.of(batch("callers", callers, EvidenceCategory.CALLER, epoch.commit(), im, fanOutIds, initial),
                        batch("tests", tests, EvidenceCategory.TEST_REF, epoch.commit(), im, fanOutIds, initial),
                        batch("type_refs", typeRefs, EvidenceCategory.TYPE_REF, epoch.commit(), im, typeOnly, initial),
                        batch("via_interface", via, EvidenceCategory.VIA_INTERFACE, epoch.commit(), im, null, initial),
                        batch("callees", callees, EvidenceCategory.CALLEE, epoch.commit(), null, null, initial))));
        @SuppressWarnings("unchecked")
        Map<String, Object> byStep = (Map<String, Object>) ran.payload();

        List<Evidence> evidence = new ArrayList<>();
        int n = 1;
        for (String step : List.of("callers", "tests", "type_refs", "via_interface", "callees")) {
            @SuppressWarnings("unchecked")
            List<Evidence> drafts = (List<Evidence>) byStep.getOrDefault(step, List.of());   // ranked in batch()
            int idx = 0;
            for (Evidence d : drafts) {
                evidence.add(EvidenceAssembler.withId(d, "e" + n++, idx++ < initial));
            }
        }
        List<Evidence> candidates = evidence.stream().filter(Evidence::includedInInitialResponse).toList();

        Symbol facts = new Symbol(target);
        int otherCalls = Math.max((int) target.symbol().callTargets().stream().filter(t -> !t.startsWith("^")).count()
                - callees.size(), 0);
        String targetUri = SymbolUri.fromId(symbolId);
        AnalysisEnvelope fitted = EnvelopeFitter.fit(candidates.size(), budget, tokenizer, (k, used) -> {
            List<Evidence> shown = candidates.subList(0, k);
            List<OmittedEntry> omitted = omitted(evidence, shown);
            AnalysisStatus status = ran.status() == AnalysisStatus.FAILED ? AnalysisStatus.FAILED
                    : (!omitted.isEmpty() || ran.status() != AnalysisStatus.COMPLETE || proj.degraded())
                            ? AnalysisStatus.PARTIAL : AnalysisStatus.COMPLETE;
            return AnalysisEnvelope.builder().analysisId(ran.analysisId()).repoId(repo)
                    .repoRevision(epoch.commit()).status(status).snapshotId(snapshotId)
                    .payload(new ExplainSymbolPayload(facts.facts(verbosity == Verbosity.FULL ? targetUri : null),
                            callers.size(), tests.size(), callees.size(), otherCalls,
                            shown.stream().map(e -> EvidenceView.row(e, verbosity, epoch.commit())).toList()))
                    .tokensUsed(used).tokenBudget(budget).omitted(omitted)
                    .limitations(withParserUnreachable(withAll(ran.limitations(), proj.limitations()), catalog, repo))
                    .limitationDetails(detail).build();
        }, k -> explainContent(target, candidates.subList(0, k), verbosity), overheadCeiling);

        int shownCount = ((ExplainSymbolPayload) fitted.payload()).evidence().size();
        List<Evidence> shown = candidates.subList(0, shownCount);
        int content = explainContent(target, shown, verbosity);
        AnalysisEnvelope result = fitted;
        Set<String> shownIds = shown.stream().map(Evidence::evidenceId).collect(java.util.stream.Collectors.toSet());
        List<Evidence> persisted = evidence.stream().map(e -> EvidenceAssembler.withId(
                e, e.evidenceId(), shownIds.contains(e.evidenceId()))).toList();
        persister.persist(new AnalysisResult(result.analysisId(), repo, epoch.commit(), WORKFLOW, budget,
                result.tokensUsed(), result.omitted(), result.limitations(), Instant.now().plus(ttl), persisted));
        metricsRecorder.record(new AnalysisMetric(result.analysisId(), WORKFLOW, result.tokensUsed(), content,
                shown.size(), result.omitted().stream().mapToInt(io.github.vedmider.dylext.domain.analysis.OmittedEntry::count).sum()));
        workflowLedger.record("explain_symbol", repo, result.tokensUsed(), shown);
        return result;
    }

    private int explainContent(Digest target, List<Evidence> shown, Verbosity verbosity) {
        int content = tokenizer.count(target.symbol().signature()) + tokenizer.count(target.symbol().docFirstLine());
        for (Evidence e : shown) {
            content += EvidenceView.contentTokens(e, verbosity, tokenizer);
        }
        return content;
    }

    private static List<OmittedEntry> omitted(List<Evidence> all, List<Evidence> shown) {
        Set<String> shownIds = shown.stream().map(Evidence::evidenceId).collect(java.util.stream.Collectors.toSet());
        List<OmittedEntry> out = new ArrayList<>();
        for (EvidenceCategory cat : List.of(EvidenceCategory.CALLER, EvidenceCategory.TEST_REF,
                EvidenceCategory.TYPE_REF, EvidenceCategory.VIA_INTERFACE, EvidenceCategory.CALLEE)) {
            List<String> ids = all.stream().filter(e -> e.category() == cat).map(Evidence::evidenceId)
                    .filter(id -> !shownIds.contains(id)).toList();
            if (!ids.isEmpty()) {
                out.add(new OmittedEntry(cat.wire(), ids.size(), ids));
            }
        }
        return out;
    }

    /** Ranks on metadata (callees keep call order), reads content only for the {@code shown} first rows (S1.18). */
    private WorkflowStep batch(String name, List<String> ids, EvidenceCategory category, String revision, Impact im,
                               java.util.Set<String> fanOut, int shown) {
        return new WorkflowStep(name, Limitation.INDEX_PARTIAL, () -> {
            List<String> capped = ids.size() <= PERSIST_CAP ? ids : ids.subList(0, PERSIST_CAP);
            List<Evidence> stubs = assembler.stubs(capped, category, revision);
            return assembler.materializeFirst(im == null ? stubs : EvidenceRanker.rankDrafts(stubs, im, fanOut), shown);
        });
    }

    private Digest digestOrInvalidScope(String symbolId) {
        try {
            return retrieve.evidenceDigests(List.of(symbolId)).get(symbolId);
        } catch (NoSuchElementException e) {
            throw new DylextToolException(ErrorCode.INVALID_SCOPE, "symbol not found: " + symbolId);
        }
    }

    /** Builds the {@link SymbolFacts} of a digest. */
    private record Symbol(Digest digest) {
        SymbolFacts facts(String uri) {
            io.github.vedmider.dylext.domain.model.Symbol s = digest.symbol();
            return new SymbolFacts(s.kind().name(), s.signature(), s.docFirstLine(),
                    digest.summary().map(io.github.vedmider.dylext.domain.model.Summary::text).orElse(null),
                    s.filePath() + ":" + s.startLine() + "-" + s.endLine(), uri);
        }
    }
}
