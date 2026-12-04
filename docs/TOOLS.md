# Tool reference (gateway MCP endpoint)

Every tool an AI can call at `POST http://localhost:18070/mcp` (MCP `tools/call`), or from a shell with
`agents/tester/dx <tool> '<json args>'`. Generated from `tools/list`, which is the live source of truth: each
argument there has the same description. How to start the apps, when to use which tool and playbooks per
situation: `agents/skills/dylext-app-first/SKILL.md`. Exact behaviour of a feature: `specs/S*.md` (also
searchable with `search_knowledge`).

Common to every Dylext tool: `contractVersion` (2 default, `repo://` ids; 1 legacy ids), `includeTrace`
(traceId in the result). Workflow results carry `status`, `limitations[]` and `omitted[]` (fetch with
`get_evidence`). Errors carry `code` and `recovery`.

## Discover a repo

Start here on an unfamiliar repo: what is indexed, which languages and modules, which parsers work.

### `list_repos`

Indexed repos with root, branch, head, file and symbol counts.

### `repo_overview`

Languages, modules (maven/gradle/go/node/...) and top-level folders of an indexed repo.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `repo` | string | yes | Indexed repo name, as listed by list_repos (e.g. dylext). |

### `languages`

Languages Dylext can parse and how (in-process or sidecar); unavailable ones are not indexed.

## Workflow tools (before and while editing)

One call returns ranked, persisted evidence instead of many greps and reads. Use them for impact, pre-edit context and explanations; drill into omitted rows with get_evidence.

### `prepare_implementation_context`

Preflight for an edit: resolves target symbols for a task intent and their callers/covering tests into one persisted evidence set (returns analysisId + evidence; drill down with get_evidence). Optional topK (targets, max 20), tokenBudget (ceiling for the whole response), verbosity (compact default | full). Compact rows are {id,cat,sym,at,sig}; full provenance via get_evidence. Knowledge/rules are not included. Give repo OR workspacePath (an absolute path inside an indexed repo); optional revision (HEAD only).

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `query` | string | yes | The task in plain language (e.g. invalidate the response cache after sync). |
| `repo` | string |  | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `workspacePath` | string |  | Absolute path inside an indexed repo; used instead of repo when you only know the folder. |
| `revision` | string |  | Commit to answer at; only the indexed HEAD (HEAD or a sha prefix of it) is served. |
| `topK` | integer |  | Maximum number of top-ranked results. |
| `tokenBudget` | integer |  | Token ceiling for the whole response; lowest-ranked rows move to omitted (drillable), never silently dropped. |
| `verbosity` | string (compact / full) |  | compact (default: {id,cat,sym,at,sig} rows) or full (provenance per row). |

### `analyze_impact`

Blast radius of ONE symbol as persisted evidence: callers and covering tests, each labelled confirmed or potential_impact. Optional limit (items per category in the first response, default 20, max 100); the rest are listed under omitted and fetched with get_evidence. tokenBudget caps the whole response (lowest-ranked rows move to omitted; too small -> BUDGET_EXCEEDED). verbosity: compact (default, rows {id,cat,sym,at,sig}) | full. An unknown symbol returns INVALID_SCOPE. depth 1..3 (default 1) adds callers of callers, each row with d=distance (potential_impact). callerCount = all impact_of callers. omitted.more 'eA..eB' is a range get_evidence accepts. Target by symbolId, or in ONE call by repo (or workspacePath) + symbol (exact name; ambiguity lists candidates).

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `symbolId` | string |  | Symbol id: repo://<repo>/<path>#<symbolPath> (from any tool output) or legacy repo:path:symbolPath. |
| `repo` | string |  | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `workspacePath` | string |  | Absolute path inside an indexed repo; used instead of repo when you only know the folder. |
| `symbol` | string |  | Simple symbol name within repo (e.g. OrderService or save); an ambiguous name returns the candidate ids to pass as symbolId. |
| `revision` | string |  | Commit to answer at; only the indexed HEAD (HEAD or a sha prefix of it) is served. |
| `limit` | integer |  | Maximum rows returned (each tool documents its default and maximum). |
| `tokenBudget` | integer |  | Token ceiling for the whole response; lowest-ranked rows move to omitted (drillable), never silently dropped. |
| `verbosity` | string (compact / full) |  | compact (default: {id,cat,sym,at,sig} rows) or full (provenance per row). |
| `depth` | integer |  | Caller hops: 1 = direct callers (default), 2-3 add callers of callers (all potential_impact). |

