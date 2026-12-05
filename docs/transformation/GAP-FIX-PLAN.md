# Gap fix plan (post-T4)

Part A is the register of every gap confirmed so far (do not lose any). Part B analyzes each one: use cases,
the behavioral tests derived from them, and the implementation steps. Part C is the execution order.

Sources: code review of dylext / sestacon / gateway, and a live MCP pass through the gateway (`:18070`, 35 calls on the
fixture repo `tester-mcp-fx`). "code" = confirmed by reading the code at file:line; "live" = reproduced through MCP.

Priority rule (user): wrong or incomplete answers first; within a tier the easiest first; security last.

## Part A. Confirmed gaps register

| ID | Gap | Confirmed by | Evidence | Tier | Effort | Status |
|---|---|---|---|---|---|---|
| G1 | [FIXED in Iteration 61] `verify_symbols` / `code_corpus` read a stale index after a commit, with no staleness signal; `recall_code` inherits it (F-054) | live + code | rename `count`->`total`, commit, `verify_symbols` first: `count` exists=true, `total` exists=false at the old revision; `CodeCorpusService(DigestStore)` has no `FreshnessGate` | 1 | S | DONE (S5.1) |
| G2 | [FIXED in Iteration 61, sestacon 7f12c72] Document links match any symbol with the same simple name, in any repo, even for fully qualified links | live + code | `KnowledgeLinks.symbolMatches` lines 88-89; used by `ResolveContextService:155`, `IndexEventService:54,95`; doc linked to `billing:…com.billing.PgStore` returned for `fx.PgStore` | 1 | S | DONE (S5.2) |
| G3 | [FIXED in Iteration 61] `untested_change` passes when any test file changes; `isTest` is a substring match (`contest/`, `latest/` count as tests) | live + code | `ReviewChangeService` lines 411-414 and 631-633; `PgStore#put` + unrelated `OtherTest` -> "a test file changed with it", 0 findings | 1 | S | DONE (S5.3) |
| G4 | [FIXED in Iteration 61] `explain_symbol` and `prepare_implementation_context` drop `via_interface` rows, and report `complete` where `analyze_impact` reports `partial` for the same target | live + code | `AnalyzeImpactService:165-205` vs `ExplainSymbolService:177-185`, `PrepareImplementationContextService:182-195` | 1 | S | DONE (S5.4) |
| G5 | [FIXED in Iteration 61] `prepare_implementation_context` writes a second ledger row (`search_symbols`) (F-048 remainder) | live + code | `PrepareImplementationContextService:133` -> `ContextService:69`; ledger delta `search_symbols +1`, `prepare +1` | 1 | S | DONE (S5.5) |
| G6 | [FIXED in Iteration 61] MCP tool schemas omit optional arguments; 11 tools publish `properties: {}` (F-055) | live + code | `McpDispatcher.tool(...)` line 549 declares required args only, all `string`; `analyze_impact {}` -> "missing required argument: repo or workspacePath" | 1 | S | DONE (S5.6) |
| G7 | [FIXED in Iteration 61] `resolve_context` returns no sections when the first section exceeds the budget | live + code | `ResolveContextService:127-129`; budget 8 -> `sections: []`, `omittedCount: 1` | 1 | S | DONE (S5.7) |
| G8 | [FIXED in Iteration 62] `prepare_implementation_context` returns no review rules and no limitation saying so (plan S1.6 left open) | code | `ReviewRuleResolver` used only by `ReviewChangeService`; no rule handling in prepare | 2 | S-M | DONE (S5.8) |
| G9 | [FIXED in Iteration 62] PR / older-commit review cannot run graph rules without a base snapshot; no fallback | live + code | `ReviewChangeService.baseGraph` 455-475; base never synced -> both rules `unable_to_evaluate`, real caller missed | 2 | M | DONE (S5.9) |
| G10 | Code-recall chunks of deleted/renamed symbols are never removed from Sestacon | live + code | gateway `McpAggregator:278-292` embeds `code:<symbolId>`, no delete; renamed method's chunk scored 0.428, dropped as `unverified: 1` | 2 | - | DROPPED (superseded by G11 decision) |
| G11 | [IN PROGRESS: phase a done; M4 = background embedding, types and public methods first (user, Iteration 63); phase b done (S5.11b), phase c done (S5.11c), phase d done (S5.11d), phase f done (S5.11f); phase e done: jina A/B, MiniLM stays default (recall CI lower bound < 0); F-063 ANN index done (S5.11e)] Code-recall score is not used in ranking (ADR-03); root cause: code vectors live in a second store (Sestacon) | code | `EvidenceRanker` orders by certainty, distance, signal weight only; S4.11 pipeline duplicates code into Sestacon | 2 | M-L | DECIDED: vectors in Dylext, Sestacon embeds |
| G12 | [FIXED in Iteration 62] Knowledge features silently missing in `vector` retrieval mode; drafts served as approved; `matchIfMissing` defaults the code to vector | code | `PgVectorDocumentStore` overrides only add/search/replace/delete/isReadable/sourceTokens; `DocumentStore` defaults; `AdapterConfig:88` | 2 | M- | DECIDED: option D |
| G13 | [FIXED in Iteration 63] Event relay cursor is one global max seq; a second Dylext instance makes the relay skip events | code | `PgDriftStore:45` `SELECT COALESCE(max(seq),0) FROM inbox_events` | 3 | M | FIXED (S5.13) |
| G14 | [FIXED in Iteration 62] `unresolved_dynamic_edges` limitation does not say which edges or how many | live | `analyze_impact PgStore` -> `["unresolved_dynamic_edges","metadata_heavy"]`, no detail | 3 | S | DONE (S5.14) |
| G15 | [FIXED in Iteration 62] Review rule `callers_not_updated` ignores `via_interface` users (type references only; calls are covered by name fan-out) | code + live | `callersRule` uses `in.callersOf` only; live: interface signature change still flagged both callers | 3 | S | DONE (S5.15) |
| G16 | [FIXED in Iteration 62] Linked Sestacon knowledge is not attached to `prepare`/`explain` answers; the agent must call `resolve_context` itself | code | gateway composes only `resolve_context` as a separate tool | 2 | S-M | DECIDED: gateway attaches on demand |
| G17 | [FIXED in Iteration 63] Answer-correctness scenarios never run: DX03 deleted file, DX09 DB down, DX20 repo moved, DX08 restart mid-index, XS02 roles, XS04 self-docs | catalog (not re-checked) | `CATALOG.md` todo rows | 1 | M | FIXED (S5.17: F-056..F-059) |
| G18 | Input/protocol robustness scenarios never run: DX01, DX02, DX05, DX06, DX10, DX11, DX14, DX17, DX22, SX10 (DX19 obsolete) | catalog (not re-checked) | `CATALOG.md` todo rows | 3 | M | DONE - S5.18 (F-072) |
| G19 | Verification debt: tests never seen red, F-050 live case, reader role not in e2e, bench/latency/mutation not re-run | handoff | 5b "Verification gaps" | 2 | M | IN PROGRESS - S5.19 (done except UC-G19.4 end-of-plan numbers and ~30 mutation survivors) |
| G20 | [HARNESS DONE in Iteration 63, schedule pending user] Benchmark arms emulated, not real agent sessions | handoff + plan | plan rows S0.2/S0.3 | 3 | M-L | DROPPED (user: real-session benchmark and daily schedule not wanted; harness removed) |
| G21 | [FIXED in Iteration 63] ChangeSet: rename+edit = removed+added; `snapshot_id` always null; ChangeSets not persisted | handoff | 5b T4 review | 2 | M | FIXED (S5.21) |
| G22 | [FIXED in Iteration 63, G22.6 open] Review rules: git-ignored rule files, single-line `forbid`, 300-char cut, linked docs not inlined, reviews not in `analysis_metrics` | handoff | 5b T4 review | 2 | M | FIXED (S5.22; UC-G22.6 dropped by user) |
| G23 | SARIF: one analyzer, stderr dropped, suppressions/baselineState ignored, cache key/restart | handoff | 5b T4 review | 3 | M | DONE - S5.23 (multi analyzer, stderr reason, suppressions/baseline, persisted cache) |
| G24 | [DROPPED, user Iteration 63: git-agnostic, no remote] No remote PR metadata (GitHub/Gerrit) | handoff | 5b T4 review | 3 | M | DROPPED |
| G25 | [FIXED in Iteration 63] Knowledge: links per document not per section; promotion keeps old section hashes, no transition history; event gap never reconciled | handoff | 5b knowledge | 2 | M | FIXED (S5.25) |
| G26 | [FIXED in Iteration 63] Call-graph precision: ~62% ambiguous overload fan-out; `unresolved_external` simple-name collisions | handoff | 5b identity/API | 2 | L | FIXED (S5.26; fan-out sites 49.3%->31.8% rw-sec-certm) |
| G27 | [FIXED in Iteration 63] Partial answers during a cold index carry no callers; bounded wait holds a thread | handoff | 5b identity/API | 2 | M | FIXED (S5.27) |
| G28 | Python/Go/TS sidecars emit no type references; fields shown as `caller` rows | handoff | 5b identity/API | 2 | L | DONE - S5.28 parts 1-3 (G28.3: imports/tests/overrides/endpoints, 4 languages) |
| G29 | `repo://` not percent-encoded; payload shapes not versioned; `search_knowledge` snippet on first term | handoff | 5b identity/API | 3 | S-M | DONE (v2 default; constructor injection) - S5.29, dylext 559eda4 9b5b5ef 8bbcbe9, gateway 0c43f43 |
| G30 | Store/ops: no owner lease; first-`begin` race; no tenant separation; SQLite translation/registry/rebuild/corrupt files; no controlled PG vs SQLite A/B | handoff | 5b snapshots, central store, SQLite | 3 | M-L | DONE - S5.30 (lease, begin race, tenants, SQLite ops, branch, parity, load, A/B) |
| G31 | Performance: hot-name publish wait, ANALYZE per publish, capture burst queue, `impact_of(class)` 52 rps, 56 s ingest, O18 budget, 112 s outlier | handoff | 5b performance | 3 | M | IN PROGRESS - S5.31 (UC-G31.10 done; measurements on a quiet machine) |
| G32 | Security tier (direct ports, self-asserted roles, static keys, no audit/OIDC/TLS, relay auth, 409 oracle, analyzer privileges, code-chunk ACL) | handoff | 5b auth, knowledge, diagnostics | 4 | M-L | DONE (S5.32; UC-G32.6 CORRECTED: create-on-taken-id is observable by design; F-077) |
| G33 | Process: FALLBACK logging not enforced; merge/PR strategy for 3 repos undecided | handoff | 5c process debt, 5b | 3 | S | DECIDED: helper + check only; no remote/merge strategy |
| G34 | Agent tooling gaps: non-code files not indexed, no filename lookup, no verbatim file read, no body text search | TOOL-LOG (13 FALLBACK) | `agents/tester/TOOL-LOG.md` | 2 | M | DONE - S5.34 (find_files, read_file, search_text) |
| G35 | Snapshot limits: full per-snapshot copy, 3.9 s capture, global-table capture guard, digests not snapshot-scoped, manifest omits binaries, 4 snapshot scenarios never run | handoff | 5b snapshots, 5c | 3 | M-L | DONE (S5.35 + S5.35b: symbol sets, file kinds, HEAD-only reads, stress IT; F-073, F-079) |
| G36 | Impact depth: no transitive impact (distance always 1), tests trimmed first (no cross-category rank), evidence beyond cap only counted, caller count excludes test callers | handoff s4/s5 | decisions 2-5, coverage gaps | 2 | M-L | DONE - S5.36 (bench at end of work) |
| G37 | Concurrency: `parallelStream` on the common pool in request threads, no workflow load test, `IndexActivity` in-memory per instance | handoff s5 | "Concurrency" doubt | 3 | M | DONE (S5.37; UC-G37.1 bound CORRECTED: queueing; F-074, F-075) |

Checked and NOT confirmed (keep for the record):
- "A class is `body_changed` whenever a member changes": live, a method edit mapped to the method and a field edit to
  the field only. Dropped.

