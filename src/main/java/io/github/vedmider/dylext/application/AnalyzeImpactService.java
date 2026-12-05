package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.model.CodeEdge;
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
import io.github.vedmider.dylext.domain.analysis.Sufficiency;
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
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.GraphReader;
import io.github.vedmider.dylext.domain.port.out.Tokenizer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Raw-order blast-radius workflow: certainty-labelled, persisted evidence with drillable omissions (S1.7). */
@Service
public class AnalyzeImpactService implements AnalyzeImpactUseCase {

    static final String WORKFLOW = "analyze_impact";
    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 100;
    private static final int PERSIST_CAP = 1000;
    private static final int LISTED_IDS = 100;
    private static final int MAX_DEPTH = 3;
    private static final int PER_DEPTH_CAP = 50;

    private final RetrieveUseCase retrieve;
    private final ImpactUseCase impact;
    private final RepoCatalogUseCase catalog;
    private final AnalysisPersister persister;
    private final WorkflowContext context;
    private final MetricsRecorder metricsRecorder;
    private final WorkflowLedger workflowLedger;
    private final Tokenizer tokenizer;
    private final AnalysisOrchestrator orchestrator;
    private final EvidenceAssembler assembler;
    private final Duration timeout;
    private final Duration ttl;
    private final double overheadCeiling;

    public AnalyzeImpactService(RetrieveUseCase retrieve, ImpactUseCase impact, RepoCatalogUseCase catalog,
            AnalysisStore store, Tokenizer tokenizer, AnalysisOrchestrator orchestrator,
            Duration timeout, Duration ttl, int ringSize) {
        this(retrieve, impact, catalog, store, tokenizer, orchestrator, WorkflowContext.none(), timeout, ttl, ringSize,
                1.0);
    }

    @Autowired
    public AnalyzeImpactService(RetrieveUseCase retrieve, ImpactUseCase impact, RepoCatalogUseCase catalog,
            AnalysisStore store, Tokenizer tokenizer, AnalysisOrchestrator orchestrator, WorkflowContext context,
            @Value("${dylext.analysis.timeout:PT10S}") Duration timeout,
            @Value("${dylext.analysis.ttl:PT24H}") Duration ttl,
            @Value("${dylext.analysis.ring-size:1000}") int ringSize,
            @Value("${dylext.analysis.envelope-overhead-ceiling:0.20}") double overheadCeiling) {
        this.retrieve = retrieve;
        this.impact = impact;
        this.catalog = catalog;
        this.persister = new AnalysisPersister(store, ringSize);
        this.context = context;
        this.metricsRecorder = new MetricsRecorder(context::metrics);
        this.workflowLedger = new WorkflowLedger(context::ledger, retrieve);
        this.tokenizer = tokenizer;
        this.orchestrator = orchestrator;
        this.assembler = new EvidenceAssembler(retrieve, tokenizer);
        this.timeout = timeout;
        this.ttl = ttl;
        this.overheadCeiling = overheadCeiling;
    }

    private boolean hasDigest(String symbolId) {
        try {
            return retrieve.evidenceDigests(List.of(symbolId)).get(symbolId) != null;   // internal lookup: not a served digest
        } catch (RuntimeException e) {
            return false;
        }
    }

    private GraphReader graphFor(String repo, String commit) {
        SnapshotResolver snapshotReads = context.snapshotReads();
        return snapshotReads == null ? null : snapshotReads.readerFor(repo, commit);
    }

    private Impact impactVia(GraphReader graph, String id, int limit) {
        return impact.workflowImpact(id, limit, graph);
    }

