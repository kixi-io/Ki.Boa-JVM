# Next-Session Kickoff: The Boa Language & Library Guide — Session 5

*Paste or upload this as the first message of the next session, alongside
the current `BoaGuide.md` and batch 1 below. Self-contained: state,
sources, and conventions are all stated here or in the named files.*

---

## The task

Continue writing `docs/BoaGuide.md` — the definitive user-facing Boa
document. Audience: scientists who know some Python. Register: accessible
but complete. Ground truth: the specs (they read as transcripts) and
CPython 3.12.3 as the oracle; any behavioral claim not pinned by a spec is
verified against sources or flagged with a probe — never asserted from
memory. Examples in `>>>` transcript style, scientist-flavored.
Terminology: "cross-check suite(s)"; "when structure".

Cadence: one section at a time, complete-file redeliveries of
`BoaGuide.md`, Daniel's review between sections. Every delivery: action
line first, semantic-marker grep check, verification notes plus a "Known
limitations and open questions" list. The marker-grep applies to
deliveries only — never to Daniel's project files (TODO.md in the project
root is his futures list and stays).

**Session 5 opens with chapter 7 (Flow control), including the `when`
structure. First step: propose the chapter 7 outline for approval before
writing §7.1** — unlike chapter 6, no outline is pre-approved.

## State

Chapters 1–6 COMPLETE (~2,678 lines). Chapter 6 (Collections, §6.1–6.8)
was written in full during session 4 and accepted; Daniel applied each
accepted delivery to local and GitHub. Chapter summaries for 1–5 are in
the session-3/4 kickoffs; chapter 6 covers: the zoo table (6.1), lists
with sort depth and aliasing (6.2), tuples and unpacking with the
deferral workaround (6.3), dicts with live views and the `|`/`|=`
asymmetry (6.4), sets with the insertion-order refinement and the
operators-vs-methods line (6.5), range and the `..`/`..<` literals with
the two-path index miss (6.6), comprehensions with the hidden-function
scoping story and the `sorted_students` idiom from `test_party.boa`
(6.7), and cross-cutting machinery — `in`'s identity shortcut,
lexicographic comparison, iteration protocol, constructors,
`len`/`sorted`/`min`/`max`/`sum` (6.8).

## Oracle register — session 4 additions, do not re-derive

Boa REPL, live-confirmed by Daniel this session:

- `type({})` → `<class 'dict'>`; `set()` → `set()`; `type((10))` →
  `<class 'int'>`; `list(0..<8)` → `[0, 1, 2, 3, 4, 5, 6, 7]`
- `[3, 'two'].sort()` → `TypeError: '<' not supported between instances
  of 'str' and 'int'` — matches CPython 3.12.3 verbatim (operand order
  confirmed both sides)
- `del [1, 2][0]` → `SyntaxError: invalid syntax` (no `del` statement;
  documented in §6.2 with transcript)

Also evidenced: `test_party.boa` (working LabNexus example) exercises
multi-arg `print`, `sorted(key=lambda ...)` with tuple keys, `when`
with `in`-range arms and comma arms, `say`, and `**kw` — usable as
behavioral evidence where specs are silent.

## Chapter 7 raw material (candidate topics, pre-outline)

From FlowControlSpec.kt (in hand, session 4): if/elif/else and inline
suites (nested inline compounds rejected); while/for with `else`
clauses (break skips else); break/continue with CPython's parse-time
messages (`'break' outside loop`, `'continue' not properly in loop`,
else-clause-is-outside-loop pin); loop variable persists after `for`
(contrast §6.7 no-leak); annotated loop variables enforced per
iteration (Boa, full mode); IndentationError taxonomy (`unexpected
indent`, `unindent does not match any outer indentation level`);
blank/comment lines never affect blocks; tuple-target deferral (§6.3
cross-ref). The `when` structure: soft keyword (§2.2), expression and
statement forms (test_party.boa shows `return when score:` with
`in 90..100:` arms and a statement form with comma-listed values),
`matches` patterns referenced in §5.2 (raw strings). The
misplaced-`else`-after-`when` diagnostic is a carried open thread —
check status before documenting.

## Batch 1 — attach at session start

Current `BoaGuide.md`, this document, plus: **FlowControlSpec.kt**,
**Interpreter.kt**, and whichever spec(s) pin the `when` structure and
`matches` (name unknown to session 4 — Daniel to supply). Second batch
on request: **Parser.kt** (inline-suite and indentation diagnostics,
`when` grammar), **Builtins.kt**, **test_party.boa**.

## Probe ledger (carried, non-blocking)

- §6.3/§6.7 REPL rendering: does the tuple-target `SyntaxError` print
  after the blank line closing the block, and does the REPL render
  `SyntaxError: ` + detail? One paste of §6.3's `for well, conc ...`
  block settles both.
- §6.7 `sorted_students` block — evidenced by test_party.boa, not
  spec-pinned; one paste confirms the `['Alice', 'Bob', 'Charlie']`
  echo.
- §6.5 four derived set-algebra reprs (gene-set transcripts) — derived
  from BoaSet order semantics, not pinned.
- §6.6 `range(10)[::2]` → `range(0, 10, 2)` — high confidence
  (rangeSlice pinned by `[::-1]`, `[1:4]`).
- §6.8 `iter`/`next` transcripts (drained iterator, `next(it, 'done')`)
  — source-verified, unpinned.
- Failure shapes still unknown (prose stays shape-agnostic): starred
  targets (`a, *rest = xs`), generator expressions.

## Open threads (carried)

- Generator expressions — named follow-up slice (suspended execution).
- Tuple targets (`for k, v in ...`, comprehension clauses, starred) —
  one coupled lift, shared deferral message.
- General augmented-symbol thread — non-collection fall-through still
  reports the base symbol (`x //= 'a'` → `//`); Daniel's call.
- D-suffix Dec literals — design conversation before code.
- `chr` lone-surrogate repr (CPython escapes, Boa prints raw) — flagged
  in Builtins.kt's own doc; chapter 5/12 thread.
- Chapter-12 parking lot from §6.8: `any`/`all` (incl. short-circuit
  leaves-rest-unconsumed), `zip`/`enumerate`/`reversed`/`map`/`filter`
  details, constructor arity messages, `min`/`max` default-restriction
  message.
- Carried unchanged: CLASS_SCOPE pins (shelved by choice); f-string
  boundary mapping; closure-doc items (exec-boundary crash safety
  highest); misplaced-`else`-after-`when` diagnostic; `%`-formatting;
  phase-2 string caching; `__class__`; complex (pending test ready).

## Conventions locked (all carry)

Everything from the session-4 kickoff, plus: keep Daniel's TODO.md out
of all checks and cleanups; multi-arg `print` is fair game in
transcripts (test_party.boa evidence); usage-then-reference duplication
across sections (e.g. `sorted` in §6.7 and §6.8) is accepted style —
Daniel reviewed and kept it.

## After the guide

Unchanged: the KS review/improvement cycle, and exec-boundary crash
safety slotted at Daniel's call.