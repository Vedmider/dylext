package io.github.vedmider.dylext.adapter.in.mcp;

import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.port.in.DynamicContextUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.in.LedgerUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

/**
 * Minimal JSON-RPC 2.0 dispatcher exposing context tools. Transport-agnostic: {@link #handle}
 * maps a request string to a response string, so it is testable without stdio wiring.
 * Supports {@code initialize}, {@code tools/list}, {@code tools/call}.
 */
@Component
public class McpDispatcher {

    private static final org.slf4j.Logger ACCESS = org.slf4j.LoggerFactory.getLogger("dylext.access");

    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final IndexUseCase index;
    private final RetrieveUseCase retrieve;
    private final ImpactUseCase impact;
    private final DynamicContextUseCase dynamic;
    private final LedgerUseCase ledger;
    private final io.github.vedmider.dylext.domain.port.in.SyncUseCase sync;
    private final io.github.vedmider.dylext.domain.port.in.SessionUseCase session;
    private final io.github.vedmider.dylext.domain.port.in.VerifyUseCase verify;
    private final io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase catalog;
    private final boolean epochEnabled;
    private final io.github.vedmider.dylext.application.ResponseCache cache;
    private final io.github.vedmider.dylext.domain.port.in.SignalUseCase signals;
    private final io.github.vedmider.dylext.domain.port.in.AnnotateUseCase annotate;
    private final io.github.vedmider.dylext.domain.port.in.GetEvidenceUseCase getEvidence;
    private final io.github.vedmider.dylext.domain.port.in.PrepareContextUseCase prepareContext;
    private final io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase analyzeImpact;
    private final io.github.vedmider.dylext.application.RequestResolver resolver;
    private final io.github.vedmider.dylext.domain.port.in.ExplainSymbolUseCase explainSymbol;
    private final io.github.vedmider.dylext.domain.port.in.AnalysisMetricsUseCase analysisMetrics;
    private final io.github.vedmider.dylext.domain.port.in.ChangeSetUseCase changeSet;
    private final io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase reviewChange;
    private final io.github.vedmider.dylext.domain.port.in.IndexEventsUseCase indexEvents;

    /** Read tools whose result is tied to a specific repo epoch (cache key + freshness tag). */
    private static final java.util.Set<String> EPOCH_TOOLS = java.util.Set.of(
            "outline", "repo_overview", "search_symbols", "get_digest", "expand", "impact_of",
            "recent_changes", "working_changes", "index", "sync", "verify_claims");

    /** Deterministic reads cacheable by (tool, args, committed epoch). Excludes mutations and dirty/live reads. */
    private static final java.util.Set<String> CACHEABLE_TOOLS = java.util.Set.of(
            "outline", "repo_overview", "search_symbols", "get_digest", "expand", "impact_of",
            "recent_changes");

    /** Mutations whose effect the epoch (git HEAD) cannot capture — they must flush the read cache. */
    private static final java.util.Set<String> MUTATION_TOOLS = java.util.Set.of(
            "index", "sync", "ingest_signals", "set_summary");

    public McpDispatcher(IndexUseCase index, RetrieveUseCase retrieve, ImpactUseCase impact,
                         DynamicContextUseCase dynamic, LedgerUseCase ledger,
                         io.github.vedmider.dylext.domain.port.in.SyncUseCase sync,
                         io.github.vedmider.dylext.domain.port.in.SessionUseCase session,
                         io.github.vedmider.dylext.domain.port.in.VerifyUseCase verify,
                         io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase catalog,
                         @org.springframework.beans.factory.annotation.Value(
                                 "${dylext.epoch.enabled:true}") boolean epochEnabled,
                         io.github.vedmider.dylext.application.ResponseCache cache,
                         io.github.vedmider.dylext.domain.port.in.SignalUseCase signals,
                         io.github.vedmider.dylext.domain.port.in.AnnotateUseCase annotate,
                         io.github.vedmider.dylext.domain.port.in.GetEvidenceUseCase getEvidence,
                         io.github.vedmider.dylext.domain.port.in.PrepareContextUseCase prepareContext,
                         io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase analyzeImpact,
                         io.github.vedmider.dylext.application.RequestResolver resolver,
                         io.github.vedmider.dylext.domain.port.in.ExplainSymbolUseCase explainSymbol,
                         io.github.vedmider.dylext.domain.port.in.AnalysisMetricsUseCase analysisMetrics,
                         io.github.vedmider.dylext.domain.port.in.ChangeSetUseCase changeSet,
                         io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase reviewChange,
                         io.github.vedmider.dylext.domain.port.in.IndexEventsUseCase indexEvents) {
        this.index = index;
        this.retrieve = retrieve;
        this.impact = impact;
        this.dynamic = dynamic;
        this.ledger = ledger;
        this.sync = sync;
        this.session = session;
        this.verify = verify;
        this.catalog = catalog;
        this.epochEnabled = epochEnabled;
        this.cache = cache;
        this.signals = signals;
        this.annotate = annotate;
        this.getEvidence = getEvidence;
        this.prepareContext = prepareContext;
        this.analyzeImpact = analyzeImpact;
        this.resolver = resolver;
        this.explainSymbol = explainSymbol;
        this.analysisMetrics = analysisMetrics;
        this.changeSet = changeSet;
        this.reviewChange = reviewChange;
        this.indexEvents = indexEvents;
    }

    /** @return the JSON-RPC response string, or null for a notification (no id). */
    public String handle(String requestJson) {
        boolean ownTrace = org.slf4j.MDC.get("traceId") == null;
        if (ownTrace) {
            org.slf4j.MDC.put("traceId", java.util.UUID.randomUUID().toString().replace("-", ""));
        }
        try {
            return handleTraced(requestJson);
        } finally {
            if (ownTrace) {
                org.slf4j.MDC.remove("traceId");
            }
        }
    }