    @Override
    public AnalysisEnvelope analyze(String symbolId, int limit, int tokenBudget, Verbosity verbosity, int depth) {
        if (symbolId == null || symbolId.isBlank()) {
            throw new IllegalArgumentException("missing required argument: symbolId");
        }
        if (depth < 1 || depth > MAX_DEPTH) {
            throw new IllegalArgumentException("depth must be 1.." + MAX_DEPTH + ": " + depth);
        }
        String repo = repoOf(symbolId);
        boolean building = IndexNotReady.awaitTarget(context.activity(), repo, symbolId, () -> hasDigest(symbolId),
                context.partialWaitMs());
        EpochRef epoch = IndexNotReady.epochOf(context.activity(), repo == null ? null : catalog.epochFor(repo), repo, building);
        if (epoch == null || EpochRef.UNINDEXED.equals(epoch.commit())) {
            throw new DylextToolException(ErrorCode.INVALID_SCOPE, "repo is not indexed: " + repo);
        }
        Digest target = digestOrInvalidScope(symbolId);
        if (building) {
            IndexNotReady.bindTargetCallers(context.digests(), symbolId);
        }
        int initial = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        int budget = Math.max(tokenBudget, 0);

        GraphReader graph = graphFor(repo, epoch.commit());
        String snapshotId = graph == null ? null : graph.snapshotId();
        Impact im = impactVia(graph, symbolId, 0);
        boolean pendingReopen = impact.pendingReopen(symbolId);
        ImpactProjection proj = ImpactProjection.of(im, pendingReopen, building);
        Set<String> typeOnly = Set.copyOf(impact.typeOnlyCallers(symbolId, graph));
        List<String> callers = proj.callers().stream().filter(c -> !typeOnly.contains(c)).toList();
        List<String> typeRefs = proj.callers().stream().filter(typeOnly::contains).toList();   // S5.28
        List<String> nominal = nominalTests(symbolId, proj.tests());
        List<String> tests = nominal.isEmpty() ? proj.tests() : distinct(proj.tests(), nominal);
        List<String> via = proj.viaInterface();
        List<String> fanOut = im.ambiguousOverload() ? impact.ambiguousCallers(symbolId, graph) : List.of();
        Set<String> fanOutIds = Set.copyOf(fanOut);
        Set<String> testPotential = nominal.isEmpty() ? fanOutIds : Set.copyOf(distinct(fanOut, nominal));
        List<String> endpoints = endpointsOf(symbolId);
        Deeper deeper = depth == 1 ? Deeper.NONE
                : transitive(symbolId, distinct(callers, tests, typeRefs, via), depth, graph);
        Map<String, Integer> distance = deeper.distance();
        List<String> allCallers = deeper.append(callers, false);
        List<String> allTests = deeper.append(tests, true);
        AnalysisEnvelope ran = orchestrator.run(new WorkflowRequest(repo, epoch.commit(), WORKFLOW, budget,
                timeout, List.of(batch("callers", allCallers, EvidenceCategory.CALLER, epoch.commit(), im, fanOutIds,
                                initial, distance),
                        batch("tests", allTests, EvidenceCategory.TEST_REF, epoch.commit(), im, testPotential, initial,
                                distance),
                        batch("type_refs", typeRefs, EvidenceCategory.TYPE_REF, epoch.commit(), im, typeOnly, initial,
                                Map.of()),
                        batch("via_interface", via, EvidenceCategory.VIA_INTERFACE, epoch.commit(), im, null, initial,
                                Map.of()))));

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
            int total = cat == EvidenceCategory.CALLER ? allCallers.size()
                    : cat == EvidenceCategory.TEST_REF ? allTests.size()
                    : cat == EvidenceCategory.TYPE_REF ? typeRefs.size() : via.size();
            if (byStep.containsKey(step) && total > PERSIST_CAP) {
                unpersisted.add(new OmittedEntry(cat.wire() + "_unpersisted", total - PERSIST_CAP, List.of()));
            }
        }

