package io.github.vedmider.dylext.application;

import org.springframework.util.function.SingletonSupplier;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Finding;
import io.github.vedmider.dylext.domain.analysis.Freshness;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.ReviewChangePayload;
import io.github.vedmider.dylext.domain.analysis.ReviewChangePayload.Rejected;
import io.github.vedmider.dylext.domain.analysis.ReviewChangePayload.RuleCoverage;
import io.github.vedmider.dylext.domain.analysis.SymbolUri;
import io.github.vedmider.dylext.domain.analysis.UuidV7;
import io.github.vedmider.dylext.domain.model.ChangeSet;
import io.github.vedmider.dylext.domain.model.ChangeSet.ChangedFile;
import io.github.vedmider.dylext.domain.model.ChangeSet.SymbolChange;
import io.github.vedmider.dylext.domain.model.Digest;
import io.github.vedmider.dylext.domain.model.EpochRef;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.model.SnapshotSymbol;
import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.port.in.ChangeSetUseCase;
import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.GraphReader;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import io.github.vedmider.dylext.domain.port.out.Tokenizer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Post-edit review: built-in graph rules + submitted findings, all validated against the ChangeSet (S4.2). */
@Service
public class ReviewChangeService implements ReviewChangeUseCase {

    static final String WORKFLOW = "review_change";
    static final String PR_WORKFLOW = "review_pull_request";
    static final String CALLERS_RULE = "dylext.callers_not_updated";
    static final String UNTESTED_RULE = "dylext.untested_change";
    static final String OVERRIDE_RULE = "dylext.override_contract";
    static final String ENDPOINT_RULE = "dylext.endpoint_changed";
    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 100;
    private static final int MAX_CALLER_ROWS = 20;
    private static final Set<String> BREAKING = Set.of("signature_changed", "renamed", "removed");
    private static final Set<String> CODE_CHANGES = Set.of("added", "signature_changed", "body_changed", "renamed");
    private static final Set<String> TYPES = Set.of("CLASS", "INTERFACE", "ENUM", "RECORD");
    private static final List<String> SEVERITIES = List.of("high", "medium", "low", "info");

    private final ChangeSetUseCase changeSets;
    private final DigestStore digests;
    private final SnapshotStore snapshots;
    private final RetrieveUseCase retrieve;
    private final RepoCatalogUseCase catalog;
    private final Tokenizer tokenizer;
    private final AnalysisPersister persister;
    private final Duration ttl;
    private final WorkflowLedger workflowLedger;
    private final MetricsRecorder metricsRecorder;
    private final Supplier<ImpactUseCase> impacts;
    private final ReviewRuleResolver rules;
    private final io.github.vedmider.dylext.domain.port.out.VcsClient vcs;

    public ReviewChangeService(ChangeSetUseCase changeSets, DigestStore digests, SnapshotStore snapshots,
                               RetrieveUseCase retrieve, RepoCatalogUseCase catalog, Tokenizer tokenizer,
                               AnalysisStore store, ReviewRuleResolver rules,
                               io.github.vedmider.dylext.domain.port.out.VcsClient vcs,
                               io.github.vedmider.dylext.domain.port.out.DiagnosticsPort diagnostics,
                               WorkflowContext context, ObjectProvider<ImpactUseCase> impacts,
                               @Value("${dylext.analysis.ttl:PT24H}") Duration ttl,
                               @Value("${dylext.analysis.ring-size:1000}") int ringSize) {
        this.changeSets = changeSets;
        this.digests = digests;
        this.snapshots = snapshots;
        this.retrieve = retrieve;
        this.catalog = catalog;
        this.tokenizer = tokenizer;
        this.persister = new AnalysisPersister(store, ringSize);
        this.ttl = ttl;
        this.rules = rules;
        this.vcs = vcs;
        this.diagnostics = diagnostics;
        this.workflowLedger = new WorkflowLedger(context::ledger, retrieve);
        this.metricsRecorder = new MetricsRecorder(context::metrics);
        this.impacts = SingletonSupplier.of(impacts::getIfAvailable);
    }

    private final io.github.vedmider.dylext.domain.port.out.DiagnosticsPort diagnostics;

    /** The call graph at a revision plus a way to describe its symbols as evidence. */
    private record Base(GraphReader graph, Function<String, String> describe) {
    }