G17-G33 come from the handoff and the catalog, not from this review's checks; each starts with R0 (reproduce first) and is
closed as "not confirmed" if R0 fails. Tier 4 = security (user: lowest).

## Part B. Analysis, use cases, behavioral tests, implementation steps

Per gap: **Use cases** (UC-Gn.k, Given / When / Then: the behaviour a caller must observe) -> **Behavioral tests**
(one or more per use case, named after the behaviour, written and seen red before the fix) -> **Steps**.
Test levels: unit, IT (Spring + store), web (MockMvc), e2e (`e2e/dev_activity.py`, GFnn), probe
(`e2e/sestacon_probe.py`, SAnn), MCP (one `dx` call through the gateway in the final live pass).

Common workflow: spec `specs/S5.n-*.md` (use cases become its acceptance criteria) -> behavioral tests red -> fix ->
targeted tests -> full verify + e2e once -> local commit -> ingest the spec -> update `REVIEW-HANDOFF.md` and `FINDINGS.md`.

### G1 Stale `verify_symbols` / `code_corpus` - S5.1 (dylext, gateway pass-through)
Analysis: every other read tool calls `FreshnessGate.ensureFresh(repo)` first (F-016/F-018). `CodeCorpusService` was
added in S4.11 without it, so it answers from whatever the last read synced. ADR-09 grounding then verifies against
the wrong revision and says nothing.
Use cases:
- UC-G1.1 Given an indexed repo and a new commit renaming `count()` to `total()`, when the agent's FIRST call is
  `verify_symbols([count, total])`, then `count` exists=false, `total` exists=true, `revision` = new HEAD.
- UC-G1.2 Given the same commit, when the first call is `code_corpus(repo)`, then the page lists `total()` and not
  `count()`, at the new HEAD.
- UC-G1.3 Given a sync that cannot finish within `dylext.freshness.max-wait-ms`, when `verify_symbols` runs, then it
  answers from the current index and says `stalenessStatus: staleness_unverified`.
- UC-G1.4 Given ids from two repos, when `verify_symbols` runs, then each repo is synced once and each id is checked
  against its own repo's HEAD.
- UC-G1.5 (NOT implemented: `recall_code` is retired by G11 phase f; kept for the record) Given UC-G1.1, when the agent calls `recall_code` first, then no result cites `count()` and the response
  carries the `stalenessStatus` from verify.
Behavioral tests:
| UC | Test | Level |
|---|---|---|
| G1.1 | `CodeCorpusFreshnessFromSpecIT.verifyAfterACommitSeesTheNewHeadWithoutAnyOtherRead` | IT |
| G1.2 | `CodeCorpusFreshnessFromSpecIT.corpusAfterACommitListsTheRenamedSymbol` | IT |
| G1.3 | `CodeCorpusServiceTest.aSyncPastTheBoundIsReportedAsStalenessUnverified` (fault-injected gate) | unit |
| G1.4 | `CodeCorpusServiceTest.idsOfTwoReposAreSyncedOncePerRepo` | unit |
| G1.5 | not implemented (see G11); e2e `GF01` covers UC-G1.1 | e2e |
Steps:
1. Spec S5.1 from UC-G1.1..5; write the tests, see them red.
2. Inject `FreshnessGate` into `CodeCorpusService` (constructor, Spring wiring, SQLite profile).
3. `verify(ids)`: group ids by repo prefix, `ensureFresh` once per repo; `corpus(repo, …)`: `ensureFresh(repo)`.
4. Add `stalenessStatus` to `Verified` and `Page` (`fresh` | `staleness_unverified` from `isStale`).
5. Record F-054 (no gateway change: `recall_code` is retired by G11).

### G2 Link matching - S5.2 (sestacon)
Analysis: the simple-name fallback was meant for bare links (`PgStore`) but applies to every link and ignores the repo:
`resolve_context` returns documents about another repo's same-named type, and index events mark unrelated documents stale.
Use cases:
- UC-G2.1 Given a doc linked to `billing:…:com.billing.PgStore`, when `resolve_context` targets `fx:…:fx.PgStore` in
  repo `fx`, then the doc is NOT returned.
- UC-G2.2 Given a doc linked to `fx:…:fx.PgStore`, when `resolve_context` targets `fx.PgStore` in `fx`, then the doc is
  returned (`matchedBy: symbol`).
- UC-G2.3 Given a doc linked to `fx.PgStore#put`, when the target is `fx.PgStore#put(String)` or `#put(String,int)`,
  then both overloads match.
- UC-G2.4 Given a doc linked by the bare name `PgStore` for repo `fx`, when the target is `fx.PgStore` in `fx`, then it
  matches; when the target is `com.billing.PgStore` in `billing`, then it does not.
- UC-G2.5 Given a bare link and a request without `repoId`, when resolving, then the simple-name match applies.
- UC-G2.6 Given a doc linked to `fx.PgStore`, when an index event for repo `billing` renames `com.billing.PgStore`, then
  its staleness is unchanged; when an event for `fx` renames `fx.PgStore`, then it becomes potentially stale.
- UC-G2.7 Given links in each form (`repo:path:fqn#m(p)`, `repo://repo/path#fqn`, `pkg.Type#m`, `Type`), when parsed,
  then repo, qualified name and simple name are extracted correctly.
Behavioral tests:
| UC | Test | Level |
|---|---|---|
| G2.1 | `ResolveContextServiceTest.aLinkToAnotherReposTypeIsNotReturned`; probe `SA30` | unit, probe |
| G2.2 | `ResolveContextServiceTest.aQualifiedLinkToTheTargetTypeIsReturned` | unit |
| G2.3 | `KnowledgeLinksFromSpecTest.aMemberLinkWithoutParametersMatchesEveryOverload` | unit |
| G2.4 | `KnowledgeLinksFromSpecTest.aBareLinkMatchesOnlyInsideItsRepo` | unit |
| G2.5 | `KnowledgeLinksFromSpecTest.aBareLinkWithoutRequestRepoMatchesBySimpleName` | unit |
| G2.6 | `IndexEventServiceTest.aRenameInAnotherRepoDoesNotMarkTheDocStale`, `…inTheSameRepoMarksItPotentiallyStale` | unit |
| G2.7 | `KnowledgeLinksFromSpecTest.everyLinkFormIsParsed` (parameterized) | unit |
Steps:
1. Spec S5.2 (truth table = UC-G2.1..6); tests red.
2. `KnowledgeLinks.parse(link)` -> (repo|null, qualified|null, simple).
3. `symbolMatches(link, target, repoId)`: repos equal when both known; qualified names equal (params ignored) when the
   link is qualified; simple names equal plus the repo check when the link is bare.
4. Pass `request.repoId()` in `ResolveContextService.matches` and `e.repoId()` in `IndexEventService` (both sites);
   remove the 2-arg method. Update the S4.6/S4.8 link rules.

### G3 `untested_change` - S5.3 (dylext)
Analysis: one unrelated test edit disables the rule for the whole change; the substring `isTest` also hides real code
under paths containing "test". Result: false PASS on reviews.
Use cases:
- UC-G3.1 Given a change to `PgStore#put` and an edit to an unrelated test that does not call `put`, when
  `review_change` runs, then `untested_change` reports `put` (medium).
- UC-G3.2 Given a change to `PgStore#put` and a changed test whose added lines call `put(`, then no finding for `put`;
  coverage reason `covered_by_changed_test`.
- UC-G3.3 Given a change to `put` and a base graph listing a test of `put`, then no finding (unchanged).
- UC-G3.4 Given a change in `src/main/java/contest/Foo.java` (or `latest/`, `attestation/`), then the file is code and
  its changed methods are checked.
- UC-G3.5 Given changed files `src/test/java/FooTest.java`, `FooIT.java`, `test_foo.py`, `foo_test.go`, `foo.spec.ts`,
  then each is a test and is not itself reported.
- UC-G3.6 Given two changed methods where only one is called by a changed test, then exactly the other one is reported.
- UC-G3.7 Given an added method with no base and no test, then it is reported with severity low (unchanged).
Behavioral tests:
| UC | Test | Level |
|---|---|---|
| G3.1 | `UntestedChangeFromSpecTest.anUnrelatedTestChangeDoesNotCoverAChangedMethod`; e2e `GF02` | unit, e2e |
| G3.2 | `UntestedChangeFromSpecTest.aChangedTestThatCallsTheMethodCoversIt` | unit |
| G3.3 | existing `ReviewChangeFromSpecIT` untested case stays green | IT |
| G3.4 | `TestPathsTest.directoriesThatOnlyContainTheWordTestAreCode` (parameterized) | unit |
| G3.5 | `TestPathsTest.conventionalTestFilesAreTests` (parameterized) | unit |
| G3.6 | `UntestedChangeFromSpecTest.onlyTheUncoveredMethodIsReported` | unit |
| G3.7 | `UntestedChangeFromSpecTest.anAddedUntestedMethodIsLowSeverity` | unit |
Steps:
1. Spec S5.3; tests red.
2. New `TestPaths.isTest(path)` (rules of UC-G3.4/5); replace `ReviewChangeService.isTest` and any other substring
   test check in `src/main` (grep first).
3. Remove the `testChanged` shortcut (lines 411-414).
4. Per symbol: covered if the base graph has tests for `beforeId` OR a changed test file's added lines contain `name(`
   / `::name` (from the ChangeSet hunks, no extra git calls).
5. `unable` only when base is needed and nothing was covered by step 4.

### G4 One impact projection for the three workflow tools - S5.4 (dylext)
Analysis: `analyze_impact` builds rows, certainty and limitations from `Impact`; explain and prepare copied part of it
and miss `viaInterface` and the ambiguous-overload rule, so one target gets three different answers.
Use cases:
- UC-G4.1 Given interface `Store`, implementation `PgStore` and `Caller` holding a `Store` field, when `explain_symbol
  PgStore` runs, then `Caller#store` and `Caller#Caller(Store)` appear as `via_interface` rows.
- UC-G4.2 Same fixture, when `prepare_implementation_context` targets `PgStore`, then the same rows appear.
- UC-G4.3 Given a call that fans out to two overload candidates, when analyze, explain and prepare run on the same
  target, then all three return the same status (`partial`) and limitation `unresolved_dynamic_edges`.
- UC-G4.4 Given a tight token budget, when explain runs, then confirmed callers are kept before `via_interface` rows
  and the dropped rows are listed under `omitted`.
- UC-G4.5 Given a class without interfaces, then the three tools return today's results (no regression).
Behavioral tests:
| UC | Test | Level |
|---|---|---|
| G4.1 | `ViaInterfaceInAllWorkflowsFromSpecTest.explainShowsInterfaceUsers` | unit |
| G4.2 | `ViaInterfaceInAllWorkflowsFromSpecTest.prepareShowsInterfaceUsers` | unit |
| G4.3 | `ViaInterfaceInAllWorkflowsFromSpecTest.ambiguousOverloadGivesTheSameStatusInAllThreeTools`; e2e `GF03` | unit, e2e |
| G4.4 | `ViaInterfaceInAllWorkflowsFromSpecTest.confirmedCallersAreKeptBeforeInterfaceUsersUnderBudget` | unit |
| G4.5 | existing Analyze/Explain/Prepare FromSpec suites green; golden 1.00; bench and latency re-run | unit, bench |
Steps:
1. Spec S5.4; tests red.
2. Extract `ImpactProjection.of(Impact, pendingReopen, building)` -> rows by category, certainty, limitations (from
   `AnalyzeImpactService:165-205`); analyze uses it unchanged.
3. Explain and prepare use it; add `VIA_INTERFACE` drafts (ranked after confirmed callers).

