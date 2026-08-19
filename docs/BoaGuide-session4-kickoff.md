# Next-Session Kickoff: The Boa Language & Library Guide — Session 4

*Paste or upload this as the first message of the next session, alongside
the current `BoaGuide.md` and batch 1 below. Self-contained: state,
sources, and conventions are all stated here or in the named files.*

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

## State

Chapters 1–5 COMPLETE and verified (~1,090 lines) — see the session-3
kickoff's chapter summaries; nothing in them changed. **Session 3 was a
code session**: instead of writing chapter 6 over three gaps, the gaps
were closed. Chapter 6 (Collections) now opens session 4 against a
settled runtime, with its outline already approved (below).

## Code shipped session 3 (all applied, compiled, suite green)

- **Values.kt** — public `Py.exactInt(v): BigInteger?`: bool/int direct,
  float and Dec only when integral, else null. The one `==`-style
  conversion behind range membership and the range methods.
- **Methods.kt** — `rangeMethods` table: `index`/`count`, qualified
  METH_O arity (`range.count() takes exactly one argument (2 given)`),
  `==`-semantics via `exactInt`, O(1) index as `(v − start) / step`.
  `index` misses split by type (see oracle register). `tableFor` routes
  `BoaRange`; attribute writes now say "'range' object attribute 'index'
  is read-only". `dictMergeFrom` went `private` → `internal` (dict `|=`
  reuse).
- **Ops.kt** — `rangeContains` converged onto `Py.exactInt` (−8 lines,
  behavior identical): membership and the methods cannot drift.
- **Interpreter.kt** — `augmented()` gained in-place arms. Set
  `|=`/`&=`/`-=`/`^=` mutate the receiver (alias-visible), require a set
  operand, raise with the *augmented* symbol. `^=` takes both snapshots
  before either mutation (`s ^= s` → `set()`). Dict `|=` calls
  `Methods.dictMergeFrom` unconditionally — update's errors propagate
  (no operator fallback; see oracle register). Everything else falls
  through to binary-and-rebind (tuple/str `+=` correct).
- **Parser.kt** — comprehensions, all three kinds, parser-only: desugar
  to `Call(Lambda(<hidden def>), [outermost iterable])` — CPython's own
  model (`<listcomp>`/`<setcomp>`/`<dictcomp>`, argument `.0`). Hidden
  names `<acc>`/`<iter>`/`<key>`/`<value>` are unmintable from source.
  Dict comps stage key/value through temps for key-then-value order.
  Clause iterables/conditions parse at `or()` level. Tuple targets
  reject with `forStmt`'s exact deferral message so both lift together.
  `braceDisplay` gained a `pos` param; `itemList` an optional pre-parsed
  `first`.
- **ComprehensionsSpec.kt** (new, 18 tests) — the three kinds, clause
  chains, the scope pins (no leak; eager outermost via `[x for x in x]`;
  closures; UnboundLocalError), key-then-value order, composition
  (f-strings, `1..4` literals, `# boa: python`), both error pins.
- **AttrMethodsSpec.kt** (+5 tests → 28) — range methods incl. both miss
  messages and the read-only split; set in-place aliasing + operator
  symbols; dict `|=` across every update-shaped source incl. a live
  `items()` view; the rebind-vs-in-place fall-through pin.

**Test ledger: 504 passed + 1 pending (complex) = 505** (was 482:
+18 comprehensions, +5 attr/methods).

## Oracle register — verified this session, do not re-derive

All CPython 3.12.3, interactive prompt, verbatim:

- `range(10).index(20)` → `ValueError: 20 is not in range`;
  **but** `range(10).index(20.5)` and `range(10).index('a')` →
  `ValueError: sequence.index(x): x not in sequence`. Two implementation
  paths: exact ints/bools miss on the O(1) fast path (formats the value),
  everything else misses in the generic sequence scan. Hits are
  `==`-based either way (`range(10).index(2.0)` → `2`).
- `range(5).count(1, 2)` → `TypeError: range.count() takes exactly one
  argument (2 given)`; `range(5).index()` → same shape, `(0 given)`.
  Qualified names; no start/stop parameters (unlike `list.index`).
- `range(5).index = 1` → `AttributeError: 'range' object attribute
  'index' is read-only`.
- `s |= [1, 2]` → `TypeError: unsupported operand type(s) for |=: 'set'
  and 'list'`; `s -= 'ab'` → same shape with `-=`. In-place set
  operators require sets and name the augmented symbol; the named
  methods (`update`, ...) accept any iterable — CPython's asymmetry.