    @Override
    public AnalysisEnvelope review(Request request) {
        String repo = request.repo();
        List<Finding> candidates = request.findings();
        List<String> checkedRules = request.checkedRules();
        int limit = request.limit();
        ChangeSet cs = request.changesetId() != null && !request.changesetId().isBlank()
                ? changeSets.find(request.changesetId()).filter(c -> c.repo().equals(repo))
                        .orElseThrow(() -> new java.util.NoSuchElementException("unknown or expired changesetId: "
                                + request.changesetId() + " - call change_set again"))
                : request.pullRequest()
                ? changeSets.buildPullRequest(repo, request.baseRef(), request.headRef())
                : changeSets.build(repo, request.mode(), request.commit());
        String workflow = request.pullRequest() ? PR_WORKFLOW : WORKFLOW;
        String root = digests.repoRoot(repo).orElse(null);
        String rulesRevision = request.pullRequest() ? vcs.resolve(root, request.baseRef()) : cs.headRevision();
        Optional<Base> base = baseGraph(repo, cs.baseRevision());
        String revision = cs.headRevision() != null ? cs.headRevision()
                : cs.baseRevision() != null ? cs.baseRevision() : EpochRef.UNINDEXED;
        Set<String> touched = new LinkedHashSet<>();
        cs.changedFiles().forEach(f -> f.symbols().forEach(s -> {
            if (s.beforeId() != null) {
                touched.add(s.beforeId());
            }
            if (s.afterId() != null) {
                touched.add(s.afterId());
            }
        }));

        List<Evidence> evidence = new ArrayList<>();
        List<Finding> raw = new ArrayList<>();
        List<RuleCoverage> coverage = new ArrayList<>();
        coverage.add(callersRule(repo, cs, base, touched, revision, evidence, raw));
        coverage.add(untestedRule(repo, root, cs, base, revision, evidence, raw));
        coverage.add(overrideRule(repo, cs, touched, revision, evidence, raw));
        coverage.add(endpointRule(repo, cs, revision, evidence, raw));

        List<Finding> submitted = candidates == null ? List.of() : candidates;
        for (Finding c : submitted) {
            if (c.ruleId() == null || c.ruleId().isBlank()) {
                throw new IllegalArgumentException("each finding needs a ruleId");
            }
        }
        Set<String> reported = new LinkedHashSet<>(checkedRules == null ? List.of() : checkedRules);
        submitted.forEach(c -> reported.add(c.ruleId()));
        List<ReviewChangePayload.RuleView> handOff = new ArrayList<>();
        Map<String, RuleCoverage> repoRules = repoRules(repo, cs, rulesRevision, reported, raw, handOff,
                request.includeIgnoredRules());
        List<ReviewChangePayload.PolicyChange> proposed = request.pullRequest()
                ? proposedPolicy(root, cs, rulesRevision) : List.of();
        raw.addAll(submitted);
        Map<String, RuleCoverage> tools = new LinkedHashMap<>();
        List<Limitation> limitations = new ArrayList<>();
        diagnosticsInto(repo, cs, request, raw, tools, limitations);
        Map<String, Integer> submittedRules = new LinkedHashMap<>();
        submitted.forEach(c -> {
            if (!repoRules.containsKey(c.ruleId())) {
                submittedRules.putIfAbsent(c.ruleId(), 0);
            }
        });

        List<Finding> verified = new ArrayList<>();
        List<Rejected> rejected = new ArrayList<>();
        for (Finding f : raw) {
            String reason = rejection(f, cs, touched);
            if (reason == null) {
                verified.add(f);
            } else {
                rejected.add(new Rejected(f.ruleId(), f.path(), f.startLine(), reason));
            }
        }
        List<Finding> merged = dedup(verified);
        merged.sort(Comparator.comparingInt((Finding f) -> severityRank(f.severity()))
                .thenComparing(f -> Objects.toString(f.path(), "")).thenComparingInt(Finding::startLine));

        List<Finding> numbered = new ArrayList<>();
        int n = 1;
        for (Finding f : merged) {
            List<String> ids = new ArrayList<>(f.evidenceIds());
            if (ids.isEmpty()) {
                String eid = "e" + (evidence.size() + 1);
                evidence.add(diagnostic(eid, repo, f, revision, providerOf(f, tools)));
                ids.add(eid);
            }
            numbered.add(f.with("f" + n++, Finding.VERIFIED, ids));
            if (submittedRules.containsKey(f.ruleId())) {
                submittedRules.merge(f.ruleId(), 1, Integer::sum);
            }
        }
        Map<String, Long> perRule = numbered.stream().collect(java.util.stream.Collectors.groupingBy(Finding::ruleId,
                java.util.stream.Collectors.counting()));
        repoRules.forEach((id, c) -> coverage.add(new RuleCoverage(id, c.status(), c.reason(),
                perRule.getOrDefault(id, 0L).intValue())));
        tools.forEach((id, c) -> coverage.add(new RuleCoverage(id, c.status(), c.reason(), (int) numbered.stream()
                .filter(f -> id.startsWith("diagnostics:") && f.ruleId().startsWith(id.substring(12) + ":")).count())));
        submittedRules.forEach((rule, count) -> coverage.add(
                new RuleCoverage(rule, RuleCoverage.APPLIED, null, count)));

        int cap = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        List<Finding> shown = numbered.subList(0, Math.min(cap, numbered.size()));
        Set<String> shownEvidence = new LinkedHashSet<>();
        shown.forEach(f -> shownEvidence.addAll(f.evidenceIds()));
        List<Evidence> persisted = evidence.stream()
                .map(e -> EvidenceAssembler.withId(e, e.evidenceId(), shownEvidence.contains(e.evidenceId())))
                .toList();

        boolean unreachable = cs.changedFiles().stream().anyMatch(f -> "parser_unreachable".equals(f.unmapped()));
        if (unreachable) {
            limitations.add(Limitation.PARSER_UNREACHABLE);
        }
        boolean unable = coverage.stream().anyMatch(c -> RuleCoverage.UNABLE.equals(c.status())
                && !RuleCoverage.AGENT_REQUIRED.equals(c.reason()));
        List<io.github.vedmider.dylext.domain.analysis.OmittedEntry> omitted = numbered.size() > shown.size()
                ? List.of(new io.github.vedmider.dylext.domain.analysis.OmittedEntry("finding",
                        numbered.size() - shown.size(), List.of()))
                : List.of();
        ReviewChangePayload payload = new ReviewChangePayload(cs.changesetId(), cs.mode(), cs.baseRevision(),
                cs.headRevision(), cs.changedFiles().size(), cs.affectedSymbolIds().size(), shown, rejected, handOff,
                coverage, proposed);
        AnalysisEnvelope draft = AnalysisEnvelope.builder().analysisId(UuidV7.generate().toString()).repoId(repo)
                .repoRevision(revision)
                .status(unable || unreachable || !omitted.isEmpty() ? AnalysisStatus.PARTIAL : AnalysisStatus.COMPLETE)
                .payload(payload).omitted(omitted).limitations(limitations).build();
        int used = EnvelopeFitter.measure(draft, tokenizer);
        AnalysisEnvelope result = AnalysisEnvelope.builder().analysisId(draft.analysisId()).repoId(repo)
                .repoRevision(revision).status(draft.status()).payload(payload).tokensUsed(used)
                .omitted(omitted).limitations(limitations).build();
        persister.persist(new AnalysisResult(result.analysisId(), repo, revision, workflow, 0, used, omitted,
                limitations, Instant.now().plus(ttl), persisted));
        workflowLedger.record(workflow, repo, used, persisted.stream()
                .filter(e -> e.category() == EvidenceCategory.CALLER).toList());
        int content = persisted.stream().mapToInt(Evidence::tokenCost).sum();
        metricsRecorder.record(new io.github.vedmider.dylext.domain.analysis.AnalysisMetric(result.analysisId(),
                workflow, used, Math.min(content, used), persisted.size(), omitted.stream()
                .mapToInt(io.github.vedmider.dylext.domain.analysis.OmittedEntry::count).sum()));   // S5.22
        return result;
    }

