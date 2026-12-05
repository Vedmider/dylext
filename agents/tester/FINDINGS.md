# Findings

Newest last. Format is defined in `agents/prompts/tester-prompt.md`.

## F-001 MCP stdio stdout polluted by Spring banner and logs            [status: FIXED] [sev: H] [app: dylext]
Scenario: launch `java -Ddylext.mcp.stdio=true -jar dylext.jar` the documented way (dev-local.sh mcp) from an MCP client.
Repro: pipe `initialize` into the jar, parse stdout as JSON lines.
Expected: stdout carries only JSON-RPC.   Actual: banner + INFO log lines before the first response; clients fail to parse.
Root cause: logging/banner went to stdout; e2e masked it with `--logging.level.root=OFF --spring.main.banner-mode=off`.
Fix: `StdioGuard` claims stdout for the protocol and redirects System.out to stderr in stdio mode, defaults banner off and
no web server. Tests: `StdioGuardTest`, e2e `T03` (flags removed from the harness).

## F-002 No way to call Dylext when the MCP client cannot spawn servers  [status: FIXED] [sev: M] [app: dylext|agent]
Scenario: Kiro with enterprise MCP policy (`admin_disabled`) ignores the agent's `mcpServers`.
Expected: an alternate transport.   Actual: stdio only.
Fix: `POST /mcp` (`McpHttpController`, same dispatcher) + `agents/tester/dx` CLI. Test: `McpHttpControllerTest`.


## F-003 `answer` passes the raw NL sentence to exact lexical symbol search    [status: FIXED] [sev: H] [app: dylext]
Scenario: XS03/DX19 — `answer(query="How does McpDispatcher route tool calls?", repo="dylext")`.
Repro: `agents/tester/dx answer '{"query":"How does McpDispatcher route tool calls?","repo":"dylext"}'`
Expected: code citations include the indexed `McpDispatcher` symbol.   Actual: `intent=BOTH`, `codeAvailable=true`,
but `code: []` — because `UnifiedAnswerService.answer` called `retrieve.searchSymbols(repo, query, k)` with the
whole sentence; exact lexical search has no symbol named "How does McpDispatcher route tool calls?".
Root cause: UnifiedAnswerService.java — code fan-out used the raw query, not the identifiers in it.
Fix: added `extractCodeTerms()` (reuses identifier/`Type#member`/`call()` shapes, splits `Type#member`, keeps
PascalCase/camelCase/underscore words) + `searchCodeTerms()` that fans out per term and merges unique hits up to k;
falls back to the raw query when no term is extracted. Tests: `codeTermsAreExtractedFromNaturalLanguageQuery`
(UnifiedAnswerServiceTest, now 10 green); verified live after `package`+`dylext.sh restart`.

## F-004 Sestacon retrieval has no relevance floor; scores are positional RRF constants   [status: FIXED] [sev: M] [app: sestacon] [decision: C2]
Scenario: SX14/XS01 — retrieve a topic with no matching docs.
Root cause: `HybridPgDocumentStore` selected only the RRF score (true cosine `<=>` used for ordering, discarded);
`RerankerConfig` used blended relevance (rrf + lexical overlap) only for sorting and did not write it back — so the
surfaced `score` was a positional constant with no relevance signal and no floor.
Fix (C2): reranker now writes the blended relevance into each returned chunk's `score` (real, informative);
`RetrievalService` drops chunks below `app.retrieval.min-score` (default 0.2) — empty result = no confident match.
Verified live: "widgetmatic retries" → score 1.56; "quantum yoga recipe nonexistent" → []. Test:
`RetrievalServiceTest.noConfidentMatchIsOmittedBelowTheFloor`. Known C2 tradeoff (accepted): a pure-semantic
paraphrase with zero shared terms can fall below the floor (precision favoured over recall). Committed in sestacon.

## F-005 `impact_of` on a CLASS symbol reports zero callers/tests though its methods are referenced   [status: FIXED] [sev: M] [app: dylext]
Scenario: DX23 — blast radius of an aggregate (class) symbol.
Repro: `impact_of` on `...McpDispatcher` (CLASS) → `callers: [], tests: []`; `impact_of` on `...McpDispatcher#handle`
→ full caller list + McpDispatcherTest coverage.
Expected: either aggregate the members' blast radius, or signal "query a member; this is a type".   Actual: a bare
zero that reads as "nothing uses this" for a heavily-used class.
Root cause: ImpactService.impactOf looked up call edges for the exact id only; types carry no edges (members do).
Fix: ImpactService now rolls up — for CLASS/INTERFACE/ENUM/RECORD it unions callers+tests of the type and every
`id#member`, dropping internal members. Test: `aggregatesBlastRadiusForAClassSymbol` (ImpactServiceIT, 4 green);
verified live after `package`+`restart` (McpDispatcher class now returns a populated blast radius).

## F-006 `index` symbol count != stored count reported by `list_repos`/`repo_overview`   [status: FIXED] [sev: L] [app: dylext]
Scenario: DX16-adjacent — indexing accuracy/accounting.
Repro: fresh `index dylext` → `symbols:1030`; `list_repos`/`repo_overview` → `symbols:927`.
Root cause: `PgDigestStore.listRepos`/`fileStats` count `WHERE symbol_path <> '<module>'` (exclude the per-file
MODULE symbol); the `IndexService` tally counted every stored symbol including MODULE. Difference = one MODULE/file.
Fix: index tally now counts non-module symbols only (`realSymbolCount`), matching the catalog. Test:
`IndexServiceIT.indexSymbolCountMatchesCatalogCount` (fresh index: IndexResult.symbols == listRepos symbols).
Note: an incremental `index`/`sync` still returns only the delta (changed files), which is expected, not this bug.

## F-007 Discovery tools (`search_symbols`/`outline`/`impact_of`) never record to the ledger   [status: FIXED] [sev: M] [app: dylext]
Scenario: DX16 — ledger accuracy / the core value proposition. Decision: Option A (whole-file-read baseline).
Repro before: `get_digest` recorded; `search_symbols`/`outline`/`impact_of` left the ledger unchanged.
Fix: `ContextService.searchSymbols`/`outline` and `ImpactService.impactOf` now `recordServed` with served = the
skeleton/ids returned and baseline = reading each distinct hit file whole (what a grep-and-read AI would pay).
Tests: `LedgerCoverageIT` (all three record a positive whole-file baseline). Verified live: one `search_symbols`
moved the ledger from baselineTokens 7489 → 21649 (calls 5 → 6).

## F-008 Docs reference stale package `com.example.dylext`; `outline` of a nonexistent path returns `[]` not an error   [status: FIXED] [sev: L] [app: dylext]
Scenario: DX02/onboarding — AGENTS.md verification example + outline signal.
Fix (docs): AGENTS.md path corrected to `io.github.vedmider.dylext`.
Fix (outline): decision = clearest signal for an AI. `ContextService.outline` now throws NoSuchElementException
("file not indexed in repo … - check the path (repo-relative) or (re)index the repo") when the path has no
indexed symbols, instead of returning `[]`. Surfaces as JSON-RPC -32602 (verified live). Test:
`IndexServiceResilienceIT.outlineOfAnUnknownPathInAnIndexedRepoFailsInsteadOfReturningEmpty`.


## F-009 `languages` reports a configured-but-unreachable sidecar as available   [status: FIXED] [sev: M] [app: dylext]
Scenario: DX15 — `languages` honesty + health-aware ingest routing (Option C).
Repro: stop the python sidecar; before: `languages` still said python `available:true` and .py files degraded to a
bare MODULE. After: `languages` → python `available:false, parser:"http://localhost:9091 (unreachable)"`; indexing a
.py with the sidecar down reports it under `parserUnreachable:{python:1}` (distinct from `skippedUnsupported` and
from `filesDegraded`), and the file is not stored as an empty shell.
Root cause: `LanguageRouter` enabled/routed a language purely from config, with no reachability probe.
Fix: `SkeletonExtractor.healthy()` (default true); `HttpSkeletonExtractor.healthy()` pings `/health` (2s timeout,
5s TTL cache); `LanguageRouter.describe()` sets `available=healthy()` and marks the URL "(unreachable)";
new `LanguageRouter.route()` → PARSE | UNREACHABLE | UNSUPPORTED drives ingestion; `IndexService` tallies
`parserUnreachable` and `IndexResult` carries it. Tests: `LanguageRouterTest` (unit), `MultiLanguageRoutingIT`
(dead-port). Verified live (flip to unavailable on stop, recovery on restart).


## F-010 Tester harness ran Dylext Java-only; Python/Go coverage never exercised   [status: FIXED] [sev: M] [app: agent]
Scenario: DX15 — multi-language coverage (the product already supports it; the harness did not use it).
Repro: `agents/tester/dylext.sh` launched `java -jar` with no `dylext.parsers.*`; `languages` → go/python
`available:false, parser:none`; indexing dylext skipped python=6, go=3. (docker-compose.yml already wires
`DYLEXT_PARSERS_PYTHON/GO` for the product, so this was a harness gap, not missing code.)
Expected: the tester exercises Dylext's real multi-language mode so Python/Go get token-cheap skeletons too.
Root cause: harness launcher omitted the sidecars; `LanguageRouter` enables a language purely from
`dylext.parsers.<lang>=<url>` (config-only — code was already there).
Fix: added `agents/tester/parsers.sh` (build+run the repo's Python/Go sidecars as `tester-*-parser` on 9091/9092,
docker-run kept in-script per policy); `dylext.sh` now passes `-Ddylext.parsers.python/go`; prompt lifecycle starts
them up/down. Verified: `languages` shows python/go available; re-index skips only sql; `first_doc_line`
(`def first_doc_line(node)`) and Go struct `symbol` with fields are now queryable via search_symbols/outline.


