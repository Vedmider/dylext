# Tester catalog

Status: `todo` | `done-pass` | `done-finding(F-nnn)`. Add new scenarios at the bottom of their section before running them.
Dylext developer-activity cases (O/B/G/F/M/T/S) already live in `e2e/dev_activity.py`; this catalog lists what is
NOT covered there. Sestacon API cases live in `e2e/sestacon_probe.py` (SA01-SA13).

## Dylext, uncovered or exploratory
| ID | Scenario | Status |
|---|---|---|
| DX01 | `search_symbols` with regex/SQL metacharacters, `%`, `_`, quotes, very long query | done-finding(F-072) |
| DX02 | `pathPrefix` with `..`, absolute path, backslashes, unicode | done-pass |
| DX03 | `expand`/`get_digest` for a symbol whose file was deleted on disk but not yet re-indexed | done-finding(F-059) |
| DX04 | `index` of a huge single file (5 MB generated source) and a 20k-file repo: time and memory | done-pass(O18 ~116-128 s/20k, at budget) |
| DX05 | symlinked directory and symlink loop inside a repo | done-pass |
| DX06 | git submodule: root listing, `working_changes`, index behaviour | done-pass (submodule files not indexed, documented) |
| DX07 | two MCP clients indexing and querying the same repo concurrently | done-pass |
| DX08 | restart Dylext mid-index, then resume: no duplicate or half-written symbols | done-finding(F-058) |
| DX09 | DB down during a query: error shape and recovery without restart | done-finding(F-057) |
| DX10 | MCP protocol: invalid JSON, unknown method, missing `params`, huge payload, id types | done-pass |
| DX11 | `session_*` with 10k facts, unicode, empty `what`, same id from two callers | done-pass |
| DX12 | `verify_claims` precision: homonyms, overloaded methods, generic types, similar names across modules | done(I-003 C+A) |
| DX13 | `impact_of` on overloads, interfaces, lambdas, static imports, reflection-only callers | done(I-003 C+A) |
| DX14 | `recent_changes` / `working_changes` on a repo with 100k commits, binary diffs, CRLF-only changes | done-pass |
| DX15 | non-Java repos: Go, Python, TypeScript with and without sidecar parsers; `languages` honesty | done-finding(F-009,F-010) |
| DX16 | `ledger` totals after a mixed session match the sum of served spans | done-finding(F-006,F-007) |
| DX17 | repo with path containing spaces, unicode, or very deep nesting | done-pass (in DX02) |
| DX18 | `git gc`, shallow-to-deep fetch, force-push upstream, orphan branch checkout | done-finding(F-020) |
| DX19 | `answer` intent classification on ambiguous questions | obsolete (answer removed in the two-app split; G18) |
| DX20 | tools after the repo directory is moved or deleted | done-finding(F-056) |
| DX21 | stdio stdout purity when launched with defaults | done-finding(F-001) |
| DX22 | HTTP `/mcp`: notifications, batch arrays, wrong content type, huge body, concurrent calls | done-pass |
| DX23 | `impact_of` for framework-wired classes (Spring beans, controllers) reports zero callers: is that signalled? | done-finding(F-005) |
| DX25 | impact_of precision on real code (fields, ctors, external types, method refs, late implementations) | done-finding(F-024,F-026) |
| DX26 | type-only uses (field/param/generic) of a class appear in its blast radius; ambiguous-name retry with a listed id | done-finding(F-041,F-042) |
| DX24 | TS/JS idiomatic parsing: arrow-fn/function-expr consts, CommonJS `module.exports`/`exports.x`, `type` aliases, anonymous `export default`; call edges from arrow consts | done-finding(F-019) |

## Sestacon, uncovered or exploratory
| ID | Scenario | Status |
|---|---|---|
| SX01 | ingest each allowed content type with real files (md, txt, pdf, docx, html, csv, json) | done-pass |
| SX02 | file at the size limit, one byte over, and a zip/archive | done-pass |
| SX03 | filename with path separators, `..`, unicode, very long, duplicate in one request | done-pass |
| SX04 | chunk boundaries: a fact split across chunks; very long single line; no whitespace | done-finding(F-013) |
| SX05 | roles: multiple roles, case sensitivity, empty `X-Roles`, role not matching, aclTags on re-ingest | done-pass |
| SX06 | metadata filter combos: unknown key, wrong type, nested, filter + ACL | done-finding(F-011) |
| SX07 | ranking: exact phrase vs paraphrase vs keyword; hybrid vs vector (if configurable) | done-finding(F-013) |
| SX08 | 50 parallel ingests and retrievals: errors, duplicates, latency | done-pass |
| SX09 | restart Sestacon: documents still retrievable; cache behaviour | done-pass |
| SX10 | `/api/documents` chunk ingest with bad payloads; delete unknown id | done-pass |
| SX11 | `/api/chat` with guardrail-triggering input, huge question, no matching docs | done-finding(F-012) |
| SX12 | prompt-injection text inside an ingested doc must not leak other docs or act as instructions | done-pass |
| SX13 | error response shape consistency across all endpoints | done-pass |
| SX14 | retrieval returns unrelated low-score hits for a topic with no docs (no score floor / no "no match" signal) | done-finding(F-004) |
| SX15 | natural-language / non-English negatives pass the floor (golden set slices) | done-finding(F-028) |
| SX16 | concurrent re-ingest of one document | done-finding(F-034) |
| SX17 | retrieval latency on a multi-MB document | done-finding(F-033) |