### G5 Prepare ledger double row - S5.5 (dylext)
Analysis: after F-048 workflow tools log one row; prepare still logs an extra `search_symbols` via the recorded search.
Use cases:
- UC-G5.1 Given a prepare call, then the ledger gains exactly one row, tool `prepare_implementation_context`.
- UC-G5.2 Given a direct `search_symbols` call, then it is still recorded (no regression).
- UC-G5.3 Given a commit before prepare, then prepare's target search sees the new HEAD.
Behavioral tests:
| UC | Test | Level |
|---|---|---|
| G5.1 | `LedgerCoverageIT.prepareRecordsExactlyOneLedgerRow` | IT |
| G5.2 | existing `LedgerCoverageIT` search case | IT |
| G5.3 | `PrepareFreshnessFromSpecIT.targetSearchSeesANewCommit` | IT |
Steps: 1. tests red; 2. `RetrieveUseCase.findSymbols(repo, query, k)` = fresh search without ledger; 3. use it at
`PrepareImplementationContextService:133`; 4. close the F-048 remainder.

### G6 Full MCP tool schemas - S5.6 (dylext)
Analysis: MCP clients and models build arguments from `inputSchema`; most optional args are invisible and every type is
`string`.
Use cases:
- UC-G6.1 Given `tools/list`, then every argument a tool reads is declared in its `properties`.
- UC-G6.2 Given numeric/boolean/array args (`limit`, `tokenBudget`, `refresh`, `ids`), then their schema types are
  `integer` / `boolean` / `array of string`.
- UC-G6.3 Given enumerated args (`verbosity`, `mode`), then the schema lists the allowed values.
- UC-G6.4 Given alternative args (`repo`+`symbol` or `symbolId`), then none is `required`, the description names the
  alternatives, and calling with neither still returns the current -32602 message.
- UC-G6.5 Given the gateway, then Dylext schemas pass through unchanged and the gateway's own tools follow the same rules.
Behavioral tests:
| UC | Test | Level |
|---|---|---|
| G6.1 | `ToolSchemaCoverageFromSpecTest.everyArgumentAToolReadsIsDeclared` (tracking `ObjectNode` records read keys) | unit |
| G6.2 | `ToolSchemaCoverageFromSpecTest.numericBooleanAndArrayArgumentsHaveTheirJsonTypes` | unit |
| G6.3 | `ToolSchemaCoverageFromSpecTest.enumeratedArgumentsListTheirValues` | unit |
| G6.4 | `ToolSchemaCoverageFromSpecTest.alternativeArgumentsAreOptionalAndStillValidated` | unit |
| G6.5 | gateway `McpAggregatorTest.dylextSchemasPassThroughUnchanged`, `…gatewayToolsDeclareTheirArguments` | unit |
Steps: 1. spec + tests red; 2. builder `tool(name, desc).req(..).opt(name, type[, enum])`; 3. fill all tools from the
args the dispatcher reads; 4. same for the gateway tools; 5. record F-055.

### G7 Truncate an oversized first section - S5.7 (sestacon)
Analysis: with a small budget the most relevant section is dropped; at the extreme the caller gets nothing.
Use cases:
- UC-G7.1 Given a matching section larger than the budget and a remaining budget >= 32 tokens, then it is returned cut
  at a sentence/line boundary with `truncated: true`, within the budget.
- UC-G7.2 Given a remaining budget < 32 tokens, then the section is omitted and counted in `omittedCount`.
- UC-G7.3 Given a big first section and small later ones, then at most one section is truncated and later ones that
  fit are added normally.
- UC-G7.4 Given sections that all fit, then the response equals today's (no `truncated` flag).
Behavioral tests:
| UC | Test | Level |
|---|---|---|
| G7.1 | `ResolveContextServiceTest.anOversizedSectionIsTruncatedAtABoundaryWithinBudget`; probe `SA31` | unit, probe |
| G7.2 | `ResolveContextServiceTest.belowTheMinimumTheSectionIsOmitted` | unit |
| G7.3 | `ResolveContextServiceTest.onlyOneSectionIsTruncatedAndLaterSmallOnesStillFit` | unit |
| G7.4 | existing `ResolveContextServiceTest` cases green | unit |
Steps: 1. tests red; 2. truncate in the budget loop (UC-G7.1..3); 3. additive `truncated` field.

### G8 Rules in prepare - S5.8 (dylext)
Analysis: before an edit is the cheapest moment to show project rules; T4 built the resolver, only review uses it.
Use cases:
- UC-G8.1 Given `a/REVIEW.md` and a target file under `a/`, when prepare runs, then the rule is in `rules[]`.
- UC-G8.2 Given the same rule and a target outside `a/`, then it is not returned.
- UC-G8.3 Given a `forbid` rule in scope, then it is returned as text (prepare does not evaluate it).
- UC-G8.4 Given more than 10 rules in scope, then 10 are returned, deepest scope first, each cut at 300 chars, the
  rest counted as omitted.
- UC-G8.5 Given a reader instance without a checkout, then prepare returns limitation `rules_unavailable`, no error.
- UC-G8.6 Given a repo without rule files, then `rules[]` is empty and there is no limitation.
Behavioral tests:
| UC | Test | Level |
|---|---|---|
| G8.1, G8.2 | `PrepareRulesFromSpecIT.aScopedRuleAppliesOnlyToTargetsInsideItsDirectory` | IT |
| G8.3 | `PrepareRulesFromSpecIT.aForbidRuleIsReturnedAsText` | IT |
| G8.4 | `PrepareRulesFromSpecTest.atMostTenRulesDeepestScopeFirst` | unit |
| G8.5 | `PrepareRulesFromSpecTest.noCheckoutGivesRulesUnavailable` | unit |
| G8.6 | `PrepareRulesFromSpecIT.noRuleFilesGiveAnEmptyListWithoutLimitation` | IT |
Steps: 1. spec S5.8 (+ correct S1.6), tests red; 2. inject `ReviewRuleResolver`; `discover(root, HEAD)` once; filter
by `applies`; cap and order; count tokens in the budget; 3. update plan row S1.6.

### G9 Review fallback without a base graph - S5.9 (dylext)
Analysis: graph rules need the base call graph; snapshots exist only for synced commits, so PR reviews usually say
`unable_to_evaluate`. At head, a caller that was not updated still calls the old name, so the head index can find it.
Use cases:
- UC-G9.1 Given a PR whose base was never synced, a rename `size`->`count`, and `Direct#go` still calling `size()` at
  head, when `review_pull_request` runs, then `callers_not_updated` reports `Direct#go` with `basis: name_fallback`,
  confidence 0.5, coverage `applied` (reason `base graph unavailable; name-based`).
- UC-G9.2 Same, but `Direct#go` updated to `count()`, then no finding.
- UC-G9.3 Given a signature change `put(String)`->`put(String,int)` and a caller still passing one argument, then it is
  reported; a call to an unrelated two-argument `put` on another type is not.
- UC-G9.4 Given a head that is not the indexed HEAD, then coverage stays `unable_to_evaluate` (unchanged).
- UC-G9.5 Given a base snapshot exists, then the snapshot path is used and no `name_fallback` appears (unchanged).
- UC-G9.6 Given the fallback, when a changed method has a test at head or a changed test calls it, then
  `untested_change` does not report it.
Behavioral tests:
| UC | Test | Level |
|---|---|---|
| G9.1 | `ReviewBaseFallbackFromSpecIT.anUnupdatedCallerIsFoundByNameWhenTheBaseWasNeverSynced`; e2e `GF04` | IT, e2e |
| G9.2 | `ReviewBaseFallbackFromSpecIT.anUpdatedCallerIsNotReported` | IT |
| G9.3 | `ReviewBaseFallbackFromSpecIT.arityFiltersSameNamedMethodsOfOtherTypes` | IT |
| G9.4 | `ReviewBaseFallbackFromSpecIT.aHeadThatIsNotIndexedStaysUnableToEvaluate` | IT |
| G9.5 | existing `ReviewPullRequestFromSpecIT` green | IT |
| G9.6 | `ReviewBaseFallbackFromSpecIT.headTestsCoverChangedMethodsInFallback` | IT |
Steps: 1. spec S5.9, tests red; 2. port `GraphReader.callersByName(repo, name, arity)` (Postgres + SQLite, uses
`edges(repo, dst_name)`); 3. `callersRule` fallback when base is empty and head is the clean indexed HEAD;
4. `untestedRule` fallback = head tests of `afterId` + the G3 check; 5. coverage reason. Rejected: on-demand base snapshot.

### G10 Prune stale code-recall chunks - DROPPED (superseded by G11)
Decision (user, post-T4 review): code vectors move into Dylext (G11), so the Sestacon code corpus and the gateway
embedding job are retired and there is nothing left to prune. Deleting a symbol version removes its vector.

### G11 Semantic code search owned by Dylext; Sestacon only embeds text - S5.11 (dylext + sestacon + gateway)
Decision (user, post-T4 review): data ownership decides placement. Code and its revision belong to Dylext, so its
vectors live there; Sestacon becomes a stateless embedder (`POST /api/embed`) that Dylext calls at index time and at
query time. Documents stay in Sestacon and are attached on demand (G16). Rejected: Sestacon keeps code vectors and is
called on demand / passes hints (stale copy, prune, verify round trip, ranking limited to known rows); separate embedder
sidecar (kept as a later swap: the endpoint is generic, `model` field); merging Dylext and Sestacon.
Analysis: the S4.11 pipeline (Dylext `code_corpus` -> gateway job -> Sestacon `corpus=code` -> `recall_code` ->
`verify_symbols`) duplicates code into a second store; G1 (recall half), G10, G11 and the 5b recall items
(job state lost on restart, answer-cache invalidation, public code chunks, `corpus=code` separation) all follow from it.
Dylext Postgres already has the `vector` extension (`V1__baseline.sql:6`), unused.
Use cases:
- UC-G11.1 Given Sestacon reachable, when a repo is indexed, then every non-module symbol gets a vector in the background,
  keyed by `(symbol_versions.version_hash, model)`; the index itself is not delayed.
- UC-G11.2 Given a commit that changes one method, when the sync runs, then only that symbol version is embedded;
  unchanged symbols (also across snapshots) are not re-embedded.
- UC-G11.3 Given a rename, when the sync runs, then semantic search never returns the old symbol, because candidates are
  joined to the live symbols of the current revision (no verify round trip); vectors of versions no snapshot references
  are garbage-collected with the snapshot prune.
- UC-G11.4 Given `search_symbols {mode: semantic}` with a natural-language query, then results are ranked by similarity
  and come from the current revision; `mode: lexical` (default) equals today's behaviour.
- UC-G11.5 Given `mode: hybrid`, then lexical and semantic results are fused (RRF) and an exact identifier match ranks first.
- UC-G11.6 Given `prepare_implementation_context`, then target selection uses hybrid search and the similarity score is a
  ranking signal after certainty and distance (never above certainty).
- UC-G11.7 Given Sestacon unreachable, then search falls back to lexical with limitation `semantic_unavailable`;
  structural answers are unaffected; embedding resumes when it is back.
- UC-G11.8 Given embedding still running, then semantic results carry `semantic_partial` with embedded/total counts.
- UC-G11.9 Given the SQLite store, then semantic search works by a brute-force scan over int8-quantized vectors with the
  same quality as Postgres on the golden set (paired `AbComparison` lower CI95 bound >= 0 for recall@k and MRR).
- UC-G11.10 Given `POST /api/embed {texts[], model?}` on Sestacon, then it returns one vector per text, stores nothing,
  needs role `indexer`, and rejects more than N texts or texts over the size limit (400).
- UC-G11.11 Given the old tools `index_code_recall` / `recall_code`, then they are removed from the gateway tool list and
  Sestacon ignores `corpus=code` ingest (400 with a pointer to `search_symbols mode=semantic`).
- UC-G11.13 Given a change of the configured model, then vectors of the old model are never compared with the new
  one: search uses only the current model's vectors (`semantic_partial` until re-embedded) and the old ones are dropped.
- UC-G11.14 Given `api-key` auth mode, then Dylext calls the embedder through the gateway (`/api/embed`) with its own key
  (role `indexer`); in loopback mode it may call Sestacon directly (`dylext.embedder.url`).
- UC-G11.15 Given a warm semantic search, then p95 adds at most 50 ms over lexical (one query embedding); measured with
  `e2e/latency.py`.
- UC-G11.12 Given the golden set and the bench, then semantic/hybrid recall is measured for MiniLM vs one code-aware model
  behind the same endpoint, and the default model is the winner.
