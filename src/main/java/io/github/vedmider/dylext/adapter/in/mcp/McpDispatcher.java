package io.github.vedmider.dylext.adapter.in.mcp;

import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.port.in.LedgerUseCase;
import io.github.vedmider.dylext.application.InteractiveActivity;
import io.github.vedmider.dylext.application.RequestResolver;
import io.github.vedmider.dylext.application.ResponseCache;
import io.github.vedmider.dylext.domain.model.EpochRef;
import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.slf4j.MDC;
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
    private final LedgerUseCase ledger;
    private final RepoCatalogUseCase catalog;
    private final boolean epochEnabled;
    private final ResponseCache cache;
    private final RequestResolver resolver;
    private final InteractiveActivity interactive;
    private final int defaultContractVersion;
    private final Map<String, ToolHandler> handlers = new HashMap<>();

    /** Read tools whose result is tied to a specific repo epoch (cache key + freshness tag). */
    private static final Set<String> EPOCH_TOOLS = Set.of(
            "outline", "repo_overview", "search_symbols", "get_digest", "expand", "impact_of",
            "recent_changes", "working_changes", "index", "sync", "verify_claims");

    /** Deterministic reads cacheable by (tool, args, committed epoch). Excludes mutations and dirty/live reads. */
    private static final Set<String> CACHEABLE_TOOLS = Set.of(
            "outline", "repo_overview", "search_symbols", "get_digest", "expand", "impact_of",
            "recent_changes");

    /** Mutations whose effect the epoch (git HEAD) cannot capture — they must flush the read cache. */
    private static final Set<String> MUTATION_TOOLS = Set.of(
            "index", "sync", "ingest_signals", "set_summary");

    @Autowired
    public McpDispatcher(List<ToolHandler> toolHandlers, LedgerUseCase ledger,
                         RepoCatalogUseCase catalog,
                         @Value("${dylext.epoch.enabled:true}") boolean epochEnabled,
                         ResponseCache cache,
                         RequestResolver resolver,
                         ObjectProvider<InteractiveActivity> interactive,
                         @Value("${dylext.contract.version:2}") int defaultContractVersion) {
        this(toolHandlers, ledger, catalog, epochEnabled, cache, resolver, interactive.getIfAvailable(),
                defaultContractVersion);
    }

    McpDispatcher(List<ToolHandler> toolHandlers, LedgerUseCase ledger,
                  RepoCatalogUseCase catalog, boolean epochEnabled,
                  ResponseCache cache,
                  RequestResolver resolver,
                  InteractiveActivity interactive, int defaultContractVersion) {
        if (defaultContractVersion != 1 && defaultContractVersion != 2) {
            throw new IllegalArgumentException("dylext.contract.version must be 1 or 2, was: " + defaultContractVersion);
        }
        for (ToolHandler h : toolHandlers) {
            for (String tool : h.tools()) {
                if (handlers.put(tool, h) != null) {
                    throw new IllegalStateException("tool " + tool + " has two handlers");
                }
            }
        }
        this.ledger = ledger;
        this.catalog = catalog;
        this.epochEnabled = epochEnabled;
        this.cache = cache;
        this.resolver = resolver;
        this.interactive = interactive;
        this.defaultContractVersion = defaultContractVersion;
    }

    /** @return the JSON-RPC response string, or null for a notification (no id). */
    public String handle(String requestJson) {
        boolean ownTrace = MDC.get("traceId") == null;
        if (ownTrace) {
            MDC.put("traceId", UUID.randomUUID().toString().replace("-", ""));
        }
        try {
            return handleTraced(requestJson);
        } finally {
            if (ownTrace) {
                MDC.remove("traceId");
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
        r.putObject("serverInfo").put("name", "dylext").put("version", "1.0.0");
        r.set("instructions", initializeInstructions());
        return r;
    }

    /** Sent on initialize so any MCP client knows how to route questions (specs/S5.38). */
    static TextNode initializeInstructions() {
        return TextNode.valueOf("""
                Dylext: exact code structure, call graph and live git state of indexed repos.
                Start: list_repos; a new repo needs index {repo, root} once (later commits sync on read).
                Before an edit: prepare_implementation_context {repo, query}. What breaks: analyze_impact {repo, symbol}.
                What is X: explain_symbol {repo, symbol}. More rows: get_evidence {analysisId, evidenceIds}.
                Find code: search_symbols {repo, query, mode lexical|semantic|hybrid}; outline {repo, path};
                get_digest then expand {symbolId} for one body. Any file: find_files, read_file, search_text.
                Edits: working_changes, recent_changes; after editing review_change {repo} (or review_pull_request
                {repo, baseRef}). Ground citations: verify_symbols {ids}, verify_claims {answer, repo}.
                Results: ids are repo:// URIs (pass back verbatim); act on status and limitations[]
                (potential_impact, index_partial, staleness_unverified, semantic_unavailable); omitted rows are
                drillable. Prefer these tools over grep and whole-file reads for anything about structure,
                callers, tests or history.""");
    }

    private ObjectNode toolsList() {
        ArrayNode tools = json.createArrayNode();
        tools.add(tool("list_repos", "Indexed repos with root, branch, head, file and symbol counts."));
        tools.add(tool("repo_overview", "Languages, modules (maven/gradle/go/node/...) and top-level folders of an indexed repo.", "repo"));
        tools.add(tool("languages", "Languages Dylext can parse and how (in-process or sidecar); unavailable ones are not indexed."));
        tools.add(tool("outline", "File skeleton: every symbol's one-line signature.", "repo", "path"));
        tools.add(tool("find_files", "Repo-relative paths of the repo's working files (not ignored ones) by name: a plain "
                + "pattern is a case-insensitive substring, one with * ? [ a glob (** crosses directories). Optional "
                + "limit (default 200, max 1000); truncated when cut. For any file type (pom.xml, *.yml, *.sql, *.md).",
                "repo", "pattern"));
        tools.add(tool("read_file", "Verbatim lines of a working-tree file for editing: from/to (1-based, inclusive; "
                + "default the whole file, max 2000 lines) with totalLines, the indexed revision and dirty (differs from "
                + "HEAD). Paths outside the repo and binary files are rejected.", "repo", "path"));
        tools.add(tool("search_text", "Lines inside file bodies (any text file: code, XML, YAML, SQL, Markdown) matching "
                + "query - literal and case-sensitive, or a Java regex with regex:true. Each hit: path, line, text "
                + "(max 200 chars) and section (enclosing symbol, Markdown heading, YAML top-level key, SQL statement). "
                + "Optional pathPrefix, limit (default 50, max 500); files over 1 MB and binary files are skipped.",
                "repo", "query"));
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
                + "not touch), dylext.untested_change, dylext.override_contract (overriders not updated / a broken "
                + "@Override) and dylext.endpoint_changed (route handler added, removed, re-routed or changed), "
                + "plus optional findings[]{ruleId,severity,path,startLine,"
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
        tools.add(tool("index", "Index (or re-index) a repo once: every supported language (Java in-process; Python, Go, "
                + "TypeScript via sidecars), symbols, call graph and a snapshot; unparsed files are recorded by kind "
                + "(binary, generated, unsupported). Incremental by content hash. Needed once per repo; reads sync later "
                + "commits automatically.", "repo", "root"));
        tools.add(tool("sync", "Bring an indexed repo up to its current HEAD and working tree now (reads do this "
                + "automatically; use after a large rebase or to force it). Returns changed-file count.", "repo", "root"));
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
                + "depth 1..3 (default 1) adds callers of callers, each row with d=distance (potential_impact). "
                + "callerCount = all impact_of callers. omitted.more 'eA..eB' is a range get_evidence accepts. "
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

    private ObjectNode callTool(JsonNode params) {
        String name = params.path("name").asText("");
        if (interactive != null && !"index_events".equals(name)) {
            interactive.touch();   // the gateway relay polls index_events; that is not interactive traffic
        }
        JsonNode args = normalizeSymbolUri(params.path("arguments"));
        int version = contractVersion(args);
        EpochRef epoch = epochEnabled ? epochFor(name, args) : null;
        String cacheKey = cacheKey(name, args, epoch);

        JsonNode payloadJson;
        Boolean cached = cacheKey == null ? null : Boolean.FALSE;
        Optional<String> hit = cache.get(cacheKey);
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
            String trace = MDC.get("traceId");
            result.put("traceId", trace != null && !trace.isBlank() ? trace
                    : UUID.randomUUID().toString().replace("-", ""));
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
        ToolHandler h = handlers.get(name);
        if (h == null) {
            throw new IllegalArgumentException("unknown tool: " + name);
        }
        return h.call(name, args);
    }

    private JsonNode readTree(String jsonText) {
        try {
            return json.readTree(jsonText);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("corrupt cache entry", e);
        }
    }

    /** Cache key for a deterministic repo read, or null when the result must not be cached. */
    private String cacheKey(String name, JsonNode args, EpochRef epoch) {
        if (!cache.enabled() || !CACHEABLE_TOOLS.contains(name) || epoch == null || epoch.dirty()) {
            return null;
        }
        if (name.equals("search_symbols") && !args.path("mode").asText("lexical").equals("lexical")) {
            return null;   // S5.11c: results change as background embedding progresses, the epoch does not
        }
        List<String> fields = new ArrayList<>();
        args.fieldNames().forEachRemaining(fields::add);
        java.util.Collections.sort(fields);
        StringBuilder sb = new StringBuilder(name).append('|');
        for (String f : fields) {
            sb.append(f).append('=').append(args.path(f).asText()).append(';');
        }
        return sb.append('|').append(epoch.token()).toString();
    }

    /** The repo epoch this call's result is tied to, or null for non-repo tools / unresolvable repo. */
    private EpochRef epochFor(String name, JsonNode args) {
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
        EpochRef base = catalog.epochFor(repo);
        if (base == null) {
            return null;
        }
        return "working_changes".equals(name) ? base.asDirty() : base;
    }

    private static final String WS = "workspacePath";
    private static final List<String> TARGET = List.of("symbolId", "repo", WS, "symbol", "revision");
    private static final List<String> FINDINGS_ARGS = List.of("repo", WS, "findings", "checkedRules",
            "sarif", "executionMode", "limit");

    /** Optional arguments per tool (S5.6); required ones come from the {@code tool(...)} call. */
    private static final Map<String, List<String>> OPTIONAL = Map.ofEntries(
            Map.entry("search_symbols", List.of("topK", "pathPrefix", "mode", "revision")),
            Map.entry("outline", List.of("revision")),
            Map.entry("get_digest", List.of("revision")),
            Map.entry("find_files", List.of("limit")),
            Map.entry("read_file", List.of("from", "to")),
            Map.entry("search_text", List.of("regex", "pathPrefix", "limit")),
            Map.entry("impact_of", List.of("limit")),
            Map.entry("recent_changes", List.of("path", "limit")),
            Map.entry("working_changes", List.of("path")),
            Map.entry("change_set", List.of("mode", "commit")),
            Map.entry("review_change", concat(FINDINGS_ARGS, List.of("mode", "commit", "changesetId",
                    "includeIgnoredRules"))),
            Map.entry("review_pull_request", concat(FINDINGS_ARGS, List.of("headRef"))),
            Map.entry("code_corpus", List.of("offset", "limit")),
            Map.entry("index_events", List.of("after", "limit")),
            Map.entry("prepare_implementation_context",
                    List.of("repo", WS, "revision", "topK", "tokenBudget", "verbosity")),
            Map.entry("analyze_impact", concat(TARGET, List.of("limit", "tokenBudget", "verbosity", "depth"))),
            Map.entry("explain_symbol", concat(TARGET, List.of("limit", "tokenBudget", "verbosity"))),
            Map.entry("get_evidence", List.of("maxTokens")),
            Map.entry("session_fact", List.of("repo", "file", "symbol", "branch")),
            Map.entry("session_recall", List.of("full", "sections")),
            Map.entry("session_list", List.of("repo", "status", "text", "topK")));

    private static final Map<String, String> TYPES = Map.ofEntries(
            Map.entry("limit", "integer"), Map.entry("topK", "integer"),
            Map.entry("tokenBudget", "integer"), Map.entry("offset", "integer"),
            Map.entry("maxTokens", "integer"), Map.entry("after", "integer"),
            Map.entry("depth", "integer"), Map.entry("from", "integer"), Map.entry("to", "integer"),
            Map.entry("regex", "boolean"),
            Map.entry("contractVersion", "integer"), Map.entry("full", "boolean"),
            Map.entry("includeIgnoredRules", "boolean"),
            Map.entry("includeTrace", "boolean"),
            Map.entry("ids", "array"), Map.entry("evidenceIds", "array"),
            Map.entry("checkedRules", "array"), Map.entry("findings", "array"),
            Map.entry("signals", "array"), Map.entry("entries", "array"),
            Map.entry("sections", "array"));

    /** Per-tool enums where an argument name means something else elsewhere ({@code tool.arg}). */
    private static final Map<String, List<String>> TOOL_ENUMS = Map.of(
            "search_symbols.mode", List.of("lexical", "semantic", "hybrid"));

    private static final Map<String, List<String>> ENUMS = Map.of(
            "verbosity", List.of("compact", "full"),
            "executionMode", List.of("fast", "extended"),
            "mode", List.of("working_tree", "commit"),
            "status", List.of("active", "done"),
            "contractVersion", List.of("1", "2"));

    /** Argument descriptions (specs/S5.38): an MCP client learns every argument from tools/list alone. */
    private static final Map<String, String> ARG_DOCS = Map.ofEntries(
            Map.entry("repo", "Indexed repo name, as listed by list_repos (e.g. dylext)."),
            Map.entry("workspacePath", "Absolute path inside an indexed repo; used instead of repo when you only know the folder."),
            Map.entry("symbolId", "Symbol id: repo://<repo>/<path>#<symbolPath> (from any tool output) or legacy repo:path:symbolPath."),
            Map.entry("symbol", "Simple symbol name within repo (e.g. OrderService or save); an ambiguous name returns the candidate ids to pass as symbolId."),
            Map.entry("ids", "Symbol ids (repo:// URIs or legacy), at most 100."),
            Map.entry("path", "Repo-relative file path (e.g. src/main/java/a/B.java)."),
            Map.entry("pathPrefix", "Only results under this repo-relative folder (e.g. web/ or src/main/)."),
            Map.entry("pattern", "File name pattern: a plain case-insensitive substring, or a glob with * ? [ ] (** crosses folders)."),
            Map.entry("query", "What to look for: a name, identifier or plain-language task description."),
            Map.entry("regex", "Treat query as a Java regular expression instead of a literal (default false)."),
            Map.entry("mode", "Operating mode; allowed values are listed in enum."),
            Map.entry("revision", "Commit to answer at; only the indexed HEAD (HEAD or a sha prefix of it) is served."),
            Map.entry("root", "Absolute path of the repo checkout on the server's disk."),
            Map.entry("limit", "Maximum rows returned (each tool documents its default and maximum)."),
            Map.entry("topK", "Maximum number of top-ranked results."),
            Map.entry("offset", "Rows to skip, for paging."),
            Map.entry("after", "Return events with seq greater than this (0 = from the start); use next from the last page."),
            Map.entry("from", "First line to return, 1-based (default 1)."),
            Map.entry("to", "Last line to return, inclusive (default end of file; at most 2000 lines per call)."),
            Map.entry("tokenBudget", "Token ceiling for the whole response; lowest-ranked rows move to omitted (drillable), never silently dropped."),
            Map.entry("maxTokens", "Token ceiling for the returned evidence items."),
            Map.entry("verbosity", "compact (default: {id,cat,sym,at,sig} rows) or full (provenance per row)."),
            Map.entry("depth", "Caller hops: 1 = direct callers (default), 2-3 add callers of callers (all potential_impact)."),
            Map.entry("analysisId", "Id returned by analyze_impact, explain_symbol, prepare_implementation_context or a review."),
            Map.entry("evidenceIds", "Evidence ids from an analysis (e12) or ranges from omitted[].more (e121..e300)."),
            Map.entry("commit", "Commit sha or ref to review (with mode commit); default HEAD."),
            Map.entry("baseRef", "Branch or commit the pull request merges into (e.g. main)."),
            Map.entry("headRef", "Branch or commit of the pull request (default HEAD)."),
            Map.entry("changesetId", "Id of a change set from change_set or an earlier review; reviews exactly that diff."),
            Map.entry("findings", "Your own findings to validate against the diff: {ruleId,severity,path,startLine,endLine,side,message,symbolId}."),
            Map.entry("checkedRules", "Ids of prose rules from rules[] you evaluated and found no violation of."),
            Map.entry("sarif", "A SARIF 2.1.0 log (object or JSON string) whose results join the review as <tool>:<ruleId> findings."),
            Map.entry("executionMode", "fast (default, built-in rules) or extended (also runs the configured analyzer with a deadline)."),
            Map.entry("includeIgnoredRules", "Also evaluate rules from git-ignored local rule files (default false)."),
            Map.entry("ruleId", "Review rule id as returned in rules[] or findings (e.g. a/REVIEW.md#1)."),
            Map.entry("signals", "Runtime signals per symbol: [{symbolId, coverage 0..1, callFrequency}]."),
            Map.entry("answer", "Prose (an LLM answer, a doc, a PR text) whose code references are checked against the index."),
            Map.entry("text", "Free text for this tool (see the tool description)."),
            Map.entry("id", "Session id returned by session_start."),
            Map.entry("task", "One-line description of the task this session tracks."),
            Map.entry("what", "The mechanical fact to record (what changed), one line."),
            Map.entry("file", "Repo-relative file the fact is about."),
            Map.entry("branch", "Git branch the fact is about."),
            Map.entry("entries", "Decision-layer entries: [{type: decision|finding|next, what, why}]."),
            Map.entry("sections", "Layers to load: decisions and/or facts."),
            Map.entry("full", "Load every fact, not only the newest (default false)."),
            Map.entry("status", "Filter by session status."),
            Map.entry("contractVersion", "Output id format: 2 (default) repo:// URIs, 1 legacy repo:path:symbolPath."),
            Map.entry("includeTrace", "Add the request's traceId to the result (quote it in bug reports)."));

    private static final Map<String, String> TOOL_ARG_DOCS = Map.ofEntries(
            Map.entry("search_symbols.mode", "lexical (default, by name), semantic (by meaning) or hybrid (both fused; exact names rank first)."),
            Map.entry("change_set.mode", "working_tree (default: uncommitted changes vs HEAD) or commit (one commit vs its parent)."),
            Map.entry("review_change.mode", "working_tree (default: uncommitted changes vs HEAD) or commit (one commit vs its parent)."),
            Map.entry("search_text.query", "Text to find inside files (literal unless regex is true)."),
            Map.entry("prepare_implementation_context.query", "The task in plain language (e.g. invalidate the response cache after sync)."),
            Map.entry("review_change.limit", "Maximum findings shown."),
            Map.entry("review_pull_request.limit", "Maximum findings shown."),
            Map.entry("set_summary.text", "The purpose/intent note to attach to the symbol."),
            Map.entry("session_list.text", "Only sessions whose task contains this text."),
            Map.entry("session_list.topK", "Maximum sessions listed."),
            Map.entry("session_fact.symbol", "Symbol the fact is about (name or id)."),
            Map.entry("index.root", "Absolute path of the repo checkout to index (all supported languages; unparsed files are recorded by kind)."));

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> out = new ArrayList<>(a);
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
        for (String arg : OPTIONAL.getOrDefault(name, List.of())) {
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
        p.put("description", TOOL_ARG_DOCS.getOrDefault(tool + "." + arg, ARG_DOCS.getOrDefault(arg, arg)));
        if (type.equals("array")) {
            p.putObject("items").put("type", arg.equals("findings") || arg.equals("signals") || arg.equals("entries")
                    ? "object" : "string");
        }
        List<String> values = TOOL_ENUMS.getOrDefault(tool + "." + arg, ENUMS.get(arg));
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

    private String ok(JsonNode id, JsonNode result) {
        ObjectNode r = json.createObjectNode();
        r.put("jsonrpc", "2.0");
        r.set("id", id == null ? null : id);
        r.set("result", result);
        return r.toString();
    }

    private static final Set<String> ID_KEYS = Set.of("id", "symbolId", "srcId", "dstId");
    private static final Set<String> ID_ARRAYS = Set.of("callers", "tests");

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
        Set<String> ids = new LinkedHashSet<>();
        visitIds(payload, null, ids::add, null);
        if (ids.isEmpty()) {
            return payload;
        }
        Map<String, String> uris = resolver.urisFor(ids);
        if (uris.isEmpty()) {
            return payload;
        }
        JsonNode copy = payload.deepCopy();
        visitIds(copy, null, x -> { }, uris);
        return copy;
    }

    /** Walks id-bearing fields; collects them, or replaces them in place when {@code uris} is given. */
    private static void visitIds(JsonNode n, String key, Consumer<String> seen,
                                 Map<String, String> uris) {
        if (n.isObject()) {
            ObjectNode o = (ObjectNode) n;
            List<String> names = new ArrayList<>();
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

    /** Lets every id argument (also inside arrays and signals) be a canonical {@code repo://} URI (S2.7, S5.29). */
    private JsonNode normalizeSymbolUri(JsonNode args) {
        if (!args.isObject() || !args.toString().contains("repo://")) {
            return args;
        }
        JsonNode copy = args.deepCopy();
        normalizeIds(copy);
        return copy;
    }

    private void normalizeIds(JsonNode node) {
        if (node.isArray()) {
            node.forEach(this::normalizeIds);
            return;
        }
        if (!node.isObject()) {
            return;
        }
        ObjectNode obj = (ObjectNode) node;
        List<String> names = new ArrayList<>();
        obj.fieldNames().forEachRemaining(names::add);
        for (String name : names) {
            JsonNode v = obj.get(name);
            if (ID_KEYS.contains(name) && isUri(v)) {
                obj.put(name, resolver.normalizeSymbolId(v.asText()));
            } else if (v.isArray() && ("ids".equals(name) || ID_ARRAYS.contains(name))) {
                ArrayNode arr = (ArrayNode) v;
                for (int i = 0; i < arr.size(); i++) {
                    if (isUri(arr.get(i))) {
                        arr.set(i, json.getNodeFactory().textNode(resolver.normalizeSymbolId(arr.get(i).asText())));
                    } else {
                        normalizeIds(arr.get(i));
                    }
                }
            } else if (v.isContainerNode()) {
                normalizeIds(v);
            }
        }
    }

    private static boolean isUri(JsonNode v) {
        return v != null && v.isTextual() && v.asText().startsWith("repo://");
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
