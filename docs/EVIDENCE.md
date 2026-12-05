# Evidence: tokens, calls, completeness and speed (Dylext 1.0.1)

What Dylext saves depends on what you compare it with. Measured numbers only; the machine is one shared 6-core
Linux host, so latency figures are indicative.

## Workflow benchmark (`e2e/bench.py --pinned`, 20 real tasks)

Task: "what references class X?" in three real repos (dylext, sestacon, sec-certm), each read from a frozen
checkout (`e2e/bench-pins.json`) so the result moves only when Dylext changes. Three scripted agents answer it:

| Agent | What it does |
|---|---|
| dylext | one `analyze_impact {repo, symbol}` call |
| grep + window | `grep -rnw` then reads a 30-line window per matching file (at most 8 files) |
| grep + whole file | `grep -rnw` then reads each matching file whole (at most 8 files) |

| Result vs grep + window | Result vs grep + whole file | Answer quality (dylext) |
|---|---|---|
| calls -79% | tokens -50% | 95% of tasks with enough evidence (recall >= 0.8) |
| tokens +40% (more) | calls -79% | mean recall 0.97 |

Reading: Dylext replaces many grep/read round trips with one call and returns a ranked, complete list of callers
and tests. It costs **more** tokens than an agent that greps and reads only small windows (that agent often stops
with an incomplete answer), and about **half** the tokens of an agent that reads whole files. Only discovery
tokens and calls are measured; the model's own reasoning tokens are not.

## Single lookups (A/B harness, Dylext's own source)

`search_symbols` -> digest -> one `expand`, versus reading every candidate file whole, on three "find the
code" tasks: 195 vs 6,333 tokens. This compares against the worst case (whole files for a name lookup); treat it
as an upper bound, not as typical savings. Reproduce: `scripts/ab-harness.py --repo self --root src/main/java`.

## Speed (warm, through the gateway unless noted)

| Operation | p50 | p95 / throughput |
|---|---|---|
| analyze_impact | 97-110 ms | p95 113-174 ms |
| explain_symbol | 76 ms | p95 94-128 ms |
| prepare_implementation_context | 202-214 ms | p95 245-273 ms |
| impact_of (class, direct) | 25 ms | 155 requests/s at 50 callers |
| first index (1,500 files, e2e O18) | - | 192 files/s; 20,000 files in 54 s |
| working_changes, 20,000-file repo | 0.4 s | clean tree |
| snapshot ready after a commit touching a hot name | 1.9-2.9 s | - |

## Correctness (`e2e/golden.py`)

Fixture repos in Java, Python, Go and TypeScript: symbols, callers (precision and recall) and covering tests
(precision and recall) all 1.00.

## Caveats

- Savings are largest when the code to find is scattered over several files. A task that needs one large file
  read end to end saves little.
- The benchmark agents are scripted, not real LLM sessions.
- An optional summarizer records its build cost to the ledger (`summarize:build`), so net savings stay honest.

## Parser quality — polyglot fidelity (Tiers 1–2)

Measured via `~/e2e/dylext_metrics.py` (MCP index → sampled symbols → `impact_of`) on real repos,
before vs after the Tier-1/2 uplift. "Before" = skeleton-level (names + bare signatures); "after" =
typed signatures + structural kinds + qualified, cross-file-resolvable call edges.

| repo (files) | symbols before → after | kinds | signature completeness | edge resolution* |
|---|---|---|---|---|
| Go — `eric-ran-rad-lcm-batchservice` (332) | 4270 → **6222** (+46%) | 2 → **4** (CLASS, FIELD, INTERFACE, METHOD) | 66% of methods carry params + return | 62% of sampled methods have ≥1 resolved caller |
| Python — `cloudran-test-rce` (181) | 1058 → **3813** (+260%) | **3** (CLASS, FIELD, METHOD) | **100%** typed | **39%** edge-level (100% of in-repo-resolvable)* |

Measured with the sidecar on **Python 3.12** (its production runtime). The sidecar's parse fidelity
is version-dependent: on this repo 3 of 181 files use 3.8+ syntax and fail to parse under an older
host interpreter — so always run/measure the sidecar on the version it ships with (3.12). Parse
failures are now **reported** (`parseOk:false` + reason) rather than silently yielding an empty
file, so a runtime mismatch is visible instead of hidden.

\* Edge resolution is reported two ways. **Edge-level** (the honest metric): of all call edges
emitted, the fraction linked to a defining symbol in the same repo — **Python: 1038/2643 = 39%**.
Critically, of the 1605 unresolved edges, **0** name a symbol that exists anywhere in the repo:
every unresolved call targets stdlib/third-party/dynamic code with no in-repo definition, so the
parser already resolves **100% of what is in-principle resolvable**. (The sampled "methods with ≥1
inbound caller" proxy reads lower, ~18–28%, because this library/test repo's methods are mostly
framework entry points with no in-repo caller — a structural property, not a parser limit.) Raising
this further needs cross-package type inference, not better parsing.
The symbol-count jumps come from newly captured structural symbols (Go struct fields / interface
methods / consts; Python module vars / class attributes).

Quality is a measured number, not a claim; re-run the gate after any parser change to catch
regressions. All parsers conform to `parsers/CONTRACT.md` (shared fixture enforced in each sidecar's
tests).
