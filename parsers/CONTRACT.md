# Neutral parser contract

The single source of truth shared by every parser (in-process `JavaSkeletonExtractor` and the
out-of-process `parsers/python`, `parsers/go`, `parsers/ts` sidecars) and the `HttpSkeletonExtractor` adapter.
A parser's only job: turn one source file into a list of **neutral symbols**. Dylext owns identity
(`repo:filePath:symbolPath`), content hashing, storage, edges and git — parsers never do.

## Endpoint (sidecars)
```
POST /parse   {repo, filePath, language, source}  ->  {symbols: [Symbol], error?}
GET  /health  ->  {status: "UP"}
```
On parse failure a sidecar returns `{"symbols": []}`; Dylext then synthesizes a single MODULE
symbol so indexing never fails.

## Symbol
```jsonc
{
  "kind":         "MODULE|CLASS|INTERFACE|ENUM|RECORD|METHOD|CONSTRUCTOR|FIELD", // required
  "name":         "string",            // required — short name
  "symbolPath":   "string",            // required — Parent#member / Parent.Nested; "<module>" for MODULE
  "signature":    "string",            // required — full: params (name+type), returns, modifiers/decorators
  "docFirstLine": "string",            // optional — first meaningful doc/comment line ("")
  "startLine":    1,                   // optional — 1-based (default 1)
  "endLine":      1,                   // optional — 1-based (default startLine)
  "callTargets":  ["string"],          // optional — QUALIFIED where known (recv.method, pkg.Func, self.m, alias.f)

  // ---- Tier 1 enrichment (all OPTIONAL; omit when unknown) ----
  "fqName":       "string",            // fully-qualified name for cross-file resolution (pkg.Type#method, module.Class.method)
  "receiver":     "string",            // owner/receiver type (Go method recv, Python class, Java enclosing type)
  "returnType":   "string",            // declared/annotated return type
  "modifiers":    ["string"],          // exported/public/static/async + decorator names
  "imports":      ["string"]           // MODULE symbol only — imported names/paths/aliases (dependency surface)
}
```

### Rules
- `kind` MUST be one of Dylext's `SymbolKind` names (above). Unknown → adapter defaults to METHOD.
- `symbolPath` MUST be unique within the file; Dylext forms `id = repo:filePath:symbolPath`.
- Exactly zero or one MODULE symbol per file. If the parser omits it, Dylext synthesizes one.
- New Tier-1 fields are additive; older sidecars that omit them stay valid (adapter is default-tolerant).
- `callTargets` carry **qualified** names where the parser can resolve them intra-file; bare names
  otherwise. Dylext's `resolvePendingEdges` links them to defining symbols across files.
- A `callTargets` entry starting with `^` is a type reference, `^<package|*>.<SimpleName>` (specs/S2.12), stored as a
  `REFERENCES_TYPE` edge and bound only to a CLASS/INTERFACE/ENUM/RECORD. Optional. Java emits `^<package>.Name`; the
  Go, Python and TS sidecars emit `^*.Name` for parameter, return, local, literal and field types (S5.28), excluding
  language builtins and type parameters; `*` binds a unique same-language type by simple name.
- `<:<package|*>.<Name>` on a type symbol is a declared supertype (S2.13). Java, Python (class bases) and TS
  (`extends`/`implements`) emit it; Go has no declared supertypes.
- Relationship targets (S5.28 part 3), on any symbol kind (MODULE included), stored as non-call edges:
  `@import:<module|package>.<Name>` (IMPORTS, from the MODULE), `@tests:<package|*>.<Name>` (TESTS, test -> subject),
  `@overrides:<name>[/<arity>]` (OVERRIDES, method -> supertype method), `@endpoint:<VERB> <path>` (EXPOSES_ENDPOINT,
  `ANY` when the registration has no verb). Emit them only where the language/framework makes them explicit:
  Java `@Override`, Spring/JAX-RS mappings, `FooTest`-style classes in test paths; Go import specs, `TestFoo` in
  `_test.go`, `HandleFunc`/`Handle` and `r.GET(...)` style routes; Python `from m import N`, `@override`,
  Flask/FastAPI route decorators, `test_foo` / `class TestFoo` in test files; TS/JS named/default imports, the
  `override` modifier, `app.get('/x', ...)` and NestJS `@Controller`/`@Get`, top-level `describe('Foo')` in
  `*.test.*`/`*.spec.*` files.

## Per-language mapping
| concept            | Java (in-proc)     | Go (sidecar)              | Python (sidecar)            | TS/JS (sidecar)                       |
|--------------------|--------------------|---------------------------|-----------------------------|---------------------------------------|
| type/class         | CLASS              | struct → CLASS            | class → CLASS               | class → CLASS; `type X=` alias → CLASS |
| interface          | INTERFACE          | interface → INTERFACE     | (ABC/Protocol) → CLASS      | interface → INTERFACE                 |
| enum / record      | ENUM / RECORD      | —                         | —                           | enum → ENUM                           |
| function/method    | METHOD             | func → METHOD             | def → METHOD                | function / arrow-or-fn-expr const → METHOD |
| constructor        | CONSTRUCTOR        | —                         | `__init__` → CONSTRUCTOR     | constructor → CONSTRUCTOR             |
| field/const/var    | FIELD              | field/const/var → FIELD   | class attr / module var → FIELD | non-function const/property → FIELD |
| receiver/owner     | enclosing type     | method recv type          | enclosing class             | enclosing class/interface             |
| module imports     | import decls       | import specs (+alias)     | import / from-import (+as)  | import specifiers; `require()` as edges |

TS/JS notes: a `const` bound to an arrow function or function expression is a METHOD (with params,
return type, `async`/`exported` modifiers and `callTargets`), not a FIELD — this is the dominant
Node/TS definition style. CommonJS `module.exports.x = fn` / `exports.x = fn` / `module.exports = fn`
are exported METHODs/FIELDs; `module.exports = {obj}` re-exports emit no symbol. Anonymous
`export default` gets the synthetic name `default`. There is no neutral TYPE kind, so a `type` alias
maps to CLASS (as Go's `type`). `callTargets` are bare qualified names (no arity suffix).

## Conformance fixtures
`parsers/conformance/` holds one fixture per language (`sample.<ext>`) and the expected neutral
symbols (`sample.<ext>.expected.json`). Each sidecar's self-test asserts its `extract()` output
matches the expected set for the shared fixture, guaranteeing all parsers agree on this contract.
