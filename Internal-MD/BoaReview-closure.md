# Boa Critical Review — Closure & Next-Session Brief

*Status: review CLOSED (Aug 2026). Suite: 471 passed + 1 pending = 472.
This document is the starting ledger for the next session and the KS cycle.*

## The seven review items — all resolved

1. **Unguarded `/` `//` `%` `**` operand types** — non-numbers leaked Kotlin
   exceptions (`"a" / 2`, `None / 2`). Fixed: `Ops.checkedNumeric` applies
   the `Py.isNumber` screen with CPython's exact symbols (`** or pow()` for
   exponentiation). Pinned in `AstralCorpusSpec` (operand-guards context).
2. **Non-BMP string inconsistency** — `len` counted code points, everything
   else counted UTF-16 chars. Fixed as a milestone: the `Str` kernel
   (`Str.kt`) plus conversions in `Ops`, `Values`, `Builtins`, `Methods`;
   `ord()`/`chr()` added; lone-surrogate repr escaping added; `capitalize`/
   `title` now titlecase per CPython 3.8+. Design record:
   `BoaStrings-design.md`. Pinned in `AstralCorpusSpec`.
3. **Big-int true division via double conversion** — `10**400 / 10**399`
   gave `nan`. Fixed: `Num.intTrueDiv`, CPython `long_true_divide`'s
   correctly-rounded algorithm, brute-verified against CPython over 400k
   operand pairs (zero mismatches, incl. subnormals and sign of zero).
   Pinned in `TrueDivisionSpec`.
4. **Constructors silently ignoring extra positionals** — `bool(1, 2)` was
   `False`. Fixed: `Builtins.atMostOne` on `bool`/`float`/`list`/`set`/
   `tuple`/`Dec`; `int()`/`str()` already had exact checks (pinned so they
   stay). Pinned in `CtorAritySpec`.
5. **`matches` on non-str subject** — code threw; design said fall through.
   Decision (Daniel): fall through, enabling heterogeneous `when` dispatch;
   non-str *pattern* stays a loud TypeError. `Evaluator.regexMatch` fixed;
   `WhenSpec`'s old pin replaced. Pinned in `WhenMatchesSpec` + `WhenSpec`.
   **Pending doc note:** record this decision in `BoaRules-design.md`.
6. **Exec boundary vs JVM Errors** — `catch (Exception)` misses
   `StackOverflowError` from deep AST recursion; a pathological one-liner
   can kill the REPL or a LabNexus host thread. **NOT YET FIXED — the one
   review item resolved by decision to defer to the hardening pass** (needs
   `Throwable` handling at the exec boundary and/or an eval depth guard).
7. **Duplicate base classes** — `class C(A, A)` produced a silently
   duplicated MRO. Fixed: identity check in `BoaClass.linearize` raising
   CPython's `duplicate base class A`; also matched CPython's real
   inconsistent-MRO message, which contains an embedded newline
   (`...resolution\norder...`) — `ClassesSpec` updated accordingly.
   Pinned in `ClassBasesSpec`.

*(Correction to item 6 above: it was reported in the review as the
crash-safety item and remains open by agreement — it is the only code item
carried forward, listed again under open threads.)*

## Pinned documented deviations (intentional, tested)

- **`str % x`** — CPython does printf-formatting; Boa has no `str.__mod__`
  yet and raises the unsupported-operand TypeError. Pinned in
  `AstralCorpusSpec` until `%`-formatting lands.
- **Arity wording** — one-arg builtins say `takes exactly one argument`,
  matching CPython (fixed from `1` this cycle); pinned.
- **repr printability** — lone surrogates now escape (`'\udc00'`), but full
  CPython printability tables (e.g. escaping `\uffff`) remain backlog.
- **`hash()` values** — internally consistent (`hash(1) == hash(1.0) ==
  hash(True) == hash(Dec('1'))`, audited clean) but numerically different
  from CPython's, which is correct: CPython's are platform-dependent and
  string-randomized. Note for the language guide.
- **Augmented-assignment messages** — CPython says `for //=`, Boa reports
  the base `for //`, across all operators. Deferred by decision (Daniel,
  this session): cosmetic, bounded, does not block KS.

## Open threads (refreshed)

- Crash-safety at the exec boundary (item 6 above) — highest of these.
- Misplaced-`else` after a `when` block gives bare `invalid syntax`; a
  targeted diagnostic would be high-value (the else-goes-inside-the-block
  grammar differs from `if` and the mistake is easy to make).
- `__class__` on instances (CPython exposes it; C1's attribute protocol
  doesn't — surfaced by ClassBasesSpec development).
- Augmented-assignment message symbols (deferred, above).
- `str.__mod__` / `%`-formatting.
- Phase-2 string caching (`BoaStrings-design.md` performance plan).
- Sort with inconsistent comparators (NaN): Java TimSort may throw where
  CPython tolerates — needs a suite case with ~200 floats + NaN.
- `str.find`-family printability edges already handled; full str-methods
  Milestone B (upper/lower/strip variants beyond current table) unchanged.
- Prior carry-forwards that remain: rule annotations steps 4–10, E1 piece 3,
  oracle corpora for classes, `expr` → `lang` rename (after types/variables
  verification), manifest 4a/4b conversation, `boar.bat` validation (Cal),
  f-string deepening, `complex` type (its acceptance test sits ready as the
  pending cross-check entry — flip `xtest` → `test` when it lands).

## Practices confirmed this cycle

- Tests ship in the same delivery as the code they cover (standing rule).
- The words "battery/batteries" are retired everywhere; say "cross-check
  suite(s)".
- Every delivery: complete file, action line first, semantic-marker landing
  check, CPython 3.12.3 probes inline, compile+green confirmation between
  deliveries.

## Test ledger

415 legacy (of which 1 was already pending-complex) → plus
`AstralCorpusSpec` (33), `TrueDivisionSpec` (8), `CtorAritySpec` (5),
`ClassBasesSpec` (6), `WhenMatchesSpec` (5), and net spec updates
(`ClassesSpec` MRO newline, `WhenSpec` fall-through pin) →
**471 passed + 1 pending = 472 total.** All committed and pushed; CI and
Windows (Cal) cover the new suites from the next push.

## Next session plan

1. **Comprehensive Boa language guide** (Daniel's stated next priority
   before KS): features, behaviors, Python compatibility, the extensions
   (`say`, `when`, rules, range literals, `Dec`, capabilities/pragmas), and
   the documented deviations above as its compatibility appendix. Sources:
   this document, `BoaStrings-design.md`, `BoaRules-design.md`,
   `BoaClasses-C1-design.md`, and the specs (which read as transcripts and
   are the behavioral ground truth).
2. **KS review/improvement cycle** — same shape as this one: full critical
   review first, fixes with paired suites, closure doc at the end.