## Cross-system
| ID | Scenario | Status |
|---|---|---|
| XS01 | Dylext `explain` with Sestacon up/down/slow: status and latency bound | done-finding(F-004) |
| XS02 | roles passed through Dylext reach Sestacon; restricted doc not in `answer` for anon | done-pass |
| XS03 | `answer` citations all pass `verify_claims` | done-finding(F-003) |
| XS04 | ingest design docs about Dylext into Sestacon, then ask Dylext `explain` about itself: relevant and correct | done-pass (7/8 top-1, 8/8 top-2; cited names exist) |

## Gap-fix regressions (docs/transformation/GAP-FIX-PLAN.md)
Added before running (step 0, B2). Status flips to done-pass when the matching G-step lands.
| ID | Scenario | Gap | Status |
|---|---|---|---|
| GF01 | rename + commit, `verify_symbols` as the FIRST call sees the new HEAD | G1 | done-pass |
| GF02 | code change + unrelated test change -> `untested_change` still reports the method | G3 | done-pass |
| GF03 | interface users (`via_interface`) and the same status in analyze/explain/prepare | G4 | done-pass |
| GF04 | PR review with a never-synced base finds an un-updated caller by name | G9 | done-pass |
| GF05 | renamed symbol is never returned by semantic search | G11 | done-finding(F-062) |
| GF06 | repo:// URIs with reserved characters round-trip; version + trace on results | G29 | done-pass |
| GF07 | depth 2 callers of callers, callerCount, `more` range paging | G36 | done-finding(F-066) |
| GF08 | relationship edges reach analyze_impact (nominal tests, endpoints) and review (override, route) | G28.3 | done-finding(F-067,F-068) |
| SA30 | a doc linked to another repo's same-named type is not returned by resolve_context | G2 | done-pass |
| SA31 | an oversized first section is truncated, not dropped | G7 | done-pass |
| XS05 | prepare/explain through the gateway carry linkedKnowledge; Sestacon down -> knowledge_unavailable | G16 | done-pass (probe XS05; down case in gateway unit test) |
| BRK01-06 | handoff section-7 break attempts as asserted cases | G19 | done-pass (harness fixes only) |
| SN01-04 | snapshot: restart with queued capture, DB outage during capture, prune under a reader, two instances | G35 | done-finding(F-073) |
| AT01-05 | text files indexed, find_files, read_file, search_text, all work repos indexed | G34 | done-pass |
| RD01 | owner + reader instances on one store | G19 | done-pass (+RD02 branch, G30) |

## Agent tooling gaps
Record every FALLBACK from `TOOL-LOG.md` here as `AT-nnn` with the missing capability.


## Pressure-test regressions (PT) — from the API decomposition attack (agents/tester/analysis/)
Confirmed defects promoted to repeatable regression cases. Status `open-regression` = test exists and
currently GAPs (red); it flips to `done-pass` once the fix lands and then guards against re-regression.
| ID | Scenario | Harness case | Status |
|---|---|---|---|
| PT-01 | ingest garbage/empty extraction stored as a 1.0-scoring retrievable chunk (no post-parse text gate) | sestacon_probe SA23 | fixed(sestacon 1fcc3a7) |
| PT-02 | `/api/documents` has no size/count cap (4 MB chunk + 3000 chunks both 200) | sestacon_probe SA24 | fixed(sestacon 6a7a07c) |
| PT-03 | forbidden `DELETE` returns 403 echoing the id = existence/ACL oracle vs unknown-id 200 | sestacon_probe SA25 | fixed(sestacon f75af30) |
| PT-04 | `GET /api/documents/{id}/version` leaks docHash/size/section-hashes of a restricted doc to anon | sestacon_probe SA26 | fixed(sestacon f75af30) |
| PT-05 | Dylext serves a stale index after a freshness-sync failure with no `stale` signal in the envelope | FreshnessGateTest / WorkflowLimitationsFromSpecTest (unit fault injection) | fixed(F-050, S1.20) |
| PT-06 | `impact_of` reports zero callers for varargs methods (strict arity drops call arity != declared) | dev_activity PT06 | fixed(dylext 37c56b8) |
| PT-07 | `search_symbols` description says "exact lexical" but matching is fuzzy/token-split | dev_activity PT07 | fixed(dylext 37c56b8) |

Note: PT-05 has no cheap deterministic case yet — inducing a sync failure (reachable HEAD + failing
diff-since) needs a fault-injection hook the harness does not expose. Logged as agent tooling gap
AT-PT05; add the regression case together with the fix.