Behavioral tests:
| UC | Test | Level |
|---|---|---|
| G11.1 | `SemanticIndexFromSpecIT.indexingEmbedsEverySymbolInTheBackground` | IT |
| G11.2 | `SemanticIndexFromSpecIT.onlyChangedSymbolVersionsAreReEmbedded` (counting fake embedder) | IT |
| G11.3 | `SemanticIndexFromSpecIT.aRenamedSymbolIsNeverReturned`; e2e `GF05` | IT, e2e |
| G11.4 | `SemanticSearchFromSpecIT.semanticModeRanksBySimilarityAtTheCurrentRevision`, `…lexicalModeIsUnchanged` | IT |
| G11.5 | `SemanticSearchFromSpecIT.hybridFusesAndExactNameRanksFirst` | IT |
| G11.6 | `EvidenceRankerTest.similarityBreaksTiesButNeverOutranksCertainty`; `PrepareSemanticFromSpecIT.targetsUseHybridSearch` | unit, IT |
| G11.7 | `SemanticSearchFromSpecIT.unreachableEmbedderFallsBackToLexicalWithLimitation` | IT |
| G11.8 | `SemanticSearchFromSpecIT.partialEmbeddingIsReported` | IT |
| G11.9 | SQLite IT run of `SemanticSearchFromSpecIT` + `SemanticParityFromSpecIT.sqliteAndPostgresAgreeOnTheGoldenSet` | IT |
| G11.10 | Sestacon `EmbedControllerTest.returnsOneVectorPerTextAndStoresNothing`, `…needsIndexerRole`, `…rejectsOversizedBatches` | web |
| G11.11 | gateway `McpAggregatorTest.recallToolsAreGone`; Sestacon `ChunkIngestionServiceTest.codeCorpusIngestIsRejected` | unit |
| G11.12 | `e2e/golden.py --semantic` + `e2e/bench.py` A/B report | bench |
| G11.13 | `SemanticIndexFromSpecIT.aModelChangeNeverMixesVectors` | IT |
| G11.14 | gateway `EmbedProxyTest.dylextKeyGetsIndexerRole`; Dylext `EmbedderClientTest.sendsTheConfiguredKey` | unit |
| G11.15 | `e2e/latency.py --semantic` (p95 delta) | bench |
Steps (phases, one commit each):
1. a: Sestacon `POST /api/embed` (stateless, existing transformers model, optional `model`); spec S5.11a.
   GATE (M3): batch sizes 1/32/128 on `rw-sec-certm` `code_corpus` texts; pass = >= 500 symbols/s (first index of 100k
   symbols <= 10 min). On fail, spec S5.11b adopts one fallback (M4) before phase b starts.
2. b: Dylext `EmbedderClient` port + HTTP adapter (`dylext.embedder.url`, health like the parser sidecars);
   Postgres V29 `symbol_embeddings(version_hash, model, dims, vector, PK(version_hash, model))` + SQLite V4 (blob, int8;
   keep `MigrationSetsFromSpecTest` green); background embedder fed by index/sync; GC with the snapshot prune; gateway
   proxies `/api/embed` for api-key mode.
3. c: `search_symbols mode` (lexical|semantic|hybrid); limitations `semantic_unavailable` / `semantic_partial`;
   update the tool schema (G6).
4. d: `prepare` targets via hybrid; similarity as an `EvidenceRanker` signal; bench + golden re-run.
5. e: model A/B (MiniLM vs one code-aware model from the local Artifactory mirror); pick the default.
6. f: retire gateway `index_code_recall`/`recall_code`/job, Sestacon `corpus=code` path; mark S4.11 superseded; update
   `docs/AI-USAGE.md` routing.
Risk: first-index CPU time NOT MEASURED (the earlier 2-4 min / 100k estimate is contradicted by the 3.2 MB ingest:
633 chunks in 56 s, ~11 chunks/s unbatched); measured by M1/M2 and gated in phase a (Part C, "Measurements"); Dylext depends on Sestacon
for semantic search only (structural answers never).

### G12 Vector mode becomes a setting of the hybrid store - S5.12 (sestacon)
Decision (user): option D. Remove `PgVectorDocumentStore`; `app.retrieval.mode=vector` = the hybrid store with the
full-text arm off (lexical weight 0), kept only as a ranking baseline.
Analysis: in vector mode every `DocumentStore` default applies: `get_document` empty, no approval filter in search
(working drafts are served as approved), `/promote` throws `UnsupportedOperationException`, no draft list, no links in
`resolve_context`, drift reconciliation writes nothing, no per-document lock (F-034 can return), `aclOf` empty (check
the version endpoint, PT-04), slow `sourceTokens` (F-033). `AdapterConfig:88` has `matchIfMissing = true` for vector,
so a config without the yml property runs vector mode.
Use cases:
- UC-G12.1 Given `mode=vector`, when a working draft exists, then normal retrieval and chat do not return it.
- UC-G12.2 Given `mode=vector`, then `get_document`, `/working`, `/promote`, the draft list, `resolve_context` links and
  drift reconciliation behave exactly as in hybrid mode.
- UC-G12.3 Given `mode=vector`, then ranking uses the vector arm only (lexical weight 0) and is no worse than the old
  vector store on the golden set: paired `AbComparison` (bootstrap CI95) lower bound >= 0 for MRR, recall@k, hit rate and
  abstention, against the baseline recorded by M5 before the old store is deleted.