    private String handleTraced(String requestJson) {
        JsonNode req;
        try {
            req = json.readTree(requestJson);
        } catch (Exception e) {
            return error(null, -32700, "parse error");
        }
        JsonNode idNode = req.get("id");
        String method = req.path("method").asText("");
        if (!"tools/call".equals(method)) {
            return dispatch(req, idNode, method);
        }
        long start = System.nanoTime();
        String tool = req.path("params").path("name").asText("");
        String out = dispatch(req, idNode, method);
        long ms = (System.nanoTime() - start) / 1_000_000;
        int code = out == null ? 0 : errorCode(out);
        if (code == 0) {
            ACCESS.info("tool={} outcome=ok durationMs={}", tool, ms);
        } else {
            ACCESS.warn("tool={} outcome=error code={} durationMs={}", tool, code, ms);
        }
        return out;
    }

    private int errorCode(String response) {
        try {
            return json.readTree(response).path("error").path("code").asInt(0);
        } catch (Exception e) {
            return 0;
        }
    }

    private String dispatch(JsonNode req, JsonNode idNode, String method) {
        try {
            return switch (method) {
                case "initialize" -> ok(idNode, initializeResult());
                case "tools/list" -> ok(idNode, toolsList());
                case "tools/call" -> ok(idNode, callTool(req.path("params")));
                case "" -> error(idNode, -32600, "invalid request: missing method");
                default -> idNode == null ? null : error(idNode, -32601, "method not found: " + method);
            };
        } catch (io.github.vedmider.dylext.domain.analysis.DylextToolException tool) {
            return toolError(idNode, tool);
        } catch (IllegalArgumentException | java.util.NoSuchElementException bad) {
            // unknown repo/symbol/session ids are caller mistakes, not server faults
            return error(idNode, -32602, bad.getMessage());
        } catch (Exception e) {
            ErrorCode outage = storeOutage(e);
            if (outage != null) {
                return error(idNode, -32603, "index store unavailable (" + rootCause(e).getClass().getSimpleName()
                        + ")", outage);
            }
            return error(idNode, -32603, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private static ErrorCode storeOutage(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof org.springframework.dao.DataAccessResourceFailureException
                    || t instanceof org.springframework.dao.TransientDataAccessException
                    || t instanceof org.springframework.dao.RecoverableDataAccessException) {
                return ErrorCode.STORE_UNAVAILABLE;
            }
        }
        return null;
    }

    private static Throwable rootCause(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t;
    }

    private ObjectNode initializeResult() {
        ObjectNode r = json.createObjectNode();
        r.put("protocolVersion", "2024-11-05");
        r.putObject("capabilities").putObject("tools");
        r.putObject("serverInfo").put("name", "dylext").put("version", "0.2.0");
        return r;
    }

    private ObjectNode toolsList() {
        ArrayNode tools = json.createArrayNode();
        tools.add(tool("list_repos", "Indexed repos with root, branch, head, file and symbol counts."));
        tools.add(tool("repo_overview", "Languages, modules (maven/gradle/go/node/...) and top-level folders of an indexed repo.", "repo"));
        tools.add(tool("languages", "Languages Dylext can parse and how (in-process or sidecar); unavailable ones are not indexed."));
        tools.add(tool("outline", "File skeleton: every symbol's one-line signature.", "repo", "path"));
        tools.add(tool("search_symbols",
                "Find a symbol by name/identifier (fuzzy token match — a near or partial name also hits). "
                        + "Optional pathPrefix (e.g. 'web/') limits it to one module/folder. mode: lexical (default, "
                        + "array of digests) | semantic (by meaning, for natural-language questions) | hybrid (both, "
                        + "exact name first); semantic/hybrid return {mode, hits[+score], limitations, embedded, total}.",
                "repo", "query"));
        tools.add(tool("get_digest", "Skeleton (+summary if built) for one symbol.", "symbolId"));
        tools.add(tool("set_summary",
                "Attach an agent-authored purpose/intent note to a symbol (surfaced by get_digest). "
                + "Stamped with the symbol's current content hash, so it auto-invalidates when the code "
                + "changes. Use after analyzing the repo. Args: symbolId, text.",
                "symbolId", "text"));
        tools.add(tool("expand", "Raw source span for exactly one symbol. Use only after a digest.", "symbolId"));
        tools.add(tool("impact_of",
                "Callers and covering tests of a symbol (blast radius). Optional limit caps callers to the top-N "
                + "(after signal ranking) and sets truncated + totalCallers for large blast radii.", "symbolId"));
        tools.add(tool("recent_changes", "Recent commits (optionally path-filtered).", "repo"));
        tools.add(tool("working_changes", "Your UNCOMMITTED changes vs HEAD. Use when actively editing.", "repo"));
        tools.add(tool("change_set",
                "What changed and which symbols it touches: diff hunks (old/new line ranges) per file mapped to "
                + "symbols with symbolChange added|removed|signature_changed|body_changed|moved|renamed and "
                + "before/after ids. mode: working_tree (default, vs HEAD) | commit (vs its first parent; commit "
                + "defaults to HEAD). Binary/unparsed files are listed with unmapped.", "repo"));
        tools.add(tool("get_review_rule",
                "One review rule by id: untruncated text, source file, severity, forbid regex, localOnly (git-ignored "
                + "local rule file) and the first section of a doc it links. rules[] entries flagged truncated have "
                + "more text here.", "repo", "ruleId"));
        tools.add(tool("get_change_set",
                "A ChangeSet built by change_set/review_change within its TTL (default 24 h), by changesetId; "
                + "pass the id to review_change to review exactly that change without rebuilding it.",
                "changesetId"));
        tools.add(tool("review_change",
                "Post-edit review of the working tree (default) or a commit: built-in rules "
                + "dylext.callers_not_updated (signature change/rename/removal with callers at base the change does "
                + "not touch) and dylext.untested_change, plus optional findings[]{ruleId,severity,path,startLine,"
                + "endLine,side(new|old),message,symbolId} you submit. Every finding is validated against the diff: "
                + "only verified_on_diff ones are returned, the rest listed under rejected (off_diff|no_location). "
                + "Scoped Markdown rules (REVIEW.md per directory, .github/instructions/*.instructions.md applyTo, "
                + ".dylext/rules/*.md, review sections of AGENTS.md/CLAUDE.md) apply to changed files in scope: "
                + "`forbid: `regex`` rules are checked on added lines; prose rules come back under rules[] for you "
                + "to evaluate - report them as findings with that ruleId or list them in checkedRules[]. "
                + "ruleCoverage: applied|not_applicable|unable_to_evaluate|conflict|missing_reference per rule. "
                + "sarif: a SARIF 2.1.0 log (object or string) whose results join as <tool>:<ruleId> findings; "
                + "executionMode extended also runs the configured analyzer (dylext.diagnostics.command) with a "
                + "deadline - a slow one returns partial + extended_analyzer_timeout and is cached for the next call. "
                + "Evidence via get_evidence. "
                + "Give repo OR workspacePath; mode, commit, limit as change_set (limit = findings shown)."));
        tools.add(tool("review_pull_request",
                "Review a pull request as one cumulative change merge-base(baseRef, headRef)..headRef (headRef "
                + "default HEAD), with the same rules, findings[], checkedRules[], sarif and executionMode as "
                + "review_change. Review rules are read ONLY from baseRef (trusted policy): rule edits made by the PR "
                + "are listed under proposedPolicyChanges (added|removed|modified) and not applied.", "baseRef"));
        tools.add(tool("code_corpus",
                "Embeddable text per typed symbol (class/interface/enum/record/method/constructor) in id order: kind, "
                + "qualified name, signature, doc line and split identifier words. Page with offset/limit (default "
                + "200, max 1000). Agents search code by meaning with search_symbols mode=semantic|hybrid.",
                "repo"));
        tools.add(tool("verify_symbols",
                "Check up to 100 symbol ids against the live index: exists, kind, signature, path, lines + revision. "
                + "Use to ground ids that came from embeddings or other tools.", "ids"));
        tools.add(tool("index_events",
                "Outbox of repo.index.updated events (one per clean snapshot at a new revision): renamed[{from,to}], "
                + "removed[], changed[] symbol ids since the repo's previous event. Page with after (seq) and limit "
                + "(default 100, max 500); next = the last seq returned. For relays/consumers (dedup by eventId)."));
        tools.add(tool("index", "Index a repo's Java source into static context.", "repo", "root"));
        tools.add(tool("sync", "Refresh a repo's index.", "repo", "root"));
        tools.add(tool("verify_claims",
                "Ground an answer's code references against the symbol index: each cited symbol is marked VERIFIED (with its real signature+location) or UNVERIFIED (not found). Use to catch hallucinated code in an LLM/doc answer.",
                "answer", "repo"));
        tools.add(tool("prepare_implementation_context",
                "Preflight for an edit: resolves target symbols for a task intent and their callers/covering tests "
                + "into one persisted evidence set (returns analysisId + evidence; drill down with get_evidence). "
                + "Optional topK (targets, max 20), tokenBudget (ceiling for the whole response), verbosity (compact default | full). "
                + "Compact rows are {id,cat,sym,at,sig}; full provenance via get_evidence. Knowledge/rules are not included. "
                + "Give repo OR workspacePath (an absolute path inside an indexed repo); optional revision (HEAD only).",
                "query"));
        tools.add(tool("analyze_impact",
                "Blast radius of ONE symbol as persisted evidence: callers and covering tests, each labelled "
                + "confirmed or potential_impact. Optional limit (items per category in the first response, "
                + "default 20, max 100); the rest are listed under omitted and fetched with get_evidence. "
                + "tokenBudget caps the whole response (lowest-ranked rows move to omitted; too small -> BUDGET_EXCEEDED). "
                + "verbosity: compact (default, rows {id,cat,sym,at,sig}) | full. An unknown symbol returns INVALID_SCOPE. "
                + "Target by symbolId, or in ONE call by repo (or workspacePath) + symbol (exact name; ambiguity lists candidates)."));
        tools.add(tool("explain_symbol",
                "Explain ONE symbol: kind, signature, purpose, agent summary (if any), true totals of callers/tests/"
                + "callees, and ranked evidence rows (caller, test_ref, callee). otherCalls counts calls that did not "
                + "resolve to a repo symbol. Same targeting, limit (default 10), tokenBudget and verbosity as "
                + "analyze_impact. Linked documentation is not included here (use search_knowledge via the gateway)."));
        tools.add(tool("get_evidence",
                "Drill down into a prior analysis: fetch specific evidence items by analysisId + evidenceIds[] "
                + "(optional maxTokens cap). Partial/over-budget items are reported, not errored; an unknown or "
                + "expired analysisId returns ANALYSIS_EXPIRED.",
                "analysisId", "evidenceIds"));
        tools.add(tool("ingest_signals",
                "Push runtime signals (per-symbol coverage + call frequency) that weight impact_of ranking: hot-and-untested callers rank first. Args: repo, signals[{symbolId, coverage, callFrequency}].",
                "repo", "signals"));
        tools.add(tool("session_start", "Start a task-reflection session; returns its id.", "task"));
        tools.add(tool("session_fact",
                "Stream ONE cheap factual edit (what changed: repo/file/symbol). Bounded ring buffer. Mechanical, no why.",
                "id", "what"));
        tools.add(tool("session_commit",
                "Batch durable decision-layer entries at a checkpoint: entries[]{type(decision|finding|next),what,why}. Never evicted. NOT per message.",
                "id", "entries"));
        tools.add(tool("session_recall",
                "Load a session by id. Default: all decisions + newest facts only. full=true for everything; sections=[decisions|facts] to pick layers.",
                "id"));
        tools.add(tool("session_list", "List session headers (id/task/status/counts) — filter by repo/status/text. No bodies.")); // no required args
        tools.add(tool("session_close", "Mark a session done.", "id"));
        tools.add(tool("session_purge", "Evict expired sessions (TTL sweep)."));  // no required args
        tools.add(tool("ledger", "Running token-savings totals.")); // no required args
        tools.add(tool("analysis_metrics",
                "First-response sufficiency and envelope overhead over all workflow analyses: analyses, how many "
                + "needed a get_evidence follow-up, sufficiencyRate (target >= 0.8), median/p95 metadata overhead "
                + "(target <= 0.2), and a per-workflow count."));
        tools.add(tool("savings",
                "Combined token-savings summary: total saved, savedPercent, and the per-tool "
                        + "breakdown for the local code-context tools.")); // no required args
        ObjectNode r = json.createObjectNode();
        r.set("tools", tools);
        return r;
    }

    private io.github.vedmider.dylext.application.InteractiveActivity interactive;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setInteractive(io.github.vedmider.dylext.application.InteractiveActivity interactive) {
        this.interactive = interactive;
    }

    private ObjectNode callTool(JsonNode params) {
        String name = params.path("name").asText("");
        if (interactive != null && !"index_events".equals(name)) {
            interactive.touch();   // the gateway relay polls index_events; that is not interactive traffic
        }
        JsonNode args = normalizeSymbolUri(params.path("arguments"));
        int version = contractVersion(args);
        io.github.vedmider.dylext.domain.model.EpochRef epoch = epochEnabled ? epochFor(name, args) : null;
        String cacheKey = cacheKey(name, args, epoch);

        JsonNode payloadJson;
        Boolean cached = cacheKey == null ? null : Boolean.FALSE;
        java.util.Optional<String> hit = cache.get(cacheKey);
        if (hit.isPresent()) {
            payloadJson = readTree(hit.get());
            cached = Boolean.TRUE;
        } else {
            payloadJson = json.valueToTree(computePayload(name, args));
            if (cacheKey != null) {
                cache.put(cacheKey, payloadJson.toString());
            }
        }
        if (MUTATION_TOOLS.contains(name)) {
            cache.invalidateAll();   // a state change the epoch can't see (e.g. signals) must bust reads
        }

        if (version == 2) {
            payloadJson = idsToUris(payloadJson);
        }
        ObjectNode result = json.createObjectNode();
        ArrayNode content = result.putArray("content");
        ObjectNode item = content.addObject();
        item.put("type", "text");
        item.set("json", payloadJson);
        result.put("contractVersion", version);
        if (args.path("includeTrace").asBoolean(false)) {
            String trace = org.slf4j.MDC.get("traceId");
            result.put("traceId", trace != null && !trace.isBlank() ? trace
                    : java.util.UUID.randomUUID().toString().replace("-", ""));
        }
        result.set("tokens", json.valueToTree(ledger.totals()));
        if (epoch != null) {
            result.set("epoch", json.valueToTree(epoch));
        }
        if (cached != null) {
            result.put("cached", cached);
        }
        return result;
    }

    Object computePayload(String name, JsonNode args) {
        return switch (name) {
            case "outline" -> retrieve.outline(req(args, "repo"), req(args, "path"));
            case "list_repos" -> catalog.listRepos();
            case "repo_overview" -> catalog.overview(req(args, "repo"));
            case "languages" -> catalog.languages();
            case "search_symbols" -> searchSymbols(args);
            case "get_digest" -> retrieve.getDigest(req(args, "symbolId"));
            case "set_summary" -> annotate.annotate(req(args, "symbolId"), req(args, "text"));
            case "expand" -> retrieve.expand(req(args, "symbolId"));
            case "impact_of" -> impact.impactOf(req(args, "symbolId"), args.path("limit").asInt(0));
            case "recent_changes" -> dynamic.recentChanges(req(args, "repo"),
                    args.path("path").asText(null), clampLimit(args, 10));
            case "working_changes" -> dynamic.workingChanges(req(args, "repo"),
                    args.path("path").asText(null));
            case "change_set" -> changeSet.build(req(args, "repo"), args.path("mode").asText(null),
                    args.path("commit").asText(null));
            case "review_change" -> reviewChange.review(new io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase
                    .Request(resolver.resolveRepo(args.path("repo").asText(null),
                            args.path("workspacePath").asText(null)), args.path("mode").asText(null),
                    args.path("commit").asText(null), parseFindings(args), stringList(args, "checkedRules"),
                    sarifOf(args), executionMode(args), args.path("limit").asInt(0), null, null,
                    args.path("changesetId").asText(null), args.path("includeIgnoredRules").asBoolean(false)));
            case "get_review_rule" -> reviewChange.rule(req(args, "repo"), req(args, "ruleId")).orElseThrow(() ->
                    new java.util.NoSuchElementException("no review rule " + args.path("ruleId").asText()
                            + " in repo " + args.path("repo").asText()));
            case "get_change_set" -> changeSet.find(req(args, "changesetId")).orElseThrow(() ->
                    new java.util.NoSuchElementException("unknown or expired changesetId: " + args.path("changesetId")
                            .asText() + " - call change_set again"));
            case "review_pull_request" -> reviewChange.review(new io.github.vedmider.dylext.domain.port.in
                    .ReviewChangeUseCase.Request(resolver.resolveRepo(args.path("repo").asText(null),
                            args.path("workspacePath").asText(null)), null, null, parseFindings(args),
                    stringList(args, "checkedRules"), sarifOf(args), executionMode(args), args.path("limit").asInt(0),
                    req(args, "baseRef"), args.path("headRef").asText(null)));
            case "code_corpus" -> corpus().corpus(req(args, "repo"), args.path("offset").asInt(0),
                    args.path("limit").asInt(0));
            case "verify_symbols" -> corpus().verify(stringList(args, "ids"));
            case "index_events" -> indexEvents.after(args.path("after").asLong(0), args.path("limit").asInt(0));
            case "index" -> {
                requireOwner("index");
                yield index.index(req(args, "repo"), req(args, "root"));
            }
            case "sync" -> {
                requireOwner("sync");
                yield sync.sync(req(args, "repo"), req(args, "root"));
            }
            case "verify_claims" -> verify.verify(req(args, "answer"), req(args, "repo"));
            case "prepare_implementation_context" -> {
                String repo = resolver.resolveRepo(args.path("repo").asText(null),
                        args.path("workspacePath").asText(null));
                resolver.checkRevision(repo, args.path("revision").asText(null));
                yield prepareContext.prepare(repo, req(args, "query"), args.path("topK").asInt(0),
                        args.path("tokenBudget").asInt(0), verbosity(args));
            }
            case "analyze_impact" -> analyzeImpact.analyze(targetSymbol(args), args.path("limit").asInt(0),
                    args.path("tokenBudget").asInt(0), verbosity(args));
            case "explain_symbol" -> explainSymbol.explain(targetSymbol(args), args.path("limit").asInt(0),
                    args.path("tokenBudget").asInt(0), verbosity(args));
            case "get_evidence" -> getEvidence.getEvidence(
                    req(args, "analysisId"), parseEvidenceIds(args), args.path("maxTokens").asInt(0));
            case "ingest_signals" -> signals.ingest(req(args, "repo"), parseSignals(args));
            case "session_start" -> session.start(req(args, "task"));
            case "session_fact" -> {
                java.util.Optional<String> warning = session.recordFact(req(args, "id"), parseFact(args));
                java.util.Map<String, Object> ack = new java.util.LinkedHashMap<>();
                ack.put("ok", true);
                warning.ifPresent(w -> ack.put("warning", w));
                yield ack;
            }
            case "session_commit" -> session.commit(req(args, "id"), parseEntries(args)).header();
            case "session_recall" -> recallView(session.recall(req(args, "id")).orElse(null), args);
            case "session_list" -> session.list(args.path("repo").asText(null),
                    parseStatus(args.path("status").asText(null)),
                    args.path("text").asText(null), clampTopK(args, 50));
            case "session_close" -> session.close(req(args, "id"));
            case "session_purge" -> java.util.Map.of("purged", session.purge());
            case "ledger" -> ledger.totals();
            case "savings" -> savingsSummary();
            case "analysis_metrics" -> analysisMetrics.summary();
            default -> throw new IllegalArgumentException("unknown tool: " + name);
        };
    }

    private static String sarifOf(JsonNode args) {
        JsonNode s = args.path("sarif");
        return s.isMissingNode() || s.isNull() ? null : s.isTextual() ? s.asText() : s.toString();
    }

    private static boolean executionMode(JsonNode args) {
        String m = args.path("executionMode").asText("fast");
        if (!m.equals("fast") && !m.equals("extended")) {
            throw new IllegalArgumentException("executionMode must be fast or extended, was: " + m);
        }
        return m.equals("extended");
    }

    private static java.util.List<String> stringList(JsonNode args, String field) {
        JsonNode arr = args.path(field);
        if (arr.isMissingNode() || arr.isNull()) {
            return java.util.List.of();
        }
        if (!arr.isArray()) {
            throw new IllegalArgumentException(field + " must be an array of strings");
        }
        java.util.List<String> out = new java.util.ArrayList<>();
        arr.forEach(n -> out.add(n.asText()));
        return out;
    }

    private static java.util.List<io.github.vedmider.dylext.domain.analysis.Finding> parseFindings(JsonNode args) {
        JsonNode arr = args.path("findings");
        if (arr.isMissingNode() || arr.isNull()) {
            return java.util.List.of();
        }
        if (!arr.isArray()) {
            throw new IllegalArgumentException("findings must be an array");
        }
        java.util.List<io.github.vedmider.dylext.domain.analysis.Finding> out = new java.util.ArrayList<>();
        for (JsonNode f : arr) {
            out.add(new io.github.vedmider.dylext.domain.analysis.Finding(null, f.path("ruleId").asText(null),
                    f.path("severity").asText(null), f.path("path").asText(null), f.path("startLine").asInt(0),
                    f.path("endLine").asInt(0), f.path("side").asText(null), f.path("symbolId").asText(null),
                    f.path("message").asText(null), null, null, f.path("confidence").asDouble(0)));
        }
        return out;
    }

    private io.github.vedmider.dylext.application.StoreRole storeRole;
    private io.github.vedmider.dylext.domain.port.in.CodeCorpusUseCase codeCorpus;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCodeCorpus(io.github.vedmider.dylext.domain.port.in.CodeCorpusUseCase codeCorpus) {
        this.codeCorpus = codeCorpus;
    }

    private io.github.vedmider.dylext.domain.port.in.CodeCorpusUseCase corpus() {
        if (codeCorpus == null) {
            throw new IllegalArgumentException("code corpus is not available in this build");
        }
        return codeCorpus;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setStoreRole(io.github.vedmider.dylext.application.StoreRole storeRole) {
        this.storeRole = storeRole;
    }

    private void requireOwner(String tool) {
        if (storeRole != null && storeRole.reader()) {
            throw new IllegalArgumentException(tool + " is not available on a read-only replica "
                    + "(dylext.store.role=reader): the owner instance indexes this store");
        }
    }

    private JsonNode readTree(String jsonText) {
        try {
            return json.readTree(jsonText);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("corrupt cache entry", e);
        }
    }

    /** Cache key for a deterministic repo read, or null when the result must not be cached. */
    private String cacheKey(String name, JsonNode args, io.github.vedmider.dylext.domain.model.EpochRef epoch) {
        if (!cache.enabled() || !CACHEABLE_TOOLS.contains(name) || epoch == null || epoch.dirty()) {
            return null;
        }
        if (name.equals("search_symbols") && !args.path("mode").asText("lexical").equals("lexical")) {
            return null;   // S5.11c: results change as background embedding progresses, the epoch does not
        }
        java.util.List<String> fields = new java.util.ArrayList<>();
        args.fieldNames().forEachRemaining(fields::add);
        java.util.Collections.sort(fields);
        StringBuilder sb = new StringBuilder(name).append('|');
        for (String f : fields) {
            sb.append(f).append('=').append(args.path(f).asText()).append(';');
        }
        return sb.append('|').append(epoch.token()).toString();
    }

    /** The repo epoch this call's result is tied to, or null for non-repo tools / unresolvable repo. */
    private io.github.vedmider.dylext.domain.model.EpochRef epochFor(String name, JsonNode args) {
        if (!EPOCH_TOOLS.contains(name)) {
            return null;
        }
        String repo = args.path("repo").asText(null);
        if (repo == null || repo.isBlank()) {
            String symbolId = args.path("symbolId").asText(null);
            int colon = symbolId == null ? -1 : symbolId.indexOf(':');
            repo = colon > 0 ? symbolId.substring(0, colon) : null;
        }
        if (repo == null || repo.isBlank()) {
            return null;
        }
        io.github.vedmider.dylext.domain.model.EpochRef base = catalog.epochFor(repo);
        if (base == null) {
            return null;
        }
        return "working_changes".equals(name) ? base.asDirty() : base;
    }

    /** Combined savings summary (I-015): ledger totals enriched with saved + savedPercent + per-tool breakdown. */
    private ObjectNode savingsSummary() {
        var t = ledger.totals();
        ObjectNode o = json.createObjectNode();
        o.put("calls", t.calls());
        o.put("tokensServed", t.tokensServed());
        o.put("baselineTokens", t.baselineTokens());
        o.put("saved", t.saved());
        o.put("savedPercent", Math.round(t.savedPercent() * 10.0) / 10.0);
        o.set("byTool", json.valueToTree(t.byTool()));
        o.set("cache", json.valueToTree(cache.stats()));
        o.set("analysis", json.valueToTree(analysisMetrics.summary()));
        return o;
    }

    private static final String WS = "workspacePath";
    private static final java.util.List<String> TARGET = java.util.List.of("symbolId", "repo", WS, "symbol", "revision");
    private static final java.util.List<String> FINDINGS_ARGS = java.util.List.of("repo", WS, "findings", "checkedRules",
            "sarif", "executionMode", "limit");

    /** Optional arguments per tool (S5.6); required ones come from the {@code tool(...)} call. */
    private static final java.util.Map<String, java.util.List<String>> OPTIONAL = java.util.Map.ofEntries(
            java.util.Map.entry("search_symbols", java.util.List.of("topK", "pathPrefix", "mode")),
            java.util.Map.entry("impact_of", java.util.List.of("limit")),
            java.util.Map.entry("recent_changes", java.util.List.of("path", "limit")),
            java.util.Map.entry("working_changes", java.util.List.of("path")),
            java.util.Map.entry("change_set", java.util.List.of("mode", "commit")),
            java.util.Map.entry("review_change", concat(FINDINGS_ARGS, java.util.List.of("mode", "commit", "changesetId",
                    "includeIgnoredRules"))),
            java.util.Map.entry("review_pull_request", concat(FINDINGS_ARGS, java.util.List.of("headRef"))),
            java.util.Map.entry("code_corpus", java.util.List.of("offset", "limit")),
            java.util.Map.entry("index_events", java.util.List.of("after", "limit")),
            java.util.Map.entry("prepare_implementation_context",
                    java.util.List.of("repo", WS, "revision", "topK", "tokenBudget", "verbosity")),
            java.util.Map.entry("analyze_impact", concat(TARGET, java.util.List.of("limit", "tokenBudget", "verbosity"))),
            java.util.Map.entry("explain_symbol", concat(TARGET, java.util.List.of("limit", "tokenBudget", "verbosity"))),
            java.util.Map.entry("get_evidence", java.util.List.of("maxTokens")),
            java.util.Map.entry("session_fact", java.util.List.of("repo", "file", "symbol", "branch")),
            java.util.Map.entry("session_recall", java.util.List.of("full", "sections")),
            java.util.Map.entry("session_list", java.util.List.of("repo", "status", "text", "topK")));

    private static final java.util.Map<String, String> TYPES = java.util.Map.ofEntries(
            java.util.Map.entry("limit", "integer"), java.util.Map.entry("topK", "integer"),
            java.util.Map.entry("tokenBudget", "integer"), java.util.Map.entry("offset", "integer"),
            java.util.Map.entry("maxTokens", "integer"), java.util.Map.entry("after", "integer"),
            java.util.Map.entry("contractVersion", "integer"), java.util.Map.entry("full", "boolean"),
            java.util.Map.entry("includeIgnoredRules", "boolean"),
            java.util.Map.entry("includeTrace", "boolean"),
            java.util.Map.entry("ids", "array"), java.util.Map.entry("evidenceIds", "array"),
            java.util.Map.entry("checkedRules", "array"), java.util.Map.entry("findings", "array"),
            java.util.Map.entry("signals", "array"), java.util.Map.entry("entries", "array"),
            java.util.Map.entry("sections", "array"));

    /** Per-tool enums where an argument name means something else elsewhere ({@code tool.arg}). */
    private static final java.util.Map<String, java.util.List<String>> TOOL_ENUMS = java.util.Map.of(
            "search_symbols.mode", java.util.List.of("lexical", "semantic", "hybrid"));

    private static final java.util.Map<String, java.util.List<String>> ENUMS = java.util.Map.of(
            "verbosity", java.util.List.of("compact", "full"),
            "executionMode", java.util.List.of("fast", "extended"),
            "mode", java.util.List.of("working_tree", "commit"),
            "status", java.util.List.of("active", "done"),
            "contractVersion", java.util.List.of("1", "2"));

    private static java.util.List<String> concat(java.util.List<String> a, java.util.List<String> b) {
        java.util.List<String> out = new java.util.ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    private ObjectNode tool(String name, String description, String... requiredArgs) {
        ObjectNode t = json.createObjectNode();
        t.put("name", name);
        t.put("description", description);
        ObjectNode schema = t.putObject("inputSchema");
        schema.put("type", "object");
        ObjectNode props = schema.putObject("properties");
        ArrayNode required = schema.putArray("required");
        for (String arg : requiredArgs) {
            declare(props, name, arg);
            required.add(arg);
        }
        for (String arg : OPTIONAL.getOrDefault(name, java.util.List.of())) {
            declare(props, name, arg);
        }
        declare(props, name, "contractVersion");
        declare(props, name, "includeTrace");
        return t;
    }

    private static void declare(ObjectNode props, String tool, String arg) {
        if (props.has(arg)) {
            return;
        }
        String type = TYPES.getOrDefault(arg, "string");
        ObjectNode p = props.putObject(arg).put("type", type);
        if (type.equals("array")) {
            p.putObject("items").put("type", arg.equals("findings") || arg.equals("signals") || arg.equals("entries")
                    ? "object" : "string");
        }
        java.util.List<String> values = TOOL_ENUMS.getOrDefault(tool + "." + arg, ENUMS.get(arg));
        if (values != null) {
            ArrayNode e = p.putArray("enum");
            values.forEach(v -> {
                if (type.equals("integer")) {
                    e.add(Integer.parseInt(v));
                } else {
                    e.add(v);
                }
            });
        }
    }

    private static final int MAX_FANOUT = 50;
    private static final int RECALL_FACTS_DEFAULT = 20;

    private io.github.vedmider.dylext.domain.model.Session.Status parseStatus(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        return io.github.vedmider.dylext.domain.model.Session.Status.valueOf(s.toUpperCase());
    }

    /** symbolId as given, or repo|workspacePath + symbol name resolved server-side; revision must be HEAD. */
    private String targetSymbol(JsonNode args) {
        String bySymbolId = args.path("symbolId").asText(null);
        String repo = bySymbolId != null && !bySymbolId.isBlank() && bySymbolId.indexOf(':') > 0
                ? bySymbolId.substring(0, bySymbolId.indexOf(':'))
                : resolver.resolveRepo(args.path("repo").asText(null), args.path("workspacePath").asText(null));
        resolver.checkRevision(repo, args.path("revision").asText(null));
        return resolver.resolveSymbol(repo, bySymbolId, args.path("symbol").asText(null));
    }

    private static io.github.vedmider.dylext.domain.analysis.Verbosity verbosity(JsonNode args) {
        return io.github.vedmider.dylext.domain.analysis.Verbosity.fromWire(args.path("verbosity").asText(null));
    }

    private java.util.List<String> parseEvidenceIds(JsonNode args) {
        JsonNode arr = args.get("evidenceIds");
        if (arr == null || !arr.isArray()) {
            throw new IllegalArgumentException("missing required argument: evidenceIds (array)");
        }
        java.util.List<String> out = new java.util.ArrayList<>();
        arr.forEach(n -> out.add(n.asText()));
        return out;
    }

    private java.util.List<io.github.vedmider.dylext.domain.model.SymbolSignal> parseSignals(JsonNode args) {
        JsonNode arr = args.get("signals");
        if (arr == null || !arr.isArray() || arr.isEmpty()) {
            throw new IllegalArgumentException("missing required argument: signals (non-empty array)");
        }
        java.util.List<io.github.vedmider.dylext.domain.model.SymbolSignal> out = new java.util.ArrayList<>();
        for (JsonNode n : arr) {
            String id = n.path("symbolId").asText(null);
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("each signal needs a symbolId");
            }
            out.add(io.github.vedmider.dylext.domain.model.SymbolSignal.of(
                    id, n.path("coverage").asDouble(0.0), n.path("callFrequency").asDouble(0.0)));
        }
        return out;
    }

    private io.github.vedmider.dylext.domain.model.SessionEntry parseFact(JsonNode args) {
        return io.github.vedmider.dylext.domain.model.SessionEntry.fact(
                args.path("repo").asText(null), args.path("file").asText(null),
                args.path("symbol").asText(null), req(args, "what"), args.path("branch").asText(null));
    }

    private java.util.List<io.github.vedmider.dylext.domain.model.SessionEntry> parseEntries(JsonNode args) {
        JsonNode arr = args.get("entries");
        if (arr == null || !arr.isArray() || arr.isEmpty()) {
            throw new IllegalArgumentException("missing required argument: entries (non-empty array)");
        }
        java.util.List<io.github.vedmider.dylext.domain.model.SessionEntry> out = new java.util.ArrayList<>();
        for (JsonNode n : arr) {
            out.add(decisionEntry(n));
        }
        return out;
    }

    private static io.github.vedmider.dylext.domain.model.SessionEntry decisionEntry(JsonNode n) {
        String what = n.path("what").asText("");
        if (what.isBlank()) {
            throw new IllegalArgumentException("each committed entry requires 'what'");
        }
        io.github.vedmider.dylext.domain.model.SessionEntry.Type type =
                parseType(n.path("type").asText(null));
        return new io.github.vedmider.dylext.domain.model.SessionEntry(
                type, what, n.path("why").asText(null),
                n.path("repo").asText(null), n.path("file").asText(null),
                n.path("symbol").asText(null), null, n.path("branch").asText(null));
    }

    private static io.github.vedmider.dylext.domain.model.SessionEntry.Type parseType(String s) {
        if (s == null || s.isBlank()) {
            return io.github.vedmider.dylext.domain.model.SessionEntry.Type.DECISION;
        }
        return io.github.vedmider.dylext.domain.model.SessionEntry.Type.valueOf(s.toUpperCase());
    }

    /** Tiered read: default = all decisions + newest facts; full=true = everything; sections picks layers. */
    private Object recallView(io.github.vedmider.dylext.domain.model.Session s, JsonNode args) {
        if (s == null) {
            return null;
        }
        boolean full = args.path("full").asBoolean(false);
        java.util.Set<String> sections = new java.util.HashSet<>();
        JsonNode sectionsNode = args.get("sections");
        if (sectionsNode != null && sectionsNode.isArray()) {
            sectionsNode.forEach(x -> sections.add(x.asText("").toLowerCase()));
        }
        boolean wantDecisions = sections.isEmpty() || sections.contains("decisions");
        boolean wantFacts = sections.isEmpty() || sections.contains("facts");

        java.util.List<io.github.vedmider.dylext.domain.model.SessionEntry> decisions =
                wantDecisions ? s.decisions() : java.util.List.of();
        java.util.List<io.github.vedmider.dylext.domain.model.SessionEntry> facts;
        if (!wantFacts) {
            facts = java.util.List.of();
        } else if (full) {
            facts = s.facts();
        } else {
            int n = s.facts().size();
            facts = n <= RECALL_FACTS_DEFAULT ? s.facts()
                    : s.facts().subList(n - RECALL_FACTS_DEFAULT, n);
        }
        return new io.github.vedmider.dylext.domain.model.Session(
                s.id(), s.task(), s.status(), s.repos(), decisions, facts, s.updatedAt());
    }

    private io.github.vedmider.dylext.domain.port.in.SemanticSearchUseCase semantic;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSemantic(io.github.vedmider.dylext.domain.port.in.SemanticSearchUseCase semantic) {
        this.semantic = semantic;
    }

    private Object searchSymbols(JsonNode args) {
        String prefix = args.path("pathPrefix").asText(null);
        String mode = args.path("mode").asText("lexical");
        if (!mode.isBlank() && !mode.equals("lexical")) {
            if (semantic == null) {
                throw new IllegalArgumentException("mode " + mode + " is not available on this server");
            }
            return semantic.search(req(args, "repo"), req(args, "query"), clampTopK(args, 10), prefix, mode);
        }
        return prefix == null || prefix.isBlank()
                ? retrieve.searchSymbols(req(args, "repo"), req(args, "query"), clampTopK(args, 10))
                : retrieve.searchSymbols(req(args, "repo"), req(args, "query"), clampTopK(args, 10), prefix);
    }

    private static int clampTopK(JsonNode args, int fallback) {
        return clamp(args.path("topK").asInt(fallback), fallback);
    }

    private static int clampLimit(JsonNode args, int fallback) {
        return clamp(args.path("limit").asInt(fallback), fallback);
    }

    private static int clamp(int requested, int fallback) {
        if (requested <= 0) {
            return fallback;
        }
        return Math.min(requested, MAX_FANOUT);
    }

    private static String req(JsonNode args, String field) {
        JsonNode v = args.get(field);
        if (v == null || v.isNull() || v.asText().isBlank()) {
            throw new IllegalArgumentException("missing required argument: " + field);
        }
        return v.asText();
    }

    private String ok(JsonNode id, JsonNode result) {
        ObjectNode r = json.createObjectNode();
        r.put("jsonrpc", "2.0");
        r.set("id", id == null ? null : id);
        r.set("result", result);
        return r.toString();
    }

    private static final java.util.Set<String> ID_KEYS = java.util.Set.of("id", "symbolId", "srcId", "dstId");
    private static final java.util.Set<String> ID_ARRAYS = java.util.Set.of("callers", "tests");

    private int defaultContractVersion = 1;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDefaultContractVersion(@org.springframework.beans.factory.annotation.Value(
            "${dylext.contract.version:1}") int version) {
        if (version != 1 && version != 2) {
            throw new IllegalArgumentException("dylext.contract.version must be 1 or 2, was: " + version);
        }
        this.defaultContractVersion = version;
    }

    /** Output id format: 1 = legacy {@code repo:path:symbolPath}, 2 = stored {@code repo://} URIs (specs/S2.7). */
    private int contractVersion(JsonNode args) {
        JsonNode v = args.get("contractVersion");
        if (v == null || v.isNull()) {
            return defaultContractVersion;
        }
        if (!v.canConvertToInt() || (v.asInt() != 1 && v.asInt() != 2)) {
            throw new IllegalArgumentException("contractVersion must be 1 or 2, was: " + v);
        }
        return v.asInt();
    }

    private JsonNode idsToUris(JsonNode payload) {
        java.util.Set<String> ids = new java.util.LinkedHashSet<>();
        visitIds(payload, null, ids::add, null);
        if (ids.isEmpty()) {
            return payload;
        }
        java.util.Map<String, String> uris = resolver.urisFor(ids);
        if (uris.isEmpty()) {
            return payload;
        }
        JsonNode copy = payload.deepCopy();
        visitIds(copy, null, x -> { }, uris);
        return copy;
    }

    /** Walks id-bearing fields; collects them, or replaces them in place when {@code uris} is given. */
    private static void visitIds(JsonNode n, String key, java.util.function.Consumer<String> seen,
                                 java.util.Map<String, String> uris) {
        if (n.isObject()) {
            ObjectNode o = (ObjectNode) n;
            java.util.List<String> names = new java.util.ArrayList<>();
            o.fieldNames().forEachRemaining(names::add);
            for (String f : names) {
                JsonNode v = o.get(f);
                if (v.isTextual() && ID_KEYS.contains(f)) {
                    seen.accept(v.asText());
                    if (uris != null && uris.containsKey(v.asText())) {
                        o.put(f, uris.get(v.asText()));
                    }
                } else {
                    visitIds(v, f, seen, uris);
                }
            }
        } else if (n.isArray()) {
            ArrayNode a = (ArrayNode) n;
            for (int i = 0; i < a.size(); i++) {
                JsonNode v = a.get(i);
                if (v.isTextual() && key != null && ID_ARRAYS.contains(key)) {
                    seen.accept(v.asText());
                    if (uris != null && uris.containsKey(v.asText())) {
                        a.set(i, a.textNode(uris.get(v.asText())));
                    }
                } else {
                    visitIds(v, key, seen, uris);
                }
            }
        }
    }

    /** Lets every symbolId argument be a canonical {@code repo://} URI (specs/S2.7). */
    private JsonNode normalizeSymbolUri(JsonNode args) {
        JsonNode sid = args.get("symbolId");
        if (sid == null || !sid.isTextual() || !sid.asText().startsWith("repo://") || !args.isObject()) {
            return args;
        }
        ObjectNode copy = ((ObjectNode) args).deepCopy();
        copy.put("symbolId", resolver.normalizeSymbolId(sid.asText()));
        return copy;
    }

    private String toolError(JsonNode id, io.github.vedmider.dylext.domain.analysis.DylextToolException e) {
        ObjectNode r = json.createObjectNode();
        r.put("jsonrpc", "2.0");
        r.set("id", id == null ? null : id);
        ObjectNode err = r.putObject("error");
        err.put("code", -32001);
        err.put("message", e.getMessage());
        ObjectNode data = err.putObject("data");
        data.put("code", e.code());
        data.put("recovery", e.recoveryHint());
        return r.toString();
    }

    private String error(JsonNode id, int code, String message) {
        return error(id, code, message, null);
    }

    private String error(JsonNode id, int code, String message, ErrorCode detail) {
        ObjectNode r = json.createObjectNode();
        r.put("jsonrpc", "2.0");
        r.set("id", id == null ? null : id);
        ObjectNode err = r.putObject("error");
        err.put("code", code);
        err.put("message", message);
        if (detail != null) {
            err.putObject("data").put("code", detail.wire()).put("recovery", detail.recoveryHint());
        }
        return r.toString();
    }
}
