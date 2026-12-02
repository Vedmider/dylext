# Dylext + Sestacon — Step-by-Step Transformation Plan (Current → Target)

**Companion to:** `docs/Dylext_Sestacon_Architecture_Reference.md` (target).
**Nature:** a **transformation** plan delivered in **small, spec-first chunks**. A working Dylext + Sestacon + gateway already exists; this document maps current → target and breaks the migration into the smallest safe, independently-shippable steps. **One step = one delivery**: spec written first, tests derived from the spec (not the code), then the smallest implementation — narrow blast radius, early gap/bug detection, verified before the next step.

---

## 1. Current state (verified via Dylext `search_symbols`/`outline`, Sestacon `retrieve`)

- **Identity:** `Symbol.symbolPath` = `Type#member(params)`; impact ids `repo:path:symbolPath`. No `symbol_uri`/`repo://`, no `provider_mappings`.
- **Revision/freshness:** `epoch` (git HEAD) + `IndexGeneration` + `FreshnessGate` + `ResponseCache` (epoch-keyed, non-git bust). **No immutable `Snapshot`.**
- **Analysis contract:** tools return results directly. No `AnalysisResult`/`Evidence`/`analysis_id`/`get_evidence`/unified envelope.
- **Engine (reuse):** `ContextService`/`DynamicContextService`, `ImpactService`, `FreshnessGate`, `ResponseCache`, `LedgerService`/`LedgerStore`, `DigestStore`/`PgDigestStore` (Postgres+pgvector), `ParserPort`/`SkeletonExtractor`, `DiagnosticsPort`, `KnowledgeProvider`.
- **Transport:** `McpDispatcher`/`McpHttpController`/`McpStdioRunner`; engine-level tool surface.
- **Gateway:** proxy/aggregator (`GatewayProxy`, `McpAggregator`, `RouteRegistry`), not a workflow host.

## 2. Target & transformation map

| Subsystem | Current → Target | Where |
| :--- | :--- | :--- |
| Identity | `symbolPath` → canonical `symbol_uri` + `provider_mappings` | T1 shim, T2 first-class |
| Revision | `epoch`/`IndexGeneration` → immutable `Snapshot` + `worktree_fingerprint` | T2 |
| Relationships | 3-value status → 4 orthogonal dims (§18.B) | T2 |
| Orchestration | direct calls → `AnalysisOrchestrator` | T1 |
| Tool surface | engine tools → agent workflow + knowledge tools | T1 |
| Progressive evidence | direct results → `analysis_id`+`Evidence`+envelope+`get_evidence` | T1 |
| Ranking | ad-hoc → ADR-03 + budget + §10.5 sufficiency | T1 |
| Storage | Postgres `DigestStore` → `GraphStore`/`SnapshotStore` ports; SQLite local-first | T1 ports, T3 SQLite |
| Gateway | proxy → sole workflow surface | T1 |
| Sestacon | ad-hoc query → `resolveContext` + lifecycle + outbox | T1 contract, T4 lifecycle |

**Decisions:** D1 keep Postgres behind ports for the contract work, SQLite at T3. D2 evolve, compose over the engine. D3 Dylext-only proves the thesis; Sestacon additive (M4).

**Staging insight:** current `epoch`+`FreshnessGate`+`ResponseCache` already give correct freshness, so the **target contract ships on the current index first (T1)**, using `epoch` as the revision stamp — *before* the heavy `Snapshot`/`symbol_uri` rewrite (T2). Value and the thesis-proof land first.

---

## 3. How every step is delivered (spec-first, chunk discipline)

Each numbered step is ONE delivery, driven by a **spec written before any code** and tests **derived from that spec, not from the implementation**. Order per step:

1. **Ground** with Dylext/Sestacon before touching anything.
2. **Write the step SPEC first** (in the repo that owns the behavior: `dylext/specs/S<id>-<name>.md` for engine/core/orchestrator steps, `dylext-gateway/specs/…` for gateway/routing steps) — the behavior contract, independent of how it will be coded:
   - *Purpose* — the single capability this step adds.
   - *Inputs* — required/optional, validation rules, and what is rejected.
   - *Outputs* — exact shape (envelope fields, types) and success values.
   - *Invariants* — what must always hold (e.g. INV-05 freshness, ≤20% envelope overhead, `symbol_uri` present on every evidence item).
   - *Edge cases* — empty/missing/oversized/partial/concurrent inputs.
   - *Error cases* — which error code/limitation for which condition.
   - *Acceptance* — the observable conditions that mean "correct."
3. **Author spec-based tests** from that document, BEFORE implementing, as black-box behavior tests. **Hard rule: tests encode the SPEC, never the implementation.** Do not read the code-to-be and mirror it; assert the intended inputs→outputs, invariants, edge and error cases. Watch them fail (red).
   - *Why:* tests written from the implementation just re-state the code (and its bugs) and pass trivially. Tests written from the spec fail wherever the implementation diverges from intent — so gaps and bugs are found **early**, at the step that introduces them, not months later.
4. **Smallest implementation** that satisfies the spec — one component/behavior; additive before destructive; keep old paths until the step that removes them.
5. **Rebuild + restart** — `mvn -B -q -DskipTests package` → `dylext.sh restart`.
6. **Run & use** — exercise the real tool via `dx <tool>`/gateway REST; confirm against ground truth.
7. **Verify & reconcile** — spec-based tests green + module build + relevant e2e/probe. If a spec-based test fails, the implementation (or the spec) is wrong — fix the one that is, and record if the spec itself had a gap (that discovery is the point).
8. **Commit one chunk** — spec + spec-tests + implementation together, locally. Do not start the next step until this one is green.

A step is "done" only when its spec's *Acceptance* holds, its spec-based tests pass, and the build/e2e is green. If a step grows beyond a small diff, split it — and split its spec too.

> **Coverage-first principle:** no step's implementation begins before its spec and spec-derived failing tests exist. Test coverage is written ahead of the change, from intended behavior, so coverage measures the spec — not the accident of what got coded.

---

## 4. Step-by-step