    @Override
    public java.util.Optional<Map<String, Object>> rule(String repo, String ruleId) {
        String root = digests.repoRoot(repo).orElseThrow(() -> new java.util.NoSuchElementException(
                "repo not indexed: " + repo + " - call index {repo, root} first"));
        return rules.discover(root, null, true).stream().filter(r -> r.ruleId().equals(ruleId)).findFirst().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ruleId", r.ruleId());
            m.put("source", r.source());
            m.put("text", r.fullText());
            m.put("severity", r.severity());
            if (r.forbid() != null) {
                m.put("forbid", r.forbid());
            }
            m.put("localOnly", r.localOnly());
            if (r.linkedText() != null) {
                m.put("linkedText", r.linkedText());
            }
            return m;
        });
    }

    /** Coverage (counts filled later) per repo rule; checkable hits go to {@code raw}, prose to {@code handOff}. */
    private Map<String, RuleCoverage> repoRules(String repo, ChangeSet cs, String rulesRevision, Set<String> reported,
                                                List<Finding> raw, List<ReviewChangePayload.RuleView> handOff,
                                                boolean includeIgnored) {
        String root = digests.repoRoot(repo).orElse(null);
        List<io.github.vedmider.dylext.domain.model.ReviewRule> all = root == null ? List.of()
                : rules.discover(root, rulesRevision, includeIgnored);
        List<String> changed = cs.changedFiles().stream()
                .map(f -> f.newPath() != null ? f.newPath() : f.oldPath()).toList();
        Map<String, List<io.github.vedmider.dylext.domain.model.ReviewRule>> byId = new LinkedHashMap<>();
        all.forEach(r -> byId.computeIfAbsent(r.ruleId(), k -> new ArrayList<>()).add(r));
        Map<String, RuleCoverage> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<io.github.vedmider.dylext.domain.model.ReviewRule>> e : byId.entrySet()) {
            List<io.github.vedmider.dylext.domain.model.ReviewRule> applicable = e.getValue().stream()
                    .filter(r -> changed.stream().anyMatch(p -> ReviewRuleResolver.applies(r, p))).toList();
            if (applicable.isEmpty()) {
                out.put(e.getKey(), new RuleCoverage(e.getKey(), RuleCoverage.NOT_APPLICABLE, null, 0));
                continue;
            }
            io.github.vedmider.dylext.domain.model.ReviewRule rule = applicable.stream()
                    .max(Comparator.comparingInt(io.github.vedmider.dylext.domain.model.ReviewRule::specificity)
                            .thenComparing(io.github.vedmider.dylext.domain.model.ReviewRule::source))
                    .orElseThrow();
            List<String> others = applicable.stream().filter(r -> r != rule && !r.text().equals(rule.text()))
                    .map(io.github.vedmider.dylext.domain.model.ReviewRule::source).distinct().toList();
            List<String> files = changed.stream().filter(p -> ReviewRuleResolver.applies(rule, p)).toList();
            String status = RuleCoverage.APPLIED;
            String reason = null;
            if (rule.checkable()) {
                java.util.regex.Pattern regex;
                try {
                    regex = java.util.regex.Pattern.compile(rule.forbid());
                    raw.addAll(forbidden(root, cs, rule, regex, files));
                } catch (java.util.regex.PatternSyntaxException bad) {
                    status = RuleCoverage.UNABLE;
                    reason = "invalid forbid regex";
                }
            } else {
                handOff.add(new ReviewChangePayload.RuleView(rule.ruleId(), rule.source(), rule.text(),
                        files.subList(0, Math.min(5, files.size())), rule.truncated(), rule.localOnly(),
                        rule.linkedText()));
                if (!reported.contains(rule.ruleId())) {
                    status = RuleCoverage.UNABLE;
                    reason = RuleCoverage.AGENT_REQUIRED;
                }
            }
            if (!rule.missingReferences().isEmpty()) {
                status = RuleCoverage.MISSING_REFERENCE;
                reason = "missing " + String.join(", ", rule.missingReferences());
            }
            if (!others.isEmpty()) {
                status = RuleCoverage.CONFLICT;
                reason = "using " + rule.source() + "; also defined in " + String.join(", ", others);
            }
            out.put(e.getKey(), new RuleCoverage(e.getKey(), status, reason, 0));
        }
        return out;
    }

    /** Rules the PR adds, removes or modifies relative to the trusted base; none when no rule file changed. */
    private List<ReviewChangePayload.PolicyChange> proposedPolicy(String root, ChangeSet cs, String baseRev) {
        boolean touched = cs.changedFiles().stream().anyMatch(f -> ReviewRuleResolver.isRuleFile(f.newPath())
                || ReviewRuleResolver.isRuleFile(f.oldPath()));
        if (!touched || root == null) {
            return List.of();
        }
        Map<String, io.github.vedmider.dylext.domain.model.ReviewRule> base = byId(rules.discover(root, baseRev));
        Map<String, io.github.vedmider.dylext.domain.model.ReviewRule> head =
                byId(rules.discover(root, cs.headRevision()));
        List<ReviewChangePayload.PolicyChange> out = new ArrayList<>();
        head.forEach((id, h) -> {
            io.github.vedmider.dylext.domain.model.ReviewRule b = base.get(id);
            if (b == null) {
                out.add(new ReviewChangePayload.PolicyChange(id, h.source(), "added", h.text()));
            } else if (!sameRule(b, h)) {
                out.add(new ReviewChangePayload.PolicyChange(id, h.source(), "modified", h.text()));
            }
        });
        base.forEach((id, b) -> {
            if (!head.containsKey(id)) {
                out.add(new ReviewChangePayload.PolicyChange(id, b.source(), "removed", b.text()));
            }
        });
        return out;
    }

    private static Map<String, io.github.vedmider.dylext.domain.model.ReviewRule> byId(
            List<io.github.vedmider.dylext.domain.model.ReviewRule> list) {
        Map<String, io.github.vedmider.dylext.domain.model.ReviewRule> m = new LinkedHashMap<>();
        list.forEach(r -> m.merge(r.ruleId(), r, (a, b) -> a.specificity() >= b.specificity() ? a : b));
        return m;
    }

    private static boolean sameRule(io.github.vedmider.dylext.domain.model.ReviewRule a,
                                    io.github.vedmider.dylext.domain.model.ReviewRule b) {
        return a.text().equals(b.text()) && Objects.equals(a.scopeDir(), b.scopeDir()) && a.globs().equals(b.globs())
                && Objects.equals(a.forbid(), b.forbid()) && a.severity().equals(b.severity());
    }

    private List<Finding> forbidden(String root, ChangeSet cs, io.github.vedmider.dylext.domain.model.ReviewRule rule,
                                    java.util.regex.Pattern regex, List<String> files) {
        List<Finding> out = new ArrayList<>();
        for (ChangedFile f : cs.changedFiles()) {
            if (f.newPath() == null || !files.contains(f.newPath()) || "binary".equals(f.unmapped())) {
                continue;
            }
            String text = vcs.readFile(root, cs.headRevision(), f.newPath());
            if (text == null) {
                continue;
            }
            List<String> lines = text.lines().toList();
            boolean multiLine = rule.forbid().contains("(?s)") || rule.forbid().contains("\\n")
                    || rule.forbid().contains("\\s");
            for (var h : f.hunks()) {
                int end = Math.min(h.newStart() + h.newCount(), lines.size() + 1);
                if (multiLine && h.newCount() > 0 && h.newStart() >= 1) {
                    // S5.22: a pattern that spans lines is matched against the hunk's added lines joined
                    String hunk = String.join("\n", lines.subList(h.newStart() - 1, end - 1));
                    java.util.regex.Matcher m = regex.matcher(hunk);
                    while (out.size() < 50 && m.find()) {
                        int line = h.newStart() + (int) hunk.substring(0, m.start()).chars().filter(c -> c == '\n').count();
                        int last = h.newStart() + (int) hunk.substring(0, m.end()).chars().filter(c -> c == '\n').count();
                        out.add(new Finding(null, rule.ruleId(), rule.severity(), f.newPath(), line, last, "new", null,
                                rule.ruleId() + ": " + rule.text(), null, null, 0.9));
                    }
                    continue;
                }
                for (int line = h.newStart(); line < end; line++) {
                    if (out.size() < 50 && regex.matcher(lines.get(line - 1)).find()) {
                        out.add(new Finding(null, rule.ruleId(), rule.severity(), f.newPath(), line, line, "new", null,
                                rule.ruleId() + ": " + rule.text(), null, null, 0.9));
                    }
                }
            }
        }
        return out;
    }

    private RuleCoverage callersRule(String repo, ChangeSet cs, Optional<Base> base, Set<String> touched,
                                     String revision, List<Evidence> evidence, List<Finding> out) {
        List<Map.Entry<ChangedFile, SymbolChange>> relevant = changes(cs, s -> BREAKING.contains(s.symbolChange()));
        if (relevant.isEmpty()) {
            return new RuleCoverage(CALLERS_RULE, RuleCoverage.NOT_APPLICABLE, "no signature change, rename or removal",
                    0);
        }
        if (base.isEmpty()) {
            return headIndexed(repo, cs) ? callersByName(repo, cs, relevant, touched, revision, evidence, out)
                    : unable(CALLERS_RULE, cs);
        }
        GraphReader graph = base.get().graph();
        int found = 0;
        for (Map.Entry<ChangedFile, SymbolChange> e : relevant) {
            SymbolChange s = e.getValue();
            List<String> ids = new ArrayList<>(List.of(s.beforeId()));
            if (TYPES.contains(s.kind()) && e.getKey().oldPath() != null) {
                graph.symbolIdsInFile(repo, e.getKey().oldPath()).stream()
                        .filter(id -> id.startsWith(s.beforeId() + "#")).forEach(ids::add);
            }
            GraphReader.Incoming in = graph.incoming(ids);
            Set<String> callers = new LinkedHashSet<>();
            ids.forEach(id -> callers.addAll(in.callersOf(id)));
            callers.removeAll(ids);
            callers.removeAll(touched);
            found += interfaceUsers(repo, cs, e, graph, callers, touched, revision, evidence, out);
            if (callers.isEmpty()) {
                continue;
            }
            found++;
            boolean removed = "removed".equals(s.symbolChange());
            String path = removed ? e.getKey().oldPath() : e.getKey().newPath();
            List<String> evidenceIds = new ArrayList<>();
            evidenceIds.add(addHunk(evidence, repo, path, s, revision));
            for (String caller : callers.stream().limit(MAX_CALLER_ROWS).toList()) {
                String eid = "e" + (evidence.size() + 1);
                evidence.add(new Evidence(eid, EvidenceCategory.CALLER, SymbolUri.fromId(caller), pathOf(repo, caller),
                        0, 0, cs.baseRevision(), "dylext_ast", Freshness.VERIFIED,
                        base.get().describe().apply(caller), 0, false));
                evidenceIds.add(eid);
            }
            out.add(new Finding(null, CALLERS_RULE, "high", path, s.startLine(), s.endLine(), removed ? "old" : "new",
                    removed ? s.beforeId() : s.afterId(),
                    callers.size() + " caller(s) of " + s.name() + " not updated by this change (" + s.symbolChange()
                            + ")", evidenceIds, null, 0.9));
        }
        return new RuleCoverage(CALLERS_RULE, RuleCoverage.APPLIED, null, found);
    }

    private RuleCoverage untestedRule(String repo, String root, ChangeSet cs, Optional<Base> base, String revision,
                                      List<Evidence> evidence, List<Finding> out) {
        List<Map.Entry<ChangedFile, SymbolChange>> relevant = changes(cs, s -> CODE_CHANGES.contains(s.symbolChange())
                && ("METHOD".equals(s.kind()) || "CONSTRUCTOR".equals(s.kind())));
        relevant.removeIf(e -> isTest(e.getKey().newPath()));
        if (relevant.isEmpty()) {
            return new RuleCoverage(UNTESTED_RULE, RuleCoverage.NOT_APPLICABLE, "no changed method outside test code",
                    0);
        }
        List<String> addedTestLines = addedTestLines(root, cs);
        relevant.removeIf(e -> calledFrom(addedTestLines, e.getValue().name()));
        if (relevant.isEmpty()) {
            return new RuleCoverage(UNTESTED_RULE, RuleCoverage.APPLIED, "covered_by_changed_test", 0);
        }
        boolean needsBase = relevant.stream().anyMatch(e -> e.getValue().beforeId() != null);
        boolean headBased = needsBase && base.isEmpty();
        if (headBased && !headIndexed(repo, cs)) {
            return unable(UNTESTED_RULE, cs);
        }
        GraphReader head = headBased ? GraphReaders.global(digests) : null;
        int found = 0;
        for (Map.Entry<ChangedFile, SymbolChange> e : relevant) {
            SymbolChange s = e.getValue();
            if (headBased && s.afterId() != null
                    && !head.incoming(List.of(s.afterId())).testsFor(s.afterId()).isEmpty()) {
                continue;
            }
            if (!headBased && s.beforeId() != null
                    && !base.get().graph().incoming(List.of(s.beforeId())).testsFor(s.beforeId()).isEmpty()) {
                continue;
            }
            found++;
            boolean added = "added".equals(s.symbolChange());
            String path = e.getKey().newPath();
            out.add(new Finding(null, UNTESTED_RULE, added ? "low" : "medium", path, s.startLine(), s.endLine(), "new",
                    s.afterId(), s.name() + " changed (" + s.symbolChange() + ") and no test references it",
                    List.of(addHunk(evidence, repo, path, s, revision)), null, added ? 0.5 : 0.7));
        }
        return new RuleCoverage(UNTESTED_RULE, RuleCoverage.APPLIED,
                headBased ? "base graph unavailable; head-based" : null, found);
    }

    /** S5.28 part 3: a breaking change to an overriding or overridden method. */
    private RuleCoverage overrideRule(String repo, ChangeSet cs, Set<String> touched, String revision,
                                      List<Evidence> evidence, List<Finding> out) {
        List<Map.Entry<ChangedFile, SymbolChange>> relevant = changes(cs, s -> BREAKING.contains(s.symbolChange())
                && "METHOD".equals(s.kind()) && s.beforeId() != null);
        if (relevant.isEmpty()) {
            return new RuleCoverage(OVERRIDE_RULE, RuleCoverage.NOT_APPLICABLE,
                    "no method signature change, rename or removal", 0);
        }
        int found = 0;
        for (Map.Entry<ChangedFile, SymbolChange> e : relevant) {
            SymbolChange s = e.getValue();
            boolean removed = "removed".equals(s.symbolChange());
            String path = removed ? e.getKey().oldPath() : e.getKey().newPath();
            String side = removed ? "old" : "new";
            String symbol = removed ? s.beforeId() : s.afterId();
            if (s.relationshipsBefore().stream().anyMatch(r -> r.startsWith("@overrides:"))) {
                found++;
                out.add(new Finding(null, OVERRIDE_RULE, "medium", path, s.startLine(), s.endLine(), side, symbol,
                        s.name() + " overrides a supertype method; this change (" + s.symbolChange()
                                + ") breaks the override", List.of(addHunk(evidence, repo, path, s, revision)), null,
                        0.8));
            }
            String symbolPath = s.beforeId().substring(s.beforeId().indexOf(':', s.beforeId().indexOf(':') + 1) + 1);
            int hash = symbolPath.indexOf('#');
            if (hash < 0) {
                continue;
            }
            List<String> overriders = digests.overriders(repo, s.name(), symbolPath.substring(0, hash)).stream()
                    .filter(o -> !touched.contains(o) && !o.equals(s.beforeId()) && !o.equals(s.afterId())).toList();
            if (overriders.isEmpty()) {
                continue;
            }
            found++;
            List<String> evidenceIds = new ArrayList<>();
            evidenceIds.add(addHunk(evidence, repo, path, s, revision));
            for (String o : overriders.stream().limit(MAX_CALLER_ROWS).toList()) {
                String eid = "e" + (evidence.size() + 1);
                evidence.add(new Evidence(eid, EvidenceCategory.VIA_INTERFACE, SymbolUri.fromId(o), pathOf(repo, o),
                        0, 0, cs.baseRevision(), "dylext_ast", Freshness.VERIFIED, o, 0, false));
                evidenceIds.add(eid);
            }
            out.add(new Finding(null, OVERRIDE_RULE, "high", path, s.startLine(), s.endLine(), side, symbol,
                    overriders.size() + " overriding method(s) of " + s.name() + " not updated by this change ("
                            + s.symbolChange() + ")", evidenceIds, null, 0.9));
        }
        return new RuleCoverage(OVERRIDE_RULE, RuleCoverage.APPLIED, null, found);
    }

    /** S5.28 part 3: a route handler that was added, removed, re-routed or changed. */
    private RuleCoverage endpointRule(String repo, ChangeSet cs, String revision, List<Evidence> evidence,
                                      List<Finding> out) {
        List<Map.Entry<ChangedFile, SymbolChange>> relevant = changes(cs,
                s -> !routes(s.relationshipsBefore()).isEmpty() || !routes(s.relationshipsAfter()).isEmpty());
        if (relevant.isEmpty()) {
            return new RuleCoverage(ENDPOINT_RULE, RuleCoverage.NOT_APPLICABLE, "no route handler changed", 0);
        }
        for (Map.Entry<ChangedFile, SymbolChange> e : relevant) {
            SymbolChange s = e.getValue();
            List<String> before = routes(s.relationshipsBefore());
            List<String> after = routes(s.relationshipsAfter());
            boolean removed = "removed".equals(s.symbolChange());
            String path = removed ? e.getKey().oldPath() : e.getKey().newPath();
            String severity;
            String message;
            if (after.isEmpty()) {
                severity = "high";
                message = "route " + String.join(", ", before) + " removed (" + s.name() + ")";
            } else if (before.isEmpty()) {
                severity = "low";
                message = "new route " + String.join(", ", after) + " (" + s.name() + ")";
            } else if (!before.equals(after)) {
                severity = "high";
                message = "route changed: " + String.join(", ", before) + " -> " + String.join(", ", after);
            } else if (BREAKING.contains(s.symbolChange())) {
                severity = "medium";
                message = "handler of " + String.join(", ", after) + " changed its signature (" + s.name() + ")";
            } else {
                severity = "info";
                message = "handler of " + String.join(", ", after) + " changed (" + s.symbolChange() + ")";
            }
            out.add(new Finding(null, ENDPOINT_RULE, severity, path, s.startLine(), s.endLine(), removed ? "old" : "new",
                    removed ? s.beforeId() : s.afterId(), message, List.of(addHunk(evidence, repo, path, s, revision)),
                    null, 0.9));
        }
        return new RuleCoverage(ENDPOINT_RULE, RuleCoverage.APPLIED, null, relevant.size());
    }

    private static List<String> routes(List<String> relationships) {
        return relationships.stream().filter(r -> r.startsWith("@endpoint:")).map(r -> r.substring(10)).sorted()
                .toList();
    }

    /** S5.15: interface users of a changed method's owner type, as one potential finding. */
    private int interfaceUsers(String repo, ChangeSet cs, Map.Entry<ChangedFile, SymbolChange> e, GraphReader graph,
                               Set<String> direct, Set<String> touched, String revision, List<Evidence> evidence,
                               List<Finding> out) {
        SymbolChange s = e.getValue();
        ImpactUseCase impactUseCase = impacts.get();
        if (impactUseCase == null || !"METHOD".equals(s.kind()) || s.beforeId() == null
                || !("signature_changed".equals(s.symbolChange()) || "removed".equals(s.symbolChange()))
                || s.beforeId().indexOf('#') < 0) {
            return 0;
        }
        String typeId = s.beforeId().substring(0, s.beforeId().indexOf('#'));
        Set<String> users = new LinkedHashSet<>(impactUseCase.workflowImpact(typeId, 0, graph).viaInterface());
        users.removeAll(direct);
        users.removeAll(touched);
        users.removeIf(u -> u.startsWith(typeId + "#") || u.equals(typeId));
        if (users.isEmpty()) {
            return 0;
        }
        boolean removed = "removed".equals(s.symbolChange());
        String path = removed ? e.getKey().oldPath() : e.getKey().newPath();
        List<String> evidenceIds = new ArrayList<>();
        evidenceIds.add(addHunk(evidence, repo, path, s, revision));
        for (String user : users.stream().limit(MAX_CALLER_ROWS).toList()) {
            String eid = "e" + (evidence.size() + 1);
            evidence.add(new Evidence(eid, EvidenceCategory.VIA_INTERFACE, SymbolUri.fromId(user), pathOf(repo, user),
                    0, 0, cs.baseRevision(), "dylext_ast", Freshness.VERIFIED, user, 0, false));
            evidenceIds.add(eid);
        }
        String type = typeId.substring(Math.max(typeId.lastIndexOf('.'), typeId.lastIndexOf(':')) + 1);
        out.add(new Finding(null, CALLERS_RULE, "medium", path, s.startLine(), s.endLine(), removed ? "old" : "new",
                removed ? s.beforeId() : s.afterId(), users.size() + " interface user(s) of " + type
                        + " may be affected by " + s.name() + " (via_interface)", evidenceIds, null, 0.4));
        return 1;
    }

    /** S5.9: the head of the change is the clean indexed HEAD, so the live index describes it. */
    private boolean headIndexed(String repo, ChangeSet cs) {
        EpochRef epoch = catalog.epochFor(repo);
        return epoch != null && cs.headRevision() != null && cs.headRevision().equals(epoch.commit())
                && digests.worktreeFingerprint(repo).isEmpty();
    }

    /** S5.9 name fallback: callers at head that still call the old name with the old parameter count. */
    private RuleCoverage callersByName(String repo, ChangeSet cs, List<Map.Entry<ChangedFile, SymbolChange>> relevant,
                                       Set<String> touched, String revision, List<Evidence> evidence,
                                       List<Finding> out) {
        int found = 0;
        for (Map.Entry<ChangedFile, SymbolChange> e : relevant) {
            SymbolChange s = e.getValue();
            if (s.beforeId() == null || !("METHOD".equals(s.kind()) || "CONSTRUCTOR".equals(s.kind()))) {
                continue;
            }
            int oldArity = arity(s.beforeId());
            if ("signature_changed".equals(s.symbolChange()) && s.afterId() != null && arity(s.afterId()) == oldArity) {
                continue;
            }
            Set<String> callers = new LinkedHashSet<>(digests.callersByName(repo, simpleName(s.beforeId()), oldArity));
            callers.removeAll(touched);
            callers.remove(s.beforeId());
            if (callers.isEmpty()) {
                continue;
            }
            found++;
            boolean removed = "removed".equals(s.symbolChange());
            String path = removed ? e.getKey().oldPath() : e.getKey().newPath();
            List<String> evidenceIds = new ArrayList<>();
            evidenceIds.add(addHunk(evidence, repo, path, s, revision));
            for (String caller : callers.stream().limit(MAX_CALLER_ROWS).toList()) {
                String eid = "e" + (evidence.size() + 1);
                evidence.add(new Evidence(eid, EvidenceCategory.CALLER, SymbolUri.fromId(caller), pathOf(repo, caller),
                        0, 0, cs.headRevision(), "dylext_ast", Freshness.VERIFIED, describeLive(caller), 0, false));
                evidenceIds.add(eid);
            }
            out.add(new Finding(null, CALLERS_RULE, "high", path, s.startLine(), s.endLine(), removed ? "old" : "new",
                    removed ? s.beforeId() : s.afterId(),
                    callers.size() + " caller(s) of " + s.name() + " not updated by this change (" + s.symbolChange()
                            + ") (name-based)", evidenceIds, null, 0.5));
        }
        return new RuleCoverage(CALLERS_RULE, RuleCoverage.APPLIED, "base graph unavailable; name-based", found);
    }

    /** Parameter count of a symbol id's descriptor, ignoring commas inside generics. */
    static int arity(String id) {
        int open = id.lastIndexOf('(');
        int close = id.lastIndexOf(')');
        if (open < 0 || close <= open + 1) {
            return 0;
        }
        int n = 1;
        int depth = 0;
        for (char ch : id.substring(open + 1, close).toCharArray()) {
            if (ch == '<') {
                depth++;
            } else if (ch == '>') {
                depth--;
            } else if (ch == ',' && depth == 0) {
                n++;
            }
        }
        return n;
    }

    private static String simpleName(String id) {
        String path = id.substring(id.lastIndexOf(':') + 1);
        int paren = path.indexOf('(');
        String head = paren >= 0 ? path.substring(0, paren) : path;
        return head.substring(Math.max(head.lastIndexOf('#'), head.lastIndexOf('.')) + 1);
    }

    private List<String> addedTestLines(String root, ChangeSet cs) {
        List<String> out = new ArrayList<>();
        for (ChangedFile f : cs.changedFiles()) {
            if (root == null || f.newPath() == null || !isTest(f.newPath()) || "binary".equals(f.unmapped())) {
                continue;
            }
            String text = vcs.readFile(root, cs.headRevision(), f.newPath());
            if (text == null) {
                continue;
            }
            List<String> lines = text.lines().toList();
            for (var h : f.hunks()) {
                for (int line = h.newStart(); line < h.newStart() + h.newCount() && line <= lines.size(); line++) {
                    out.add(lines.get(line - 1));
                }
            }
        }
        return out;
    }

    private static boolean calledFrom(List<String> lines, String name) {
        if (name == null || name.isBlank() || lines.isEmpty()) {
            return false;
        }
        java.util.regex.Pattern call = java.util.regex.Pattern.compile("(\\b" + java.util.regex.Pattern.quote(name)
                + "\\s*\\()|(::\\s*" + java.util.regex.Pattern.quote(name) + "\\b)");
        return lines.stream().anyMatch(l -> call.matcher(l).find());
    }

    private static RuleCoverage unable(String rule, ChangeSet cs) {
        return new RuleCoverage(rule, RuleCoverage.UNABLE,
                "no call graph of base revision " + abbrev(cs.baseRevision()), 0);
    }

    private static List<Map.Entry<ChangedFile, SymbolChange>> changes(ChangeSet cs,
                                                                      java.util.function.Predicate<SymbolChange> p) {
        List<Map.Entry<ChangedFile, SymbolChange>> out = new ArrayList<>();
        for (ChangedFile f : cs.changedFiles()) {
            for (SymbolChange s : f.symbols()) {
                if (p.test(s)) {
                    out.add(Map.entry(f, s));
                }
            }
        }
        return out;
    }

    private Optional<Base> baseGraph(String repo, String baseRevision) {
        if (baseRevision == null) {
            return Optional.empty();
        }
        try {
            Optional<Snapshot> snap = snapshots.findByIdentity(repo, baseRevision, null)
                    .filter(s -> s.status() == Snapshot.Status.READY && snapshots.isComplete(s.snapshotId()));
            if (snap.isPresent()) {
                String id = snap.get().snapshotId();
                return Optional.of(new Base(GraphReaders.snapshot(snapshots, id), symbolId -> snapshots
                        .symbol(id, symbolId).map(ReviewChangeService::describe).orElse(symbolId)));
            }
        } catch (RuntimeException e) {
            return Optional.empty();
        }
        EpochRef epoch = catalog.epochFor(repo);
        if (epoch != null && baseRevision.equals(epoch.commit()) && digests.worktreeFingerprint(repo).isEmpty()) {
            return Optional.of(new Base(GraphReaders.global(digests), this::describeLive));
        }
        return Optional.empty();
    }

    private static String describe(SnapshotSymbol s) {
        return s.skeletonText() != null && !s.skeletonText().isBlank() ? s.skeletonText()
                : Objects.toString(s.signature(), s.id());
    }

    private String describeLive(String symbolId) {
        try {
            Digest d = retrieve.evidenceDigests(List.of(symbolId)).get(symbolId);
            return d == null ? symbolId : d.skeleton().text();
        } catch (RuntimeException e) {
            return symbolId;
        }
    }

    private static String addHunkContent(String path, SymbolChange s) {
        return path + " " + s.symbolChange() + " " + s.kind().toLowerCase() + " " + s.name() + " lines "
                + s.startLine() + "-" + s.endLine();
    }

    private static String addHunk(List<Evidence> evidence, String repo, String path, SymbolChange s, String revision) {
        String eid = "e" + (evidence.size() + 1);
        String id = s.afterId() != null ? s.afterId() : s.beforeId();
        evidence.add(new Evidence(eid, EvidenceCategory.DIFF_HUNK, SymbolUri.fromId(id), path,
                s.startLine() == null ? 0 : s.startLine(), s.endLine() == null ? 0 : s.endLine(), revision,
                "git_diff", Freshness.VERIFIED, addHunkContent(path, s), 0, false));
        return eid;
    }

    /** Adds SARIF candidates (inline and, in extended mode, from the analyzer) and one coverage entry per tool. */
    private void diagnosticsInto(String repo, ChangeSet cs, Request request, List<Finding> raw,
                                 Map<String, RuleCoverage> tools, List<Limitation> limitations) {
        String root = digests.repoRoot(repo).orElse("");
        if (request.sarif() != null && !request.sarif().isBlank()) {
            addSarif(SarifParser.parse(request.sarif(), root), raw, tools);
        }
        if (!request.extended()) {
            return;
        }
        List<String> files = cs.changedFiles().stream().map(ChangedFile::newPath).filter(Objects::nonNull).toList();
        var run = diagnostics.run(root, files, cs.changesetId(), diagnostics.deadline());
        String key = "diagnostics:extended";
        switch (run.status()) {
            case DONE -> {
                try {
                    addSarif(SarifParser.parse(run.sarif(), root), raw, tools);
                    tools.putIfAbsent(key, new RuleCoverage(key, RuleCoverage.APPLIED, null, 0));
                } catch (IllegalArgumentException bad) {
                    tools.put(key, new RuleCoverage(key, RuleCoverage.UNABLE, "unparsable analyzer output", 0));
                }
            }
            case RUNNING -> {
                limitations.add(Limitation.EXTENDED_ANALYZER_TIMEOUT);
                tools.put(key, new RuleCoverage(key, RuleCoverage.UNABLE, "running", 0));
            }
            default -> tools.put(key, new RuleCoverage(key, RuleCoverage.UNABLE, run.reason(), 0));
        }
    }

    private static void addSarif(List<SarifParser.Result> results, List<Finding> raw, Map<String, RuleCoverage> tools) {
        for (SarifParser.Result r : results) {
            raw.add(r.finding());
            String id = "diagnostics:" + r.tool();
            tools.putIfAbsent(id, new RuleCoverage(id, RuleCoverage.APPLIED, null, 0));
        }
    }

    private static String providerOf(Finding f, Map<String, RuleCoverage> tools) {
        for (String id : tools.keySet()) {
            String tool = id.substring("diagnostics:".length());
            if (f.ruleId().startsWith(tool + ":")) {
                return tool;
            }
        }
        return "submitted";
    }

    private static Evidence diagnostic(String eid, String repo, Finding f, String revision, String provider) {
        String path = f.path() != null ? f.path() : pathOf(repo, f.symbolId());
        String subject = f.symbolId() != null ? f.symbolId() : Symbol.idOf(repo, path, "<module>");
        return new Evidence(eid, EvidenceCategory.DIAGNOSTIC, SymbolUri.fromId(subject), path, f.startLine(),
                f.endLine() == 0 ? f.startLine() : f.endLine(), revision, provider, Freshness.VERIFIED,
                f.ruleId() + ": " + Objects.toString(f.message(), ""), 0, false);
    }

    /** Null when the finding concerns the diff; otherwise why it is rejected. */
    private static String rejection(Finding f, ChangeSet cs, Set<String> touched) {
        if (f.symbolId() != null && touched.contains(f.symbolId())) {
            return null;
        }
        if (f.path() == null || f.path().isBlank() || f.startLine() <= 0) {
            return "no_location";
        }
        boolean old = "old".equals(f.side());
        int end = Math.max(f.endLine(), f.startLine());
        for (ChangedFile file : cs.changedFiles()) {
            if (!f.path().equals(old ? file.oldPath() : file.newPath())) {
                continue;
            }
            for (var h : file.hunks()) {
                int start = old ? h.oldStart() : h.newStart();
                int count = old ? h.oldCount() : h.newCount();
                if (count > 0 && f.startLine() <= start + count - 1 && end >= start) {
                    return null;
                }
            }
        }
        return "off_diff";
    }

    private static List<Finding> dedup(List<Finding> in) {
        List<Finding> out = new ArrayList<>();
        for (Finding f : in) {
            int match = -1;
            for (int i = 0; i < out.size(); i++) {
                Finding o = out.get(i);
                if (o.ruleId().equals(f.ruleId()) && Objects.equals(o.path(), f.path())
                        && Objects.equals(side(o), side(f)) && Objects.equals(o.symbolId(), f.symbolId())
                        && f.startLine() <= Math.max(o.endLine(), o.startLine())
                        && Math.max(f.endLine(), f.startLine()) >= o.startLine()) {
                    match = i;
                    break;
                }
            }
            if (match < 0) {
                out.add(normalized(f));
                continue;
            }
            Finding o = out.get(match);
            Set<String> ev = new LinkedHashSet<>(o.evidenceIds());
            ev.addAll(f.evidenceIds());
            Finding keep = severityRank(normalized(f).severity()) < severityRank(o.severity()) ? normalized(f) : o;
            out.set(match, keep.with(null, null, List.copyOf(ev)));
        }
        return out;
    }

    private static Finding normalized(Finding f) {
        String severity = f.severity() == null ? "medium" : f.severity().toLowerCase();
        if (!SEVERITIES.contains(severity)) {
            throw new IllegalArgumentException("severity must be one of " + SEVERITIES + ", was: " + f.severity());
        }
        return new Finding(null, f.ruleId(), severity, f.path(), f.startLine(), Math.max(f.endLine(), f.startLine()),
                side(f), f.symbolId(), f.message(), f.evidenceIds(), null, f.confidence() > 0 ? f.confidence() : 0.5);
    }

    private static String side(Finding f) {
        return "old".equals(f.side()) ? "old" : "new";
    }

    private static int severityRank(String s) {
        int i = SEVERITIES.indexOf(s);
        return i < 0 ? SEVERITIES.size() : i;
    }

    private static boolean isTest(String path) {
        return io.github.vedmider.dylext.domain.model.TestPaths.isTest(path);
    }

    private static String pathOf(String repo, String symbolId) {
        int from = repo.length() + 1;
        int to = symbolId.indexOf(':', from);
        return to < 0 ? symbolId : symbolId.substring(from, to);
    }

    private static String abbrev(String sha) {
        return sha == null ? "(none)" : sha.substring(0, Math.min(8, sha.length()));
    }
}