- UC-G12.4 Given no `app.retrieval.mode` property, then the hybrid mode is used.
- UC-G12.5 Given 20 concurrent re-ingests of one document in vector mode, then exactly one version remains.
- UC-G12.7 Given a deployment that ran vector mode (chunks in Spring AI's `vector_store` table), when upgraded, then a
  startup check reports the old table's document count and the documented one-time re-ingest (or a copy migration) moves
  them into `rag_chunks`; nothing is silently lost.
- UC-G12.6 Given a restricted document in vector mode, then the version endpoint does not leak it to anon (PT-04 holds).
Behavioral tests:
| UC | Test | Level |
|---|---|---|
| G12.1 | `VectorSettingFromSpecIT.workingDraftsAreNotRetrievedInVectorMode` | IT |
| G12.2 | `VectorSettingFromSpecIT.knowledgeFeaturesWorkInVectorMode` (parameterized over the features) | IT |
| G12.3 | `scripts/eval-live.py --compare` vs the M5 baseline (`AbComparison.bIsNoWorse`) | bench |
| G12.4 | `AdapterConfigTest.missingModeMeansHybrid` | unit |
| G12.5 | `ConcurrentReingestIT` parameterized for vector mode | IT |
| G12.6 | probe `SA26` run with `RETRIEVAL_MODE=vector` | probe |
| G12.7 | `VectorSettingFromSpecIT.leftoverVectorStoreRowsAreReported` | IT |
Steps: 1. spec S5.12, tests red; 2. hybrid store takes `lexicalWeight` (0 in vector mode); 3. `AdapterConfig`: one
store bean, `matchIfMissing` -> hybrid; 4. delete `PgVectorDocumentStore` and its vector-only tests; 5. leftover
`vector_store` check + re-ingest note (UC-G12.7); 6. update application.yml comment and docs.

### G13 Per-source event cursor - S5.13 (sestacon + gateway)
Use cases:
- UC-G13.1 Given two Dylext sources with overlapping seq numbers, then events of both are applied, none skipped.
- UC-G13.2 Given a duplicate (source, seq), then it is ignored (idempotent).
- UC-G13.3 Given one source, then behaviour equals today's.
- UC-G13.4 Given existing inbox rows without a source, then the migration assigns the default source and the
  watermark is preserved.
Behavioral tests:
| UC | Test | Level |
|---|---|---|
| G13.1 | `IndexEventsPerSourceFromSpecIT.twoSourcesWithOverlappingSeqAreBothApplied`; gateway `IndexEventRelayTest.passesItsSource` | IT, unit |
| G13.2 | `IndexEventsPerSourceFromSpecIT.aDuplicatePerSourceIsIgnored` | IT |
| G13.3 | existing `IndexEventsFromSpecIT` green | IT |
| G13.4 | `InboxMigrationV6IT.existingRowsGetTheDefaultSource` | IT |
Steps: 1. events carry `source`; 2. V6: inbox unique (source, seq), watermark per source; 3.
`GET /api/events/watermark?source=`; 4. relay passes its source.

### G14 Limitation detail - S5.14 (dylext)
Use cases:
- UC-G14.1 Given an ambiguous overload fan-out, then the envelope has `limitationDetails.unresolved_dynamic_edges` with
  the count and up to 3 example caller ids.
- UC-G14.2 Given no ambiguity, then there is no detail entry.
- UC-G14.3 Then the detail is identical in analyze, explain and prepare (via `ImpactProjection`, G4).
Behavioral tests:
| UC | Test | Level |
|---|---|---|
| G14.1 | `ImpactProjectionTest.ambiguousFanOutIsDetailedWithCountAndExamples` | unit |
| G14.2 | `ImpactProjectionTest.noAmbiguityGivesNoDetail` | unit |
| G14.3 | `ViaInterfaceInAllWorkflowsFromSpecTest.limitationDetailIsTheSameInAllThreeTools` | unit |
Steps: 1. tests red; 2. additive `limitationDetails`; 3. fill it in `ImpactProjection`.

### G15 Review rules and interface users - S5.15 (dylext, low)
Use cases:
- UC-G15.1 Given a signature change of `PgStore#put` and a class referencing `Store` only as a field type, then
  `callers_not_updated` lists it as a `potential` finding (confidence 0.4).
- UC-G15.2 Given a body-only change, then no interface-user finding.
- UC-G15.3 Given direct callers, then findings equal today's.
Behavioral tests:
| UC | Test | Level |
|---|---|---|
| G15.1 | `ReviewViaInterfaceFromSpecIT.signatureChangeListsInterfaceUsersAsPotential` | IT |
| G15.2 | `ReviewViaInterfaceFromSpecIT.bodyChangeListsNoInterfaceUsers` | IT |
| G15.3 | existing review ITs green | IT |
Steps: after G4; add `viaInterface` users for signature_changed/removed public methods.

### G16 Attach linked Sestacon knowledge to workflow answers on demand - S5.16 (gateway)
Decision (user): documents are owned by Sestacon, so the gateway calls it when needed and attaches the result to the
Dylext answer (two owners meet at the gateway). Dylext stays unchanged.
Analysis: today the agent must call `resolve_context` itself after `prepare`/`explain`; conventions and ADRs linked to
the target are easy to miss.
Use cases:
- UC-G16.1 Given a doc linked to the target symbol (or a path rule covering the target file), when `prepare` or
  `explain_symbol` is called through the gateway, then the response has `linkedKnowledge[]` (docId, section, approval,
  staleness) from `resolve_context`, within `knowledgeBudget` (default 400 tokens).
- UC-G16.2 Given `knowledge: false`, then no Sestacon call is made and the response equals Dylext's.
- UC-G16.3 Given Sestacon down or slow (> 1.5 s), then the Dylext answer is returned with limitation
  `knowledge_unavailable`, never an error.
- UC-G16.4 Given roles on the caller (api-key principal), then only documents readable by those roles are attached.
- UC-G16.6 Given Sestacon up, then the wrapped call adds at most 150 ms p95 over the Dylext call (`e2e/latency.py`).
- UC-G16.5 Given working drafts, then they are attached only when `includeWorkingDrafts: true`.
Behavioral tests:
| UC | Test | Level |
|---|---|---|
| G16.1 | gateway `WorkflowKnowledgeTest.linkedDocsAreAttachedWithinBudget`; e2e/probe `XS05` | unit, e2e |
| G16.2 | gateway `WorkflowKnowledgeTest.optOutMakesNoSestaconCall` | unit |
| G16.3 | gateway `WorkflowKnowledgeTest.sestaconDownGivesKnowledgeUnavailable` (stub server) | unit |
| G16.4 | gateway `WorkflowKnowledgeTest.onlyDocsReadableByTheCallerAreAttached` | unit |
| G16.5 | gateway `WorkflowKnowledgeTest.draftsOnlyOnRequest` | unit |
| G16.6 | `e2e/latency.py` through the gateway (p95 delta) | bench |
Steps: 1. spec S5.16, tests red; 2. gateway wraps `prepare_implementation_context` and `explain_symbol`: read target
symbol URIs/paths from the Dylext envelope, call `resolve_context`, attach; 3. timeout + circuit breaker reuse
(`CircuitBreakerRegistry`); 4. tool schemas gain `knowledge`, `knowledgeBudget`, `includeWorkingDrafts`.
Depends on G2 (correct link matching) and G7 (budget truncation).

### Items promoted from Part D (G17-G33)
These come from REVIEW-HANDOFF 5b/5c and `agents/tester/CATALOG.md`, not from this review's code/live checks. Every one
starts with **R0: reproduce first** (a failing test or a live `dx` call). If R0 does not reproduce, the gap is closed as
"not confirmed" in Part A with the evidence, and no fix is made.

### G17 Answer-correctness scenarios never run (catalog) - S5.17 (dylext + sestacon)
Use cases:
- UC-G17.1 (DX03) Given a file deleted on disk but not yet re-indexed, when `get_digest`/`expand`/`analyze_impact` hit
  one of its symbols, then the answer is fresh (symbol gone) or carries `staleness_unverified`, never stale content as fresh.
- UC-G17.2 (DX09) Given Postgres down during a query, then the tool returns a structured `-32603`-class error with
  `recovery`, no stack trace, and succeeds again after the DB returns without a Dylext restart.
- UC-G17.3 (DX20) Given a repo directory moved or deleted, then reads report `INVALID_SCOPE` ("root not found") instead of
  serving the old index as fresh; re-`index` at the new root works.
- UC-G17.4 (DX08) Given a restart mid-index, then after the next sync there are no duplicate or half-written symbols and
  `index` == stored counts.
- UC-G17.5 (XS02) Given roles passed to a gateway call, then Sestacon receives exactly those roles and a restricted doc
  never appears for anon in any composed answer (`resolve_context`, G16 `linkedKnowledge`).
- UC-G17.6 (XS04) Given Dylext design docs ingested in Sestacon, when `search_knowledge` asks about a Dylext concept,
  then the top hit is the right doc and its cited symbols pass `verify_symbols`.
Behavioral tests:
| UC | Test | Level |
|---|---|---|
| G17.1 | e2e `DX03` + `FreshnessGateIT.aDeletedFileIsNotServedAsFresh` | e2e, IT |
| G17.2 | e2e `DX09` (stop/start `dylext-agent-pg`) + `DbOutageFromSpecIT.toolsRecoverWithoutRestart` | e2e, IT |
| G17.3 | e2e `DX20` + `MissingRootFromSpecIT.movedRootIsInvalidScope` | e2e, IT |
| G17.4 | e2e `DX08` (kill -9 during index) | e2e |
| G17.5 | probe/e2e `XS02` | e2e |
| G17.6 | e2e `XS04` | e2e |
Steps: R0 = run the six scenarios; fix each failure test-first in the owning service; add the cases to the catalog.

### G18 Input and protocol robustness scenarios never run (catalog) - S5.18 (dylext + sestacon)
Use cases:
- UC-G18.1 (DX01) Given `search_symbols` with `%`, `_`, quotes, regex metacharacters or a 10 KB query, then no SQL error,
  metacharacters match literally, oversized queries get `-32602`.
- UC-G18.2 (DX02/DX17) Given `pathPrefix` with `..`, an absolute path, backslashes, unicode, spaces or very deep nesting,
  then traversal is rejected and legitimate unicode/space paths work.
- UC-G18.3 (DX05) Given a symlinked directory and a symlink loop, then indexing terminates, follows no link outside the
  root, and reports skipped links.
- UC-G18.4 (DX06) Given a git submodule, then the root lists it, `working_changes` reports it, and its files are either
  indexed as part of the parent or explicitly skipped (documented).
- UC-G18.5 (DX10/DX22) Given invalid JSON, unknown method, missing `params`, string/number/null ids, batch arrays,
  notifications, wrong content type, a body over the limit, then each gets the JSON-RPC-correct response (or none for
  notifications) and no 500.
- UC-G18.6 (DX11) Given 10k session facts, unicode, an empty `what`, or the same session id from two callers, then caps
  apply with a clear error and no data from one caller appears in another's recall.
- UC-G18.7 (DX14) Given a repo with 100k commits, binary diffs or CRLF-only changes, then `recent_changes` /
  `working_changes` stay within their limits and report CRLF-only changes correctly.
- UC-G18.8 (SX10) Given bad `/api/documents` chunk payloads or a delete of an unknown id, then RFC-7807 400/404 and no
  partial writes.
- UC-G18.9 (DX19) `answer` was removed in the two-app split: close DX19 as obsolete in the catalog.
Behavioral tests: e2e `DX01`, `DX02`, `DX05`, `DX06`, `DX10`, `DX11`, `DX14`, `DX17`, `DX22`; probe `SX10`; each failure
gets a unit/IT reproduction before the fix.
Steps: R0 = run the scenarios; fix failures test-first; mark DX19 obsolete.

### G19 Verification debt - S5.19 (dylext + sestacon + gateway)
Use cases:
- UC-G19.1 Given each test written together with its code (`ReviewChangeFromSpecIT` rule cases, `DiagnosticsFromSpecIT`,
  `DiagnosticsTimeoutFromSpecIT`, `GitDiffFromSpecTest`/`ChangeSetFromSpecTest` initial set, S1.18, S2.13, S3.3 guard,
  `EvidenceDigestBatchingTest`), when its production code is mutated by `e2e/mutate.py`, then at least one test fails.
- UC-G19.2 (F-050) Given a sync that takes longer than `max-wait-ms` on a real large repo (`rw-sec-certm` after many
  commits), then the read returns within the bound with `staleness_unverified` (live, not only fault injection).
- UC-G19.3 Given the reader role (S4.10), then e2e runs owner + reader instances on one store and asserts reader never
  writes the index and reports staleness when its HEAD differs.
- UC-G19.4 Given the end of this plan, then golden, bench (both truths), latency and the mutation sweep are re-run and
  their numbers recorded (also covers "bench not re-run in T4").
Behavioral tests: `e2e/mutate.py` targets list extended (G19.1, survivors become new tests); e2e `F050LIVE` (G19.2);
e2e `RD01` reader pair (G19.3); recorded runs (G19.4).
Steps: extend mutate targets; write the live/reader e2e cases; kill every surviving mutant with a test.

Added by the completeness check:
- UC-G19.5 Given the mutation sweep, then it covers more operator kinds (boundary, negate-condition, remove-call, return
  values) and runs ITs too, including the snapshot classes (`SnapshotRecorder`, `SnapshotResolver`, `PgSnapshotStore`,
  `SyncService` overlay); score reported per class.
- UC-G19.6 Given WF09 (threshold changed after measurement), then its threshold is re-derived from a fresh measurement
  with a documented margin, or the change is reverted.
- UC-G19.7 Given a real repo with rule files (fixture repo built from real REVIEW.md/AGENTS.md/.github instructions
  layouts), then S4.3 discovery and scoping are exercised beyond synthetic fixtures.
- UC-G19.8 Given a real SARIF analyzer installed from the local mirror (semgrep or spotbugs), then extended review mode
  runs end to end on a fixture with a known finding.
- UC-G19.9 Given a probe run after a bulk re-ingest, then the harness waits for the ingest rate-limit window (or uses
  the indexer bucket) so no false 429 GAPs occur.
- UC-G19.10 Given equal-score results, then tie order is deterministic and identical on Postgres and SQLite (test pins it).
Tests: `e2e/mutate.py --with-it --operators all` report (G19.5); WF09 re-measure note (G19.6); e2e `RULES-REAL` (G19.7),
`SARIF-REAL` (G19.8); probe self-check `SA00 rate-window` (G19.9); `ResultOrderingFromSpecIT.tieOrderIsStableAcrossStores` (G19.10).

Added from the iteration log (handoff section 9) and section 7:
- UC-G19.11 Given the 3 remaining mutation survivors (Prepare:111, GetEvidence:80, EnvelopeFitter:37: `budget<=0` vs `<0`),
  then each is killed by a boundary test or proven equivalent in a written argument reviewed in the spec.
- UC-G19.12 Given the section-7 break attempts (overloaded/ambiguous names via `analyze_impact {repo,symbol}`, symlink
  workspace escapes, budget 1 and huge budgets, concurrent index + workflow calls, repos with 0 callers, classes
  referenced only via interfaces), then each is an e2e case with an asserted outcome.
Tests: `EnvelopeFitterTest.budgetZeroAndNegativeBoundary`, `PrepareBudgetBoundaryTest`, `GetEvidenceBudgetBoundaryTest`;
e2e `BRK01-BRK06`.

Added in Iteration 61 (checkpoint after step 7):
- UC-G19.13 Given the bench tasks on live repos (dylext, sestacon change with every commit), then the bench runs against
  pinned revisions (a frozen worktree per repo) so the gate moves only when Dylext changes. Evidence: after steps 1-7 the
  class-truth sufficiency read 0.75 (Iteration 42: 0.85); an A/B on one database (pre-T5 jar 33b9261 as a reader on
  :18091 vs current jar) gave identical per-task recall (both 0.75, mean recall 0.88) - the drop is truth drift (e.g.
  ResponseCache truth 4 -> 6 files from new tests), not a regression.
Test: `e2e/bench.py --pinned` reproduces the same numbers on two consecutive commits that do not touch `src/main`.

### G20 Benchmark arms are emulated, not real agent sessions - S5.20 - DROPPED (user)
Use cases:
- UC-G20.1 Given 10 bench tasks, when a real LLM agent session solves each with only built-ins and again with the
  gateway tools, then tokens, calls and correctness are recorded per task from the session transcript.
- UC-G20.2 Given the two arms, then the S0.4b gate is evaluated on real sessions with paired CI.
Behavioral tests: `e2e/bench_live.py` produces JSONL per session; `AbComparison`-style paired report.
Decision (user, Iteration 63): option A, real Kiro agent sessions, run at most once a day (not per commit).
Mechanism: `kiro-cli chat --no-interactive --output-format stream-json --model <pinned> --agent <arm>`; the ACP event
stream gives per-run credits (`turn_completion.promptTurnSummaries`), context tokens (`context_usage.breakdown`),
every tool call, elapsed time and the final answer, which is scored against the grep truth. Two agent configs with
the same prompt and task text: stock (built-ins only) and dylext (built-ins + `dx`/gateway). `/usage` is an
interactive slash command (not available headless); it serves as the manual cross-check of the daily account total.
Steps: decision on which agent/model and budget (costs LLM tokens); script the sessions; keep the emulated arms as a
cheap regression.

Added by the completeness check:
- UC-G20.3 Given the Dylext arm retries an ambiguous name, then the error response tokens are counted in the arm's total.
Test: `BenchAccountingTest.retryErrorTokensAreCounted`.

Added from handoff sections 5/8:
- UC-G20.4 Given both arms, then the Dylext arm is NOT given the class name for free (same task text as the stock arm),
  and reasoning tokens are counted for real sessions; S1.15 acceptance is re-evaluated on real sessions (decision 8c).
Test: `BenchTaskParityTest.bothArmsGetTheSameTaskText`.

### G21 ChangeSet accuracy - S5.21 (dylext)
Use cases:
- UC-G21.1 Given a rename plus a small body edit, then the symbol is `renamed` (similarity >= 0.8 of the body, same
  parent and kind), not removed + added.
- UC-G21.2 Given a change built at a revision with a READY snapshot, then `change_set.snapshot_id` is that snapshot id
  (null only when none exists).
- UC-G21.3 Given a ChangeSet, then it is persisted with a TTL and retrievable by `changesetId`
  (`get_change_set`), and a review reuses it instead of rebuilding.
Behavioral tests: `ChangeSetFromSpecTest.aRenameWithASmallEditIsRenamed`, `…aLargeRewriteIsRemovedPlusAdded`;
`ChangeSetSnapshotFromSpecIT.snapshotIdIsSetWhenReady`; `ChangeSetPersistenceFromSpecIT.storedAndReusedByReview`.
Steps: R0; similarity measure on normalized body tokens; snapshot lookup by identity; table + TTL sweep (Postgres +
SQLite migration).

### G22 Review rules completeness - S5.22 (dylext)
Use cases:
- UC-G22.1 Given a rule file ignored by git (e.g. local `.dylext/rules`), then it is discovered only when
  `includeIgnoredRules: true`, and listed as `local_only`.
- UC-G22.2 Given a multi-line `forbid` pattern (`(?s)`), then it matches across added lines within one hunk.
- UC-G22.3 Given a rule longer than 300 chars, then `rules[]` carries a `truncated: true` flag and the full text is
  fetchable by rule id.
- UC-G22.4 Given a rule that links a doc, then the doc's first section is inlined within a per-rule budget.
- UC-G22.5 Given review_change / review_pull_request calls, then they appear in `analysis_metrics` like the workflow tools.
Behavioral tests: `ReviewRuleResolverTest.ignoredRuleFilesOnlyOnRequest`, `…multiLineForbidMatchesWithinAHunk`,
`…longRuleIsFlaggedTruncated`, `…linkedDocIsInlinedWithinBudget`; `AnalysisMetricsIT.reviewCallsAreCounted`.
Steps: R0; implement per UC; update S4.3 spec.

Added by the completeness check (needs decision):
- UC-G22.6 Given a PR whose head adds rules (strictly additive), when `evaluateProposedRules: true`, then those rules are
  evaluated and their findings are labelled `untrusted_policy` (never block); default stays base-only.
Test: `ReviewPullRequestFromSpecIT.additiveHeadRulesEvaluatedOnlyOnRequestAndLabelled`.

### G23 SARIF / diagnostics limits - S5.23 (dylext)
Use cases:
- UC-G23.1 Given two configured analyzers, then both run (bounded concurrency) and findings carry their provider.
- UC-G23.2 Given an analyzer failure, then the limitation includes the first stderr line (redacted, capped).
- UC-G23.3 Given SARIF `suppressions` or `baselineState: unchanged`, then those results are not reported as new findings.
- UC-G23.4 Given an analyzer config change, then the SARIF cache misses (key = changesetId + config hash) and the cache
  survives a restart (stored with the ChangeSet, G21).
Behavioral tests: `DiagnosticsFromSpecIT.twoAnalyzersBothRun`, `…stderrLineInLimitation`,
`SarifParserTest.suppressedAndUnchangedResultsAreNotNew`, `DiagnosticsCacheFromSpecIT.configChangeMissesAndRestartHits`.
Steps: R0; implement per UC (after G21 for persistence).

### G24 Remote PR metadata (GitHub/Gerrit) - S5.24 (dylext or gateway; needs decision)
Use cases:
- UC-G24.1 Given a PR/change URL, then `review_pull_request` resolves base/head refs and title/description from the remote
  (read-only token from config) and reviews it like a local range.
- UC-G24.2 Given no token or the remote unreachable, then a clear limitation and the local-range review still works.
Behavioral tests: adapter tests against a stub HTTP server (`GerritPrAdapterTest`, `GitHubPrAdapterTest`).
Decision (user, Iteration 63): DROPPED. "We do not need a Gerrit adapter. We should be git agnostic. We do not care
about remote." Dylext and the gateway work on local git state only: `review_pull_request` keeps base/head refs
resolved in the local clone; no remote API, token or adapter. UC-G24.1/G24.2 are withdrawn.
Steps: decision (which remotes; where the adapter lives - gateway is the natural place for outbound calls); stub-based
tests only (no live external calls in tests).

### G25 Knowledge lifecycle and drift completeness - S5.25 (sestacon)
Use cases:
- UC-G25.1 Given a doc with sections linked to different symbols, then `resolve_context` returns only the linked
  section(s) (per-section links), not the whole doc.
- UC-G25.2 Given a promotion, then the version store's section hashes are refreshed (the next identical re-ingest is
  `UNCHANGED`) and a transition row (who, when, from, to) is recorded and readable.
