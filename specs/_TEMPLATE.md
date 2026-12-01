# S<id> — <capability name>

- **Step:** S<id>    **Repo:** dylext | dylext-gateway    **Status:** draft | in-progress | done
- **Phase:** T0 | T1 | T2 | T3 | T4

> Write this BEFORE any code. It is the behavior contract, independent of how it will be implemented.
> Tests are authored from THIS document, never from the implementation (see `specs/README.md`).

## Purpose
The single capability this step adds (one or two sentences).

## Inputs
- Required: `<name>` (`<type>`) — meaning, validation rule.
- Optional: `<name>` (`<type>`, default `<x>`).
- Rejected: what inputs are invalid and MUST be refused.

## Outputs
- Exact shape of the success result (envelope fields, types, example).

## Invariants
- What must ALWAYS hold (e.g. INV-05 freshness-on-read, ≤20% envelope overhead,
  `symbol_uri` present on every evidence item, no secret values in output).

## Edge cases
- empty / missing / oversized / partial / concurrent / duplicate inputs and the expected behavior.

## Error cases
- `<condition>` → `<error code / limitation>` (reference §16.C of the architecture).

## Acceptance
- The observable conditions that mean "correct" — each becomes a spec-based test.
- [ ] <assertion 1>
- [ ] <assertion 2>