### `explain_symbol`

Explain ONE symbol: kind, signature, purpose, agent summary (if any), true totals of callers/tests/callees, and ranked evidence rows (caller, test_ref, callee). otherCalls counts calls that did not resolve to a repo symbol. Same targeting, limit (default 10), tokenBudget and verbosity as analyze_impact. Linked documentation is not included here (use search_knowledge via the gateway).

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `symbolId` | string |  | Symbol id: repo://<repo>/<path>#<symbolPath> (from any tool output) or legacy repo:path:symbolPath. |
| `repo` | string |  | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `workspacePath` | string |  | Absolute path inside an indexed repo; used instead of repo when you only know the folder. |
| `symbol` | string |  | Simple symbol name within repo (e.g. OrderService or save); an ambiguous name returns the candidate ids to pass as symbolId. |
| `revision` | string |  | Commit to answer at; only the indexed HEAD (HEAD or a sha prefix of it) is served. |
| `limit` | integer |  | Maximum rows returned (each tool documents its default and maximum). |
| `tokenBudget` | integer |  | Token ceiling for the whole response; lowest-ranked rows move to omitted (drillable), never silently dropped. |
| `verbosity` | string (compact / full) |  | compact (default: {id,cat,sym,at,sig} rows) or full (provenance per row). |

### `get_evidence`

Drill down into a prior analysis: fetch specific evidence items by analysisId + evidenceIds[] (optional maxTokens cap). Partial/over-budget items are reported, not errored; an unknown or expired analysisId returns ANALYSIS_EXPIRED.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `analysisId` | string | yes | Id returned by analyze_impact, explain_symbol, prepare_implementation_context or a review. |
| `evidenceIds` | array | yes | Evidence ids from an analysis (e12) or ranges from omitted[].more (e121..e300). |
| `maxTokens` | integer |  | Token ceiling for the returned evidence items. |

### `analysis_metrics`

First-response sufficiency and envelope overhead over all workflow analyses: analyses, how many needed a get_evidence follow-up, sufficiencyRate (target >= 0.8), median/p95 metadata overhead (target <= 0.2), and a per-workflow count.

## Project knowledge (Sestacon via the gateway)

Conventions, ADRs, runbooks and design notes, linked to code. Use for 'why' and 'how do we do X here' questions, and to record decisions as drafts that become approved documents.

### `get_project_context`

