# Next-Session Kickoff: The Boa Language & Library Guide — Session 3

*Paste or upload this as the first message of the next session, alongside
the current `BoaGuide.md`. It is self-contained: state, sources, and
conventions are all stated here or in the named files.*

---

## The task (unchanged)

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
limitations and open questions" list.

## State: chapters 1–5 COMPLETE and verified (~1,090 lines)

1. **Welcome & first steps** — REPL via `boar.sh`/`boar.bat`, echo
   semantics, multi-line/blank-line rules, `exit`. File execution
   documented (shipped this session, below).
2. **The Python compatibility promise** — subset guarantee, the four
   capabilities, pragma grammar, `:mode`, byte-exact scope, register note
   (Boa contracts, CPython doesn't). CLASS_SCOPE Gauge example verified
   end-to-end (full → `False`, `# boa: python` → `True`, CPython → `True`).
3. **Values & types** — type zoo, truthiness, exact cross-type equality,
   `is`, hash unification + dict-key collapse, reprs. All transcripts
   CPython-verified; `bool(Dec('0'))` → `False` and dict-literal
   unhashable-key error probe-confirmed.
4. **Numbers** — operator table, floor `/`/`//`/`%` semantics, `**`,
   correctly-rounded int division, ZeroDivision/Overflow messages,
   nan/inf (constructors probe-confirmed), full `Dec` section (28-digit
   context, truncating `//`, sign-of-dividend `%`, no float mixing,
   int-only `**` — `Dec('1')/Dec('3')` and `Dec('-7')//Dec('3')`
   probe-confirmed). Includes the mixed int/float overflow behavior
   **fixed this session** (below).
5. **Strings** — code-point story, literals/raw/triple, indexing/slicing
   (clamping probe-confirmed: `'abc'[1:99]` → `'bc'`), ord/chr, the
   20-method reference (from Methods.kt's table; `format`/`encode`
   deferred → AttributeError), f-strings, comparison ordering.

## Code shipped this session (all compiled, green)

- **REPL.kt** — file-execution mode: `boar.sh script.boa` runs silently
  (echoes discarded, CPython-style; `say`/`print` only), exit codes 0/1/2
  (CPython convention), errors render to stderr. Chunks via
  `Input.locatedChunks` so E1 piece 3 (the `File "x.boa", line 7` + caret
  renderer) plugs in with no rework. Exactly one script argument accepted
  (no `sys.argv` yet). Smoke-tested.
- **WhenSpec.kt** — new pin: inline `when` (`when 1: 1: say "one"`) is a
  SyntaxError by design (branches aren't statements; the colon-after-colon
  shape Python itself rejects for inline compounds). `when` must never
  join `Input.startsCompound` (soft keyword; would break `when = 5`).
- **Num.kt + IntFloatBoundarySpec.kt (new, 8 tests)** — defect found by
  probe and fixed same-session: mixed arithmetic with an int beyond
  double range returned `inf` where CPython raises
  `OverflowError: int too large to convert to float`. Fix: the guard on
  the single conversion seam `Num.toDouble` (same guard `ctorFloat`
  already had). Conversion-vs-result distinction pinned: `2**1023 * 2.0`
  and pure-float overflow stay IEEE `inf`; comparisons exact/unaffected.

**Test ledger: 481 passed + 1 pending (complex) = 482.**

## Facts verified this session (do not re-derive)

- **f-strings are well past "light"** (probe-verified): interpolation
  with `str()` rendering (strings unquoted), format specs (`{x:.2f}`,
  `{12:>6}`), conversion flags (`{'x'!r}`), and the debug form
  (`f"{conc=}"` → `'conc=12.5'`). §5.6 documents exactly this set. What
  remains of the grammar is unmapped — the "f-string deepening" thread.
  A Methods.kt KDoc aside ("f-strings are absent too") is stale.
- **Sequence unpacking is implemented** (current Interpreter.kt):
  `a, b = b, a + b` (RHS fully evaluated first), nested targets, list
  brackets, CPython's exact unpack errors. Still deferred: for-loop
  tuple targets (`For` binds one `Name`; FlowControlSpec pin stands) and
  starred targets (`a, *rest`). Appendix B must say precisely this.
  **Node.kt and FlowControlSpec snapshots predate this** — request
  current versions before chapters 6–8.
- `float('nan')` / `float('inf')` work (probe-confirmed).
- Attribute assignment targets work (`Interpreter.assignTo` handles
  `Attribute`), `augmented` does in-place list `+=`/`*=` (ch6 material).
- Interpreter details for later chapters: per-interpreter `print` via
  `printOut` (character stream) vs `sayOut` (line stream); `say` color
  palette (16 names in `Interpreter.sayColors`) + bold/italic and their
  error messages; recursion limit 1000; qualnames `Person.greet` (class)
  but plain names for function-nested functions — a **documented
  deviation** for Appendix A; `metaclass=`/class keywords and subclassing
  builtin types raise actionable messages — Appendix A/B.
- KTS types beyond `Dec`: `Builtins.ki` exposes exactly `Dec` today.
  Other Ki.Core types (Version, Grid, Duration, ...) can cross into Boa
  only as opaque host objects via `boa["x"] = ...` — chapter 14 covers
  this honestly (planned subsection: "bringing your own JVM types",
  worked example `Duration`).

## Open threads (new and carried)

- **D-suffix Dec literals** (`235.22523D`) — Daniel wants this;
  language-design conversation required before code (lexer change,
  `ki_syntax`-gated, `d` vs `D` undecided). Logged, not started.
- **CLASS_SCOPE pins in CapabilitiesSpec** — shelved by choice; the spec
  currently has zero CLASS_SCOPE coverage (why this session needed manual
  probes). Two Gauge tests; CapabilitiesSpec.kt is in hand. Also fold in
  the redundant ClassesSpec pin idea (dropped as separate item).
- **f-string boundary mapping** — probe set to find what still errors,
  then sharpen §5.6/Appendix B.
- Carried from the closure doc, unchanged: exec-boundary crash safety
  (item 6, highest), misplaced-`else`-after-`when` diagnostic, `%`-
  formatting, phase-2 string caching, `__class__`, augmented-assignment
  message symbols, complex (pending test ready).

## Conventions locked this session

- **Probe format** (after two rounds lost to paste artifacts): every
  probe states *Where* (REPL prompt / file / ScriptApp), *Type exactly
  this* (code only — no `→`, no expected value on the same line), and
  *Expected* separately. Prefer self-contained files over REPL sessions
  when state could contaminate (the CLASS_SCOPE lesson).
- Multi-part answers from Daniel may interleave with numbered lists —
  confirm the mapping when ambiguous, briefly.
- Guide impact of code changes lands in the same session the change is
  confirmed (e.g., §4.4's conversion-overflow paragraph).
- All prior working agreements from `BoaRules-design.md` carry: design
  before code, action line first, complete files, one at a time, compile
  confirmation, semantic-marker verification, tests ship with code,
  probe-confirmed bounded defects get fixed immediately, no hacks.

## Remaining chapters, with sources to attach per chapter

Attach at session start: **current `BoaGuide.md`**, this document, and
batch 1 below. Later batches on request (~4 files/message), only when the
chapter being written needs them.

1. **Ch 6 Collections** — Values.kt (BoaTuple/BoaDict/BoaSet/BoaRange),
   Methods.kt (list/dict/set/tuple/range tables), Ops.kt (getItem/
   slicing/contains/augmented), **current Node.kt**, plus any
   list/collection specs (e.g. ListsSpec/CollectionsSpec if they exist —
   Daniel names them). Covers `+=` aliasing, range laziness, `..`/`..<`
   literals, unpacking (newly implemented).
2. **Ch 7 Flow control** — **current FlowControlSpec.kt**, WhenSpec.kt
   (updated version with the inline pin), WhenMatchesSpec.kt, Node.kt.
   Must state: `else` goes *inside* the `when` block; no inline `when`.
3. **Ch 8 Functions** — Interpreter.kt (in hand), Node.kt,
   **ParamEnforcementSpec.kt and VariablesAndTypingSpec.kt (never
   uploaded)**, lambda/scoping specs if separate.
4. **Ch 9 Classes** — Classes.kt, ClassBasesSpec.kt (in hand),
   **ClassesSpec.kt (never uploaded)**, BoaClasses-C1-design.md.
5. **Ch 10 say** — Interpreter.kt execSay (in hand; palette enumerated).
6. **Ch 11 Rules** — BoaRules-design.md (in hand), ParamEnforcementSpec.
7. **Ch 12 Builtins reference** — Builtins.kt (in hand; read fully).
8. **Ch 13 Errors** — BoaError.kt (in hand) + message register notes.
9. **Ch 14 Embedding** — Interpreter.kt, Interop.kt, Input.kt (in hand).
10. **Appendix A Deviations** — BoaReview-closure.md (in hand) + this
    session's additions (qualname deviation; hash-values note already
    placed in §3.5).
11. **Appendix B Not yet implemented** — closure doc's open threads +
    this session's precision on unpacking, `format`/`encode`, complex,
    imports, `del`, f-string boundary.

## After the guide

Unchanged: the KS review/improvement cycle, and exec-boundary crash
safety slotted at Daniel's call.