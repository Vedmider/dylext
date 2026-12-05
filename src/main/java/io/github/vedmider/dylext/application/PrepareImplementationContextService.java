package io.github.vedmider.dylext.application;

import java.util.stream.Collectors;
import java.util.Comparator;
import io.github.vedmider.dylext.domain.model.TestPaths;
import org.springframework.util.function.SingletonSupplier;
import io.github.vedmider.dylext.domain.port.in.SemanticSearchUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.GraphReader;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.AnalysisMetric;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.PrepareContextPayload;
import io.github.vedmider.dylext.domain.analysis.OmittedEntry;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.analysis.WorkflowRequest;
import io.github.vedmider.dylext.domain.analysis.WorkflowStep;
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
    private final AnalysisPersister persister;
    private final WorkflowContext context;
    private final Supplier<ReviewRuleResolver> rules;
    private final Supplier<SemanticSearchUseCase> semantics;
    private final MetricsRecorder metricsRecorder;
    private final WorkflowLedger workflowLedger;
    private final Tokenizer tokenizer;
    private final EvidenceAssembler assembler;
    private final AnalysisOrchestrator orchestrator;
    private final Duration timeout;
    private final Duration ttl;
    private final int ringSize;
    private final double overheadCeiling;

    public PrepareImplementationContextService(RetrieveUseCase retrieve, ImpactUseCase impact,
            RepoCatalogUseCase catalog, AnalysisStore store, Tokenizer tokenizer,
            AnalysisOrchestrator orchestrator, Duration timeout, Duration ttl, int ringSize) {
        this(retrieve, impact, catalog, store, tokenizer, orchestrator, WorkflowContext.none(), () -> null,
                () -> null, timeout, ttl, ringSize, 1.0);
    }

    @Autowired
    public PrepareImplementationContextService(RetrieveUseCase retrieve, ImpactUseCase impact,
            RepoCatalogUseCase catalog, AnalysisStore store, Tokenizer tokenizer,
            AnalysisOrchestrator orchestrator, WorkflowContext context, ObjectProvider<ReviewRuleResolver> rules,
            ObjectProvider<SemanticSearchUseCase> semantics,
            @Value("${dylext.analysis.timeout:PT10S}") Duration timeout,
            @Value("${dylext.analysis.ttl:PT24H}") Duration ttl,
            @Value("${dylext.analysis.ring-size:1000}") int ringSize,
            @Value("${dylext.analysis.envelope-overhead-ceiling:0.20}") double overheadCeiling) {
        this(retrieve, impact, catalog, store, tokenizer, orchestrator, context, SingletonSupplier.of(rules::getIfAvailable),
                SingletonSupplier.of(semantics::getIfAvailable), timeout, ttl, ringSize, overheadCeiling);
    }

    PrepareImplementationContextService(RetrieveUseCase retrieve, ImpactUseCase impact,
            RepoCatalogUseCase catalog, AnalysisStore store, Tokenizer tokenizer,
            AnalysisOrchestrator orchestrator, WorkflowContext context, Supplier<ReviewRuleResolver> rules,
            Supplier<SemanticSearchUseCase> semantics, Duration timeout,
            Duration ttl, int ringSize, double overheadCeiling) {
        this.retrieve = retrieve;
        this.impact = impact;
        this.catalog = catalog;
        this.persister = new AnalysisPersister(store, ringSize);
        this.context = context;
        this.rules = rules;
        this.semantics = semantics;
        this.metricsRecorder = new MetricsRecorder(context::metrics);
        this.workflowLedger = new WorkflowLedger(context::ledger, retrieve);
        this.tokenizer = tokenizer;
        this.assembler = new EvidenceAssembler(retrieve, tokenizer);
        this.orchestrator = orchestrator;
        this.timeout = timeout;
        this.ttl = ttl;
        this.ringSize = ringSize;
        this.overheadCeiling = overheadCeiling;
    }

    private GraphReader graphFor(String repo, String commit) {
        SnapshotResolver snapshotReads = context.snapshotReads();
        return snapshotReads == null ? null : snapshotReads.readerFor(repo, commit);
    }

    private ImpactUseCase.Impact impactVia(GraphReader graph, String id, int limit) {
        return impact.workflowImpact(id, limit, graph);
    }

    static final int MAX_RULES = 10;

    /** S5.8: rules covering any target file, most specific first; null = no readable checkout. */
    private List<io.github.vedmider.dylext.domain.model.ReviewRule> rulesFor(String repo, List<SymbolDigest> targets) {
        ReviewRuleResolver ruleResolver = rules.get();
        DigestStore digests = context.digests();
        if (ruleResolver == null || digests == null) {
            return List.of();
        }
        String root = digests.repoRoot(repo).orElse(null);
        if (root == null || !java.nio.file.Files.isDirectory(java.nio.file.Path.of(root))) {
            return null;
        }
        java.util.Set<String> files = new java.util.LinkedHashSet<>();
        for (SymbolDigest t : targets) {
            String[] parts = t.id().split(":", 3);
            if (parts.length == 3) {
                files.add(parts[1]);
            }
        }
        try {
            return ruleResolver.discover(root, null).stream()
                    .filter(r -> files.stream().anyMatch(f -> ReviewRuleResolver.applies(r, f)))
                    .sorted(java.util.Comparator.comparingInt(
                            io.github.vedmider.dylext.domain.model.ReviewRule::specificity).reversed())
                    .toList();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static PrepareContextPayload.Rule view(io.github.vedmider.dylext.domain.model.ReviewRule r) {
        return new PrepareContextPayload.Rule(r.ruleId(), r.source(), r.scopeDir() == null ? "" : r.scopeDir(), r.text(),
                r.forbid(), r.truncated(), r.linkedText());
    }


    // S5.11d: hybrid when an embedder answers; otherwise exactly the lexical targets of S5.5.
    private List<SymbolDigest> targets(String repo, String query, int k, java.util.Set<Limitation> limits) {
        SemanticSearchUseCase semantic = semantics.get();
        if (semantic != null) {
            var r = semantic.targets(repo, query, 3 * k);
            if (r.mode().equals("hybrid")) {
                if (r.limitations().contains(Limitation.SEMANTIC_PARTIAL.wire())) {
                    limits.add(Limitation.SEMANTIC_PARTIAL);
                }
                // tests are named in prose and win similarity; the code to change comes first (stable otherwise)
                List<SymbolDigest> hits = r.hits().stream().filter(h -> !h.kind().equals("MODULE"))
                        .sorted(Comparator.comparing(h -> TestPaths.isTest(
                                h.id().split(":", 3).length == 3 ? h.id().split(":", 3)[1] : "")))
                        .map(h -> new SymbolDigest(h.id(), h.kind(), h.name(), h.signature(), h.docFirstLine(),
                                h.startLine(), h.endLine())).toList();
                return typesBeforeTheirConstructors(hits).stream().limit(k).toList();
            }
        }
        List<SymbolDigest> lexical = retrieve.findSymbols(repo, query, k);
        if (lexical.stream().noneMatch(t -> "CONSTRUCTOR".equals(t.kind()))) {
            return lexical;
        }
        // constructors share the type's name and can fill the top k: widen, then put the type first
        return typesBeforeTheirConstructors(retrieve.findSymbols(repo, query, 3 * k)).stream().limit(k).toList();
    }

    private static final Set<String> TYPE_KINDS = Set.of("CLASS", "INTERFACE", "ENUM", "RECORD");

    /** A constructor ranks after the type it constructs when both are hits (G19 live: XS05). */
    static List<SymbolDigest> typesBeforeTheirConstructors(List<SymbolDigest> hits) {
        Set<String> types = hits.stream().filter(h -> TYPE_KINDS.contains(h.kind())).map(SymbolDigest::id)
                .collect(Collectors.toSet());
        return hits.stream().sorted(Comparator.comparingInt(h -> "CONSTRUCTOR".equals(h.kind())
                && h.id().indexOf('#') > 0 && types.contains(h.id().substring(0, h.id().indexOf('#'))) ? 1 : 0))
                .toList();
    }

    @Override
    public AnalysisEnvelope prepare(String repo, String query, int topK, int tokenBudget, Verbosity verbosity) {
        if (repo == null || repo.isBlank()) {
            throw new IllegalArgumentException("missing required argument: repo");
        }
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("missing required argument: query");
        }
        boolean building = IndexNotReady.awaitTarget(context.activity(), repo, null, () -> true, 0);
        EpochRef epoch = IndexNotReady.epochOf(context.activity(), catalog.epochFor(repo), repo, building);
        if (epoch == null || EpochRef.UNINDEXED.equals(epoch.commit())) {
            throw new DylextToolException(ErrorCode.INVALID_SCOPE, "repo is not indexed: " + repo);
        }
        int k = topK <= 0 ? DEFAULT_TOP_K : Math.min(topK, MAX_TOP_K);
        int budget = Math.max(tokenBudget, 0);
        java.util.Set<Limitation> semanticLimits = new java.util.HashSet<>();
        List<SymbolDigest> targets = targets(repo, query, k, semanticLimits);
        if (building) {
            targets.forEach(t -> IndexNotReady.bindTargetCallers(context.digests(), t.id()));
        }
        List<io.github.vedmider.dylext.domain.model.ReviewRule> found = rulesFor(repo, targets);
        List<PrepareContextPayload.Rule> rules = found == null ? List.of()
                : found.stream().limit(MAX_RULES).map(PrepareImplementationContextService::view).toList();
        int rulesOmitted = found == null ? 0 : Math.max(found.size() - MAX_RULES, 0);
        java.util.Set<Limitation> ruleLimits = found == null ? java.util.Set.of(Limitation.RULES_UNAVAILABLE)
                : java.util.Set.of();

        GraphReader graph = graphFor(repo, epoch.commit());
        String snapshotId = graph == null ? null : graph.snapshotId();
        DigestStore digestsForDirty = context.digests();
        boolean dirty = digestsForDirty != null && digestsForDirty.worktreeFingerprint(repo).isPresent();
        List<WorkflowStep> steps = new ArrayList<>();
        java.util.Set<Limitation> projected = java.util.concurrent.ConcurrentHashMap.newKeySet();
        projected.addAll(semanticLimits);
        java.util.concurrent.atomic.AtomicBoolean degraded = new java.util.concurrent.atomic.AtomicBoolean(building);
        java.util.Set<String> ambiguousCallers = java.util.concurrent.ConcurrentHashMap.newKeySet();
        for (SymbolDigest t : targets) {
            steps.add(new WorkflowStep("impact:" + t.id(), Limitation.INDEX_PARTIAL,
                    () -> impactEvidence(graph, t.id(), epoch.commit(), building, projected, degraded,
                            ambiguousCallers)));
        }
        AnalysisEnvelope ran = orchestrator.run(new WorkflowRequest(
                repo, epoch.commit(), WORKFLOW, budget, timeout, steps));

        List<Evidence> evidence = numbered(ran.payload());
        AnalysisEnvelope fitted = EnvelopeFitter.fit(evidence.size(), budget, tokenizer, (shownCount, used) -> {
            List<Evidence> shown = evidence.subList(0, shownCount);
            List<OmittedEntry> omitted = new ArrayList<>(omittedOf(evidence.subList(shownCount, evidence.size())));
            if (rulesOmitted > 0) {
                omitted.add(new OmittedEntry("rule", rulesOmitted, List.of()));
            }
            AnalysisStatus status = ran.status() == AnalysisStatus.FAILED ? AnalysisStatus.FAILED
                    : !omitted.isEmpty() || degraded.get() ? AnalysisStatus.PARTIAL : ran.status();
            List<Limitation> lims = ExplainSymbolService.withParserUnreachable(ExplainSymbolService.withAll(
                    ExplainSymbolService.withAll(ExplainSymbolService.withIndexPartial(ran.limitations(),
                            building), ruleLimits), projected), catalog, repo);
            int omittedCount = omitted.stream().mapToInt(io.github.vedmider.dylext.domain.analysis.OmittedEntry::count).sum();
            io.github.vedmider.dylext.domain.analysis.Sufficiency sufficiency =
                    io.github.vedmider.dylext.domain.analysis.Sufficiency.of(targets.size(), shown.size(),
                            shown.size() + omittedCount, omittedCount, lims, targets.isEmpty());
            return AnalysisEnvelope.builder().analysisId(ran.analysisId()).repoId(repo)
                    .repoRevision(epoch.commit()).status(status).snapshotId(snapshotId)
                    .payload(new PrepareContextPayload(targets, rules,
                            shown.stream().map(e -> EvidenceView.row(e, verbosity, epoch.commit())).toList()))
                    .tokensUsed(used).tokenBudget(budget).omitted(omitted)
                    .limitations(lims)
                    .limitationDetails(ImpactProjection.ambiguityDetail(List.copyOf(ambiguousCallers)))
                    .sufficiency(sufficiency).dirty(dirty).build();
        }, n -> prepareContent(targets, evidence.subList(0, n), verbosity), overheadCeiling);

        int shownCount = ((PrepareContextPayload) fitted.payload()).evidence().size();
        List<Evidence> shown = evidence.subList(0, shownCount);
        int content = prepareContent(targets, shown, verbosity);
        AnalysisEnvelope result = fitted;

        List<Evidence> persisted = new ArrayList<>();
        for (int i = 0; i < evidence.size(); i++) {
            persisted.add(EvidenceAssembler.withId(evidence.get(i), evidence.get(i).evidenceId(), i < shownCount));
        }
        persister.persist(new AnalysisResult(result.analysisId(), repo, epoch.commit(), WORKFLOW, budget,
                result.tokensUsed(), result.omitted(), result.limitations(), Instant.now().plus(ttl), persisted));
        metricsRecorder.record(new AnalysisMetric(result.analysisId(), WORKFLOW, result.tokensUsed(), content,
                shown.size(), result.omitted().stream().mapToInt(io.github.vedmider.dylext.domain.analysis.OmittedEntry::count).sum()));
        workflowLedger.record("prepare_implementation_context", repo, result.tokensUsed(), shown);
        return result;
    }

    private static List<OmittedEntry> omittedOf(List<Evidence> dropped) {
        List<OmittedEntry> out = new ArrayList<>();
        for (EvidenceCategory cat : List.of(EvidenceCategory.CALLER, EvidenceCategory.TEST_REF,
                EvidenceCategory.VIA_INTERFACE)) {
            List<String> ids = dropped.stream().filter(e -> e.category() == cat).map(Evidence::evidenceId).toList();
            if (!ids.isEmpty()) {
                out.add(new OmittedEntry(cat.wire(), ids.size(), ids));
            }
        }
        return out;
    }

    private List<Evidence> impactEvidence(GraphReader graph, String targetId,
                                          String revision, boolean building, java.util.Set<Limitation> limits,
                                          java.util.concurrent.atomic.AtomicBoolean degraded,
                                          java.util.Set<String> ambiguousCallers) {
        ImpactUseCase.Impact im = impactVia(graph, targetId, PER_TARGET_LIMIT);
        if (im.ambiguousOverload()) {
            ambiguousCallers.addAll(impact.ambiguousCallers(targetId, graph));
        }
        ImpactProjection proj = ImpactProjection.of(im, impact.pendingReopen(targetId), building);
        limits.addAll(proj.limitations());
        if (proj.degraded()) {
            degraded.set(true);
        }
        List<Evidence> out = new ArrayList<>(assembler.drafts(cap(proj.callers()), EvidenceCategory.CALLER, revision));
        out.addAll(assembler.drafts(cap(proj.tests()), EvidenceCategory.TEST_REF, revision));
        out.addAll(assembler.drafts(cap(proj.viaInterface()), EvidenceCategory.VIA_INTERFACE, revision));
        return out;
    }

    private static List<String> cap(List<String> ids) {
        return ids.size() <= PER_TARGET_LIMIT ? ids : ids.subList(0, PER_TARGET_LIMIT);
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
            out.add(EvidenceAssembler.withId(e, "e" + n++, e.includedInInitialResponse()));
        }
        return out;
    }

    private int prepareContent(List<SymbolDigest> targets, List<Evidence> shown, Verbosity verbosity) {
        int content = targets.stream().mapToInt(t -> tokenizer.count(t.signature())).sum();
        for (Evidence e : shown) {
            content += EvidenceView.contentTokens(e, verbosity, tokenizer);
        }
        return content;
    }
}
