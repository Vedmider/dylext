---
name: dylext-app-first
description: How to use the Dylext + Sestacon apps through the gateway for every code, repo, git and knowledge question - the full tool surface, which tool answers which question, how to read results, and the app-first rule (grep/find/cat only after the app could not answer). Load in any repo indexed by Dylext.
---

# Dylext + Sestacon: app first

## Rule: complex questions go to the app; grep only when it is genuinely quicker
Ask the app FIRST for anything that needs understanding: who calls / what breaks / which tests, what a symbol
does, context before an edit, is this change safe, which docs apply, anything across files or languages.
grep/find/cat is fine when it is clearly quicker and enough:
- one literal string you already know (an error message, a config key, a TODO) in a known folder;
- a file outside every indexed repo (/tmp logs, system files, a non-indexed checkout);
- verifying an app answer against ground truth;
- the app tool was tried in this task and could not answer (error, empty, wrong).
Before each grep ask: "Is this a simple literal lookup, or does it need structure, callers, history or
knowledge?" Structure/callers/history/knowledge -> app. If the optional strict hook is installed, it blocks the
grep until the command carries `# app-checked: <reason>` (e.g. `# app-checked: literal error text in /tmp/build.log`).

## Call
`agents/tester/dx <tool> '<json>'` -> `POST http://localhost:18070/mcp` (gateway). `dx tools` lists all tools
and arguments. Remote: `DX_URL=https://host/mcp` + `DX_API_KEY` or `DX_TOKEN`. Exit 0 ok, 1 tool error (read
`recovery`), 2 gateway down (`bash agents/tester/gateway.sh up`). Never call :18090 / :18080 directly.

## Which tool
| Need | Tool (instead of) |
|---|---|
| what is indexed / layout / languages | `list_repos`, `repo_overview {repo}`, `languages` (ls, tree) |
| a symbol by name or meaning | `search_symbols {repo, query, mode: lexical/semantic/hybrid, pathPrefix}` (grep -r Name) |
| a file's structure | `outline {repo, path}` (cat File.java) |
| one symbol's body | `get_digest {symbolId}` -> `expand {symbolId}` (sed -n / cat) |
| a file by name | `find_files {repo, pattern}` (find -name) |
| text inside files: YAML, SQL, Markdown, call sites, strings | `search_text {repo, query, regex, pathPrefix}` (grep -rn) |
| exact lines of any file | `read_file {repo, path, from, to}` (cat / head / sed -n) |
| context before an edit | `prepare_implementation_context {repo, query}` |
| what breaks if I change X | `analyze_impact {repo, symbol, depth}` (grep for callers) |
| explain a symbol | `explain_symbol {repo, symbol}` |
| more evidence rows | `get_evidence {analysisId, evidenceIds}` |
| raw callers + tests | `impact_of {symbolId}` |
| my uncommitted edits / recent commits | `working_changes {repo}`, `recent_changes {repo}` (git diff/log for code questions) |
| review my edit / a commit / a PR | `review_change {repo}`, `review_change {repo, mode: commit, commit}`, `review_pull_request {repo, baseRef}` |
| conventions, ADRs, runbooks | `search_knowledge {query}`, `resolve_context {repo, targetSymbols, targetPaths}`, `get_document {documentId}` |
| write a design note | `save_working_document`, `update_working_document`, `promote_document` |
| are ids / claims real | `verify_symbols {ids}`, `verify_claims {answer, repo}` |
| memory across steps | `session_start`, `session_fact`, `session_commit`, `session_recall` |
| tokens / payoff | `ledger`, `savings`, `analysis_metrics` |
| (re)index | `index {repo, root}` once per repo; reads sync automatically, `sync {repo, root}` forces it |

## Read the result
- Ids: `repo://<repo>/<path>#<symbolPath>`; pass back verbatim. Ambiguous name -> the error lists candidates.
- `status` complete/partial/failed and `limitations[]`: `potential_impact`/`unresolved_dynamic_edges` = check
  those callers; `index_partial` = retry shortly; `staleness_unverified` = index may lag a just-made commit;
  `parser_unreachable` = language not analysed; `semantic_*` = lexical fallback; `knowledge_unavailable` =
  docs down, code answers hold. `omitted.more` = rows left, fetch with `get_evidence`.
- `outline` of a binary/generated/unsupported file says so: use `read_file`.
- `outline`, `get_digest`, `search_symbols` serve the indexed HEAD only.

## Edit loop
prepare/analyze -> expand or read_file the spans -> edit -> build + test -> `review_change` -> fix findings ->
`working_changes` + `session_fact`. Ground anything you cite with `verify_symbols`/`verify_claims`.