- UC-G25.3 Given an event gap (seq jump) for a repo, then the next consistent event triggers a reconciliation of all
  linked docs of that repo against the current snapshot, so missed renames still mark docs stale.
Behavioral tests: `ResolveContextServiceTest.perSectionLinksReturnOnlyLinkedSections`;
`DocumentLifecycleServiceTest.promotionRefreshesHashesAndRecordsTransition`;
`IndexEventsFromSpecIT.aGapTriggersFullReconciliation`.
Steps: R0; section-level link metadata at ingest; transition table (V7); reconciliation job.

### G26 Call-graph precision: overload fan-out and external-type collisions - S5.26 (dylext)
Use cases:
- UC-G26.1 Given a call whose argument count and literal/declared argument types identify one overload, then it binds to
  that overload only (`resolved_concrete`), not to all same-name candidates.
- UC-G26.2 Given a call on an external type whose simple name equals a repo type, then the import (or FQN) decides; a
  call on the imported external type stays `unresolved_external`.
- UC-G26.3 Given the dylext and rw-sec-certm repos, then the share of `resolved_potential` fan-out edges drops from ~62%
  (measured before/after) and golden stays 1.00.
Behavioral tests: `ImpactServiceIT.argumentTypesPickTheOverload`, `…importedExternalTypeWinsOverSameNamedRepoType`;
`e2e/golden.py` + an edge-statistics report.
Steps: R0 (measure the 62% now); extractor emits argument type hints; resolver uses them; IndexGeneration bump.

### G27 Callers during a cold index - S5.27 (dylext)
Use cases:
- UC-G27.1 Given a cold index in progress and a prioritized target, then a partial answer includes the callers that are
  already indexed (intermediate resolve for the target's name), labelled `index_partial`.
- UC-G27.2 Given the cold-start bounded wait, then no request thread is held longer than `partial-wait-ms`, and the wait
  is released early when the target's files are done.
Behavioral tests: `PartialReadyFromSpecIT.partialAnswerHasAlreadyIndexedCallers`, `…waitReleasesWhenTargetFilesAreDone`.
Steps: R0; resolve the prioritized name after its files; completion signal per target.

### G28 Type references for Python/Go/TS sidecars - S5.28 (parsers + dylext)
Use cases:
- UC-G28.1 Given a Python/Go/TS function whose parameter or field type is a repo type, then a `REFERENCES_TYPE` edge
  exists and the type's blast radius includes it (`potential`).
- UC-G28.2 Given fields referencing a type, then they appear as `type_ref` rows, not `caller` rows (also for Java).
Behavioral tests: conformance fixtures per sidecar (`parsers/conformance/*.expected.json` gain `typeRefs`);
`ReferencesTypeEdgesFromSpecIT` parameterized per language; golden per language.
Steps: R0; one sidecar at a time (TS, Go, Python); new `type_ref` evidence category.

Added by the completeness check:
- UC-G28.3 Given Java/sidecar code, then IMPORTS, TESTS (test -> subject), OVERRIDES and EXPOSES_ENDPOINT edges are emitted
  where the language makes them explicit, stored with S2.8 dimensions, and used by impact (tests) and review (overrides).
- UC-G28.4 Given same-named types behind on-demand (`*`) imports, then binding uses the package's indexed types (unique
  match binds, otherwise unbound with a reason).
- UC-G28.5 Given a type used only as a field/param type, then certainty is assigned per evidence item (type refs
  `potential`, calls `confirmed`) instead of downgrading the whole analysis.
Tests: `RelationshipEdgesFromSpecIT` per edge type; `TypeReferenceTargetsFromSpecTest.onDemandImportBindsUniqueType`;
`PerItemCertaintyFromSpecTest.typeRefsDoNotDowngradeConfirmedCallers`.

### G29 Identity and API details - S5.29 (dylext + sestacon)
Use cases:
- UC-G29.1 Given a path containing `#`, `%` or spaces, then `repo://` URIs are percent-encoded and round-trip exactly.
- UC-G29.2 Given any workflow payload, then it carries `contractVersion` and a shape change bumps it (documented).
- UC-G29.3 Given `search_knowledge`, then the snippet is anchored on the best-scoring passage (most query terms), not
  the first matching term.
Behavioral tests: `SymbolUriTest.reservedCharactersRoundTrip`; `ContractVersionFromSpecIT.everyPayloadCarriesItsVersion`;
`SearchKnowledgeSnippetTest.snippetCentersOnTheBestPassage`.
Steps: R0; encode/decode in `SymbolUri` (stored URIs migrated by a generation bump); contract version field; snippet scorer.

Added by the completeness check:
- UC-G29.4 Given any workflow payload, then certainty is reported per evidence item (also the envelope's summary).
- UC-G29.5 Given `get_project_context`, then its query is built from the repo (README/AGENTS headings, top modules) and the
  approved knowledge types, not a fixed string.
- UC-G29.6 Given `McpDispatcher` (19 constructor parameters), then tool handlers are split into per-area handler beans
  registered in a tool registry; `tools/list` output is unchanged (golden JSON).
Tests: `PerItemCertaintyFromSpecTest` (shared with G28.5); `ProjectContextFromSpecIT.queryDerivedFromRepo`;
`ToolRegistryTest.toolsListIsUnchanged`.

Added from handoff sections 4/5:
- UC-G29.7 Given `search_knowledge`, then hits are compact (title, section, best snippet <= 60 tokens, docId) with full
  text via `get_document`; 2 hits cost <= 250 tokens instead of ~1100 (decision 4.9).
- UC-G29.8 Given engine tools with `contractVersion` default 1 (legacy ids), then the default moves to 2 after a
  deprecation window, with a test that every tool honours both.
- UC-G29.9 Given services using setter injection (`setMetrics/setActivity/setCatalog`), then dependencies are
  constructor-injected (part of the G29.6 handler split); behaviour unchanged.
Tests: `SearchKnowledgeCompactFromSpecTest.twoHitsFitIn250Tokens`; `ContractVersionFromSpecIT.bothVersionsForEveryTool`;
existing suites green after the injection refactor.

Added from the iteration log:
- UC-G29.10 Given a tool call with `includeTrace: true`, then the result carries the trace id (today only headers/logs
  have it), so an agent can quote it in a bug report.
Test: `McpTraceFromSpecTest.traceIdInResultOnRequest`.

### G30 Store and operations correctness - S5.30 (dylext)
Use cases:
- UC-G30.1 Given two `owner` instances on one store, then only the lease holder writes; the other becomes reader until the
  lease expires (fencing token on writes).
- UC-G30.2 Given two first-time snapshot `begin`s, then both pick the same parent (advisory lock per repo).
- UC-G30.3 Given readers, then sessions/ledger/analyses are partitioned by caller principal (tenant), not shared.
- UC-G30.4 Given the SQLite store, then every store SQL statement runs on SQLite in CI (statement-level coverage report),
  the repo registry is updated synchronously, rebuild runs files in parallel, and `*.corrupt-*` files older than N days
  are removed.
- UC-G30.5 Given the same repo and machine, then a controlled Postgres vs SQLite A/B (same day, alternating runs) is
  recorded.
Behavioral tests: `OwnerLeaseFromSpecIT.secondOwnerCannotWrite`; `SnapshotBeginRaceIT.sameParentForConcurrentBegins`;
`TenantPartitionFromSpecIT.readersDoNotSeeEachOthersSessions`; `SqliteStatementCoverageTest`,
`SqliteRegistryFromSpecIT`, `SqliteRebuildFromSpecIT`, `CorruptFileCleanupTest`; A/B script output.
Steps: R0; lease table + fencing; begin lock; principal column on agent data; SQLite items one by one.

Added by the completeness check:
- UC-G30.6 Given a reader on a branch the owner never indexes, then the reader can request an owner-side index of that
  branch (per-branch index keyed by (repo, branch)) or gets a clear `branch_not_indexed` limitation instead of generic
  staleness.
Test: `ReaderBranchFromSpecIT.unindexedBranchIsReportedOrIndexedOnRequest`.

Added from the iteration log:
- UC-G30.7 Given the same fixture on Postgres and SQLite, then every tool's result is compared row by row (not only by
  identical assertions) and differences fail the run.
