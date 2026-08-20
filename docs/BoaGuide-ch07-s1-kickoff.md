# Kickoff: BoaGuide-ch07-s1 — Chapter 7, Flow Control

*Paste or upload this as the first message of session ch07-s1, alongside
the current `BoaGuide.md`, `BoaGuide-ledger.md`, and batch 1 below.
Self-contained: state, sources, and conventions are all stated here or in
the named files. Supersedes `BoaGuide-session5-kickoff.md` (frozen).*

---

## The organization system (new as of this session)

Chapters are the unit; sessions are numbered within a chapter and never
span chapters. This session is **ch07-s1** — the first (and possibly
only) session of chapter 7. Naming: `BoaGuide-ch<NN>-s<N>[-addition]`.
`BoaGuide-ledger.md` in `docs/` is the durable cross-session index —
update it at session end, alongside producing the next kickoff
(`BoaGuide-ch07-s2-kickoff.md` if chapter 7 continues, or
`BoaGuide-ch08-s1-kickoff.md` if it completes).

## The task

Write chapter 7 (Flow control), including the `when` structure, in
`docs/BoaGuide.md` — the definitive user-facing Boa document. Audience:
scientists who know some Python. Register: accessible but complete.
Ground truth: the specs (they read as transcripts) and CPython 3.12.3 as
the oracle; any behavioral claim not pinned by a spec is verified against
sources or flagged with a probe — never asserted from memory. Examples in
`>>>` transcript style, scientist-flavored. Terminology: "cross-check
suite(s)"; "when structure".

Cadence: one section at a time, complete-file redeliveries of
`BoaGuide.md`, Daniel's review between sections. Every delivery: action
line first, semantic-marker grep check, verification notes plus a "Known
limitations and open questions" list. The marker-grep applies to
deliveries only — never to Daniel's project files (TODO.md in the project
root is his futures list and stays).

**First step: propose the chapter 7 outline for approval before writing
§7.1** — no outline is pre-approved.

## State

Chapters 1–6 COMPLETE (2,677 lines), applied to local and GitHub, and
**verified 2026-08-20**: a semantic-marker pass over the checked-in
`BoaGuide.md` confirmed all §6.1–6.8 content from the accepted session-4
deliveries is present (sort TypeError verbatim, `del` rejection, two-path
range-index miss, `|`/`|=` asymmetry, insertion-order refinement,
hidden-function scoping, tuple-target deferral message, `..<` literal,
live views, sorting idiom with the `['Alice', 'Bob', 'Charlie']` echo).
Chapter summaries for 1–5 are in the frozen session-3/4 kickoffs; the
ledger has the chapter map.

## Oracle register — session-4 additions, do not re-derive

Boa REPL, live-confirmed by Daniel:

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

From FlowControlSpec.kt: if/elif/else and inline suites (nested inline
compounds rejected); while/for with `else` clauses (break skips else);
break/continue with CPython's parse-time messages (`'break' outside
loop`, `'continue' not properly in loop`, else-clause-is-outside-loop
pin); loop variable persists after `for` (contrast §6.7 no-leak);
annotated loop variables enforced per iteration (Boa, full mode);
IndentationError taxonomy (`unexpected indent`, `unindent does not match
any outer indentation level`); blank/comment lines never affect blocks;
tuple-target deferral (§6.3 cross-ref).

The `when` structure — **spec names now resolved: WhenSpec.kt and
WhenMatchesSpec.kt** (both in the project; the session-5 open item is
closed). Coverage there: statement and expression forms; all matcher
kinds (EQ, in, not in, is, is not, matches, comma-combined); subjectless
form; nesting; expression form requires `else`; multi-statement branch
bodies; soft-keyword status (`when = 5` legal; §2.2 cross-ref);
`# boa: python` rejection with CPython's `invalid syntax`; no inline
one-liner form (probe-confirmed Aug 2026 — header form only);
`matches` full-match semantics, raw-string patterns (§5.2 cross-ref),
non-str subject falls through (heterogeneous dispatch — a design
decision, Boa-defined, not oracle-pinned), non-str pattern is a loud
TypeError, invalid pattern is ValueError, `matches` requires a subject.
Grammar note: in `when`, `else` is a branch inside the indented block,
not a column-0 clause like `if`/`else`.

The misplaced-`else`-after-`when` diagnostic is a carried open thread —
**check status before documenting.**

## Batch 1 — attach at session start

`BoaGuide.md`, `BoaGuide-ledger.md`, this document, plus:
**FlowControlSpec.kt**, **WhenSpec.kt**, **WhenMatchesSpec.kt**,
**Interpreter.kt**. Second batch on request: **Parser.kt** (inline-suite
and indentation diagnostics, `when` grammar), **Builtins.kt**,
**test_party.boa**.

## Probe ledger & open threads

Carried in `BoaGuide-ledger.md` — the ledger is now their home; this
kickoff no longer duplicates them. Chapter-7-relevant items: the
§6.3/§6.7 REPL-rendering probe (tuple-target SyntaxError placement), and
the misplaced-`else`-after-`when` diagnostic status check.

## Conventions locked

All in `BoaGuide-ledger.md` § "Conventions locked". Unchanged from the
session-4/5 kickoffs.

## After the guide

Unchanged: the KS review/improvement cycle, and exec-boundary crash
safety slotted at Daniel's call.