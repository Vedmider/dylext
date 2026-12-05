# Dylext

[![CI](https://github.com/Vedmider/dylext/actions/workflows/ci.yml/badge.svg)](https://github.com/Vedmider/dylext/actions/workflows/ci.yml)
[![Java 21](https://img.shields.io/badge/Java-21-orange.svg)](https://adoptium.net)
[![Spring Boot 3.3](https://img.shields.io/badge/Spring%20Boot-3.3-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![License: BSL 1.1](https://img.shields.io/badge/license-BSL--1.1-blue.svg)](LICENSE)

An AI code-context **MCP server**. It keeps a codebase's **static context** (compressed code
skeletons: names + signatures + call targets) and **dynamic context** (git history + uncommitted
working-tree changes) in Postgres, and serves them to an AI agent **digest-first**: cheap skeletons
on search/outline, raw source spans only on demand via `expand`. The goal is to cut the tokens an
agent spends rediscovering a codebase. A token ledger and a benchmark measure it (see "What it saves").

## What it's for / what questions it answers

Dylext is the **exact-code + live-state layer** behind the gateway. It answers precise, token-cheap questions
about code you can name, its blast radius, and what you're editing *right now* — returning skeletons, spans
and ranked evidence rows, never a whole file unless you ask for it.

Use it to answer:
- "Before I edit X, what breaks?" → `analyze_impact` (callers, tests, interface users; `depth` 1..3).
- "Explain this symbol" → `explain_symbol`; "context for this task" → `prepare_implementation_context`.
  All three persist their evidence; `get_evidence` drills in, `analysis_metrics` shows whether they pay off.
- "Jump to / outline / show only this body" → `search_symbols` (lexical | semantic | hybrid), `outline`,
  `get_digest`, `expand`.
- "Find a file / read it / grep inside bodies" → `find_files`, `read_file`, `search_text` (any file type).
- "What am I changing, and is it safe?" → `working_changes`, `change_set`, `review_change`,
  `review_pull_request` (rules: callers not updated, untested change, override contract, endpoint changed,
  repo REVIEW.md rules, optional external analyzers via SARIF).
- "Is this id real?" → `verify_symbols`, `verify_claims`.
- "How many tokens am I saving?" → `ledger`, `savings`.

Dylext serves **code context only**. Documentation is **Sestacon**; both sit behind the **gateway**
(`:18070`), the single ingress. The gateway adds knowledge tools (`search_knowledge`, `resolve_context`,
`get_document`, working drafts) and attaches `linkedKnowledge` to `prepare`/`explain`. Dylext never calls
Sestacon for answers; it only uses it as the embedder for semantic symbol search. See `docs/ARCHITECTURE.md`.

## Tools (MCP, JSON-RPC over stdio or HTTP `POST /mcp`)

Discovery: `list_repos` `repo_overview` `languages` `outline` `search_symbols` `get_digest` `expand`
`find_files` `read_file` `search_text` `code_corpus` · Workflow: `analyze_impact` `explain_symbol`
`prepare_implementation_context` `get_evidence` `analysis_metrics` · Change review: `change_set` `get_change_set`
`review_change` `review_pull_request` `get_review_rule` · Live state: `working_changes` `recent_changes`
`index_events` · Grounding: `verify_symbols` `verify_claims` · Index: `index` `sync` `ingest_signals`
`set_summary` · Session memory: `session_*` · Accounting: `ledger` `savings` `impact_of` (raw).

Responses use contract v2 by default (`repo://` URIs, compact evidence rows); `contractVersion: 1` keeps the old
shape. `tools/list` declares every argument with its JSON type. Reads are fresh: a commit, rebase or edit is
synced before the answer, bounded by `dylext.freshness.max-wait-ms` (past it: `staleness_unverified`).
`outline`, `get_digest` and `search_symbols` answer at the indexed HEAD only; another `revision` is rejected.

## Architecture

Hexagonal. Domain is transport/storage/git-agnostic.
- **in-ports:** Index, Retrieve, Impact, DynamicContext, Sync, Ledger, workflow use cases, Review, FileTools.
- **out-ports:** DigestStore, SnapshotStore, EmbeddingStore, SkeletonExtractor, VcsClient, Diagnostics, ...
- **adapters:** MCP stdio + HTTP (`adapter/in/mcp`, one `ToolHandler` bean per tool group), Postgres or SQLite
  (`adapter/out/store`), JavaParser + sidecars (`adapter/out/parser`), JGit (`adapter/out/vcs`).

Static context is keyed by content hash. Workflow tools read an immutable **snapshot** of the call graph per
(revision, worktree): edges and symbol membership are stored once per file content (`edge_sets`, `symbol_sets`),
a snapshot is a manifest of one row per tracked file with its `kind` (source, parse_failed, generated, binary,
unsupported). Several instances can share one store (opt-in owner lease; readers follow the owner).

## Languages — swappable parser Lego

Parsing is a port (`SkeletonExtractor`), so a language is a pluggable implementation, not core code.
Dylext owns every pipeline (index, store, git, verify, ledger); a parser only turns a file into
symbols. The core never names a language — routing is data-driven by `dylext.languages` (extension →
language) + `dylext.parsers.<language>=<url>`.

- **Java** — in-process (`JavaParser`), always on.
- **Python / Go** — out-of-process sidecars (`parsers/python`, `parsers/go`) behind
  `HttpSkeletonExtractor`, each parsing with its own native tool (`ast`, `go/parser`) and emitting
  one neutral symbol contract (see **[`parsers/CONTRACT.md`](parsers/CONTRACT.md)** — the single
  source of truth, with a shared conformance fixture each sidecar is tested against).

Each parser emits **full fidelity**, not just names: typed signatures (params + return types;
Python hints/defaults/decorators), structural kinds (Go struct fields, interface methods,
consts/vars; Python module vars + class attributes), module import/dependency surface, and
**qualified call targets** (`recv.method`, `pkg.Func`, `self.attr`). Qualified targets are
normalized to their simple name at edge time so cross-file call resolution works uniformly across
Java, Go and Python — making `impact_of` / blast-radius meaningful in every language.

**Adding a language = a new sidecar + one config line — zero Dylext code change.** Parsers are
optional: with none configured Dylext is Java-only; a parser that is down/unreachable degrades to a
MODULE-only skeleton for its files (the index never fails on a parser). Dylext owns symbol identity
(`repo:filePath:symbolPath`) and hashing, so sidecars stay dumb and interchangeable.

```bash
# host jar: enable parsers (sidecars running on the host)
DYLEXT_PARSERS_PYTHON=http://localhost:9091 DYLEXT_PARSERS_GO=http://localhost:9092 \
  bash scripts/dev-local.sh mcp
# compose: the python-parser + go-parser services are wired automatically
docker compose up -d
```

## Build & test

```bash
source env.sh
mvn -B verify                                  # ~520 unit + ~310 Testcontainers ITs (Postgres)
mvn -B verify -Ddylext.it.store=sqlite -Dtest=NoSuch -Dsurefire.failIfNoSpecifiedTests=false   # ITs on SQLite
bash e2e/run.sh --strict                       # ~155 developer-activity cases on real git repos
python3 e2e/live_pass.py                       # MCP use cases through the gateway on a fresh fixture
python3 e2e/latency.py [--concurrency 50]      # workflow-tool p50/p95
```

## Run locally

```bash
bash scripts/dev-local.sh up      # pgvector + app as containers, wait for health
bash scripts/dev-local.sh mcp     # stdio MCP server for an MCP client
bash scripts/dev-local.sh down    # tear down + wipe data
java -jar target/dylext-*.jar --spring.profiles.active=sqlite --dylext.sqlite.path=/path/dylext.db   # no Docker
```

Key settings: `DB_URL` (Postgres) or the `sqlite` profile; `dylext.parsers.<lang>=<url>` (sidecars);
`dylext.embedder.url` (Sestacon `/api/embed`, enables semantic search); `dylext.diagnostics.command` /
`dylext.diagnostics.analyzers.<name>` (SARIF analyzers, env allow-list `dylext.diagnostics.env-allow`);
`dylext.workflow.max-concurrent-steps` (default 8); `dylext.store.lease.enabled` (multi-instance).

Security: `/mcp` over HTTP is loopback-only unless `dylext.mcp.http.token` is set; behind an authenticating
gateway set `dylext.mcp.http.loopback-bypass=false` so every caller needs `X-Dylext-Token`. See
`../dylext-gateway/docs/SECURITY-HARDENING.md`.

## Tester agent (Dylext + Sestacon QA)

`agents/` holds a Kiro agent that tests Dylext and Sestacon by using them first (hard rule), finds gaps,
bugs and uncovered cases, logs them in `agents/tester/FINDINGS.md`, and fixes them test-first locally
(never pushes). It can improve its own prompt and catalog.

Two agents, AI-agnostic (plain prompts + `dx`, any model that can run shell), tuned for Claude:
`dylext-sestacon-pro` (daily coding through the apps) and `dylext-sestacon-tester` (QA). Both load the skill
`agents/skills/dylext-app-first` (full tool surface; complex questions go to the app, grep only when it is
genuinely quicker). No hook by default. Optional strict enforcement: `--strict` adds a pre-tool hook
(`agents/hooks/app-first-guard.py`) that blocks grep/find/cat until the command carries `# app-checked: <reason>`.

```bash
bash agents/install-agent.sh [--strict]      # Kiro agents; Claude Code: copy agents/claude/ into <repo>/.claude
bash agents/tester/dylext.sh up              # Dylext on :18090 (own Postgres)
bash agents/tester/gateway.sh up             # gateway on :18070; agents/tester/dx calls it
kiro-cli chat --agent dylext-sestacon-tester # then: "start"
```

Sestacon API probe: `python3 e2e/sestacon_probe.py` (needs Sestacon on :18080). Native MCP servers may be
disabled by Kiro enterprise policy; `dx` uses the HTTP `/mcp` endpoint instead.

## Standalone vs composed

- **Standalone:** every code tool works; semantic search falls back to lexical (`semantic_unavailable`).
- **Composed:** run Sestacon (:18080) and the gateway (:18070); point MCP clients at the gateway. Dylext uses
  Sestacon only as its embedder (`dylext.embedder.url`); prose and knowledge come through the gateway.

## What it saves (measured, 1.0.1)

On 20 real "what references X?" tasks (`e2e/bench.py --pinned`): one `analyze_impact` call replaces the grep/read
round trips (**-79% calls**), returns a complete answer in 95% of tasks (mean recall 0.97), and uses about **half
the tokens of reading whole files** - but **~40% more** than a grep agent that reads only small windows (and
often misses callers). Details and caveats: `docs/EVIDENCE.md`.

## Performance (measured, one shared 6-core host)

analyze_impact p50 ~100 ms (p95 113-174 ms), explain_symbol p50 76 ms, prepare p50 ~210 ms; `impact_of` 155
requests/s at 50 callers; first index ~190 files/s (20,000 files in 54 s); `working_changes` on 20,000 files 0.4 s.

## How the apps fit together

For the full explanation of how the **gateway** (single ingress/router), **Dylext** (dynamic code +
live git state), and **Sestacon** (static docs/RAG) compose into one AI context-retrieval system —
including the tool-routing decision table and end-to-end flow — see
[`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).


## Enterprise setup & support

Dylext is free for non-production use. If you want to run it in production — or just want it
wired into your stack without the lift — we offer commercial engagements:

- **Production/commercial license** — unlock production and competitive use before the Change Date.
- **Integration & setup** — deploy into your infrastructure (on-prem, VPC, or air-gapped) and wire
  it to your repositories, CI, IDEs, and AI agents / MCP clients.
- **Custom development** — new language parsers, connectors, and features prioritized for your roadmap.
- **Support & SLAs** — priority support, security reviews, upgrade assistance, and guaranteed response times.
- **Team enablement** — onboarding your engineers onto token-efficient, grounded AI workflows.

📩 Talk to us: **andrii.lisovets@gmail.com** — tell us your repos, scale, and the AI agents you run,
and we'll scope an integration.

## License

Source-available under the [Business Source License 1.1](LICENSE) — © 2026 Andrii Lisovets.
You may read, build from source, modify, and make **non-production** use freely. Production use
requires a commercial license until the Change Date, when each version converts to Apache-2.0.

- Licensed Work: Dylext v1.0.1
- Additional Use Grant: None
- Change Date: 2029-12-05 (v1.0.1; each release sets its own, ~3 years out)
- Change License: Apache License, Version 2.0

See [`LICENSE`](LICENSE) for the full text.