> Every **code-behavior** step below starts with its spec (in the owning repo's `specs/`) and spec-derived failing tests before any implementation (§3). **Measurement/benchmark steps (Phase T0) are the exception** — they have no behavior spec; their acceptance is the §10 benchmark methodology and the stated gate. The step list names the capability; the spec names the behavior; the spec-tests guard it.

### Phase T0 — Prove the thesis (gate; no app code changes)
- **S0.0** Spec & test scaffolding: create `specs/` in **both** repos (`dylext/specs`, `dylext-gateway/specs`) + the spec template (§3 fields), and the spec-test conventions (where spec-based unit/IT/e2e tests live, naming `…FromSpec…`). *Done:* template + one worked example spec+test compile and run.
- **S0.1** Benchmark harness: **extend the existing eval infra** (`e2e/dev_activity.py` + `e2e/run.sh`, Sestacon's probe/eval) — do not build greenfield. Add the task list (8–10 real tasks), token + `Grep/Glob/Read` capture, result schema. *Done:* harness runs an empty arm.
- **S0.2** Stock arm: run tasks with the plain agent, capture metrics. *Done:* stock numbers recorded.
- **S0.3** Dylext arm: same tasks using existing `search_symbols`+`impact_of`+`get_digest`. *Done:* dylext numbers recorded.
- **S0.4** Scoring: ≥5 runs/arm, paired CI95, sufficiency + completion. *Gate:* ≥20% tokens AND ≥30% fewer discovery calls → proceed; else fix ADR-03 ranking first.
- **S0.5** Graph-correctness golden set (prereq for trusting the workflows): a labeled fixture corpus with hand-verified symbols/callers/impact per language (§28). *Done:* `impact_of`/`search_symbols` scored for precision/recall against ground truth; baseline recorded. *Why first:* every T1 workflow spec-test composes these engine results — they must be known-correct before workflows are built on them.

### Phase T1 — Target contract over the current index (M1A)
> Ordering note (PR-04): S1.6–S1.9 ship the workflow tools in **raw, pre-ranking shape** — their acceptance is output *shape* only. The sufficiency (§10.5) and budget/overhead (§16.A) gates apply after S1.10–S1.12 land ranking and budgeting; do not gate the raw workflow steps on sufficiency.
- **S1.0** Request context + `workspace_path → repo_id` resolution at the gateway edge (current code has `RepoResolver`/`repoId` for repo *names* but no workspace resolution). Standard request context (`workspace_path`, `revision`, `token_budget`, `timeout_ms`). *Done:* a workspace path resolves to a logical `repo_id`; invalid path → `INVALID_SCOPE`.
- **S1.1** Unified envelope DTO (`analysis_id`, `repo_revision`=epoch, `status`, `limitations[]`, `omitted[]`, `tokens_used/budget`); wrap ONE existing read’s output, no behavior change. *Done:* one tool returns the envelope; schema test green.
- **S1.1b** Canonical error model (§16.C): `INVALID_SCOPE`/`INDEX_NOT_READY`/`ANALYSIS_EXPIRED`/`BUDGET_EXCEEDED`/`INTERNAL_ERROR` as one shared type all tools emit. *Done:* each code is produced by its trigger condition in a test (so S1.3/S1.11 reuse it, not reinvent).
- **S1.2** `AnalysisResult` + `Evidence` store (tables/port) + `analysis_id` generation + TTL/ring; evidence rows **self-contained** (AF-11). *Done:* persist+load round-trips in a test.
- **S1.3** `get_evidence` tool: load by `analysis_id`+`evidence_ids[]`; partial-existence + over-`max_tokens` semantics (§22.D). *Done:* `dx get_evidence` returns persisted items; partial/over-budget tests green.
- **S1.4** `symbol_uri` compat shim: derive `repo://…` from current ids; expose in envelope/evidence (additive). *Done:* every evidence item carries a stable `symbol_uri`.
- **S1.5** `AnalysisOrchestrator` skeleton coordinating ONE workflow (parallel fan-out + limitation collection). *Done:* orchestrator unit test with a mocked engine.
- **S1.6** `prepare_implementation_context` via orchestrator (resolve symbols + `impact_of` + rules-stub + Sestacon), returns envelope+evidence. *Done:* `dx prepare_implementation_context` on dylext returns real context (**shape only**; ranking/budget come in S1.10–S1.12).
- **S1.7** `analyze_impact` workflow (compose `impact_of` + certainty labels + `analysis_id`). *Done:* live call returns the impacted set (**raw order**) with `omitted`; ranking/budget in S1.10–S1.12.
- **S1.8** `explain_symbol` workflow (signature + relationships + linked docs). *Done:* live call on a known symbol.
- **S1.9** Knowledge tools via gateway routing: `get_project_context`, `search_knowledge`, `get_document` → Sestacon. *Done:* live calls return seeded knowledge.
- **S1.10** `ContextBuilder` ranking — add signals incrementally (structural distance → confidence → test-gap → token cost), ADR-03. *Done:* ranking unit tests per signal.
- **S1.11** Token budget trimming + `omitted` reporting + envelope token accounting + ≤20% overhead ceiling (§16.A). *Done:* over-ceiling emits `metadata_heavy`; budget test green.
- **S1.12** §10.5 sufficiency + overhead metrics wired to `LedgerService`. *Done:* metrics emitted per analysis.
- **S1.13** Gateway: expose workflow tools as the agent surface; engine tools remain callable (kept for internal/test use — **do not remove them**, the e2e harness `e2e/dev_activity.py` consumes `impact_of`/`search_symbols`/`get_digest` directly). *Done:* `initialize` advertises the workflow tools; engine tools still answer.
- **S1.14** Invariant verification on the new surface: INV-05 (freshness on every workflow read), INV-06 (cache bust), INV-07 (degraded honesty); plus §23 git-hook/JGit check. *Done:* cache-on regression tests green.
- **S1.15** Run §10 M1A acceptance benchmark. *Gate:* warm p95 <300 ms, ≥30% tokens/≥40% calls, sufficiency ≥80%, overhead ≤20%, 100% contract compliance.
- **S1.16** Ship the agent routing policy (§26 / ADR-10) + soft self-audit (§26.E) into `AGENTS.md` / steering so agents actually route to the new workflow tools. *Done:* policy names the workflow tools; a routing smoke check shows an agent choosing `analyze_impact` over grep for a blast-radius question.
- **S1.17** Harness migration: migrate `e2e/dev_activity.py` + the tester to the workflow tools (keeping engine-tool cases as internal regression). *Done:* e2e green on both surfaces; only after this may any engine tool be considered for deprecation (not in M1A).

### Phase T2 — Snapshot model + identity canonicalization (M1B)
- **S2.1** `Snapshot` entity + status lifecycle (building/ready/failed) + `SnapshotStore` port, shadow-written (readers unchanged). *Done:* snapshots created on index, not yet read.
- **S2.2** `worktree_fingerprint` + snapshot identity key `(repo_id, base_revision, worktree_fingerprint)`. *Done:* two dirty edits map to distinct snapshots (test).
- **S2.3** File rows snapshot-scoped (migration + backfill). *Done:* files resolve by `snapshot_id`.
- **S2.4** Symbol rows snapshot-scoped & immutable. *Done:* reader sees single-snapshot symbols.
- **S2.5** Relationship rows snapshot-scoped. *Done:* edges resolve by `snapshot_id`.
- **S2.6** Reader isolation: workflows read the latest `ready` snapshot; map `epoch → snapshot_id`. **Cut over behind a feature flag with a dual-read parity check** (snapshot-read vs. current epoch-read must agree on a sample) before flipping the default; keep epoch-read as rollback until parity holds. *Done:* freshness tests pass against snapshots; parity check green; flag flipped.
- **S2.7** Promote `symbol_uri` + `provider_mappings` to first-class (retire the shim). *Done:* canonical ids everywhere; shim removed.
- **S2.8** 4-dimension relationship schema + derive 3-value projection (AF-02/AO-07). *Done:* projection test green.
- **S2.9** Dirty-overlay snapshot + incremental reuse (content-hash). *Done:* uncommitted edit reflected without full reindex.
- **S2.10** Hot-name edge-reopen bound (§20.B): lazy/background re-resolve, capped sync batch. *Done:* hot-symbol edit stays O(changed) on the hot path.
- **S2.11** Partial-ready cold start (§14.A): target-first, `index_partial`. *Done:* first cold call answers partial instead of blocking.

### Phase T3 — SQLite local-first store (M1B)
- **S3.1** Finalize `GraphStore`/`SnapshotStore` ports over the Postgres adapter. *Done:* all storage access goes through ports.
- **S3.2** SQLite WAL adapter implementing the ports. *Done:* full suite green on SQLite.
- **S3.3** Config switch + forward-only migrations + corruption quarantine/rebuild (§13.C). *Done:* corrupt DB auto-rebuilds from Git.

### Phase T4 — Review, knowledge maturity, scale (M2–M5)
- **S4.1** `ChangeSet` builder (commit / working-tree). *Done:* diff hunks mapped to symbols.
- **S4.2** `review_change` + diff-grounded finding validation (`verified_on_diff`) + rule-coverage audit. *Done:* off-diff findings rejected.
- **S4.3** Review Rule Resolver (scoped Markdown rules). *Done:* scoped rules applied.
- **S4.4** `DiagnosticsPort` Semgrep/SARIF adapter (Extended Path, async). *Done:* ingested findings merged, never block Fast Path.
- **S4.5** `review_pull_request` (merge-base..head) + base-branch trusted rule policy. *Done:* head rule edits surfaced, not applied.
- **S4.6** Sestacon `resolveContext` contract + `staleness_status` fields. *Done:* contract test green.
- **S4.7** Sestacon lifecycle (approved/working/historical) + draft tools. *Done:* promotion flow.
- **S4.8** `repo.index.updated` outbox + idempotent consumer + staleness propagation. *Done:* rename re-binds doc links.
- **S4.9** Remote gateway + auth (M5). **S4.10** Centralized storage (M5). **S4.11** Grounded code-embedding recall provider, ADR-09 embed→resolve→verify (M5).

---

## 5. Cross-cutting (start in T1, continuous)
Validation (§28, correctness+security blocking, cost tracked) · Observability (§29, ledger KPI) · Security (§23 git-hook/JGit in T1) · Config (§27, externalize per step) · Sestacon seeding (ingest ADRs + arch doc; now seeded).

## 6. Sequencing & risk
T0 gates all. T1 ships the target surface in small steps on the current index (no snapshot rewrite). T2 is the heaviest change — deferred to where dirty-overlay needs it. Residual risk after T0: ranking sufficiency (ST-14) — §10.5 is the early-warning metric. Keep each step a small diff; if it grows, split it.

---

## 7. Execution status (T0-T1) and why anything is not done

Legend: DONE = acceptance met and verified; PARTIAL / NOT DONE carry the reason and what unblocks them.
Evidence lives in `specs/`, `e2e/` (WF + SEC cases, `bench.py`, `golden.py`) and `agents/tester/FINDINGS.md`.

| Step | Status | Notes / argument |
|---|---|---|
| S0.0 scaffolding | DONE | specs template, conventions, worked example. |
| S0.1 harness | DONE | `e2e/bench.py` extends the existing e2e infra, 10 real tasks, token + call capture, result schema. |
| S0.2 stock arm / S0.3 dylext arm | PARTIAL (emulated) | Arms are deterministic scripts (grep+read vs one `analyze_impact` call), not real LLM sessions. Measures discovery tokens and calls only; excludes LLM reasoning tokens. A real-agent run needs sessions that cannot be driven unattended here. |
| S0.4 scoring + gate | [UPDATED post-T4: current numbers in REVIEW-HANDOFF section 2 and 5b (S0.4b gate PASS, full overhead 0.199/0.18, latency Iteration 48); this row is historical] [SUPERSEDED in Iteration 32 by S0.4b] PARTIAL, **gate not met** | vs the stronger windowed stock arm: tokens +15.9% (CI -32.9..54.1), calls +76.5% (CI 68.5..83.1), sufficiency 0.80. Gate needs >=20% tokens AND >=30% calls: calls pass, tokens miss by 4 points with a CI that spans zero. Stratified: +51.0% on tasks with >=3 referencing files, -36.8% on small ones. Human decision required (see status report). |
| S0.5 golden set | DONE | Java/Python/Go/TS fixtures, labels true by construction, P=R=1.00 everywhere. Limits: small and unambiguous (no overloads / homonyms); extend before treating 1.00 as a ceiling. |
| S1.0 + S1.0b | DONE | lexical guard + real-path workspace resolution, symbol-by-name, revision check. `timeout_ms` and the global token ceiling are gateway-edge concerns (the gateway already enforces timeouts) and are not duplicated in core. |
| S1.1 envelope | DONE | New tools return it. "Wrap one existing read" was intentionally NOT done: changing an existing tool's response shape would break `e2e/dev_activity.py`; the plan's own S1.13/S1.17 keep engine tools unchanged. |
| S1.1b/S1.1c errors | DONE | all five codes have trigger tests (INDEX_NOT_READY via IndexActivity, BUDGET_EXCEEDED via the fitter). |
| S1.2 store (+S1.2b) | DONE | TTL sweep was never wired in the first cut; fixed and tested (gap found by this audit). |
| S1.3 (+S1.3b) | DONE | `revision_superseded` added after audit. |
| S1.4 symbol_uri shim | DONE | additive; retired by S2.7. |
| S1.5 orchestrator | DONE | |
| S1.6 prepare_implementation_context | [UPDATED in Iteration 62: rules section DONE in S5.8 (GAP-FIX-PLAN G8)] PARTIAL by design | rules-stub: review rules are an M1B capability, nothing to stub honestly. Sestacon enrichment is composed at the gateway (S1.9) because Dylext core must not call other services. |
| S1.7 analyze_impact | DONE | |
| S1.8 explain_symbol | DONE (code half) | linked docs come from the gateway's knowledge tools. |
| S1.9 knowledge tools | DONE | gateway tools + a new Sestacon `GET /api/documents/{id}` (branch `feat/get-document`, all-or-nothing ACL). |
| S1.10 ranking | DONE | structural distance is constant 1 until transitive traversal (T2). |
| S1.11 budget/overhead | [UPDATED post-T4: current numbers in REVIEW-HANDOFF section 2 and 5b (S0.4b gate PASS, full overhead 0.199/0.18, latency Iteration 48); this row is historical] DONE, **overhead target not met** | budget fitting, compact rows, BUDGET_EXCEEDED done. Median metadata overhead 0.78 vs the 0.20 criterion: structural for signature-level rows. Decision required. |
| S1.12 metrics | DONE | `analysis_metrics`, `savings.analysis`. |
| S1.13 gateway surface | DONE | workflow tools first, engine tools kept. |
| S1.14 invariants | DONE | INV-05 (WF04/WF14), INV-06 (WF07), INV-03 (WF08), §23 hooks (SEC01). INV-07 (parser-unreachable honesty) is covered by the pre-existing `parserUnreachable` index result, not re-tested for workflows. |
| S1.15 acceptance benchmark | [UPDATED post-T4: current numbers in REVIEW-HANDOFF section 2 and 5b (S0.4b gate PASS, full overhead 0.199/0.18, latency Iteration 48); this row is historical] PARTIAL | measured: warm p95 analyze_impact 186 ms, explain_symbol 279 ms, prepare 239 ms (<300 ms, after F-036); contract compliance covered by e2e (104 cases green); token/call gate and sufficiency >=80% need the S0.4 decision and a real-agent run; envelope overhead criterion not met (see S1.11). |
| S1.16 routing policy | DONE | `docs/AI-USAGE.md`, `AGENTS.md`, tester prompt. Smoke check is emulated (the driver is an LLM): `analyze_impact` chosen first on all 10 tasks. |
| S1.17 harness migration | DONE | WF group on the workflow tools alongside the untouched engine-tool cases; tester prompt migrated. |
| S2.1 Snapshot + SnapshotStore (shadow-written) | DONE | spec `specs/S2.1-snapshot-entity-and-store.md`; V11 `snapshots`; written on index and incremental sync; no reader uses it yet. Identity key `(repo, base_revision, worktree_fingerprint)` is in the contract; fingerprint computation is S2.2. Started on the user's go-ahead with the S0.4 gate still UNDECIDED (T2 is storage-only; it does not change the payloads the gate measures). |
| S2.2 worktree fingerprint | DONE (with a documented limitation) | spec `specs/S2.2-worktree-fingerprint.md`; full `index` records `(HEAD, fingerprint)` so two dirty edits are distinct snapshots. Fingerprint hashes files differing from HEAD (argued deviation). Incremental `sync` still records the clean identity: fixed properly by S2.9. |
| S2.3 snapshot-scoped files | DONE (manifest copy) | spec `specs/S2.3-snapshot-scoped-files.md`; new `files` table (V12) captured at READY, immutable per snapshot, backfill of indexed repos. There was no files table to re-key; skipped/binary files have no row yet. Still shadow-only. |
| S2.4 snapshot-scoped symbols | DONE (shadow, with a measured cost problem) | spec `specs/S2.4-snapshot-scoped-symbols.md`; immutable `symbol_versions` + per-snapshot membership (V13), GC on prune. Capture cost (2.2 s per 20k symbols) is now off the sync thread (async capture + moved-on guard) and incremental for moving syncs; the underlying per-snapshot row copy is still O(symbols) in the background. Global tables still the only read path. |
| S2.5 snapshot-scoped edges | DONE (shadow) | spec `specs/S2.5-snapshot-scoped-edges.md`; per-file content-addressed edge sets (V15), resolution frozen per snapshot, GC on prune. Measured on 475k edges: ~3.9 s steady-state, ~10.4 s first capture, in the background. |
| S2.6 reader cut-over | DONE (both parts; `on` behind flag, default off) | spec `specs/S2.6-snapshot-read-parity.md`; snapshot callers read path + `dylext.snapshots.read=off|shadow` dual-read parity (V16). Part 2 (`specs/S2.6b-snapshot-reads-on.md`): `GraphReader` port, workflow tools read the call graph from a complete comparable snapshot, envelope `snapshotId`, completeness bits (V18), parity over the rolled-up blast radius. Live: 8/8 targets from snapshot, payloads identical to global. |
| S2.9 dirty overlay (moved before S2.6 part 2) | DONE (behind flag, default off) | spec `specs/S2.9-dirty-overlay.md`; sync re-parses only uncommitted/reverted files, `(HEAD, fingerprint)` snapshots with incremental capture, freshness-on-read on fingerprint drift (V17). Live: dirty dylext 6/6 parity `match` (was 5/5 `lag`). Flag flip = product decision. |
| S2.7 symbol_uri first-class | DONE | spec `specs/S2.7-symbol-uri-first-class.md`; generated unique `symbols.symbol_uri` (V19), `provider_mappings` for external providers (V20), every `symbolId` input accepts a `repo://` URI, versioned output contract (`contractVersion` 2 / `dylext.contract.version`) emits stored URIs from every engine tool; v1 (default) unchanged for compatibility. |
| S2.8 relationship dimensions | DONE | spec `specs/S2.8-relationship-dimensions.md`; edge_type/resolution_status/impact_certainty/provenance on live edges and snapshot edge sets (V21), incremental classification, `RelationshipProjection`, analyze_impact certainty = worst incoming. Only `CALLS` is emitted (no extractor produces other edge types yet). |
| S2.10 hot-name reopen bound | DONE | spec `specs/S2.10-hot-name-reopen-bound.md`; hot/over-cap names deferred to a per-name queue (V23) drained in the background; affected analyses `partial`/`potential_impact`/`index_partial`; snapshots wait for the drain. |
| S2.11 partial-ready cold start | DONE | spec `specs/S2.11-partial-ready-cold-start.md`; target-first indexing queue, bounded wait, `partial` + `index_partial` answers while building, building HEAD as revision; supersedes the S1.1c blanket refusal. |
| S0.4b stratified gate + overhead (user-approved redefinition) | DONE as measurement; **gate FAILS** | spec `specs/S0.4b-stratified-gate-and-overhead.md`; 20 tasks / 3 repos. Zone (n=14, >=3 files): tokens 66.6% (CI 52.1..80.3), calls 85.6% -> PASS. Sufficiency 0.40 -> FAIL (F-038: variable-receiver calls unresolved on sec-certm). Outside zone (n=6): tokens -35.4%, calls 65.3% (reported). Overhead full median 0.924 -> FAIL (F-039); compact cost per useful row ratio 0.147 -> PASS. [UPDATED in Iteration 33 after F-038/F-040/F-039 fixes: zone 54.8% tokens / 85.6% calls PASS, sufficiency 0.60 FAIL (F-041), full overhead 0.29 FAIL, compact ratio 0.163 PASS; F-038's root cause was corrected to stale edges] |
| T2 defaults | DONE (user decision) | `snapshots.read=on` and `sync.worktree-overlay=true` are the defaults since Iteration 31; opt-out by env. |
| T3 | DONE (Iteration 46) | S3.1 ports guard, S3.2 SQLite store (IT suite + parity on both stores), S3.3 quarantine/rebuild. |
| T4 | DONE (Iteration 59) | S4.1-S4.11 done; open limits in REVIEW-HANDOFF 5b. |
| T5 | IN PROGRESS | gap fixes from the post-T4 review: `docs/transformation/GAP-FIX-PLAN.md` (G1-G37, step 0 done). |