Level-1 project context: the top knowledge hits for a project's architecture, conventions and decisions. Call once at session start.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `project` | string | yes | Project or repo name whose architecture, conventions and decisions to load. |
| `topK` | integer |  | Maximum number of hits. |
| `roles` | array |  | Reader roles for document ACLs; ignored behind api-key/oidc auth (the credential's roles apply). |

### `search_knowledge`

Search approved project knowledge (ADRs, runbooks, conventions) in Sestacon. Returns hits {source, score, text} with text cut to maxChars (default 400, 0 = whole; get_document reads in full); if Sestacon is down returns hits [] with limitations [sestacon_unavailable]. Prose only - use Dylext tools for code.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `query` | string | yes | What to look for, in plain language. |
| `topK` | integer |  | Maximum number of hits. |
| `sourceSystem` | string |  | Only hits from this source system (as given at ingest). |
| `maxChars` | integer |  | Characters of text per hit (default 400, 0 = whole hit). |
| `roles` | array |  | Reader roles for document ACLs; ignored behind api-key/oidc auth (the credential's roles apply). |

### `resolve_context`

Knowledge for a code task: sections of APPROVED documents linked to targetSymbols (ids or simple names) or targetPaths (repo paths), then taskIntent hits, within tokenBudget (default 2000; omittedCount = what did not fit). Each section has docId, docVersion, approvalStatus, stalenessStatus, staleReason, matchedBy. includeWorkingDrafts adds drafts. Sestacon down -> sections [] + limitations [sestacon_unavailable].

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `repoId` | string |  | Dylext repo name the target symbols/paths belong to (scopes symbol links to that repo). |
| `revision` | string |  | Commit the targets were read at (used for staleness of linked sections). |
| `targetSymbols` | array |  | Symbol ids (repo:// or legacy) or simple names you are about to touch. |
| `targetPaths` | array |  | Repo-relative paths you are about to touch (path rules match by prefix). |
| `taskIntent` | string |  | The task in plain language; adds intent hits after the linked sections. |
| `tokenBudget` | integer |  | Token ceiling for returned sections; the rest is counted in omittedCount. |
| `includeWorkingDrafts` | boolean |  | Also return working drafts (default false: approved documents only). |
| `roles` | array |  | Reader roles for document ACLs; ignored behind api-key/oidc auth (the credential's roles apply). |

### `get_document`

Read one whole knowledge document by id, in order. Unknown and not-readable documents both return INVALID_SCOPE.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `documentId` | string | yes | Knowledge document id (e.g. adr-012-retries.md). |
| `roles` | array |  | Reader roles for document ACLs; ignored behind api-key/oidc auth (the credential's roles apply). |

### `save_working_document`

Save a NEW working draft (design note, proposal) in Sestacon. Drafts are hidden from search/resolve_context until promoted. supersedes names the approved doc it would replace. 409 if the id exists.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `documentId` | string | yes | Knowledge document id (e.g. adr-012-retries.md). |
| `content` | string | yes | Markdown content of the document. |
| `docType` | string |  | Kind of document, e.g. adr, runbook, design-note, convention. |
| `supersedes` | string |  | Id of the approved document this draft would replace once promoted. |
| `symbols` | array |  | Symbol ids or names this document is about (links it to code). |
| `paths` | array |  | Repo paths this document is about (links it to code by prefix). |
| `aclTags` | array |  | Roles allowed to read the document (empty = everyone). |
| `roles` | array |  | Reader roles for document ACLs; ignored behind api-key/oidc auth (the credential's roles apply). |

### `update_working_document`

Replace the content of an existing working draft (continue it in a later session). Omitted aclTags keep the draft's ACL. 409 if the doc is not a draft.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `documentId` | string | yes | Knowledge document id (e.g. adr-012-retries.md). |
| `content` | string | yes | Markdown content of the document. |
| `docType` | string |  | Kind of document, e.g. adr, runbook, design-note, convention. |
| `supersedes` | string |  | Id of the approved document this draft would replace once promoted. |
| `symbols` | array |  | Symbol ids or names this document is about (links it to code). |
| `paths` | array |  | Repo paths this document is about (links it to code by prefix). |
| `aclTags` | array |  | Roles allowed to read the document (empty = everyone). |
| `roles` | array |  | Reader roles for document ACLs; ignored behind api-key/oidc auth (the credential's roles apply). |

### `promote_document`

Change a document's lifecycle: working -> approved (default) or historical, approved -> historical. Promoting a draft with supersedes moves the superseded doc to historical. Only explicit promotion makes a draft authoritative.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `documentId` | string | yes | Knowledge document id (e.g. adr-012-retries.md). |
| `to` | string (approved / historical) |  | Target lifecycle state: approved (default) or historical. |
| `roles` | array |  | Reader roles for document ACLs; ignored behind api-key/oidc auth (the credential's roles apply). |

## Find and read code

Progressive disclosure: search or outline (signatures only), then get_digest, then expand one body. Never a whole file unless you ask for it.

### `search_symbols`

Find a symbol by name/identifier (fuzzy token match — a near or partial name also hits). Optional pathPrefix (e.g. 'web/') limits it to one module/folder. mode: lexical (default, array of digests) | semantic (by meaning, for natural-language questions) | hybrid (both, exact name first); semantic/hybrid return {mode, hits[+score], limitations, embedded, total}.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `repo` | string | yes | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `query` | string | yes | What to look for: a name, identifier or plain-language task description. |
| `topK` | integer |  | Maximum number of top-ranked results. |
| `pathPrefix` | string |  | Only results under this repo-relative folder (e.g. web/ or src/main/). |
| `mode` | string (lexical / semantic / hybrid) |  | lexical (default, by name), semantic (by meaning) or hybrid (both fused; exact names rank first). |
| `revision` | string |  | Commit to answer at; only the indexed HEAD (HEAD or a sha prefix of it) is served. |

### `outline`

File skeleton: every symbol's one-line signature.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `repo` | string | yes | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `path` | string | yes | Repo-relative file path (e.g. src/main/java/a/B.java). |
| `revision` | string |  | Commit to answer at; only the indexed HEAD (HEAD or a sha prefix of it) is served. |

### `get_digest`

Skeleton (+summary if built) for one symbol.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `symbolId` | string | yes | Symbol id: repo://<repo>/<path>#<symbolPath> (from any tool output) or legacy repo:path:symbolPath. |
| `revision` | string |  | Commit to answer at; only the indexed HEAD (HEAD or a sha prefix of it) is served. |

### `expand`

Raw source span for exactly one symbol. Use only after a digest.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `symbolId` | string | yes | Symbol id: repo://<repo>/<path>#<symbolPath> (from any tool output) or legacy repo:path:symbolPath. |

### `impact_of`

Callers and covering tests of a symbol (blast radius). Optional limit caps callers to the top-N (after signal ranking) and sets truncated + totalCallers for large blast radii.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `symbolId` | string | yes | Symbol id: repo://<repo>/<path>#<symbolPath> (from any tool output) or legacy repo:path:symbolPath. |
| `limit` | integer |  | Maximum rows returned (each tool documents its default and maximum). |

### `set_summary`

Attach an agent-authored purpose/intent note to a symbol (surfaced by get_digest). Stamped with the symbol's current content hash, so it auto-invalidates when the code changes. Use after analyzing the repo. Args: symbolId, text.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `symbolId` | string | yes | Symbol id: repo://<repo>/<path>#<symbolPath> (from any tool output) or legacy repo:path:symbolPath. |
| `text` | string | yes | The purpose/intent note to attach to the symbol. |

### `code_corpus`

Embeddable text per typed symbol (class/interface/enum/record/method/constructor) in id order: kind, qualified name, signature, doc line and split identifier words. Page with offset/limit (default 200, max 1000). Agents search code by meaning with search_symbols mode=semantic|hybrid.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `repo` | string | yes | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `offset` | integer |  | Rows to skip, for paging. |
| `limit` | integer |  | Maximum rows returned (each tool documents its default and maximum). |

## Any file (config, SQL, YAML, Markdown, logs in the repo)

For files that are not code symbols, or text inside bodies.

### `find_files`

Repo-relative paths of the repo's working files (not ignored ones) by name: a plain pattern is a case-insensitive substring, one with * ? [ a glob (** crosses directories). Optional limit (default 200, max 1000); truncated when cut. For any file type (pom.xml, *.yml, *.sql, *.md).

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `repo` | string | yes | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `pattern` | string | yes | File name pattern: a plain case-insensitive substring, or a glob with * ? [ ] (** crosses folders). |
| `limit` | integer |  | Maximum rows returned (each tool documents its default and maximum). |

### `read_file`

Verbatim lines of a working-tree file for editing: from/to (1-based, inclusive; default the whole file, max 2000 lines) with totalLines, the indexed revision and dirty (differs from HEAD). Paths outside the repo and binary files are rejected.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `repo` | string | yes | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `path` | string | yes | Repo-relative file path (e.g. src/main/java/a/B.java). |
| `from` | integer |  | First line to return, 1-based (default 1). |
| `to` | integer |  | Last line to return, inclusive (default end of file; at most 2000 lines per call). |

### `search_text`

Lines inside file bodies (any text file: code, XML, YAML, SQL, Markdown) matching query - literal and case-sensitive, or a Java regex with regex:true. Each hit: path, line, text (max 200 chars) and section (enclosing symbol, Markdown heading, YAML top-level key, SQL statement). Optional pathPrefix, limit (default 50, max 500); files over 1 MB and binary files are skipped.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `repo` | string | yes | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `query` | string | yes | Text to find inside files (literal unless regex is true). |
| `regex` | boolean |  | Treat query as a Java regular expression instead of a literal (default false). |
| `pathPrefix` | string |  | Only results under this repo-relative folder (e.g. web/ or src/main/). |
| `limit` | integer |  | Maximum rows returned (each tool documents its default and maximum). |

## Changes and review

What is changing, and is it safe: built-in rules, repository rules and external analyzers, validated against the diff.

### `working_changes`

Your UNCOMMITTED changes vs HEAD. Use when actively editing.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `repo` | string | yes | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `path` | string |  | Repo-relative file path (e.g. src/main/java/a/B.java). |

### `recent_changes`

Recent commits (optionally path-filtered).

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `repo` | string | yes | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `path` | string |  | Repo-relative file path (e.g. src/main/java/a/B.java). |
| `limit` | integer |  | Maximum rows returned (each tool documents its default and maximum). |

### `change_set`

What changed and which symbols it touches: diff hunks (old/new line ranges) per file mapped to symbols with symbolChange added|removed|signature_changed|body_changed|moved|renamed and before/after ids. mode: working_tree (default, vs HEAD) | commit (vs its first parent; commit defaults to HEAD). Binary/unparsed files are listed with unmapped.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `repo` | string | yes | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `mode` | string (working_tree / commit) |  | working_tree (default: uncommitted changes vs HEAD) or commit (one commit vs its parent). |
| `commit` | string |  | Commit sha or ref to review (with mode commit); default HEAD. |

### `get_change_set`

A ChangeSet built by change_set/review_change within its TTL (default 24 h), by changesetId; pass the id to review_change to review exactly that change without rebuilding it.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `changesetId` | string | yes | Id of a change set from change_set or an earlier review; reviews exactly that diff. |

### `review_change`

Post-edit review of the working tree (default) or a commit: built-in rules dylext.callers_not_updated (signature change/rename/removal with callers at base the change does not touch), dylext.untested_change, dylext.override_contract (overriders not updated / a broken @Override) and dylext.endpoint_changed (route handler added, removed, re-routed or changed), plus optional findings[]{ruleId,severity,path,startLine,endLine,side(new|old),message,symbolId} you submit. Every finding is validated against the diff: only verified_on_diff ones are returned, the rest listed under rejected (off_diff|no_location). Scoped Markdown rules (REVIEW.md per directory, .github/instructions/*.instructions.md applyTo, .dylext/rules/*.md, review sections of AGENTS.md/CLAUDE.md) apply to changed files in scope: `forbid: `regex`` rules are checked on added lines; prose rules come back under rules[] for you to evaluate - report them as findings with that ruleId or list them in checkedRules[]. ruleCoverage: applied|not_applicable|unable_to_evaluate|conflict|missing_reference per rule. sarif: a SARIF 2.1.0 log (object or string) whose results join as <tool>:<ruleId> findings; executionMode extended also runs the configured analyzer (dylext.diagnostics.command) with a deadline - a slow one returns partial + extended_analyzer_timeout and is cached for the next call. Evidence via get_evidence. Give repo OR workspacePath; mode, commit, limit as change_set (limit = findings shown).

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `repo` | string |  | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `workspacePath` | string |  | Absolute path inside an indexed repo; used instead of repo when you only know the folder. |
| `findings` | array |  | Your own findings to validate against the diff: {ruleId,severity,path,startLine,endLine,side,message,symbolId}. |
| `checkedRules` | array |  | Ids of prose rules from rules[] you evaluated and found no violation of. |
| `sarif` | string |  | A SARIF 2.1.0 log (object or JSON string) whose results join the review as <tool>:<ruleId> findings. |
| `executionMode` | string (fast / extended) |  | fast (default, built-in rules) or extended (also runs the configured analyzer with a deadline). |
| `limit` | integer |  | Maximum findings shown. |
| `mode` | string (working_tree / commit) |  | working_tree (default: uncommitted changes vs HEAD) or commit (one commit vs its parent). |
| `commit` | string |  | Commit sha or ref to review (with mode commit); default HEAD. |
| `changesetId` | string |  | Id of a change set from change_set or an earlier review; reviews exactly that diff. |
| `includeIgnoredRules` | boolean |  | Also evaluate rules from git-ignored local rule files (default false). |

### `review_pull_request`

Review a pull request as one cumulative change merge-base(baseRef, headRef)..headRef (headRef default HEAD), with the same rules, findings[], checkedRules[], sarif and executionMode as review_change. Review rules are read ONLY from baseRef (trusted policy): rule edits made by the PR are listed under proposedPolicyChanges (added|removed|modified) and not applied.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `baseRef` | string | yes | Branch or commit the pull request merges into (e.g. main). |
| `repo` | string |  | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `workspacePath` | string |  | Absolute path inside an indexed repo; used instead of repo when you only know the folder. |
| `findings` | array |  | Your own findings to validate against the diff: {ruleId,severity,path,startLine,endLine,side,message,symbolId}. |
| `checkedRules` | array |  | Ids of prose rules from rules[] you evaluated and found no violation of. |
| `sarif` | string |  | A SARIF 2.1.0 log (object or JSON string) whose results join the review as <tool>:<ruleId> findings. |
| `executionMode` | string (fast / extended) |  | fast (default, built-in rules) or extended (also runs the configured analyzer with a deadline). |
| `limit` | integer |  | Maximum findings shown. |
| `headRef` | string |  | Branch or commit of the pull request (default HEAD). |

### `get_review_rule`

One review rule by id: untruncated text, source file, severity, forbid regex, localOnly (git-ignored local rule file) and the first section of a doc it links. rules[] entries flagged truncated have more text here.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `repo` | string | yes | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `ruleId` | string | yes | Review rule id as returned in rules[] or findings (e.g. a/REVIEW.md#1). |

### `index_events`

Outbox of repo.index.updated events (one per clean snapshot at a new revision): renamed[{from,to}], removed[], changed[] symbol ids since the repo's previous event. Page with after (seq) and limit (default 100, max 500); next = the last seq returned. For relays/consumers (dedup by eventId).

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `after` | integer |  | Return events with seq greater than this (0 = from the start); use next from the last page. |
| `limit` | integer |  | Maximum rows returned (each tool documents its default and maximum). |

## Grounding

Check that ids and code claims in an answer, doc or PR text are real before you rely on them.

### `verify_symbols`

Check up to 100 symbol ids against the live index: exists, kind, signature, path, lines + revision. Use to ground ids that came from embeddings or other tools.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `ids` | array | yes | Symbol ids (repo:// URIs or legacy), at most 100. |

### `verify_claims`

Ground an answer's code references against the symbol index: each cited symbol is marked VERIFIED (with its real signature+location) or UNVERIFIED (not found). Use to catch hallucinated code in an LLM/doc answer.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `answer` | string | yes | Prose (an LLM answer, a doc, a PR text) whose code references are checked against the index. |
| `repo` | string | yes | Indexed repo name, as listed by list_repos (e.g. dylext). |

## Index

index once per repo; reads sync later commits automatically. ingest_signals adds runtime data to ranking.

### `index`

Index (or re-index) a repo once: every supported language (Java in-process; Python, Go, TypeScript via sidecars), symbols, call graph and a snapshot; unparsed files are recorded by kind (binary, generated, unsupported). Incremental by content hash. Needed once per repo; reads sync later commits automatically.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `repo` | string | yes | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `root` | string | yes | Absolute path of the repo checkout to index (all supported languages; unparsed files are recorded by kind). |

### `sync`

Bring an indexed repo up to its current HEAD and working tree now (reads do this automatically; use after a large rebase or to force it). Returns changed-file count.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `repo` | string | yes | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `root` | string | yes | Absolute path of the repo checkout on the server's disk. |

### `ingest_signals`

Push runtime signals (per-symbol coverage + call frequency) that weight impact_of ranking: hot-and-untested callers rank first. Args: repo, signals[{symbolId, coverage, callFrequency}].

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `repo` | string | yes | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `signals` | array | yes | Runtime signals per symbol: [{symbolId, coverage 0..1, callFrequency}]. |

## Session memory

Working memory for a multi-step task: cheap facts as you go, decisions with their why at checkpoints, recall to resume.

### `session_start`

Start a task-reflection session; returns its id.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `task` | string | yes | One-line description of the task this session tracks. |

### `session_fact`

Stream ONE cheap factual edit (what changed: repo/file/symbol). Bounded ring buffer. Mechanical, no why.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `id` | string | yes | Session id returned by session_start. |
| `what` | string | yes | The mechanical fact to record (what changed), one line. |
| `repo` | string |  | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `file` | string |  | Repo-relative file the fact is about. |
| `symbol` | string |  | Symbol the fact is about (name or id). |
| `branch` | string |  | Git branch the fact is about. |

### `session_commit`

Batch durable decision-layer entries at a checkpoint: entries[]{type(decision|finding|next),what,why}. Never evicted. NOT per message.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `id` | string | yes | Session id returned by session_start. |
| `entries` | array | yes | Decision-layer entries: [{type: decision\|finding\|next, what, why}]. |

### `session_recall`

Load a session by id. Default: all decisions + newest facts only. full=true for everything; sections=[decisions|facts] to pick layers.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `id` | string | yes | Session id returned by session_start. |
| `full` | boolean |  | Load every fact, not only the newest (default false). |
| `sections` | array |  | Layers to load: decisions and/or facts. |

### `session_list`

List session headers (id/task/status/counts) — filter by repo/status/text. No bodies.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `repo` | string |  | Indexed repo name, as listed by list_repos (e.g. dylext). |
| `status` | string (active / done) |  | Filter by session status. |
| `text` | string |  | Only sessions whose task contains this text. |
| `topK` | integer |  | Maximum sessions listed. |

### `session_close`

Mark a session done.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `id` | string | yes | Session id returned by session_start. |

### `session_purge`

Evict expired sessions (TTL sweep).

## Accounting

Token savings of the code tools.

### `ledger`

Running token-savings totals.

### `savings`

Combined token-savings summary: total saved, savedPercent, and the per-tool breakdown for the local code-context tools.

## Sestacon direct

Raw document operations; prefer the knowledge tools above for agent work.

### `sestacon_retrieve`

Retrieve the most relevant Sestacon document chunks for a query (RAG, no LLM).

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `query` | string | yes | What to look for, in plain language. |
| `topK` | integer |  | Maximum number of hits. |
| `roles` | array |  | Reader roles for document ACLs; ignored behind api-key/oidc auth (the credential's roles apply). |

### `sestacon_chat`

Ask a question answered grounded in Sestacon's documents, with sources.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `question` | string | yes | The question to answer from Sestacon's documents. |
| `roles` | array |  | Reader roles for document ACLs; ignored behind api-key/oidc auth (the credential's roles apply). |

### `sestacon_ingest`

Ingest pre-chunked documents into Sestacon (JSON chunk contract).

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `chunks` | array | yes | Pre-chunked documents in Sestacon's chunk contract: [{documentId, text, metadata}]. |
| `sourceSystem` | string |  | Only hits from this source system (as given at ingest). |

### `sestacon_delete`

Delete a document and all its chunks by id (all-or-nothing ACL by roles).

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `documentId` | string | yes | Knowledge document id (e.g. adr-012-retries.md). |
| `roles` | array |  | Reader roles for document ACLs; ignored behind api-key/oidc auth (the credential's roles apply). |

### `sestacon_version`

Get a document's stored version identity (hashes/size); ACL-gated by roles.

| Argument | Type | Required | Meaning |
|---|---|---|---|
| `documentId` | string | yes | Knowledge document id (e.g. adr-012-retries.md). |
| `roles` | array |  | Reader roles for document ACLs; ignored behind api-key/oidc auth (the credential's roles apply). |