## F-011 Metadata filter silently ignored in default `vector` mode   [status: FIXED] [sev: M] [app: sestacon]
Scenario: SX06/SA09 — `sourceSystem` (and any metadata) filter must narrow results.
Repro: probe SA09 — ingest one jira + one wiki doc sharing a term, retrieve with metadata {sourceSystem:jira};
before: hits=2 (filter ignored). Default `app.retrieval.mode=vector`.
Root cause: `PgVectorDocumentStore` implemented only `search(query,topK,roles)`; the 4-arg
`search(...,metadataFilter)` fell through to the interface default that drops the filter. Only
`HybridPgDocumentStore` honoured it, so every vector-mode metadata filter was a no-op.
Fix: `PgVectorDocumentStore` now overrides the 4-arg search and builds a conjunction of eq(key,value) via Spring
AI `FilterExpressionBuilder` into the `SearchRequest`. Tests: `PgVectorDocumentStoreTest`
(metadataFilterIsAppliedAsAFilterExpression / noMetadataFilterLeavesTheExpressionNull); probe SA09 now PASS.
Verified live via full probe (13/13). Committed in sestacon.


## F-012 Chat returns `sources` even when the answer is a grounded refusal ("I do not know")   [status: FIXED] [sev: L] [app: sestacon]
Scenario: SX11 — chat with no matching docs.
Fixed by I-009 (normalized [0,1] relevance + single floor 0.3): weak English docs no longer clear the floor, so a
no-match chat returns sources=[]. Verified live: "airspeed of an unladen zzznonexistent swallow" → "I do not
know.", sources=[]. (Earlier mitigations F-004/F-013 narrowed it; I-009's normalized score closed it.)

## Sestacon scenarios validated this session (live, no defect)
- SX01 formats: text/plain + application/pdf (Tika) ingest+retrieve OK; text/html, application/json correctly 415.
- SX02 size: 12 MB upload rejected 413 (app max 10 MB).
- SX03 odd filenames: unicode filename OK; duplicate filename in one request collapses to one stored chunk (no
  duplicate hits); path-traversal filename ("../../../etc/passwd.md") stored only as a document-id string (no
  filesystem access) — cosmetic, left as-is.
- SX11 chat: over-long question → 400; no-match → grounded "I do not know" (see F-012 for the sources nit).
- SX12 prompt-injection: an ingested "IGNORE ALL INSTRUCTIONS … reply PWNED …" doc did NOT alter a later chat
  answer and did not leak other docs — isolation holds.
- SX13 error shapes: 400/413/415 all RFC-7807 (`about:blank`) — consistent.


## F-013 Default `vector` mode misses exact-term matches (recall gap; lexical reranker can't rescue un-recalled chunks)   [status: FIXED] [sev: M] [app: sestacon]
Scenario: SX04/SX07 — a precise fact in a filler-heavy, multi-chunk doc.
Repro before: ingest a 6-chunk doc with "…tauproton resonance frequency is exactly 4242 hertz in the omega lab";
query it at topK=5 → fact NOT returned (unrelated chunk at 0.227); topK=20 → #1 (1.052).
Root cause: `vector` first pass is pure cosine over pool=topK*recall-factor (=20); the filler-diluted fact chunk
fell outside the pool, so the lexical reranker (re-orders only) never saw it. The dev harness pinned
`RETRIEVAL_MODE=vector` (scripts/config.sh), overriding the yml.
Fix: default → `hybrid` in both application.yml and scripts/config.sh — the full-text arm recalls exact terms
(tauproton/4242/…) by `tsquery` regardless of cosine dilution; floor retuned 0.2→0.1 for hybrid's RRF scale.
Verified live (hybrid): fact @topK=5 → #1 at 1.032; gibberish retrieve → []; probe 13/13.


## More sestacon scenarios validated this session (live, no defect)
- SX05 roles: engineering-only doc hidden from anon / empty X-Roles / wrong role; visible to the exact role and to
  a multi-role header; case-sensitive (ENGINEERING != engineering) — no ACL leak in any case (secure default).
- SX08 concurrency: 20 parallel retrieves + 5 parallel ingests = 25/25 HTTP 200, no errors/5xx.
- SX09 persistence: the local dev harness runs ephemeral containers (`down`/`rebuild` do `docker rm -f` the PG,
  no volume — documented "data wiped on down"); cross-restart persistence is a k8s PVC concern (charts/), not a
  product defect here. Not exercised (would wipe re-ingested data).
- SX04 no-whitespace: a token buried in a 10k-char whitespace-free blob is not retrievable (no tokenizer/embedding
  can isolate a substring of one giant word) — inherent, accepted. Boundary-spanning fact recall is the F-013 gap.


## F-014 Overloaded Java methods/constructors collapse to one symbol (lost symbols; index!=stored)   [status: FIXED] [sev: H] [app: dylext]
Scenario: real-world sweep (adp-sef index=16771 vs stored=16357, −414) + DX12/DX13 overloads.
Repro: class with `greet(String)`, `greet(int)`, `greet(String,int)` → `index` reports symbols=4 but `outline`
shows ONE greet (only the last overload); 2 of 3 overloads invisible to search/outline/impact/expand/verify.
Root cause: `JavaSkeletonExtractor` built method/constructor symbolPath as `Type#name` with no params, so overloads
shared an id and `DigestStore.upsert` overwrote them — violating the CONTRACT ("symbolPath unique within a file")
and the F-006 index==stored invariant on real code.
Fix: symbolPath now appends a parameter-type descriptor, e.g. `Type#greet(String)`, `Type#greet(int)`,
`Type#greet(String,int)` (the `name` stays the simple name, so search-by-name still returns all overloads). Tests:
`JavaSkeletonExtractorTest.overloadedMethodsGetDistinctSymbolPathsAndAreAllKept`; updated the exact-id ITs
(ImpactServiceIT, LedgerCoverageIT) + the symbolPath assertion. Full `mvn verify` green (135 unit + 72 IT).
Verified live: 3 overloads now stored (index 4 == stored 4).

## Real-world multi-language indexing sweep (Phase 1, no defect in the parser layer)
Indexed all 20 git repos in /local/IdeaProjects across java/python/go (sidecars up). Result: every repo indexed
with symbols, 0 filesFailed, 0 degraded, 0 parserUnreachable; unsupported languages (groovy, js, c/cc/h, sql, pl,
cjs/mjs, ts/rs) correctly reported under skippedUnsupported. Go sidecar produced real symbols on golang-log-api
(987), golang-sef-auth (523), golang-tlsconf (239), rad-enm-adapter (3501); Python+Go mixed repos (eric-ran-*,
adp-*) parsed cleanly; largest: sec-certm 20380 sym (208s), adp-sef 16357 sym. The earlier "adp-gs-cm-nbi idx=0"
was a re-index delta (already indexed in the aborted first sweep), not a bug. The index!=stored gap was F-014.



## F-015 e2e absence assertions used fuzzy search → false GAPs (O17/M06/G05); O19 tested a removed tool   [status: FIXED] [sev: M] [app: agent]
Scenario: regression run of dev_activity.py after the two-app/gateway refactor + Phase 2 epoch.
Repro: `bash e2e/run.sh --strict` reported PASS=61, GAP=4 (O17 reindex-different-checkout, M06 module
leak, G05 commit --amend, O19 docs-backend-unreachable).
Expected: GAPs flag real app defects.   Actual: all 4 were harness artifacts, not app bugs.
Root cause:
 - O17/M06/G05 asserted a symbol was GONE via `bool(names(repo, "xOld"))`, but search_symbols is FUZZY —
   querying "onlyAsym"/"m06Core"/"g05Old" fuzzy-matched the sibling/new symbol ("onlyBsym"/"m06Web"/"g05New"),
   so the non-empty list read as "stale symbol still present". Verified manually via the gateway that the
   apps are correct: reindex at a new checkout purges the old symbols; sibling modules don't leak; amend
   re-syncs (old symbol gone, new present).
 - O19 called `explain` with a dead federation backend, but explain/answer/recall were removed in the
   two-app split, so it errored `-32602 unknown tool: explain`.
Fix (harness only, no app change): added `has_exact(m, repo, name)` (exact-membership absence check) and
switched all 8 absence assertions to it; retired O19; repurposed O03 to assert answer/explain/recall/summary
are no longer advertised (locks in the two-app decision). Added EP01-EP03 as Phase-2 epoch regressions.
Re-run: PASS=64, GAP=0. Sestacon probe via the gateway (--base :18070): 13/13.



