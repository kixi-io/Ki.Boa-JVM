# Next-Session Kickoff: The Boa Language & Library Guide

*Paste or upload this as the first message of the next session. It is
self-contained: everything Claude needs is stated here or in the project
Context documents it names.*

---

## The task

Write the comprehensive **Boa Language & Library Guide** — the definitive
user-facing document for Boa. Audience: Boa and LabNexus users, primarily
scientists who know some Python. The register is **accessible but
complete**: a reader new to Boa can start at the top and learn the language,
while the later chapters and appendices cover every feature including the
complex ones (rules, capabilities, `when` expressions, code-point string
semantics, Dec, embedding). Nothing in the language may be undocumented.

Working defaults (override at session start if desired):
- One document, `BoaGuide.md`, delivered **section by section** — the same
  one-delivery-at-a-time cadence as code, with Daniel's review between
  sections instead of compile confirmation. Complete-file redeliveries when
  a section is revised.
- Every behavioral claim must be true of the *current* tree. The specs are
  the ground truth — they read as transcripts — and CPython 3.12.3 remains
  the oracle for compatibility claims. When the guide asserts a behavior
  not already pinned by a spec, verify it against the sources (or flag it)
  rather than asserting from memory.
- Examples throughout, in transcript style (`>>>` REPL form), favoring the
  scientist-reader: measurements, units, data cleanup — not fizzbuzz.
- Terminology: "cross-check suite(s)"; the words battery/batteries are
  retired. "when structure" = statement or expression collectively.

## Proposed structure (adjust with Daniel before writing)

1. **Welcome & first steps** — what Boa is (Python-superset scripting for
   the Ki universe / LabNexus), the REPL via `boar.sh`/`boar.bat`,
   multi-line blocks, `exit`.
2. **The Python compatibility promise** — the subset guarantee,
   capabilities & pragmas (`# boa: python`, `full`, feature lists — source:
   `Capabilities.kt`), what "byte-exact with CPython 3.12" means.
3. **Values & types** — None/bool/int (arbitrary precision)/float/str/Dec;
   truthiness; equality vs identity; numeric unification (`1 == 1.0 ==
   True`, dict-key collapse).
4. **Numbers** — operators incl. `//`/`%` floor semantics, `**`,
   correctly-rounded `/`, ZeroDivision/Overflow errors, Dec arithmetic and
   its non-mixing with float.
5. **Strings** — code-point semantics (the modern-Unicode story, accessible
   telling of `BoaStrings-design.md`), indexing/slicing, methods reference,
   `ord`/`chr`, f-strings (current, light, flagged as deepening), raw
   strings.
6. **Collections** — list/tuple/dict/set/range; methods reference;
   `+=` aliasing semantics; range laziness and literals `..`/`..<`.
7. **Flow control** — if/while/for (+else), break/continue,
   **the `when` structure** (statement and expression; all matcher kinds;
   `else` goes *inside* the block — call this out, it trips people;
   heterogeneous dispatch and `matches` fall-through).
8. **Functions** — def, params (*args/**kwargs/keyword-only), defaults
   (mutable-default behavior), lambdas, scoping
   (global/nonlocal/UnboundLocalError), recursion limit.
9. **Classes** — definitions, inheritance, C3 MRO, duplicate-base and
   inconsistent-MRO errors, bound methods, CLASS_SCOPE capability.
10. **`say`** — KS's output statement, options, the list idiom.
11. **Rules** — rule-style annotations (`age: int in 0..150`), enforcement
    order, early binding, TYPE_ENFORCEMENT gating.
12. **Builtins reference** — every builtin with signature and one example.
13. **Errors** — the exception taxonomy, reading messages, Boa-voice vs
    CPython-voice register.
14. **Embedding Boa from Kotlin** — Interpreter, Interop conversions,
    sayOut redirection (source: `Interop.kt`, `Interpreter.kt` KDocs).
15. **Appendix A: Documented deviations from CPython** — lift directly from
    `BoaReview-closure.md`'s pinned-deviations section, reworded for users.
16. **Appendix B: Not yet implemented** — complex, `%`-formatting,
    tuple-unpacking targets, del, etc., from the open-threads list.

## Sources

Already in the project Context (read these first):
`BoaReview-closure.md` (the ledger: deviations, open threads, decisions),
`BoaStrings-design.md`, `BoaRules-design.md`, `BoaClasses-C1-design.md`.

**Before starting, Daniel refreshes the project's attached files to the
current post-review versions** — the prior snapshot predates this cycle's
fixes. If a needed file isn't in the project, Daniel parcels files as chat
uploads in these batches (~4 per message, in this order, on request):

1. `Capabilities.kt`, `Boa.kt`, `Node.kt`, `BoaError.kt` — semantics
   spine: the KDocs here describe most language behavior.
2. `Builtins.kt`, `Methods.kt` — the builtins and method tables the
   reference chapters enumerate.
3. `Num.kt`, `Str.kt`, `Values.kt`, `Ops.kt`, `Classes.kt` — numeric,
   string, operator, and class semantics.
4. `WhenSpec.kt`, `FlowControlSpec.kt`, `AstralCorpusSpec.kt`,
   `WhenMatchesSpec.kt` — transcript ground truth for chapters 5–7.
5. `TrueDivisionSpec.kt`, `CtorAritySpec.kt`, `ClassBasesSpec.kt`,
   `Interop.kt`, `Input.kt` — remaining behavior pins and embedding.

Claude requests the next batch only when the section being written needs
it, to conserve context for prose.

## Open decisions to settle at session start (defaults given)

1. Single `BoaGuide.md` vs. guide + separate reference? *Default: single
   document with reference chapters.*
2. Where it lives: repo `docs/` (versioned with the language) vs. project
   Context only? *Default: repo `docs/BoaGuide.md`, copy in Context.*
3. Does the guide document `KI_SYNTAX`-off behavior per feature inline, or
   only in chapter 2? *Default: inline one-liners ("under `# boa: python`
   this is a SyntaxError"), full story in chapter 2.*

## After the guide

The KS review/improvement cycle begins — same shape as Boa's: full critical
review, fixes with paired cross-check suites, closure document. The one Boa
code item deliberately still open (exec-boundary crash safety,
`BoaReview-closure.md` item 6) can be slotted before or after the guide at
Daniel's call.