- UC-G30.8 Given SQLite with several readers and one writer under load, and SQLite on a large repo (`rw-sec-certm`),
  then no `SQLITE_BUSY` errors surface to callers and timings are recorded.
Tests: `StoreParityRowByRowIT` (both stores, same fixture); `SqliteConcurrencyLoadIT`; large-repo timing report.

### G31 Performance - S5.31 (dylext + sestacon)
Use cases (each with a measured before/after; target in brackets):
- UC-G31.1 A queued hot name no longer blocks snapshot publication (publish independent of the reopen queue; [<= 5 s]).
- UC-G31.2 `ANALYZE` runs at most once per N publishes or when the snapshot is the first of its repo ([planner estimate
  stays within 10x of actual]).
- UC-G31.3 A commit burst coalesces to one capture of the latest commit ([no FAILED stale snapshots]).
- UC-G31.4 `impact_of(class)` uses one bulk query for members ([>= 150 rps at c=50]).
- UC-G31.5 Sestacon ingest batches embeddings and inserts ([3.2 MB doc <= 10 s]).
- UC-G31.6 O18 (20k files) keeps >= 167 files/s in an isolated run.
- UC-G31.7 The one-off 112 s first analyze after 55 changed files is reproduced or closed with evidence.
Behavioral tests: e2e `O18`, `e2e/latency.py`, load scripts per UC; `SnapshotPublishFromSpecIT.hotNameDoesNotBlockPublish`,
`CaptureCoalescingIT.burstCapturesOnlyTheLatest`.
Steps: R0 = measure each baseline; fix in order of user-visible latency (G31.1, G31.5, G31.4, G31.3, G31.2, G31.6, G31.7).

Added by the completeness check:
- UC-G31.8 Given a pending hot name, then only symbols actually affected by the reopen read `index_partial`; unrelated
  same-named symbols in other types answer `complete`.
- UC-G31.9 Given `analyze_impact` after S2.13 (p95 ~166 ms vs 118 ms before; F-046 note: above the 186 ms T1 number on
  large targets), then supertype lookups are batched and p95 returns to <= 130 ms on dylext.
Tests: `HotNameReopenFromSpecIT.unrelatedSameNamedSymbolsStayComplete`; `e2e/latency.py` before/after.

Added from handoff section 4:
- UC-G31.10 Given `EnvelopeFitter.fit`, then fitting uses a binary search or incremental token sums instead of O(n)
  serializations; output identical (golden JSON) and fit time on 300 rows <= 5 ms.
Test: `EnvelopeFitterTest.binarySearchFitEqualsLinearFit`, micro-benchmark.

Added from the iteration log:
- UC-G31.11 Given `working_changes` on a 20k-file repo, then the worktree fingerprint cost is measured and kept <= 0.5 s
  (cached by mtime if needed).
- UC-G31.12 Given class roll-ups, then an owner-class column on edges serves them in one indexed query, and evidence
  beyond the shown rows is COUNT-only with cursor paging instead of persisting ~300 rows per call (pairs with G36.3).
Tests: O18-sized `working_changes` timing; `ImpactServiceIT.classRollUpIsOneQuery` (statement count);
`EvidencePagingFromSpecIT` (shared with G36).

### G32 Security (user: lowest priority) - S5.32 (gateway + dylext + sestacon)
Use cases:
- UC-G32.1 Given `gateway.auth.mode=api-key`, then Dylext and Sestacon bind to loopback/private network only, or require
  a shared internal token, and a direct call without it gets 401.
- UC-G32.2 Given loopback mode, then a startup WARN states that `X-Roles` is self-asserted.
- UC-G32.3 Given API keys, then keys support expiry, revocation without restart (reloadable file), per-key rate limits and
  an audit line (principal, tool, status) on both MCP and `/api/**` proxy paths.
- UC-G32.4 Given an OIDC/JWT config, then the `Authenticator` validates tokens (issuer, audience, expiry) and maps claims
  to roles; TLS is terminated by a documented proxy config.
- UC-G32.5 Given the event relay, then it authenticates with its own key instead of a raw `X-Roles: indexer`.
- UC-G32.6 Given `/working` on an unreadable id, then the answer equals the unknown-id answer (no existence signal).
- UC-G32.7 Given a configured analyzer, then it runs with a restricted environment (allow-listed env vars, working dir =
  checkout, timeout) and the config is admin-only.
- UC-G32.8 Given code-corpus data after G11, then semantic search respects repo access (no public code chunks remain).
Behavioral tests: gateway `InternalTokenFromSpecIT`, `ApiKeyLifecycleTest`, `AuditLogTest`, `OidcAuthenticatorTest`
(stub JWKS); Sestacon `WorkingExistenceOracleTest`; Dylext `AnalyzerSandboxTest`; relay `IndexEventRelayAuthTest`.
Steps: R0 per item; implement in UC order.

Note: after G11 phase f the public code chunks are gone (UC-G32.8 then checks Dylext-side access only).

Added from handoff section 5 (security-relevant code to read closely):
- UC-G32.9 Given `RequestResolver`, then realpath containment holds against symlink swaps between check and use (TOCTOU):
  the resolved real path is the one used for every later read.
- UC-G32.10 Given gateway `ToolFailure` mapping, then no internal exception text, path or stack leaks to the client.
- UC-G32.11 Given SEC01 (hook scenario), then a test proves no hook/command executes (sentinel file never created).
Tests: `RequestResolverToctouTest`, `ToolFailureMappingTest.noInternalDetailLeaks`, e2e `SEC01` strengthened.

### G33 Process items - S5.33 (agent harness + repos; needs decision)
Use cases:
- UC-G33.1 Given any built-in read/grep during a tester session, then a FALLBACK/VERIFY line is appended to
  `agents/tester/TOOL-LOG.md` (harness helper `agents/tester/fallback` does it in one call).
- UC-G33.2 Given the 3 repos (dylext, gateway, sestacon) with local commits, then a written merge/PR strategy exists
  (branches, order, squash or not) before anything is pushed.
Behavioral tests: harness check `agents/tester/check-toollog.sh` (session log has a line per fallback); strategy doc reviewed by the user.
Steps: add the helper + check; user decision on merge/PR strategy (blocked on the user).
Decision (user, Iteration 63, "we do not care about remote"): UC-G33.2 withdrawn - work stays on local `main`, no
push, PR or merge strategy is planned. UC-G33.1 (fallback helper + `check-toollog.sh`) stays.

### G34 Agent tooling gaps (TOOL-LOG FALLBACKs) - S5.34 (dylext)
Evidence: 13 FALLBACK lines in `agents/tester/TOOL-LOG.md`; recurring missing capabilities: non-code files (pom.xml,
application.yml, SQL migrations, Markdown rules) are not indexed; no filename lookup; no verbatim full-file read for
editing; no search inside bodies (statements, call sites, DELETE statements); the gateway repo was not indexed (now
listed by `list_repos`; re-check).
Use cases:
- UC-G34.1 Given XML/YAML/SQL/Markdown files, then they are indexed as text documents with sections (top-level keys,
  SQL statements, headings) and searchable by `search_text`.
- UC-G34.2 Given a filename or glob, then `find_files {repo, pattern}` returns repo-relative paths (fast, capped).
- UC-G34.3 Given a file about to be edited, then `read_file {repo, path, from, to}` returns verbatim lines with the
  indexed revision, and the ledger records it.
- UC-G34.4 Given a literal or regex, then `search_text {repo, query, pathPrefix}` returns matching lines inside bodies
  (bounded, from the indexed revision) - replaces the grep fallback.
- UC-G34.5 Given all repos under `/local/IdeaProjects` used by this work (dylext, gateway, sestacon), then each is indexed
  and `list_repos` shows it.
Behavioral tests: `TextFilesIndexFromSpecIT.yamlXmlSqlMarkdownAreSearchable`, `FindFilesFromSpecIT`,
`ReadFileFromSpecIT.verbatimLinesWithRevision`, `SearchTextFromSpecIT.literalAndRegexInsideBodies`, e2e `AT01-AT05`.
Steps: R0 (re-run the 13 FALLBACK needs through `dx`); text-document extractor; three tools; ledger rows; update
`docs/AI-USAGE.md` and the tester prompt routing table.

### G35 Snapshot design limits and untested snapshot scenarios - S5.35 (dylext)
Evidence (5b/5c): membership is a full per-snapshot copy (O(symbols)); edge capture ~3.9 s per commit (10.4 s first) on
the 475k-edge repo; capture reads global tables (correctness relies on the moved-on guard); only the call graph is read
from snapshots (digests/search/outline stay global); the file manifest has no rows for binary/generated/unsupported files;
four snapshot scenarios were never added to the catalog.
Use cases:
- UC-G35.1 Given a commit that changes k files, then membership and edge capture cost O(k) (delta from the parent
  snapshot), measured on the 475k-edge repo ([<= 1 s per small commit]).
- UC-G35.2 Given a capture racing a new sync, then the snapshot is either consistent with its (cursor, fingerprint) or
  FAILED - proven by a concurrency test, not only the guard.
- UC-G35.3 Given `snapshots.read=on`, then digests/search/outline can be served from the snapshot of the requested
  revision (`revision` arg), not only the call graph.
- UC-G35.4 Given binary/generated/unsupported files, then the manifest lists them with a `kind` so `change_set` and
  review can report them.
- UC-G35.5 (catalog) restart while a capture is queued -> no BUILDING snapshot left behind; DB outage during capture ->
  FAILED and retried; prune while a reader uses a snapshot -> the reader's answer completes; two Dylext instances with
  async capture on one DB -> one READY snapshot per identity.
Behavioral tests: `SnapshotDeltaCaptureFromSpecIT.costIsProportionalToChangedFiles` + timing report;
`SnapshotCaptureRaceIT.captureIsConsistentOrFailed`; `SnapshotReadsFromSpecIT.digestAndSearchAtARevision`;
`FileManifestFromSpecIT.unsupportedFilesAreListed`; e2e `SN01-SN04` (UC-G35.5).
Steps: R0; delta membership/edge capture; race test; snapshot-backed digest/search; manifest kinds; catalog rows SN01-SN04.

Added from the iteration log:
- UC-G35.6 Given `latestReady`, then recency is decided by commit order (or capture time of the identity), not reordered
  by a `begin` on an old identity.
- UC-G35.7 Given snapshots created before V13 (no symbol membership), then they are backfilled or retired, and a read
  never uses a snapshot without membership.
Tests: `SnapshotRecencyFromSpecIT.beginOnOldIdentityDoesNotBecomeLatest`; `LegacySnapshotFromSpecIT.noMembershipIsNeverRead`.

### G36 Impact model depth: transitive impact, cross-category ranking, persist caps - S5.36 (dylext)
Evidence (handoff section 4 decisions 2-5, section 5 coverage gaps): structural distance is constant 1 (no transitive
traversal); budget trimming drops from the end of callers-then-tests-then-callees (tests trimmed first, no ranking across
categories); evidence beyond 50-100 per category is persisted only as counts; a symbol that is both caller and test is
shown once as `test_ref`, so analyze's caller count differs from `impact_of`.
Use cases:
- UC-G36.1 Given `depth: 2..3`, then callers of callers are returned with their distance, ranked by distance after
  certainty, with cycle protection and a per-depth cap.
- UC-G36.2 Given a tight budget, then trimming is by global rank across categories (a confirmed test of the target is
  not dropped before a distant potential caller).
- UC-G36.3 Given more than the persist cap, then the remaining items are fetchable via `get_evidence` pages (not only a
  count).
- UC-G36.4 Given a symbol that is both caller and test, then it is one `test_ref` row AND counted in `callerCount`, so the
  totals match `impact_of`.
Behavioral tests: `TransitiveImpactFromSpecIT.depthTwoReturnsCallersOfCallersWithDistance`, `…cyclesTerminate`;
`EnvelopeFitterTest.trimmingFollowsGlobalRank`; `EvidencePagingFromSpecIT.beyondTheCapIsPageable`;
`AnalyzeImpactFromSpecTest.callerCountIncludesTestCallers`; golden + bench re-run (sufficiency must not drop).
Steps: R0; distance-aware traversal on the snapshot graph; global-rank fitter; paged persistence; count fix.

