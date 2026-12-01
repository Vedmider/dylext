# Specs — spec-first, coverage-first conventions

Every code-behavior step in the transformation plan
(`docs/transformation/IMPLEMENTATION-PLAN.md`) begins with a spec here, then
spec-derived failing tests, then the smallest implementation. The target
architecture it transforms toward is `docs/transformation/Dylext_Sestacon_Architecture_Reference.md`.
This repo is the single implementation hub: architecture reference, plan, and all
specs live here together.

## Rules

1. **Spec before code.** Write `specs/S<id>-<name>.md` from the plan step using
   `_TEMPLATE.md`. It describes intended behavior, not a design of the code.
2. **Tests from the spec, never from the implementation.** Author the tests from
   the spec's *Inputs / Outputs / Invariants / Edge cases / Error cases /
   Acceptance* — do not read the code-to-be and mirror it. Tests that mirror code
   only restate its bugs; tests from the spec fail where code diverges from intent,
   surfacing gaps early.
3. **Red first.** Watch the spec-tests fail before implementing.
4. **Smallest implementation** that satisfies the spec; additive before destructive.
5. **Rebuild → run & use → verify.** `mvn -B -q -DskipTests package` →
   `bash agents/tester/dylext.sh restart` → exercise via `dx <tool>` → run the
   spec-tests + module build green.
6. **One chunk per commit:** spec + spec-tests + implementation together.

## Test naming & location

- Java spec-tests live under `src/test/java/.../<area>/` named `*FromSpec*Test`
  (e.g. `RequestContextFromSpecTest`) so they are identifiable as spec-derived.
- Cross-tool/e2e behavior spec-tests extend `e2e/dev_activity.py` / probes.
- Measurement/benchmark steps (Phase T0) have NO behavior spec; their acceptance
  is the §10 benchmark methodology and the step's gate.

## Spec home

- All transformation specs — engine/core/orchestrator AND gateway/routing — live
  here (`dylext/specs`), co-located with the plan and architecture reference under
  `docs/transformation/`, so implementation has one place. Gateway/routing steps
  are implemented in the `dylext-gateway` repo but specified here.

See `S0.0-example.md` for a worked example and
`src/test/java/io/github/vedmider/dylext/specdemo/SpecScaffoldingDemoFromSpecTest.java`
for the matching spec-derived test.
