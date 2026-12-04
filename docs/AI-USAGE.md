# AI usage guide — the local context toolset

You (the AI) talk to **one ingress: the gateway** (`:18070`). Behind it are two independent providers:

- **Dylext** — exact, *dynamic* code structure + live git state. Reached as **MCP tools** via the
  gateway's `/mcp` (through the `dx` client, which targets the gateway by default).
- **Sestacon** — *static* documentation/RAG over prose (docs, skills, conventions). Reached as
  MCP knowledge tools on the gateway (`search_knowledge`, `resolve_context`, `get_document`); REST `/api/*` only for
  ingest and non-MCP clients.

The gateway routes each request to the owning provider; **the providers never call each other**. Route
each question to the cheapest backend that can answer; read bytes only with `expand`.

## Workflow tools — use these FIRST for code questions (§26)

One call returns ranked, budgeted, revision-stamped evidence; drill down only if you need more.

| You need… | Call | Instead of |
|---|---|---|
| what breaks if I change X (callers + covering tests) | `analyze_impact {repo, symbol}` (or `symbolId`) | multi-round `grep` + reading callers |
| pre-edit context for a task (targets + their callers/tests) | `prepare_implementation_context {repo, query}` | 5+ grep/read round-trips |
| what is X, who uses it, what it calls | `explain_symbol {repo, symbol}` | reading whole files |
| more detail on omitted/compact rows | `get_evidence {analysisId, evidenceIds[]}` (batch ids, one call) | re-running the analysis |
| project conventions / ADRs / "why" (prose) | `get_project_context {project}`, `search_knowledge {query}`, `get_document {documentId}` | grep over docs |
| a file by name (pom.xml, *.yml, a migration) | `find_files {repo, pattern}` | `find` / glob |
| review my uncommitted edit / a commit / a PR | `review_change {repo}` / `review_pull_request {repo, baseRef}` | reading the diff by hand |
| exact lines of a file you are about to edit | `read_file {repo, path, from, to}` | `cat` / reading the whole file |
| a statement, call site, YAML key or SQL inside bodies | `search_text {repo, query, regex?, pathPrefix?}` | `grep -rn` |