- `d |= [('a', 1)]` works (PEP 584: `|=` accepts what `update` accepts);
  `d |= 5` → `TypeError: 'int' object is not iterable` — **not** an
  unsupported-operand error: `__ior__` propagates update's own errors,
  no operator-protocol fallback. `d |= [1]` → `TypeError: cannot convert
  dictionary update sequence element #0 to a sequence`.
- Comprehension semantics spot-confirmed: `x = [1, 2]; [x for x in x]`
  → `[1, 2]` (eager outermost, enclosing scope); `{k % 2: k for k in
  range(4)}` → `{0: 2, 1: 3}`; `[i * 10 + j for i in range(3) for j in
  range(i)]` → `[10, 20, 21]`; `[x if x > 1 else -x for x in [0, 1, 2,
  3]]` → `[0, -1, 2, 3]`.

**Session-3 scorecard: eleven template-derived expectations checked, two
wrong (both fixed same-session).** Lesson, now demonstrated twice:
CPython messages must be oracle'd per-case, never extrapolated from a
sibling case — its C implementations split paths invisibly.

## Chapter 6 outline (approved, amended)

Sections as approved in session 3, with the session's code reflected:

1. **6.1 The collection zoo** — five types, mutability/hashability table,
   §3.5 pointer. The comprehensions honesty note is DELETED — replaced by
   a forward pointer to the new §6.7.
2. **6.2 Lists** — 11 methods grouped; `sort` depth (stable, `<`-only,
   `key=`/`reverse=`); aliasing: `+=`/`*=` mutate in place vs rebind;
   slice assignment still raises (Appendix B).
3. **6.3 Tuples** — immutability, `(x,)`, hashability; **unpacking**
   (RHS-first, nested, exact errors); starred and for-tuple targets
   deferred, workaround shown.
4. **6.4 Dicts** — order, KeyError-repr, 10 methods, views (live,
   equality rules), `|` merge AND `|=` in-place (update contract, oracle
   errors); no `del` → `d.pop(k)`.
5. **6.5 Sets** — literals, 13 methods, operators-require-sets vs
   methods-take-iterables, in-place operators with alias transcripts,
   subset ordering; insertion-order refinement (Appendix A note).
6. **6.6 range and the Boa range literals** — laziness phrased as
   memory, not output: "a range stores three numbers, not its elements;
   values are produced one at a time as you iterate" (instant
   `10**12 in range(10**18)` demo). `index`/`count` with the two-path
   miss messages. `..`/`..<`.
7. **6.7 Comprehensions** (NEW) — all three kinds, clause chains,
   scoping story (no leak, eager outermost, closures), the sorted-with-
   lambda comparison idiom (Daniel's `sorted_students` example), genexp
   deferral note.
8. **6.8 Cross-cutting machinery** — `in` (identity shortcut: `nan in
   [nan]`), lexicographic comparison, iteration protocol, single-pass
   iterators, constructors and `len`/`sorted`/`min`/`max`/`sum`.

## Batch 1 — attach at session start

Current `BoaGuide.md`, this document, plus: **Values.kt, Methods.kt,
Ops.kt, ComprehensionsSpec.kt** (all session-3 versions). Second batch
on request when writing §6.4–6.8: **AttrMethodsSpec.kt, Interpreter.kt,
Parser.kt, Builtins.kt, FlowControlSpec.kt** (specs outrank prose
recall; the guide quotes their transcripts).

## Open threads (new and carried)

- **Generator expressions** — named follow-up slice (needs suspended
  execution; not fakeable eagerly without lying about infinite sources).
- **Tuple targets** (`for k, v in ...`, comprehension clauses, starred
  `a, *rest`) — one coupled lift; both sites share the deferral message.
- **General augmented-symbol thread** — non-collection fall-through
  still reports the base symbol (`x //= 'a'` → `//`); bounded change,
  Daniel's call on scheduling.
- **D-suffix Dec literals** (`235.22523D`) — design conversation before
  code (lexer, `ki_syntax`-gated, `d` vs `D` undecided).
- Carried unchanged: CLASS_SCOPE pins in CapabilitiesSpec (shelved by
  choice); f-string boundary mapping; closure-doc items (exec-boundary
  crash safety highest); misplaced-`else`-after-`when` diagnostic;
  `%`-formatting; phase-2 string caching; `__class__`; complex (pending
  test ready).

## Conventions locked (all carry)

Everything from the session-3 kickoff, plus: **oracle per-case, never by
template** (see scorecard); shrinking files get full line accounting in
the delivery notes before Daniel asks; paired code+spec fixes ship
together with the batching justification stated; "full suite" =
`./gradlew test`, and a delivery is unapplied until explicitly confirmed.

## After the guide

Unchanged: the KS review/improvement cycle, and exec-boundary crash
safety slotted at Daniel's call.