        List<Evidence> candidates = EvidenceRanker.globalOrder(
                evidence.stream().filter(Evidence::includedInInitialResponse).toList());
        ImpactCertainty certainty = proj.certainty(im, pendingReopen, impact.worstIncomingCertainty(symbolId, graph));
        String targetUri = SymbolUri.fromId(symbolId);
        Set<Limitation> base = new LinkedHashSet<>(ExplainSymbolService.withParserUnreachable(ran.limitations(),
                catalog, repo));
        base.addAll(proj.limitations());
        Map<String, Object> detail = im.ambiguousOverload()
                ? ImpactProjection.ambiguityDetail(fanOut) : Map.of();
        AnalysisEnvelope fitted = EnvelopeFitter.fit(candidates.size(), budget, tokenizer, (k, used) -> {
            List<Evidence> shown = candidates.subList(0, k);
            List<OmittedEntry> omitted = omitted(evidence, shown, unpersisted);
            boolean degraded = !omitted.isEmpty() || proj.degraded() || ran.status() != AnalysisStatus.COMPLETE;
            AnalysisStatus status = ran.status() == AnalysisStatus.FAILED ? AnalysisStatus.FAILED
                    : degraded ? AnalysisStatus.PARTIAL : AnalysisStatus.COMPLETE;
            int omittedCount = omitted.stream().mapToInt(OmittedEntry::count).sum();
            Sufficiency sufficiency = Sufficiency.of(1, shown.size(), shown.size() + omittedCount,
                    omittedCount, List.copyOf(base), false);
            return AnalysisEnvelope.builder().analysisId(ran.analysisId()).repoId(repo)
                    .repoRevision(epoch.commit()).status(status).snapshotId(snapshotId)
                    .payload(new AnalyzeImpactPayload(verbosity == Verbosity.FULL ? targetUri : null,
                            shown.stream().map(e -> EvidenceView.row(e, verbosity, epoch.commit())).toList(),
                            AnalyzeImpactPayload.wire(certainty), im.ambiguousOverload(), im.capabilityNote(),
                            im.callers().size(), endpoints))
                    .tokensUsed(used).tokenBudget(budget).omitted(omitted).limitations(List.copyOf(base))
                    .limitationDetails(detail).sufficiency(sufficiency).build();
        }, k -> k == 0 ? -1 : contentOf(candidates.subList(0, k), verbosity, targetUri), overheadCeiling);