### G37 Concurrency and multi-instance state - S5.37 (dylext)
Evidence (handoff section 5): `parallelStream()` runs on the common ForkJoin pool inside request threads; no load test of
the workflow tools; `IndexActivity` (and the cold-start/pending state) is in-memory per process, so a second instance
does not see another's indexing.
Use cases:
- UC-G37.1 Given 50 concurrent workflow calls, then evidence building uses a bounded dedicated executor (not the common
  pool), p95 stays within 2x of single-caller p95, and no request starves the index/sync threads.
- UC-G37.2 Given two instances on one store, then index activity / partial-ready state is visible to both (store-backed),
  so the second instance answers `index_partial` instead of `complete` during the other's index.
Behavioral tests: `WorkflowLoadFromSpecIT.fiftyConcurrentCallsStayWithinBound` (+ `e2e/latency.py --concurrency 50`);
`IndexActivitySharedFromSpecIT.secondInstanceSeesIndexing`.
Steps: R0 (load test now); dedicated executor; store-backed activity table (Postgres + SQLite migration).
Result (S5.37): done. UC-G37.1 "p95 within 2x" [CORRECTED]: 50 callers on 6 cores queue (Little's law); measured
c=50 p95 analyze 2.8 s, 0 errors, sync under load 7.7 s vs 2.3 s idle. R0 also found F-074 and F-075.

### Final live MCP pass (after all steps)
Repeat the 35-call pass through the gateway on a fresh fixture; each use case marked "MCP-checkable" (G1.1, G2.1, G3.1,
G4.1-G4.3, G5.1, G6.1, G7.1, G8.1, G9.1, G11.3, G11.4, G11.7, G12.1, G16.1) is called once with `dx` and its expected outcome recorded in the handoff.
Result: `e2e/live_pass.py --with-outage`, 16/16 PASS (G12.1 obsolete: vector mode removed in S5.12); found F-078.

### Deferred
Nothing. Every known item is planned as G1-G37 (recall embedder quality is part of G11 phase e).

## Measurements (unverified assumptions and how they are settled)

Run M1, M2, M5 now (step 0, before any code; local, no code changes); M3 is a gate inside G11 phase a; M4 is the
fallback written into the spec only if M3 fails. Record every number in this file and in the handoff section 2.

| ID | Assumption | How | When | Pass / use |
|---|---|---|---|---|
| M1 | first-index embedding time (G11 b) | `index_code_recall` on `rw-sec-certm` (~20k symbols) through the gateway, timed to `done` (existing S4.11 pipeline: batched short texts, embed + insert) | step 0 | end-to-end upper bound; input to M3 target |
| M2 | query embedding cost (UC-G11.15 +50 ms) and G16 +150 ms | 30 warm `/api/retrieve` calls (each embeds one query) vs lexical-only timing; gateway `resolve_context` p95 | step 0 | per-text latency; confirms or revises the 50/150 ms limits |
| M3 | embed throughput is acceptable | batch 1/32/128 via `/api/embed` on `rw-sec-certm` corpus texts | G11 phase a gate | >= 500 symbols/s (100k first index <= 10 min) |
| M4 | fallback if M3 fails | pick one: embed types + public methods only; lazy per-file embedding on first semantic query; dedicated embedder sidecar behind the same endpoint | only if M3 fails | adopted in spec S5.11b before phase b |
| M5 | old vector-store quality baseline (G12) | `scripts/eval-live.py` golden set (21 pos / 11 neg) with `RETRIEVAL_MODE=vector`, then hybrid; save JSONL rows (needs a Sestacon restart + spec re-ingest; mind the 60 rpm ingest limit) | step 0 (must precede G12 step 4, which deletes the old store) | baseline for UC-G12.3 paired no-worse test |

### Measurement results (step 0, measured on this machine, local tester stack)
- M1: existing S4.11 pipeline on `rw-sec-certm`: 14,067 symbols embedded in 411 s = **34 symbols/s** end to end
  (gateway pages `code_corpus`, Sestacon chunk ingest = embed + insert, transformers MiniLM on CPU). Extrapolated
  100k symbols ~ 49 min. 15x below the M3 target (500/s); the M3 gate is a real risk, M4 fallbacks likely needed
  unless raw `/api/embed` batching (no insert, no ACL/version bookkeeping) is much faster - M3 decides.
- M2: through the gateway, 25 warm calls each: `/api/retrieve` with distinct queries (embeds one query + hybrid search)
  p50 38 / p95 47 ms; lexical `search_symbols` p50 37 / p95 48 ms; `resolve_context` p50 39 / p95 57 ms. Client+HTTP
  overhead dominates (~35 ms); query embedding is inside the noise (< ~10 ms). Limits kept: +50 ms semantic search
  (UC-G11.15) and +150 ms knowledge attach (UC-G16.6) are both feasible.
- M5: golden set (14 docs, 21 pos / 11 neg) `scripts/eval-live.py`: vector store ALL P 0.75 R 0.90 MRR 0.88 hit 0.90
  abstention 1.00, p95 75 ms; hybrid identical (paired MRR delta +0.000, CI95 [0,0], 0/0/21; abstention +0.000).
  Baseline rows stored in sestacon `src/test/resources/eval/baselines/vector-store-m5.jsonl` (used by UC-G12.3).
  Both miss the same 2 paraphrase cases.

- M3 (Iteration 62, G11 phase a): `/api/embed` raw throughput on 1024 rw-sec-certm corpus texts: batch 1 = 23/s,
  32 = 60/s, 128 = 83/s. **Gate (>= 500/s) FAILED.** Phase b is blocked until an M4 fallback is chosen (user decision). [UPDATED Iteration 63: M4 chosen = background
  embedding, types and public methods first; live 24/s idle with a 3 s yield to tool calls.]

## Part C. Execution order

Decisions recorded (user, post-T4 review): G10 dropped; G11 = semantic code search in Dylext with Sestacon as a stateless
embedder; G12 = option D (vector mode as a hybrid-store setting); G16 = gateway attaches linked knowledge on demand.

| Step | Gap | Repo | Effort | Spec | Regression case |
|---|---|---|---|---|---|
| 0 | Measurements M1, M2, M5 (DONE, results above) + bookkeeping B1-B6 + G33 helper | gateway + sestacon | S | - | numbers recorded here |
| 1 | G1 stale verify/corpus | dylext | S | S5.1 | GF01 |
| 2 | G2 link matching | sestacon | S | S5.2 | SA30 |
| 3 | G3 untested_change + TestPaths | dylext | S | S5.3 | GF02 |
| 4 | G4 shared impact projection | dylext | S | S5.4 | GF03 |
| 5 | G5 prepare ledger row | dylext | S | S5.5 | LedgerCoverageIT |
| 6 | G6 full tool schemas | dylext | S | S5.6 | ToolSchemaCoverageFromSpecTest |
| 7 | G7 truncate first section | sestacon | S | S5.7 | SA31 |
| 8 | G12 vector mode as hybrid setting (draft leak) | sestacon | M- | S5.12 | VectorSettingFromSpecIT, SA26 vector |
| 9 | G8 rules in prepare | dylext | S-M | S5.8 | PrepareRulesFromSpecIT |
| 10 | G9 review name fallback | dylext | M | S5.9 | GF04 |
| 11 | G16 linked knowledge attached by the gateway | gateway | S-M | S5.16 | XS05 |
| 12 | G14 limitation detail | dylext | S | S5.14 | unit |
| 13 | G15 review via_interface | dylext | S | S5.15 | unit/IT |
| 14 | G11 a-f semantic code search in Dylext | sestacon + dylext + gateway | M-L | S5.11a-f | GF05, golden --semantic, bench |
| 15 | G13 per-source cursor | sestacon + gateway | M | S5.13 | IT |
| 16 | G17 answer-correctness scenarios | dylext + sestacon | M | S5.17 | DX03, DX09, DX20, DX08, XS02, XS04 |
| 17 | G26 overload/external precision | dylext | L | S5.26 | golden + edge stats |
| 18 | G21 ChangeSet accuracy | dylext | M | S5.21 | ChangeSet ITs |
| 19 | G25 knowledge sections/lifecycle/drift | sestacon | M | S5.25 | IndexEventsFromSpecIT |
| 20 | G27 cold-index callers | dylext | M | S5.27 | PartialReadyFromSpecIT |
| 21 | G28 sidecar type references | parsers + dylext | L | S5.28 | conformance + golden |
| 22 | G22 review rules completeness | dylext | M | S5.22 | ReviewRuleResolverTest |
| 23 | G19 verification debt | all | M | S5.19 | mutate, F050LIVE, RD01 |
| 24 | G29 identity/API details | dylext + sestacon | S-M | S5.29 | unit |
| 25 | G30 store/ops correctness | dylext | M-L | S5.30 | ITs |
| 26 | G31 performance | dylext + sestacon | M | S5.31 | O18, latency, load |
| 27 | G23 SARIF limits | dylext | M | S5.23 | Diagnostics ITs |
| 28 | G18 robustness scenarios | dylext + sestacon | M | S5.18 | DX01..DX22, SX10 |
| 29 | G20 real-agent benchmark | e2e | M-L | S5.20 | decision first |
| 30 | ~~G24 remote PR metadata~~ DROPPED | gateway | M | S5.24 | decision first |
| 31 | G34 agent tooling gaps | dylext | M | S5.34 | AT01-AT05 |
| 32 | G35 snapshot limits + scenarios | dylext | M-L | S5.35 | SN01-SN04 |
| 33 | G36 transitive impact + global ranking | dylext | M-L | S5.36 | golden + bench |
| 34 | G37 concurrency + shared activity | dylext | M | S5.37 | load IT |
| 35 | G32 security tier | all | M-L | S5.32 | auth ITs |
| - | G33 process | harness | S | S5.33 | in step 0 (helper) + user decision before any push |
| - | G10 prune code chunks | - | - | - | dropped (superseded by G11) |

Full verification after steps 7, 11, 14, 15, 21, 26, 32, 34 and 35: Dylext verify (Postgres + SQLite IT), Sestacon verify, gateway verify,
e2e strict, probe, golden, bench, latency. At the end, repeat the live MCP pass and record the deltas in the handoff.

## Part D. Bookkeeping

Bookkeeping tasks (step 0, with the measurements; docs only):
- B1 `agents/tester/FINDINGS.md`: record F-054 (G1) and F-055 (G6) now, OPEN; link every other G-id to its finding when fixed.
- B2 `agents/tester/CATALOG.md`: add the new regression cases before running them (GF01-GF05, SA30, SA31, XS05).
- B3 `REVIEW-HANDOFF.md`: pointer to this file in sections 0 and 5b; mark the 5b items this plan covers as
  `[PLANNED in GAP-FIX-PLAN Gn]`; record the G10/G11/G12/G16 decisions in section 4 and the log.
- B4 `IMPLEMENTATION-PLAN.md`: correct the stale status rows (S0.4, S1.11, S1.15 still show old "not met" results;
  S1.6 points to G8) and add a T5 row = this plan.
- B5 `docs/AI-USAGE.md`: routing updates with G6 (schemas), G11 (`search_symbols mode=semantic|hybrid`, recall tools gone)
  and G16 (`linkedKnowledge` in prepare/explain, opt-out).
- B6 commit this plan locally once reviewed (it is uncommitted).

All items previously listed here as "not covered" are now planned as G17-G37 (Part A register, Part B sections,
Part C steps 16-35). Completeness checked line by line against REVIEW-HANDOFF sections 4, 5, 5b, 5c, 6, 7, 8 and the
section 9 iteration log (keyword scan of 418 lines: open/not done/not measured/deferred/remaining) (5b/5c: 72
open/watch/accepted lines), CATALOG `todo` rows (17, all in G17/G18),
FINDINGS open notes (F-033, F-034, F-046) and TOOL-LOG (13 FALLBACK lines). Step 0 also adds the G33 TOOL-LOG helper.