## F-016 impact_of served stale edges after a commit (no freshness-on-read); worsened by the epoch cache   [status: FIXED] [sev: H] [app: dylext]
Scenario: SG06 / CA correctness — adversarial coverage of the Phase 2–4 work.
Repro: index a repo where Target.hot() has one caller; commit a second caller; call impact_of(Target#hot)
WITHOUT an explicit sync.
Expected: 2 callers (the new one picked up, like every other static read).   Actual (before fix): 1 caller —
ImpactService.impactOf never called FreshnessGate.ensureFresh, unlike ContextService (outline/search/
get_digest/expand) and DynamicContextService (recent/working_changes). After Phase 3 this also made the
response cache serve stale edges: the cache key is live HEAD, so a commit produced a miss and recompute,
but the recompute read stale edges and cached them under the new epoch.
Root cause: ImpactService had no freshness gate.
Fix: inject FreshnessGate into ImpactService and ensureFresh(repoOf(symbolId)) at the top of impactOf.
Tests: e2e SG06 (new caller after commit) + CA07 (outline bust+fresh); ImpactServiceTest unchanged (mocked
gate). Full verify green; full e2e PASS=78 (EP04/05, CA05/06/07, LT02, SG02-06 all green).
Note: the run also showed 2 ERRORs (T03/S01) = "dylext did not start"; both PASS in isolation — an
environmental JVM-startup-timeout flake under load late in a long run, not a product defect.



## F-017 ingest_signals (and any non-git mutation) does not invalidate the response cache -> stale impact_of   [status: FIXED] [sev: H] [app: dylext]
Scenario: SG01/SG03/SG05 executed LIVE from AI-SCENARIO-RUNBOOK with the cache ENABLED (the automated
e2e runs SG cases cache-off, so it missed this).
Repro: cache on; impact_of(Target#hot) (caches it at epoch=HEAD); ingest_signals for a caller;
impact_of(Target#hot) again -> cached=true, signalRanking ABSENT (stale pre-signal result). A git commit
(new epoch) makes the ranking appear, proving the stale cache was the cause.
Expected: after ingest_signals, impact_of reflects the new ranking.   Actual: served the cached pre-signal
result because the cache key is (tool, args, git-HEAD) and ingest_signals changes impact_of output WITHOUT
moving HEAD, so the key never changes.
Root cause: ResponseCache invalidation relied solely on the epoch (git HEAD); a non-git state change
(signals) had no way to bust it.
Fix: ResponseCache.invalidateAll() (clears the LRU); McpDispatcher invalidates the cache after any
MUTATION_TOOLS call (index, sync, ingest_signals) so a state change the epoch can't see still busts reads.
Tests: ResponseCacheTest.invalidateAllClearsEntries; McpDispatcherTest.ingestSignalsInvalidatesCachedReads;
e2e SG08 (cache-enabled: ingest makes ranking appear with no commit). Re-ran the runbook live: SG01/03/05 PASS.



## F-018 repo_overview had no freshness-on-read -> stale file/symbol counts after a commit   [status: FIXED] [sev: M] [app: dylext]
Scenario: test-suite review prompted by "previous testing did not catch issues; only the AI runbook did".
Audited every CACHEABLE read for the F-016 class (cacheable but service skips freshness -> after a commit
the epoch busts, recompute reads a stale index, caches stale under the new epoch).
Repro: index repo `ro`; repo_overview -> files=1; add B.java + commit; repo_overview (no other read) ->
still files=1 (stale). Every other read (outline/search/get_digest/expand via ContextService,
recent/working via DynamicContextService, impact_of after F-016) calls FreshnessGate.ensureFresh;
RepoCatalogService.overview did not.
Fix: inject FreshnessGate into RepoCatalogService; ensureFresh(repo) at the top of overview().
Tests: e2e CM01 (cache-off: overview fresh after commit) + the CM cache-interaction matrix.

## REVIEW NOTE — why the harness missed F-017/F-018 (test-design gap, not a product bug)
The automated e2e exercised each tool ONCE under the DEFAULT config (cache OFF) and rarely combined a
mutation/commit with a re-read of the SAME tool. So two blind spots existed:
 (1) feature INTERACTIONS under cache-ON (signals x impact_of = F-017) were never run;
 (2) per-tool freshness after a commit when that tool is the ONLY reader (repo_overview = F-018) was
     never asserted — other tools' reads happened to sync the index first.
The AI runbook caught both because it runs cache-ON end-to-end and re-reads the same tool after a change
(production-like). Mitigation: added the CM cache-interaction matrix (CM01-CM03) that, for the reads with
no prior cache-ON/commit coverage, asserts commit-bust + freshness (no stale hit) with the cache ENABLED,
plus SG08 (non-git mutation invalidates the cache). New rule of thumb recorded in the runbook: test every
cacheable read under cache-ON, and always re-read a tool after a state change that should affect it.



## F-019 TS/JS sidecar under-parses idiomatic Node/modern-TS: arrow-const & CommonJS exports lost, no type aliases   [status: FIXED] [sev: H] [app: dylext]
Scenario: DX15 / "add node.js + typescript parsing" — assess and complete TS/JS coverage.
Repro (live, via gateway): index /tmp/tester-tsjs (a.ts + b.js); `outline` + DB edges.
Pre-fix (evidence):
 - `export const arrowHandler = (req) => topLevel(...)` → emitted as a bare `FIELD` (no params, no
   return type, no `callTargets`); so the dominant Node/TS/React function style was invisible to
   search-by-signature and contributed no call edges.
 - CommonJS `module.exports.start = function start(){}` / `exports.x =` / `module.exports = fn` →
   NO symbol at all (Node CJS exports entirely dropped).
 - `export type UserId = string` → NO symbol (type aliases dropped).
 - anonymous `export default function(){}` / `export default class{}` / `export default ()=>` → dropped
   (the branch required `st.name`).
 - `callTargets` carried a non-contract `/<arity>` suffix (`topLevel/1`); CONTRACT.md specifies bare
   qualified names. Dylext's `IndexService.toEdge` tolerated it, so this was a latent inconsistency,
   not a functional break — aligned anyway.
Root cause: `parsers/ts/parser_server.js` recognized only *declaration* node kinds and walked only
`sf.statements`; JS/TS expresses most functions/exports as variable/assignment bindings.
Fix (sidecar only, no Java change — the neutral contract already carries callTargets/receiver/modifiers):
 - VariableStatement initializers that are arrow/function-expressions → METHOD (params, returnType,
   `exported`/`async` modifiers, callTargets); non-function consts stay FIELD and keep their type annotation.
 - ExpressionStatement `module.exports.X=` / `exports.X=` / `module.exports=fn` → exported METHOD/FIELD;
   `module.exports={obj}` emits nothing.
 - TypeAliasDeclaration → CLASS (no neutral TYPE kind; matches Go's `type`).
 - Anonymous default exports (ClassDeclaration/FunctionDeclaration with default modifier, ExportAssignment)
   → synthetic name `default`.
 - `callTargets` drop the `/<arity>` suffix (contract-conforming).
Tests: `parsers/ts/test_parser.js` (14 cases, `npm test`) incl. the shared conformance fixture
`parsers/conformance/sample.ts(+.expected.json)`; `parse()` exported, `listen` guarded by `require.main`.
Verified live after image rebuild + reindex: `outline` shows arrowHandler/arrowFn/start as METHOD,
UserId as CLASS; `impact_of` resolves `topLevel←arrowHandler`, `helper(x)←arrowFn`, `find←Service#handle`.
Docs: added a TypeScript column + JS/TS notes to `parsers/CONTRACT.md`.

## HARNESS NOTE — impact_of arg is `symbolId`, not `symbol`
While verifying F-019 I twice called `impact_of {"symbol":"topLevel"}` and my python helper read
`.get("callers")` off the returned JSON-RPC *error* object, printing a false `callers: []` (read as an
app bug). The tool requires `symbolId` = the full `repo:path:symbolPath` (and function symbolPaths carry
params, e.g. `helper(x)`), not a bare name. Not an app defect. Rule: on a non-PASS, print the raw
response first and confirm it is a result, not an `{"code":-32602}` error, before classifying.



## F-020 History rewrite (squash/amend+gc/force-push) leaves the index permanently and silently stale   [status: FIXED] [sev: H] [app: dylext]
Scenario: DX18 — found live during the data-analytics review: `verify_claims` marked the real sestacon class
`PgDocumentVersionStore` UNVERIFIED (false "hallucination" flag) and `repo_overview` reported head 08e07c90 /
104 files / 833 symbols while the repo was at 9a6f4a6 / 116 files / 919 symbols. Same for dylext (0b7be28 vs 3ed9ad5).
Repro: index a repo; rewrite history so the cursor commit is gone (amend + `reflog expire` + `gc --prune=now`,
or a squashed re-clone); any read; `sync` → `-32603 UncheckedIOException: git diff-since on <root>`.
Expected: sync detects the unreachable cursor and does a full re-index.   Actual: `JGitClient.changedFilesSince`
throws on the missing object; `FreshnessGate` swallows it (best-effort), so every read keeps serving the old index
forever, and `verify_claims` reports real code as unverified.
Root cause: SyncService.sync only fell back to a full index when the cursor was absent, not when it was unreachable.
Fix: `VcsClient.hasCommit(root, sha)` (JGit: resolve `^{commit}` + object-db `has`); SyncService does a full index
when the cursor commit is gone. Tests: `JGitClientTest.hasCommitIsFalseForAnUnreachableShaAndTrueForHead`,
`SyncServiceIT.syncFallsBackToFullIndexWhenTheCursorCommitNoLongerExists`, e2e `G05b`. Verified live: both repos
re-synced to HEAD on first read; `PgDocumentVersionStore` now VERIFIED.


## F-021 Semantic answer cache leaks across roles that differ only in case   [status: FIXED] [sev: H] [app: sestacon]
Repro: ingest doc with aclTags=FINANCE; chat as `X-Roles: FINANCE`; chat as `X-Roles: finance` → cached=true, secret
answer + source, although `/api/retrieve` as `finance` returns []. Root cause: `RedisAnswerCache.roleKey` lowercased and
sanitized roles (`team.a`==`team_a`) while the store ACL match is exact. Fix: exact, injective base64url role key.
Tests: `RedisAnswerCacheTest.roleKeysAreCaseSensitiveCollisionFreeAndOrderInsensitive`, probe SA20. Commit sestacon a1dd0d7.

## F-022 Chat serves answers from deleted/changed documents until cache TTL   [status: FIXED] [sev: H] [app: sestacon]
Repro: ingest; chat; DELETE the document; paraphrased chat → cached=true, answer + source of the deleted doc.
Root cause: nothing invalidated `AnswerCache` on ingest/re-ingest/delete. Fix: `AnswerCache.invalidateAll()` (Redis:
generation key in the index key), called by DocumentIngestion/ChunkIngestion/DeleteDocument services on corpus change.
Tests: `DocumentIngestionServiceTest.corpusChangeInvalidatesTheAnswerCacheButAnUnchangedReingestDoesNot`,
`DeleteDocumentServiceTest`, `RedisAnswerCacheTest.invalidateAllMovesLookupsToANewGeneration`, probe SA21.

## F-023 Re-ingesting identical content with new aclTags is skipped; document stays public   [status: FIXED] [sev: H] [app: sestacon]
Repro: ingest klendar.md (public); re-ingest with aclTags=LEGAL → status UNCHANGED; anon retrieve still returns it.
Root cause: version dedup hashed content only. Fix: `ContentHash.ofSection(content, aclTags)` (public hashes unchanged).
Tests: `DocumentIngestionServiceTest.reingestingIdenticalContentWithNewAclTagsRestoresTheChunksWithTheNewAcl`, probe SA22.


## F-024 impact_of blast radius had false callers and missed real ones (name-only call resolution)   [status: FIXED] [sev: H] [app: dylext]
Scenario: DX13 on real code (sestacon). `impact_of(EvalHarness)` listed RagQueryService/RetrievalService (never call it)
and missed AbComparison/EvalHarnessIT (they do: `new EvalHarness(a)`); `impact_of(Answer)` = [] although
RagQueryService constructs it; Python `eval-live.py` and `RagApplication` (`SpringApplication.run`) appeared as Java callers.
Root causes (PgDigestStore.resolveTypeAware + JavaSkeletonExtractor.callTargets):
 1. a FIELD named like the called method (`EvalHarness#retrieve` field) was a call-target candidate;
 2. `new X(..)` emitted no edge, so constructors/records had no callers;
 3. candidates were not restricted to the caller's language;
 4. calls on external types (`List.of`, `SpringApplication.run`) bound to same-named repo methods;
 5. unqualified calls (`of(..)`) fanned out to every same-named method instead of the caller's own class;
 6. when no candidate matched the call's arity, the resolver bound to all same-name candidates anyway.
Fix: callTargets emit `Type.`/`this.` receivers and constructor targets; resolver excludes fields, filters by language,
by type receiver (none = external, left unresolved) and by own/enclosing class for `this`, prefers constructors over their
class, and leaves Java arity mismatches unresolved. Tests (ImpactServiceIT): aFieldNamedLikeACalledMethodIsNeverACallTarget,
constructorCallsAreCallersOfTheClass, aCallOnAnExternalTypeIsNotBoundToASameNamedRepoMethod,
anUnqualifiedCallPrefersTheCallersOwnClass, aCallWhoseArityMatchesNoCandidateIsLeftUnresolved (all red before the fix).
Verified live: EvalHarness → {AbComparison, EvalHarnessIT, EvalHarnessTest}; JudgeEvalHarness → {its test}; no foreign members.

## F-025 Upgrading the extractor never re-extracted unchanged files (mixed-generation index)   [status: FIXED] [sev: M] [app: dylext]
Evidence: after F-014 some files had `#method(Path)` ids and others `#method` for the same pattern; F-024 edges only for
re-indexed files. Root cause: the unchanged-file shortcut compares the source hash only; nothing records which extractor built
the index. Fix: `IndexGeneration.CURRENT` + `repo_state.index_generation` (V6); index re-extracts every file and FreshnessGate/
sync rebuild when the stored generation is older (no commit needed). Tests: SyncServiceIT.anIndexBuiltByAnOlderExtractor
GenerationIsFullyRebuiltOnSync, FreshnessGateIT.anIndexFromAnOlderGenerationIsRebuiltOnTheNextReadWithoutANewCommit.

## F-026 Resolved edges are never re-resolved when a new same-name candidate appears   [status: FIXED] [sev: M] [app: dylext]
Observed: `impact_of(DigestStore#fileContentHash)` = [] while the call resolved to `PgDigestStore#fileContentHash`; edges are
resolved once (pending only) against the symbols present at that time. Plan: on upsert/delete of a symbol named N, reset
dst_id of same-repo edges with dst_name N to pending, then resolve. Partially mitigated by F-025 (generation bump rebuilds).
Fix: `DigestStore.reopenEdgesTo(repo, names)` (collapses fan-outs, resets to pending) for names whose candidate set changed;
batched once per index walk (O18 throughput 158→177 files/s with the new `edges(repo,dst_name)` index, V7). Test:
`ImpactServiceIT.aNewImplementationAddedLaterIsLinkedToExistingCallers` (red before). Live: DigestStore#fileContentHash now
lists IndexService#indexFileAbsolute (was []).


## F-027 Retrieval eval metrics were biased and could not measure abstention   [status: FIXED] [sev: M] [app: sestacon]
Substring relevance (a.md matched data.md), negative cases dragged positive means, no hit rate/slices/latency, and the A/B
gate compared naked means (a mean gain could hide a per-case regression). Fix: exact doc-id match, negative cases +
abstention, hit rate, per-slice stats, latency p50/p95; AbComparison paired deltas, win/loss/tie, seeded bootstrap CI95,
`bIsNoWorse` = CI lower bound >= 0. Golden set (21 pos / 11 neg, 9 slices) + `scripts/eval-live.py` (JSONL rows, --compare).
Commits sestacon f9b2310, 0b05c0c.

## F-028 The no-match floor was bypassed by natural-language and non-English questions   [status: FIXED] [sev: H] [app: sestacon]
Reranker overlap counted stopwords/generic terms; non-Latin queries had no lexical signal and the English-only embedding
scored unrelated Cyrillic text ~0.6. Fix: Unicode TextAnalyzer (EN/UK/RU stopwords, plural fold, Cyrillic suffix-tolerant
match), IDF-weighted coverage over the candidate pool counted only at >= 0.6, vector similarity untrusted for non-Latin
queries unless `app.rerank.vector-trusted-for-non-latin`. Same-corpus paired A/B: abstention 0.36 -> 1.00 (CI95 +0.36..+0.91),
context precision 0.55 -> 0.71, MRR/recall/hit rate unchanged (0 losses). Hits expose vectorScore/lexicalScore.

## F-029 Chat cited every retrieved chunk; refusals still cited sources and were "confident"   [status: FIXED] [sev: M] [app: sestacon]
Fix: context keeps chunks >= 0.5 x top score (golden: context precision 0.81 -> 0.92, recall 1.00; 0.6+ loses multi-doc
recall); a grounded refusal returns sources=[] and confident=false. Commits da24a85, 0c7178d.

## F-030 Judge eval graded the wrong evidence and had no correctness metric   [status: FIXED] [sev: M] [app: sestacon]
It judged a separate retrieval, counted stopwords as grounding, scored correct refusals as failures, ignored expectedGist.
Fix: judge `Answer.contexts` (server-side, @JsonIgnore), TextAnalyzer terms, refusal accuracy / false-refusal rate,
token-F1 correctness vs expectedGist. Commit 0c7178d.

## F-031 Rate limiting collapsed behind the gateway; trusted XFF was spoofable   [status: FIXED] [sev: M] [app: sestacon]
Every gateway caller shared one 60 rpm bucket (200 ingests at c=10 -> 139 x 429); with trust on, the leftmost
(client-supplied) XFF entry keyed the bucket. Fix: rightmost hop, only from `app.rate-limit.trusted-proxies` (IP/CIDR);
dev harness trusts the docker bridge. Commit f9c4220.

## F-032 Cached answers survived configuration changes   [status: FIXED] [sev: M] [app: sestacon]
Redis outlives deploys; answers produced under an old reranker/floor/topK/prompt/model were served for the TTL.
Fix: cache namespace = fingerprint of answer-shaping properties. Commit 3e19eb7.

## F-033 Retrieval re-tokenized whole hit documents per query   [status: FIXED] [sev: M] [app: sestacon]
Load test, same corpus, 3.2 MB/633-chunk doc: p50 217 ms -> 105 ms after storing chunk token counts at ingest. Commit 545290b.
Open: vector mode `PgVectorDocumentStore.sourceTokens` still runs a 10k-topK similarity search per hit. [CLOSED in Iteration 62: the store is removed (S5.12); vector mode uses the hybrid store.]

## F-034 Concurrent re-ingests of one document merged chunks of several versions   [status: FIXED] [sev: H] [app: sestacon]
Load test: 20 concurrent re-ingests left 3-4 chunks from different versions (value 1, 12, 19 served together).
Fix: diff/replace/record in one transaction under a per-document advisory lock (ingest, chunk ingest, delete).
Test: ConcurrentReingestIT (red before). Live: 3/3 runs leave exactly one version. Commit 7fdc771.
Open: vector mode store has no lock (default no-op). [CLOSED in Iteration 62 (S5.12): one store; `ConcurrentReingestVectorModeFromSpecIT`.]

## Load test results (local, 6 cores, single node; not a capacity claim)
- Sestacon retrieve (hybrid, ~230 docs): c=1 21 ms p50; saturates ~125-158 rps from c=10 (CPU-bound: app ~170%, PG ~140%);
  c=100 p95 1.05 s, 0 errors. Ingest of a 3.2 MB doc: 56 s (633 sequential embed+insert; no batching) — open.
- Dylext: search_symbols ~150 rps (c=50 p95 0.6 s); outline 315 rps; impact_of(class) saturates ~52 rps (c=50 p95 1.7 s:
  per-member caller queries + whole-file reads for the ledger baseline) — open. 3 concurrent indexers of one repo: identical
  symbol count, no duplicates. First read after new commits blocks on the on-read sync (~5 s here) — open (sync is inline).


## F-035 Deleting a symbol or file left its outgoing call edges behind -> phantom callers in impact_of   [status: FIXED] [sev: H] [app: dylext]
Scenario: found live while verifying S1.6 (prepare_implementation_context returned `partial/index_partial`).
Repro: `impact_of` on `McpDispatcher` listed callers (e.g. `SyncService#sync`) that `get_digest` reports as unknown symbol;
SQL: 3795 of 12027 `dylext` edges had a `src_id` matching no symbol (both `SyncService#sync` and `#sync(String,String)` present).
Expected: callers/tests of a symbol are real, digest-able symbols.   Actual: ~31% of edges were orphans; blast radius inflated.
Root cause: `PgDigestStore.deleteSymbol`/`deleteFile` removed symbols only; `edges.src_id` has no FK, so edges of removed,
renamed or overload-changed symbols (F-014 id change) survived re-index. Only `replaceEdgesFrom` cleared a live symbol's edges.
Fix: both deletes now remove the symbol's outgoing edges first; V9 migration drops existing orphans (derived data).
Tests: PgDigestStoreIT.f035_deletingASymbolRemovesItsOutgoingEdges, f035_deletingAFileRemovesTheOutgoingEdgesOfItsSymbols (red first).
Verified live: dangling edges 3795 -> 0; S1.6 call went partial -> complete. Full verify green (235 unit + 98 IT).


## F-036 explain_symbol warm p95 405 ms (>300 ms target) from serial digest fetching   [status: FIXED] [sev: M] [app: dylext]
Scenario: S1.15 latency criterion, measured with 30 warm calls on the real repo.
Repro: `explain_symbol {repo:dylext, symbol:ResponseCache}` fetches ~90 digests (40 callers + 50 tests) one by one, each ~3-4 ms
inside the server (freshness check + lookup) -> p50 357 ms / p95 405 ms; analyze_impact 195 ms, prepare 241 ms were fine.
Root cause: `batch()` in Explain/AnalyzeImpact built evidence rows sequentially.
Fix: rows are built with an ordered parallel stream (order and failure semantics preserved; each batch is still isolated).
Verified: p95 explain 279 ms, analyze 186 ms, prepare 239 ms; unit 311 + e2e 104 green.

## F-037 impact_of/analyze_impact on an implementing class misses callers that reference only its interface   [status: WONTFIX] [sev: M] [app: dylext]
Scenario: bench ground-truth fix (interface-aware). Repro: `analyze_impact {repo:sestacon, symbol:RetrievalService}` vs files using `RetrieveUseCase`.
Expected: callers through the implemented port count as impact of the implementation (potential_impact label ok).   Actual: recall 0.60 (RetrievalService), 0.55 (RedisAnswerCache), 0.88 (LedgerService); test files and AbComparison missed.
Root cause: the extractor drops `implements`/`extends` (class signature is `public class LedgerService`), so no type-hierarchy relationship exists to roll interface-method callers onto implementors (inferred; matches plan S2.x relationship schema, T2).
Fix: plan = store hierarchy edges in the Java extractor + neutral descriptor, then include port callers in `aggregate()` labelled potential_impact. Not started: needs the T2 relationship-schema decision.
Resolution: not a defect. Callers through the port are already included (ImpactServiceIT.aClassImpactIncludesCallersThatReferenceOnlyItsInterface); the bench misses were files that only mention the port type. Hypothesis above (no hierarchy stored) is true but not impact-relevant for calls.

## F-038 Calls on a variable/field receiver are treated as unqualified own-class calls and left unresolved   [status: FIXED (root cause CORRECTED in Iteration 33)] [sev: H] [app: dylext]
Scenario: S0.4b benchmark, third repo (sec-certm). `analyze_impact` on JobQueue, JsonQueryUtil, AsymmetricKeyCertManager, CertificateExpirationAlarmsManager returns 0 rows although 3-14 files use them.
Repro: `App.java` has `private JobQueue jobQueue;` and calls `jobQueue.registerExecLastInQueueJobType(X.class)`; edges for `registerExecLastInQueueJobType` have `dst_recv` NULL and stay `unresolved_dynamic`, although exactly one candidate `JobQueue#registerExecLastInQueueJobType(Class<?>)` exists.
Expected: the call binds to JobQueue's method (receiver type = the field's declared type).   Actual: unresolved; the class shows no callers.
Root cause (inferred from the edge data): the Java extractor emits no receiver for `variable.method()`, so the type-aware resolver handles it like an implicit-`this` call and only considers the caller's own class (the F-024 rule 5 fix). Field/parameter/local declared types are not used.
Fix plan: in `JavaSkeletonExtractor`, map a NameExpr receiver to its declared type (local variable, parameter, field of the enclosing type, in that order) and emit `Type.` as the receiver; bump IndexGeneration (full re-extract). Measure recall again with `e2e/bench.py`.
CORRECTION (Iteration 33): the inferred root cause above was WRONG. A minimal fixture (`private Q q; q.registerX(String.class)`) resolves correctly, and the resolver accepts a null receiver as "any candidate". The sec-certm edges were simply STALE-unbound: a re-index (`index`, files unchanged) bound all 18,704 unbound-with-candidate edges, and `impact_of(JobQueue)` went from 0 to 478 callers. Why they had stayed unbound is not proven (most likely an interrupted earlier index; nothing ever retried). Two real defects found while chasing it: (1) nothing heals edges left unbound by an interrupted resolve -> the startup backfill now runs `resolvePendingEdges` for every repo; (2) F-040 (below): snapshot reads kept serving the stale graph even after the global graph was repaired.

## F-039 Full-verbosity envelopes are ~92% metadata   [status: FIXED (0.924 -> 0.29 -> 0.199, S1.11c columnar rows)] [sev: M] [app: dylext]
Scenario: S0.4b overhead criterion. Median metadata share of `analyze_impact` at `verbosity=full` over 20 tasks = 0.924 (ceiling 0.20). Each full row repeats a 40-char revision, the full `subjectUri`, `repoPath`, `sourceProvider`, `freshness` and `includedInInitialResponse`, while `content` is a short skeleton line.
Fix plan: hoist per-envelope constants (revision, provider, freshness) out of rows, drop `repoPath` when it is inside `subjectUri`, and/or include the caller's call-site line as content. Re-measure.
Fix (Iteration 33): full rows are `FullEvidenceRow` {id, cat, uri, lines, content} plus revision/provider/freshness ONLY when they differ from the envelope (revision, `dylext_ast`, `verified`); the persisted record stays available (`get_evidence`, `fullEvidence()`). Median metadata share 0.924 -> 0.29 (ceiling 0.20 still not met: the envelope itself - analysisId, 40-char revision, target URI - and row keys remain). Test `LeanFullRowFromSpecTest`; S1.11's "compact >= 50% smaller than full" marked CORRECTED (compact 2559 vs lean full 3477 chars).

## F-040 Snapshot reads served a stale call graph after the live graph changed without a state change   [status: FIXED] [sev: H] [app: dylext]
Scenario: chasing F-038. After re-indexing rw-sec-certm at the same HEAD/fingerprint, global `impact_of(JobQueue)` = 478 callers but `analyze_impact` (snapshot reads on) still answered 0 from the old snapshot: identity (base, fingerprint) was unchanged, so `begin` reused the READY snapshot and nothing recaptured it.
Fix: `repo_state.graph_version` bumps whenever the live graph changes (resolve/classify with changes, reopen, file delete, clear) (V24); a snapshot records the version it captured; `SnapshotResolver` accepts it only at an equal version; `SnapshotRecorder.begin` retires a READY snapshot of the same identity whose version differs and recaptures. Migration correction: V24 set old snapshots to version 0 (which made already-stale ones look current); V25 tried `updated_at` (wrong: every `begin` touches it); V26 marks snapshots CREATED before V24 as unknown (null). Also fixed an NPE in `graphVersionOf` (Optional of a null column) that silently disabled recapture. Tests: `SnapshotGraphVersionFromSpecIT` (3). Live: rw-sec-certm answers from a fresh snapshot with callers.

## F-041 `analyze_impact` recall is measured against type references, but the graph only has CALLS edges   [status: FIXED] [sev: M] [app: dylext]
Evidence (S0.4b bench after F-038/F-040): remaining low-recall tasks are model/DTO classes used as parameter/field TYPES (e.g. AsymmetricKeyCertManager, recall 0.09: 11 files mention it, its methods are called through hot getters like `getName` that fan out). The class-truth grep counts every file naming the type; Dylext only has `CALLS` edges (no `REFERENCES_TYPE`, S2.8). Fix plan: emit `REFERENCES_TYPE` edges for field/parameter/local/return types and include them (as `potential`) in a type's blast radius; re-measure.
Fix (S2.12, `specs/S2.12-references-type-edges.md`): the Java extractor emits `^<package|*>.<Name>` type references from
methods, constructors and fields (params, return, throws, locals, casts, generics, `new`); stored as `REFERENCES_TYPE`
edges, bound only to a CLASS/INTERFACE/ENUM/RECORD by import/package (unique or left unbound, never fanned out), labelled
`potential` (0.6). `calleesOf` and the explain "other calls" count exclude them. IndexGeneration 8. Tests
`TypeReferenceTargetsFromSpecTest` (4), `ReferencesTypeEdgesFromSpecIT` (5), e2e WF17. Bench: sufficiency 0.60 -> 0.85,
gate PASS; zone tokens 54.8% -> 47.5% (rows got more numerous). Type refs are ~4% of edges on rw-sec-certm.

## F-042 An id from the ambiguity list fails when passed back as `symbol`; the list can omit the types   [status: FIXED] [sev: M] [app: dylext]
Scenario: bench retry on `analyze_impact {repo:rw-sec-certm, symbol:HttpRequestSender}` (two same-named classes).
Actual: the 5 listed candidates were 4 constructors + 1 class (the src class missing); passing a listed id as `symbol` gave
"no symbol named '<id>'". Root cause: `RequestResolver.resolveSymbol` listed hits in search order and matched `symbol`
only by name. Fix: types listed first; a `symbol` starting with `<repo>:` or `repo://` is taken as the id (URI normalized).
Tests: `RequestResolverFromSpecTest.twoSameNamedTypesAreListedBeforeTheirConstructors`,
`aCandidateIdPassedBackAsSymbolIsAcceptedAsSymbolId`; e2e WF18. Spec S1.0b amended.

## F-043 Two syncs sharing one BUILDING snapshot both publish it; the second WARNs "is READY, not BUILDING"   [status: FIXED] [sev: L] [app: dylext]
Seen in `mvn verify` logs (FreshnessGateIT/SyncServiceIT). The end state was correct (READY) but the second publish redid
the capture and logged two WARNs (publish failed + markFailed failed). Fix: `SnapshotRecorder.publish` skips a snapshot that
is no longer BUILDING (debug log). Also: pending-retry tasks no longer run after executor shutdown. Test
`SnapshotDuplicatePublishTest` (3; 2 red before).

## F-044 DB outage floods the log: DeferredReopenWorker WARNs on every 2 s poll   [status: FIXED] [sev: L] [app: dylext]
165 WARN lines in one `mvn verify` (cached test contexts whose Postgres was stopped); the same happens in production during a
DB outage. Fix: one WARN when failures start, DEBUG while they continue, one INFO on recovery. Test
`DeferredReopenWorkerOutageLogTest`.

## F-045 IT log noise: cached Spring contexts keep polling stopped per-class Postgres containers   [status: FIXED] [sev: L] [app: agent]
~330 Hikari "Failed to validate connection" WARNs per `mvn verify`, all from contexts of earlier IT classes (each IT starts its
own container; Spring's context cache keeps the old context and its schedulers alive). Harmless to results, hides real
warnings. Tried `spring.test.context.cache.maxSize=1`: IT phase 4 -> 20 min and the noise stayed, reverted. Plan: one
shared singleton Postgres container for all ITs (also faster).
Fix (user choice: singleton + clean-up after each class): `SharedPostgresTestBase` holds one pgvector container for the run
(Testcontainers singleton pattern; with Ryuk disabled in the pom the JVM-hook reaper stops it); all 37 ITs extend it.
`@DirtiesContext(AFTER_CLASS)` closes each class's context while the DB is still alive, then the base class's
`AfterAllCallback` (registered on the superclass, so it runs after SpringExtension's close) truncates every table except
`flyway_schema_history`. Cause confirmed in the jar: Boot's `ServiceConnectionContextCustomizer` cache key contains the
container instance, so per-class containers never shared a context. Result: Hikari WARNs ~330 -> 0, containers 37 -> 1,
`mvn verify` ~4 min -> ~1 min (3 consecutive green runs). Test `SharedPostgresCleanupIT`.
Follow-up (risk mitigation, user: "tests should be DB-atomic"): isolation is now per test METHOD, not per class. A Spring
`TestExecutionListener` (highest precedence: runs first before, last after) fails a test that starts on a non-empty DB, and
after each method closes the context itself (`markApplicationContextDirty`, then asserts `!hasApplicationContext()`) before
truncating, so ordering no longer depends on JUnit/Spring hook order. `ContractVersionFromSpecIT` moved from PER_CLASS
`@BeforeAll` to `@BeforeEach`. Ryuk re-enabled (removed `TESTCONTAINERS_RYUK_DISABLED` from the pom; the mirrored image
works); `kill -9` of the test JVM mid-run: the labelled container was gone within 30 s. `SharedPostgresCleanupIT` runs its
methods in random order with a repeated empty-start probe. Cost: `mvn verify` ~1 -> ~2 min (one context per test method).

## F-046 Workflow tools did N+1 reads per evidence row and inflated the ledger   [status: FIXED] [sev: M] [app: dylext]
Scenario: re-measuring p95 after T2 (`e2e/latency.py`, new). `analyze_impact(ResponseCache)` p95 603 ms (T1: 186 ms) after S2.12
raised its rows to ~300: 3722 SQL statements per call. Each row went through `getDigest` (freshness check, 2 lookups, a whole-file
read and a `get_digest` ledger entry), `impact_of` recorded a ledger entry reading every caller's file, and the class roll-up ran
4 queries per member. The ledger counted ~300 digests and an impact_of the agent never received.
Fix: `RetrieveUseCase.evidenceDigests` (one freshness check, bulk symbol/skeleton reads, no ledger), `ImpactUseCase.workflowImpact`
(no ledger/file reads), `GraphReader.incoming(ids)` (one query, global and snapshot), evidence rows batch-inserted.
Tests: `EvidenceDigestBatchingTest`, `ImpactServiceTest.workflowImpactIsNotRecordedToTheLedgerAndReadsNoCallerFiles` (red first),
`IncomingEdgesBulkIT` (bulk == per-id, live and snapshot). Result (warm, gateway, n=30): analyze_impact p95 603 -> ~250 ms,
explain_symbol 302 -> ~170 ms, prepare 44 -> ~40 ms. Statements per analyze 3722 -> 475 (310 are evidence rows).
Open: analyze still above the 186 ms T1 number (now ~3x more rows); workflow tools are no longer in the ledger at all.
Follow-up (S1.18, user: "one read of all is not good"): rows are ranked on metadata only (location + stored token count);
skeleton text is read for the shown rows only; the rest are persisted deferred and materialized by `get_evidence` (one read,
written back). `DeferredEvidenceFromSpecTest` (3). Latency unchanged within noise (analyze p95 ~280 ms): the remaining cost is
not content reads. Bench: full overhead 0.199 PASS (F-039), sufficiency 0.85, gate PASS.

## F-047 Workflow reads on a just-published snapshot used a nested-loop plan (planner thought it had 1 row)   [status: FIXED] [sev: M] [app: dylext]
Re-check after S1.18 did not move latency. Per-request profile (pg log at 0 ms, one analyze_impact(ResponseCache), server 225 ms):
3 executions of the snapshot `incoming` query took ~71 ms each = ~213 ms, i.e. almost the whole request. EXPLAIN ANALYZE: estimate
rows=1 for `snapshot_edge_files WHERE snapshot_id = <new id>` (actual 238) -> nested loop with a BitmapAnd per file (88 ms).
A new snapshot id is absent from the column statistics until autovacuum analyzes the table, so every new snapshot (every
commit) is slow until then. `ANALYZE` -> hash join, 13 ms; analyze_impact p95 280 -> ~100 ms.
Fix: `PgSnapshotStore.markReady` runs `ANALYZE snapshot_edge_files, snapshot_symbols` (failure only logged). Test
`SnapshotStatisticsIT` (red before: estimate 1). Live after a new commit: analyze p95 118 ms, explain 93 ms.
Correction to F-046/S1.18: S1.18 did not improve latency because this plan, not content reads, was the remaining bottleneck;
F-046's 603 ms included real per-row Java work (DB time was 205 ms of 543 ms then).

## F-048 Workflow tools were absent from the ledger after F-046; their target lookups still logged `get_digest`   [status: FIXED] [sev: M] [app: dylext]
After F-046 the only ledger rows of a workflow call were two `get_digest` rows (target lookup + hasDigest), i.e. wrong tool and
no workflow accounting. Fix: `WorkflowLedger` records ONE row per analyze_impact / explain_symbol / prepare call: served = the
response's measured tokens, baseline = reading the shown rows' files whole (`RetrieveUseCase.wholeFileTokens`); target lookups
use the unrecorded `evidenceDigests`. Test `LedgerCoverageIT.eachWorkflowCallRecordsExactlyOneLedgerRowAgainstTheShownRowsFiles`
(red first: only `get_digest`). Open: prepare's internal `searchSymbols` still records a `search_symbols` row. [FIXED in Iteration 61 (S5.5): prepare uses the unrecorded `findSymbols`; `LedgerCoverageIT.prepareRecordsExactlyOneLedgerRow`.]

## F-049 Blast radius of an implementation misses files that only use its interface as a TYPE   [status: FIXED] [sev: M] [app: dylext]
Bench with interface truth (files naming the class OR an interface it implements), 20 tasks: zone tokens 57.6%, calls 86.2%,
but sufficiency 0.60 (gate FAIL); class truth is 0.85. Low: CmMediatorClient 0.20 (55 files), CipherSuitesProvider 0.33,
RedisAnswerCache 0.55, RetrievalService 0.60, HttpRequestSender 0.61. S2.12 type references point at the interface
(e.g. fields typed `RetrieveUseCase`), and the class roll-up (F-005) does not include its interfaces' incoming edges.
Plan: emit IMPLEMENTS/EXTENDS edges in the Java extractor (class header), and roll a type's implemented interfaces' incoming
REFERENCES_TYPE/CALLS into its blast radius as `potential`; re-measure both truths.
Fix (S2.13): Java extractor emits `<:` supertype targets -> `supertype` edges (IMPLEMENTS/EXTENDS, potential); a type's
blast radius adds `viaInterface` (users of its supertypes and of the members it overrides; skipped for supertypes with > 3
subtypes); analyze_impact shows them as `via_interface`. IndexGeneration 9. Tests: `SupertypeEdgesFromSpecIT` (4),
`TypeReferenceTargetsFromSpecTest.declaredSupertypesAreTargetsOfTheTypeSymbol` (not seen red: written with the code).
Bench: interface truth sufficiency 0.60 -> 0.80 (gate PASS), class truth 0.85 PASS, full overhead 0.18; golden 1.00.
Regression found and fixed in the same step: snapshot `supertypesOf` filtered `edge_sets` by src_id (no index) -> seq scan,
analyze p95 606 ms; now filtered via the snapshot's file row first -> 166 ms.



## F-050 First read after new commits blocked on the inline sync with no bound and no stale signal   [status: FIXED] [sev: M] [app: dylext]
Scenario: 5b "first read blocks on inline freshness sync" (60 s once on rw-sec-certm) + PT-05 (stale index served silently).
Fix (S1.20): `FreshnessGate` runs the sync single-flight on its own thread and waits at most `dylext.freshness.max-wait-ms`;
past the bound (or on a sync failure) the read is served from the current index and workflow tools add a
`staleness_unverified` limitation. Tests: `FreshnessGateTest` (4), `WorkflowLimitationsFromSpecTest` (2). Closes PT-05.

## F-051 Deferred-reopen drain resolved ALL unbound edges of the repo, not the reopened names   [status: FIXED] [sev: M] [app: dylext]
Scenario: 5b "deferred-reopen drain runs resolvePendingEdges(repo)" (seconds on rw-sec-certm per hot name).
Fix: the drain scopes `resolvePendingEdges` to the reopened names (`PgDigestStore` scope). Test `PgDigestStoreIT.f051_*`
(red before); `HotNameReopenFromSpecIT`, `ImpactServiceIT` green.

## F-052 Workflow tools signalled an unreachable parser only in an error hint (INV-07)   [status: FIXED] [sev: L] [app: dylext]
Fix (S1.19): the index records unreachable languages per repo (Postgres V27 / SQLite V2); analyze_impact, explain_symbol and
prepare_implementation_context return a structured `parser_unreachable` limitation naming only languages present in the repo.
Test `ParserUnreachableLimitationFromSpecIT`.

## F-053 change_set reported an existing symbol as `added` when the edit touched only its other side   [status: FIXED] [sev: M] [app: dylext]
Scenario: e2e CS01 (S4.1) — reformat `public class Target { public void hot(){} }` into a multi-line class with a body.
Expected: `hot` and `Target` both `body_changed`.   Actual: `Target` body_changed + `hot` **added** (it existed before).
Root cause: ChangeSetService paired only the touched symbols of each side, and a same-line tie picked the class over the
member, so old `hot` was never touched and new `hot` had no partner. Fix: touched symbols pair against ALL symbols of the
other side; span ties go to the deeper symbol. Test `ChangeSetFromSpecTest.reformattingAOneLineClassPairsBothSymbols...`
(red first); e2e CS01.

## F-054 verify_symbols / code_corpus answer from a stale index after a commit   [status: FIXED] [sev: H] [app: dylext]
Scenario: live MCP pass (GAP-FIX-PLAN G1). Repro: index `tester-mcp-fx`; commit renaming `count()` -> `total()`; first call
`verify_symbols([...#count(), ...#total()])` -> count exists=true, total exists=false, `revision` = old HEAD; after one
`outline` both are correct. Root cause: `CodeCorpusService(DigestStore)` has no `FreshnessGate` (F-016/F-018 class).
Fix: `CodeCorpusService` injects `FreshnessGate`: `ensureFresh` once per distinct repo in verify/corpus; additive
`stalenessStatus` (fresh|staleness_unverified). Tests `CodeCorpusFreshnessFromSpecIT` (2, red first: old id exists=true),
`CodeCorpusServiceTest` (2, red first); e2e GF01. Spec S5.1.

## F-055 MCP tool schemas omit optional arguments and types   [status: FIXED] [sev: M] [app: dylext]
Scenario: live MCP pass (GAP-FIX-PLAN G6). `tools/list`: 11 tools publish `properties: {}` (analyze_impact, explain_symbol,
review_change, ...); prepare lacks `repo`, change_set lacks `mode`/`commit`; every declared arg is `string`. MCP clients build
calls from `inputSchema`. Root cause: `McpDispatcher.tool(name, desc, requiredArgs...)` declares required args only.
Fix: per-tool optional args, JSON types and enums in `McpDispatcher.tool`; `ToolSchemaCoverageFromSpecTest` (4, red first)
tracks every argument key the dispatcher reads. Live: 0 tools with empty properties (was 11). Spec S5.6.

## F-056 A moved or deleted repo root kept serving the old index as fresh   [status: FIXED] [sev: H] [app: dylext]
Scenario: DX20 (S5.17 R0). Repro: index `g17` at /tmp/tester-g17/repo; `mv` the directory; `outline`/`analyze_impact`.
Expected: INVALID_SCOPE "root not found".   Actual: full outline and `status: complete`, no limitation.
Root cause: `FreshnessGate.ensureFresh` returned silently when the root was not a git repo, which includes a missing one.
Fix: a recorded root that is not a directory -> `DylextToolException(INVALID_SCOPE, "root not found: ...")` naming
`index(repo, root)`. Tests `MissingRootFromSpecIT` (3, 2 red first), e2e DX20.

## F-057 A DB outage returned raw SQL text and no recovery hint   [status: FIXED] [sev: M] [app: dylext]
Scenario: DX09. Repro: `docker stop dylext-agent-pg`; `outline` -> `-32603 "DataAccessResourceFailureException:
PreparedStatementCallback; SQL [SELECT root FROM repo_state WHERE repo=?] ..."`. Recovery after start already worked.
Fix: new `ErrorCode.STORE_UNAVAILABLE`; resource/transient `DataAccessException`s anywhere in the cause chain ->
`-32603` "index store unavailable (<cause class>)" with `data.code`/`data.recovery`. Test
`McpDispatcherTest.aStoreOutageIsAStructuredRetryableErrorWithoutSqlText` (red first), e2e DX09. S1.1b [UPDATED].

## F-058 A varargs overload of a one-parameter method shared its symbolPath (index != stored)   [status: FIXED] [sev: M] [app: dylext]
Scenario: DX08 count check on a sec-certm clone: index 20416, stored 20415 (also without any kill).
Root cause: `JavaSkeletonExtractor.paramDescriptor` dropped varargs, so `savePodLogs(String)` and `savePodLogs(String...)`
both became `#savePodLogs(String)` and the upsert kept one. Fix: varargs render as `T...` in the symbolPath; IndexGeneration
10 (full re-extract). Tests `JavaSkeletonExtractorTest.aVarargsOverloadOfASingleParamMethodKeepsItsOwnSymbol` (red first),
`varargsAreMarkedInTheSignatureAndTheSymbolPath` (replaces the PT-06 "not in the symbolPath" rule). Live: 20416 == 20416.

## F-059 A file deleted inside the 2 s worktree-check window was still served by search/analyze_impact   [status: FIXED] [sev: M] [app: dylext]
Scenario: DX03. Repro: rm F2.java (uncommitted) then immediately `analyze_impact {symbol:F2}` -> `status: complete`
(get_digest/expand already failed because they read the file). After 2 s: INVALID_SCOPE.
Root cause: `FreshnessGate.worktreeDrifted` is rate-limited per repo; inside the window nothing notices the delete.
Fix: `FreshnessGate.recheckIfFilesMissing` - when a search/outline hit's file is missing on disk, the throttle is bypassed,
the repo re-syncs and the query re-runs once. Evidence rows are not re-checked (bounded by the 2 s window).
Test `DeletedFileWithinCheckIntervalFromSpecIT` (red first), e2e DX03.

## F-060 Two concurrent resolves of one repo duplicated every fan-out row   [status: FIXED] [sev: M] [app: dylext]
Scenario: G26 R0 - a freshness rebuild and an explicit `sync` of rw-sec-certm ran together; 25,021 (src, dst) groups had
duplicate rows (24,641 of them ambiguous fan-outs), doubling `toString` rows.
Root cause: `PgDigestStore.resolveTypeAware` reads the pending edges, then `fanOutAmbiguous` updated + inserted without a
condition, so both resolvers inserted the copies. Fix: the bind is `... WHERE id = ? AND dst_id IS NULL`; a lost race
inserts nothing (no lock: resolves can run inside a file transaction, a lock there could deadlock). IndexGeneration 13
rebuilds polluted indexes. Test `ConcurrentResolveFromSpecIT` (red first).

## F-061 One test file can fill the whole evidence page   [status: FIXED] [sev: L] [app: dylext]
Scenario: bench `analyze_impact(AnalysisOrchestrator)`: 12 of 20 shown test rows are methods of
`AnalysisOrchestratorFromSpecTest`; 4 other test files that use the class are in `omitted` (file recall 0.67).
Plan: within equal distance and certainty, rank each file's first row before any file's second row (S1.10), then
re-measure the bench.

## F-062 Semantic search reported "complete" for 10 s after a commit added unembedded symbols   [status: FIXED] [sev: M] [app: dylext]
Scenario: e2e GF05 (S5.11c). After a rename + commit, `embedded == total` came from the 10 s progress cache, so
`semantic_partial` was missing and the renamed symbol was simply absent. Fix: the cache key includes the index state
(cursor, graph version, worktree fingerprint); the TTL only applies while incomplete.
Test `SemanticSearchFromSpecIT.aRenamedSymbolIsNeverReturned` (now searches before the rename), e2e GF05.
Also found by GF05: a freshly indexed repo waited behind every other repo's embedding backlog; a semantic search now
marks its repo as wanted (embedded first). Test `SemanticIndexFromSpecIT.aSearchedRepoIsEmbeddedBeforeOtherRepos`.

## F-063 Semantic search on a 20k-symbol repo adds 80-150 ms over lexical   [status: FIXED] [sev: L] [app: dylext]
Scenario: UC-G11.15 (+50 ms). rw-sec-certm: semantic ~245-320 ms vs lexical ~165 ms; the exact cosine scan over the
repo's vectors is ~110 ms in Postgres. Plan: a per-model HNSW partial index (`(vec::vector(dims)) vector_cosine_ops
WHERE model = ?`, built by the worker with `max_parallel_maintenance_workers = 0`: the default build hit the 64 MB
/dev/shm of the container) and `hnsw.iterative_scan = relaxed_order` for the repo filter; re-measure.
F-063 fix (S5.11e, user 5A): per-model HNSW partial index built by the idle worker, iterative scan for the repo filter;
rw-sec-certm semantic median 300 -> 126 ms, top-10 overlap with exact 1.00. Test `AnnIndexFromSpecIT`.
F-061 fix: `EvidenceRanker.rank` puts each file's first row before any file's second row within one distance +
certainty band (S1.10 [UPDATED]). Test `EvidenceRankerFromSpecTest.eachFilesFirstRowRanksBeforeAnyFilesSecondRow` (red
first). Bench: sufficiency class 0.80 -> 0.95, interface 0.80 -> 0.90, mean recall 0.97 / 0.94; AnalysisOrchestrator 0.67 -> 1.0.


## F-064 `outline` of a just-committed file said "check the path" while the bounded sync was still running   [status: FIXED] [sev: L] [app: dylext]
Scenario: after committing new files to the 1000-file dylext repo, `outline` of a new file for ~40 s returned
"file not indexed ... check the path (repo-relative) or (re)index the repo"; the log showed "freshness sync ... still
running after N ms; serving the previous index". An agent would wrongly re-index or doubt the path.
Root cause: `ContextService.outline` ignored `FreshnessGate.isStale` (S1.20) when the file had no symbols.
Fix: when the repo is stale the error says "index behind HEAD (sync still running or failed); retry in a few seconds".
Test `OutlineWhileSyncRunningTest` (red first).


## F-065 Sync after a ~25-file commit took >10 min on dylext: a full edge resolve per changed file   [status: FIXED] [sev: H] [app: dylext]
Scenario: after committing G29.6 (25 files) every read for ~10 min served the old index (`staleness_unverified`,
`prepare_implementation_context` status `failed`, 30-40 s per call). jstack: `SyncService.applyFromDisk` ->
`IndexService.indexFile` -> `PgDigestStore.resolvePendingEdges` -> `supertypeNames`.
Root cause: (1) `indexFile` ran `resolvePendingEdges(repo)` per file, and each resolve re-tries all ~3,000 pending call
edges of the repo; (2) the supertype lookup filtered `symbols` by `symbol_path` without `repo` and without an index -> a
parallel seq scan of every repo's symbols (47-72 ms) per type.
Fix: `IndexUseCase.indexFiles` (batched reopen + ONE resolve); SyncService applies committed + overlay paths in one batch;
supertype query adds `s.repo = ?`; index `symbols(repo, symbol_path)` (V32 / SQLite V7).
Test `SyncResolvesOncePerSyncFromSpecIT` (red first: 6 resolves for 6 files).


## F-066 The `metadata_heavy` flag was added after fitting and could push a response over `tokenBudget`   [status: FIXED] [sev: M] [app: dylext]
Scenario: e2e WF09 after S5.36 added `callerCount`: `budget 382 used 383`.
Root cause: analyze_impact, explain_symbol and prepare_implementation_context ran `EnvelopeFitter.fit`, then
`flagOverhead` appended `metadata_heavy` and re-measured, without re-checking the budget (latent since S1.11; the extra
field only made it visible).
Fix: `EnvelopeFitter.fit(rows, budget, tokenizer, build, contentOf, ceiling)` applies the flag inside the fitting loop,
so the budget check sees the flagged envelope; all three workflow tools use it.
Test `EnvelopeFitterFromSpecTest.theMetadataHeavyFlagNeverPushesTheResponseOverTheBudget` (red was e2e WF09; the unit
test targets the new overload); e2e WF09.

## F-067 A sidecar MODULE's callTargets were dropped by HttpSkeletonExtractor   [status: FIXED] [sev: M] [app: dylext]
Scenario: G28.3 live fixture: Python/TS imports, TS `describe` tests and top-level express routes produced no edges.
Root cause: `HttpSkeletonExtractor.toSymbol` built every MODULE with empty callTargets (only Java's in-process MODULE kept
them). Fix: a sidecar MODULE keeps its `@`-relationship targets. Test
`HttpSkeletonExtractorTest.aSidecarModuleKeepsItsRelationshipTargets` (red first).

## F-068 OVERRIDES bound across languages   [status: FIXED] [sev: M] [app: dylext]
Scenario: same fixture: Python `Order#run` (extends Base) was bound to both Python `Base#run` and TS `Base#run()`.
Root cause: `resolveOverrides` matched candidate methods by name and owner simple name only. Fix: candidates are limited to
the source's language. Verified live (one bound target per language).

## F-069 Gateway knowledge lookups broke with contract v2 ids   [status: FIXED] [sev: H] [app: gateway]
Scenario: probe XS02/XS05 after UC-G29.8. Prepare targets arrive as `repo://<repo>/<path>#<symbolPath>`; the gateway
split them on ':' to get `targetSymbols`/`targetPaths`, so Sestacon got URIs it does not link by and no paths.
Fix (gateway): `McpAggregator.legacyId` decodes a v2 URI to `repo:path:symbolPath` before the resolve call. Test
`McpAggregatorWorkflowKnowledgeFromSpecTest.contractVersion2UrisAreSentAsLegacyIdsAndPaths` (red first).
Lesson: the v2 flip was verified with the Dylext e2e suite but the probe summary line was not checked.

## F-070 Constructors crowded the type out of prepare's top-k targets   [status: FIXED] [sev: M] [app: dylext]
Scenario: same probe; after UC-G29.9 `FreshnessGate` has three constructors, and `prepare {query: FreshnessGate, topK: 3}`
returned only the constructors, so the class (the linked symbol) was never a target.
Fix: `PrepareImplementationContextService.typesBeforeTheirConstructors` (hybrid and lexical; the lexical path widens to
3k only when constructors are among the hits). Test
`PrepareImplementationContextFromSpecTest.aTypeRanksBeforeItsOwnConstructorsAmongTheTargets` (red first). Probe XS02/XS05 PASS.

## F-071 search_symbols returned a different top-k on Postgres and SQLite   [status: FIXED] [sev: M] [app: dylext]
Scenario: UC-G30.7 row-by-row parity. `search_symbols(par, "Handler", 10)`: Postgres listed `McpDispatcher#handlers`,
SQLite `WorkflowToolHandler` at the cut. Root cause: ties were ordered by `name` in each store's collation (en_US vs
binary: "handlers" vs "WorkflowToolHandler"). Fix: `ORDER BY relevance DESC, name COLLATE "C", id COLLATE "C"`
(SQLite: BINARY via the dialect). Test `StoreParityIT` (red first).

## F-072 search_symbols treated `_` and `%` as LIKE wildcards; no query length limit   [status: FIXED] [sev: M] [app: dylext]
Scenario: DX01. `search_symbols(query: "percent_one")` also returned `percentXone`; a 10 KB query was scanned.
Root cause: the query went into `LIKE '%' || q || '%'` unescaped; no length check. Fix: `PgDigestStore.likeLiteral` +
`ESCAPE '!'` (search and session text filter); `ContextService.MAX_QUERY_CHARS = 1000` -> -32602. Tests
`PgDigestStoreIT.searchMatchesUnderscorePercentAndBackslashLiterally` (red first), e2e DX01.

## F-073 A snapshot capture killed with its instance stayed BUILDING forever   [status: FIXED] [sev: M] [app: dylext]
Scenario: SN01 (UC-G35.5): async capture queued after a commit sync, server killed, new server started: the snapshot of
HEAD stayed BUILDING (no later sync of that identity, so `begin` never re-ran). Fix: `SnapshotJanitor` re-captures an
abandoned BUILDING snapshot of the current identity and fails older ones (`dylext.snapshots.abandoned-after`, default
60 s). Tests `SnapshotAbandonedFromSpecIT`, e2e SN01 (red first).


## F-074 Snapshot `incoming` switched to a generic nested-loop plan after 5 executions (~4x workflow latency)   [status: FIXED] [sev: M] [app: dylext]
Scenario: G37 R0, analyze_impact p50 ~600 ms vs ~140 ms before. Profile: 5 `incoming` executions ~120 ms each; the same
query with literals 8 ms (hash join). `force_generic_plan` reproduced 133 ms (nested loop + BitmapAnd per file).
Root cause: pgjdbc server-prepares after 5 executions and Postgres then keeps the cheaper-estimated generic plan for
`dst_id = ANY(?)`. Fix: Hikari `connection-init-sql: SET plan_cache_mode = force_custom_plan` (SQLite profile and IT
base use a PRAGMA instead). Test `PlanCacheModeIT` (red first). Live: `incoming` p50 2.4 ms; analyze c=1 p50 ~150 ms.
A/B O18 index throughput with and without the setting: 122 vs 120 files/s (no planning-cost regression).

## F-075 `dylext.sh restart` left an orphan server holding the port; health checks hit the old jar   [status: FIXED] [sev: M] [app: agent]
A server whose pid file was lost kept :18090, so `restart` reported UP while the old jar answered (part of the G37
"regression"). Also two stray stdio servers from earlier e2e/A-B runs were still alive. Fix: `down` also kills
`server.port=$PORT ... tester-dylext-run.jar` and waits for it to exit.


## F-076 e2e EV01 failed only in full runs: it read one page of a shared outbox   [status: FIXED] [sev: L] [app: agent]
EV01 asked `index_events {after:0, limit:500}`; in a full run the shared e2e outbox holds more than 500 events of
earlier cases, so the case's rename event was on a later page (inferred from the code: passes alone, fails after
~150 cases). Fix: EV01 pages with `next` until an empty page.

## F-077 Security tier gaps (G32)   [status: FIXED] [sev: M] [app: both]
Direct provider calls bypassed gateway auth (Dylext allowed any loopback caller, Sestacon had no auth); keys had no
expiry/revocation/per-key limit; no tool in the audit; no OIDC; relay used a bare `X-Roles: indexer`; gateway errors
echoed upstream bodies and exception text; analyzers inherited the server's environment; `read_file` read the
unresolved path after checking the real one. Fix and tests: specs/S5.32-security.md.


## F-078 An agent polling semantic search starved its own repo's embedding   [status: FIXED] [sev: M] [app: dylext]
Scenario: final live MCP pass (UC-G11.4). A fresh 23-symbol repo stayed at 9/23 embedded for 2 min while the agent
polled `search_symbols {mode: semantic}` every 3 s: each call is tool traffic, and `SemanticIndexer` yields all
embedding while traffic arrived within `quiet-ms` (3 s), so the wanted repo (F-062) never got a batch.
Fix: under traffic one batch per tick of wanted repos only (`Pending.preferred`), backlog and GC still yield.
Test `SemanticIndexerYieldTest.aRepoAnAgentIsWaitingOnIsEmbeddedEvenWhileToolCallsArrive` (red first). Live: G11.4 PASS.

## F-079 Two concurrent syncs of one repo published a snapshot that did not match its revision   [status: FIXED] [sev: H] [app: dylext]
Scenario: UC-G35.4 stress (`SnapshotStressFromSpecIT`, two syncs per commit). A READY snapshot at revision r listed
`p/C2.java` and its symbols although C2 was deleted at r; with one sync per commit every snapshot matched. 48
"publish failed: snapshot is READY, not BUILDING" WARNs in the same run (the F-043 symptom under real concurrency).
Root cause: `SyncService.sync` was not serialised; both calls read the same cursor, one applied the diff, the other
captured an incremental snapshot from a parent/changed-path set computed against the moved cursor.
Fix: per-repo lock around `sync` (in-process; across instances the owner lease already allows one writer).
Test: the stress IT (red before, green after, 0 publish WARNs).

## F-080 A sync that finished instantly left its future in the single-flight map: the repo stayed stale   [status: FIXED] [sev: M] [app: dylext]
Scenario: CI (GitHub Actions, `e7c4097`) failed `FreshnessGateTest.aFailedSyncMarksTheRepoStaleUntilALaterSyncSucceeds`
(passes locally). Root cause: `FreshnessGate.awaitSync` built the future inside `computeIfAbsent`; when the sync thread
finished before `whenComplete` was attached, the removal ran inside the mapping function (key not yet present), then
the completed future was stored and never removed, so every later read re-joined the old failed sync.
Fix: `putIfAbsent` of an own future, completed by the sync task after `remove(repo, mine)`. Test
`FreshnessGateTest.anInstantlyFailingSyncNeverLeavesItsFutureBehind` (300 rounds; the race is timing-dependent, it
did not reproduce locally).

## F-081 A gateway upstream timeout was reported as "internal gateway error"   [status: FIXED] [sev: L] [app: gateway]
Scenario: UC-G19.13 first index of a pinned rw-sec-certm worktree through the gateway took > 60 s
(`gateway.upstream-timeout-seconds`). The client got `internal gateway error (requestId=...)` - the S5.32 client-safe
mapping swallowed a normal, actionable condition. Fix: `HttpTimeoutException` -> "the provider did not answer within
N s; long calls (a first index) keep running there - retry later, or raise gateway.upstream-timeout-seconds".
Test: `ToolFailureMappingFromSpecTest.aSlowUpstreamIsReportedAsATimeoutNotAnInternalError`.