        int shownCount = ((AnalyzeImpactPayload) fitted.payload()).evidence().size();
        List<Evidence> shown = candidates.subList(0, shownCount);
        int content = contentOf(shown, verbosity, targetUri);
        AnalysisEnvelope result = fitted;
        Set<String> shownIds = shown.stream().map(Evidence::evidenceId).collect(Collectors.toSet());
        List<Evidence> persisted = evidence.stream().map(e -> EvidenceAssembler.withId(
                e, e.evidenceId(), shownIds.contains(e.evidenceId()))).toList();
        persister.persist(new AnalysisResult(result.analysisId(), repo, epoch.commit(), WORKFLOW, budget,
                result.tokensUsed(), result.omitted(), result.limitations(), Instant.now().plus(ttl), persisted));
        metricsRecorder.record(new AnalysisMetric(result.analysisId(), WORKFLOW, result.tokensUsed(), content,
                shown.size(), result.omitted().stream().mapToInt(OmittedEntry::count).sum()));
        workflowLedger.record("analyze_impact", repo, result.tokensUsed(), shown);
        SnapshotParityCheck parity = context.parity();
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
        Set<String> shownIds = shown.stream().map(Evidence::evidenceId).collect(Collectors.toSet());
        List<OmittedEntry> out = new ArrayList<>();
        for (EvidenceCategory cat : List.of(EvidenceCategory.CALLER, EvidenceCategory.TEST_REF,
                EvidenceCategory.TYPE_REF, EvidenceCategory.VIA_INTERFACE)) {
            List<String> ids = all.stream().filter(e -> e.category() == cat)
                    .map(Evidence::evidenceId).filter(id -> !shownIds.contains(id)).toList();
            if (!ids.isEmpty()) {
                out.add(listed(cat.wire(), ids));
            }
        }
        out.addAll(unpersisted);
        return out;
    }

    /** S5.36: at most {@link #LISTED_IDS} ids; a contiguous rest is given as an {@code eA..eB} range. */
    static OmittedEntry listed(String category, List<String> ids) {
        if (ids.size() <= LISTED_IDS) {
            return new OmittedEntry(category, ids.size(), ids);
        }
        List<String> rest = ids.subList(LISTED_IDS, ids.size());
        int first = ordinal(rest.get(0));
        int last = ordinal(rest.get(rest.size() - 1));
        if (first < 0 || last - first + 1 != rest.size()) {
            return new OmittedEntry(category, ids.size(), ids);
        }
        return new OmittedEntry(category, ids.size(), ids.subList(0, LISTED_IDS), "e" + first + "..e" + last);
    }

    private static int ordinal(String evidenceId) {
        try {
            return evidenceId.startsWith("e") ? Integer.parseInt(evidenceId.substring(1)) : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** S5.28 part 3: tests named after the target that do not call it (potential rows); not inherited by members. */
    private List<String> nominalTests(String symbolId, List<String> callingTests) {
        DigestStore digests = context.digests();
        if (digests == null) {
            return List.of();
        }
        return digests.relationshipSources(CodeEdge.TESTS, List.of(symbolId)).stream()
                .filter(t -> callingTests.stream().noneMatch(c -> c.equals(t) || c.startsWith(t + "#"))).toList();
    }

    /** Routes the target exposes; for a type, the routes of its members (S5.28 part 3). */
    private List<String> endpointsOf(String symbolId) {
        DigestStore digests = context.digests();
        if (digests == null) {
            return List.of();
        }
        List<String> ids = new ArrayList<>(List.of(symbolId));
        String[] parts = symbolId.split(":", 3);
        if (parts.length == 3 && !parts[2].contains("#")) {
            digests.symbolsInFile(parts[0], parts[1]).stream().map(Symbol::id)
                    .filter(id -> id.startsWith(symbolId + "#")).forEach(ids::add);
        }
        return digests.endpointsOf(ids).values().stream().flatMap(List::stream).distinct().sorted().toList();
    }

    /** Symbols reached beyond distance 1, with their distance and whether they are tests. */
    private record Deeper(Map<String, Integer> distance, Map<String, Boolean> isTest) {
        static final Deeper NONE = new Deeper(Map.of(), Map.of());

        List<String> append(List<String> direct, boolean tests) {
            if (distance.isEmpty()) {
                return direct;
            }
            List<String> out = new ArrayList<>(direct);
            distance.keySet().stream().filter(id -> isTest.getOrDefault(id, false) == tests).forEach(out::add);
            return out;
        }
    }

    /** Callers of callers up to {@code depth} (S5.36): smallest distance wins, cycles stop, per-level cap. */
    private Deeper transitive(String target, List<String> direct, int depth, GraphReader graph) {
        DigestStore digests = context.digests();
        GraphReader reader = graph != null ? graph : digests == null ? null : GraphReaders.global(digests);
        if (reader == null) {
            return Deeper.NONE;
        }
        Map<String, Integer> distance = new LinkedHashMap<>();
        Map<String, Boolean> isTest = new HashMap<>();
        Set<String> seen = new HashSet<>(direct);
        seen.add(target);
        List<String> frontier = direct;
        for (int d = 2; d <= depth && !frontier.isEmpty(); d++) {
            GraphReader.Incoming in = reader.incoming(frontier);
            List<String> next = new ArrayList<>();
            for (String f : frontier) {
                Set<String> testsOfF = Set.copyOf(in.tests().getOrDefault(f, List.of()));
                List<String> sources = new ArrayList<>(in.callers().getOrDefault(f, List.of()));
                sources.addAll(testsOfF);
                for (String c : sources) {
                    if (next.size() < PER_DEPTH_CAP && seen.add(c)) {
                        next.add(c);
                        distance.put(c, d);
                        isTest.put(c, testsOfF.contains(c));
                    }
                }
            }
            frontier = next;
        }
        return new Deeper(distance, isTest);
    }

    @SafeVarargs
    private static List<String> distinct(List<String>... lists) {
        Set<String> out = new LinkedHashSet<>();
        for (List<String> l : lists) {
            out.addAll(l);
        }
        return List.copyOf(out);
    }

    /** Ranks on metadata, reads content only for the {@code shown} first rows; the rest persist deferred (S1.18). */
    private WorkflowStep batch(String name, List<String> ids, EvidenceCategory category, String revision, Impact im,
                               Set<String> fanOut, int shown, Map<String, Integer> distance) {
        return new WorkflowStep(name, Limitation.INDEX_PARTIAL, () -> {
            List<String> capped = ids.size() <= PERSIST_CAP ? ids : ids.subList(0, PERSIST_CAP);
            List<Evidence> stubs = assembler.stubs(capped, category, revision).stream()
                    .map(e -> e.withDistance(distance.getOrDefault(SymbolUri.toId(e.subjectUri()), 1))).toList();
            return assembler.materializeFirst(EvidenceRanker.rankDrafts(stubs, im, fanOut), shown);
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