Rules of thumb:
- Target by name in ONE call (`repo` + `symbol`); pass `workspacePath` instead of `repo` if you only know the folder.
- Responses are compact by default (`{id,cat,sym,at,sig}`); ask `verbosity:"full"` only when you need provenance.
- Set `tokenBudget` when context is tight: lowest-ranked rows move to `omitted` (drillable), never silently dropped.
- `analyze_impact {depth: 2|3}` adds callers of callers (rows carry `d`, all `potential_impact`); `callerCount` is the
  full `impact_of` caller count. Rows are ranked across categories (confirmed first), so a budget never drops a confirmed
  test before a potential caller. `omitted[].more: "e121..e300"` is a range: pass it as one `evidenceIds` entry
  (at most 100 ids per range). `endpoints` lists the routes the target (or a type's members) exposes; a test named
  after the target (`FooTest`, `test_foo`, `TestFoo`, `describe('Foo')`) that does not call it is a potential
  `test_ref` row. `review_change` also reports `dylext.override_contract` and `dylext.endpoint_changed`.
- Read the envelope honestly: `status:"partial"`, `limitations[]` (`index_partial`, `sestacon_unavailable`,
  `revision_superseded`, `unresolved_dynamic_edges`), `omitted[]` and `potential_impact` mean "widen the search".
- Escalation to native tools is expected, not a failure, on `INDEX_NOT_READY` (retry shortly), `INVALID_SCOPE`
  (fix the id/path), or an empty result with limitations. Route back to the workflow tools once the index is ready.
- Native `grep`/`read` stay right for: a literal in one known file, logs/config/lockfiles, binary or generated
  files, files outside the repo, and every edit/build/git action. The engine tools (`search_symbols`, `impact_of`,
  `get_digest`, `expand`, `outline`) remain for exact lookups and reading one symbol's body.

Self-audit (every so often, cheap): `dx analysis_metrics` — `sufficiencyRate` (share of analyses that needed no
`get_evidence` follow-up; target >= 0.8) and `medianOverhead`. Many follow-ups on the same tool means widen `limit`
or `tokenBudget` on the first call instead of drilling repeatedly.

## Decide by question type (cheapest first)

| The question is… | Call (via gateway :18070) | Backend |
|---|---|---|
| concept / "what / why / which / convention / explain" | `search_knowledge {query}` (MCP, via the gateway); docs linked to the code you touch: `resolve_context {repo, targetSymbols}` | Sestacon |
| known identifier / "jump to NAME", list a file's symbols | `dx search_symbols` / `dx outline` | Dylext |
| code by intent, no name yet ("where do we persist orders") | `dx search_symbols {repo, query, mode: "hybrid"}` (`semantic` = meaning only) | Dylext |
| read one symbol's body | `dx get_digest` then `dx expand(symbolId)` | Dylext |
| blast radius / "what calls this, which tests cover it" | `dx impact_of(symbolId)` | Dylext |
| live edits / "what am I changing right now" | `dx working_changes()` | Dylext |
| history / "what changed recently" | `dx recent_changes()` | Dylext |
| is the code this answer cites real? | `dx verify_claims(answer, repo)` | Dylext |
| how many tokens am I saving | `dx ledger()` / `dx savings()` | Dylext |

Defaults: workflow tools read the call graph from the latest complete snapshot (`snapshotId` in the envelope) and sync also indexes uncommitted/untracked files; opt out with `SNAPSHOTS_READ=off` / `WORKTREE_OVERLAY=false`.

Symbol ids: any `symbolId` argument accepts the legacy `repo:path:symbolPath` or the canonical `repo://<repo>/<path>#<symbolPath>`. Outputs use canonical URIs by default (contract version 2); pass `contractVersion: 1` (or run with `dylext.contract.version=1`) for legacy ids. URIs from an output are accepted wherever an id goes in, also in `ids[]` and `signals[].symbolId`. In a URI, `%`, space, `#` and `?` of the path are percent-encoded (`%25 %20 %23 %3F`), and `%`/space in the symbol path; decode before showing a path. Every tool result carries `contractVersion` (1 or 2; a payload shape change bumps it). Add `includeTrace: true` to get the request's `traceId` in the result (quote it in bug reports).

## Ground answers before trusting them (anti-hallucination)

When an answer (from a doc, an LLM, or Sestacon) names code symbols — `Type#method`, `someMethod()` —
run it through `verify_claims(answer, repo)` before relying on it. Each cited symbol comes back
**VERIFIED** (exists, with its real signature + file + line) or **UNVERIFIED** (not in the index —
likely hallucinated or stale). The answer is annotated, never rewritten. Use it especially for anything
that becomes a handover doc, ADR, or runbook.

## Progressive disclosure (always)

`search_symbols` / `outline` → `get_digest` → `expand`. A digest is signatures only; it answers most
structural questions without a body. Call `expand` on ONE symbol, only once you know you need its
body. `expand` returns exactly that symbol's span — never a whole file.

## Routing heuristics

- Have an exact identifier? Go straight to `search_symbols` — don't spend a doc query.
- Natural-language intent, no symbol name yet? For CODE, `search_symbols mode=hybrid` ranks symbols by meaning
  (check `limitations`: `semantic_partial` = embedding still running, `semantic_unavailable` = lexical only). For
  docs/concepts ask `search_knowledge`; let the hit name a symbol; THEN `search_symbols` → `expand`.
- Actively editing? `working_changes()` before reading committed code — it shows your uncommitted diff.

## Token discipline

- Prefer `get_digest` over `expand`. Prefer `expand` over reading a file yourself.
- Don't re-`expand` a symbol you've already seen this session.
- Watch the `tokens` footer on code-tool responses — it is your running savings ledger.

## Degrade gracefully

If `dx` exits 2 the gateway is down — start it with `bash agents/tester/gateway.sh up`. If Sestacon doc
retrieval fails or returns empty, fall back to Dylext's local `search_symbols` (you can still locate
exact identifiers offline).

## Worked example — "fix a bug in rate limiting"

1. `search_knowledge {"query":"how does rate limiting work"}` → a doc names `RateLimitInterceptor`.
2. `dx search_symbols {repo, "RateLimitInterceptor"}` → exact symbol id.
3. `dx get_digest(id)` → signature + any summary (often enough to plan the fix).
4. `dx expand(id)` → the one method body you'll edit.
5. `dx impact_of(id)` → callers + covering tests, so you know what you might break.
6. `dx working_changes(repo)` → confirm your edit, uncommitted, before moving on.

Steps 1–3 cost a few hundred tokens; the alternative (grep + read whole files) costs thousands.
