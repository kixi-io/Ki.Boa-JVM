# Boa Rule-Style Annotations — R1 in progress

Record of the rule-style annotation slice in Ki.Boa-JVM (`age: int in 0..150`),
plus the closing of the `Py.typeName` thread that preceded it. Written mid-slice:
**steps 1–3 of 10 are implemented, compiled, and green**; steps 4–10 are
specified below in enough detail to be executed without re-deriving anything.

Companion to `BoaClasses-C1-design.md`, which remains current for classes.

---

## Status

| File | State |
|---|---|
| `Values.kt` | ✅ `Py.typeName` arms for `BoaInstance` / `BoaMethod` |
| `Methods.kt` | ✅ bound-method attribute-read delegation + KDoc |
| `ClassesSpec.kt` | ✅ 11 new tests, "Type names in error messages" |
| `boar.bat` | ⏳ written, **untestable on macOS** — awaiting Cal |
| `Node.kt` | ✅ `MatcherKind.CMP`, `WhenMatcher.cmpOp`, `TypeRule` |
| `Evaluator.kt` | ✅ `MatcherKind.CMP` arm in `matcherHits` |
| `Classes.kt` | ✅ `BoaRule` |
| `Evaluator.kt` (2nd pass) | ⬜ step 4 — `is TypeRule ->` arm |
| `Parser.kt` | ⬜ step 5 — `annotationExpr()` |
| `Interpreter.kt` | ⬜ step 6 — rule enforcement + wording sweep |
| `ParamEnforcementSpec.kt` | ⬜ step 7 — 9 rewordings + rule tests |
| `VariablesAndTypingSpec.kt` | ⬜ step 8 — 2 rewordings |
| `FlowControlSpec.kt` | ⬜ step 9 — 1 rewording + "batteries" → "cross-check suites" |
| `ClassesSpec.kt` (2nd pass) | ⬜ step 10 — 1 rewording |

Suite after step 3: **405 tests, zero failures** (394 + 11).

**Steps 6–10 are an atomic group.** The build goes red at step 6 and returns to
green at step 10. Steps 4 and 5 keep it green throughout, since nothing
constructs a `TypeRule` until the parser produces one.

---

## Preceding work: `Py.typeName` (C1 open thread 1) — closed

`Py.typeName` reported JVM class names (`'BoaInstance'`, `'BoaMethod'`) for the
class model. Two arms fixed it:

```kotlin
is BoaInstance -> v.cls.name
is BoaMethod -> "method"
```

**`BoaClass` deliberately has no arm** — a class *is* a type and `type(Person)`
is `type`, correct until metaclasses exist. Were one ever added it would have to
precede `is BoaType`, since a `when` matches in order.

Pinned against CPython 3.12.3: an instance reports its class's **plain** name, so
a nested class is `'B'` and never `'A.B'` — CPython's error path reads `tp_name`,
while the dotted form belongs to reprs. All **28 downstream message sites** across
`Ops.kt`, `Builtins.kt`, `Interpreter.kt` and `Methods.kt` became byte-exact with
no edit, because each already carried the quoting idiom CPython uses at that site
(`'Person'`, `"Person"`, and bare `Person` all occur).

**One defect found by probing and fixed** (not documented — see working
agreements): `alice.greet.foo` reported `'method' object has no attribute 'foo'`
where CPython reports `'function' ...`, because CPython's method objects proxy
attribute *reads* to the underlying function. One line in `Methods.getAttr`:

```kotlin
if (receiver is BoaMethod) return getAttr(receiver.func, name, pos)
```

Writes still report `method` — that asymmetry is CPython's, not Boa's. `__func__`
and `__self__` are the only names a method answers for itself; they wait on
function attributes generally (`__name__`, `__qualname__`, `__doc__`), which no
receiver supports yet, and get intercepted above the delegation when they land.

---

## Decisions locked

| Topic | Decision |
|---|---|
| Grammar (F1) | A dedicated `annotationExpr()` production, not shape-recognition of a parsed `Compare`. Decisive reason: `matches` is not an expression operator anywhere, so `str matches r"\w+"` is unspellable under shape-recognition — a hard ceiling, not extra work. |
| Comparison constraints | Included, in the same suffix grammar. Reuses `Parser.cmpOpOrNull()`. |
| Runtime value (F2) | `BoaRule : BoaType`. Every enforcement path already routes through `BoaType.matches`, so rules work in variables, params, returns, `isinstance` and `when … is` with no new plumbing — the same property that made `BoaClass` free. |
| Binding time (F3) | **Early.** The constraint operand is evaluated once, when the annotation is, and the rule holds a *value*. A rule is therefore self-contained and matches without an environment. Consequence: `x: str in allowed` captures `allowed` as it was, like a parameter default. |
| Matcher kinds (F4) | `in`, `not in`, `matches`, and the six comparisons. `is` / `is not` are redundant with the base-type slot and are not produced. |
| Rendering (F7) | From the **evaluated** operand, so a constraint written against a variable shows the values actually checked. Unit-step ranges render back to `a..b` form; `0..<150` therefore renders `0..149` — an equivalent span, not the original spelling. |
| Constraint count | **One per annotation.** Multiples need a conjunction spelling, and comma cannot be it: comma means *or* between `when` matchers and would read backwards. `and` is the natural extension later. |
| Subset gate (F6) | The constraint suffix is gated on `BoaFeature.KI_SYNTAX`. Under `# boa: python`, `x: int in 0..150` stays an ordinary expression annotation that CPython evaluates and discards. This is the one place an obvious implementation silently breaks the strict-subset guarantee. |
| Check order | `base.matches(v)` **before** the constraint. Guarantees a `matches` constraint sees a `str` when its base is `str`, and lets the interpreter distinguish the two failure modes. |
| `matches` on a non-`str` | Fails the constraint; does not raise. Only reachable with a base looser than `str` (`x: object matches r"\d+"`). Raising would turn a constraint violation into a different error class. |
| Regex compilation | At annotation time, so a malformed pattern is reported where it was written. A non-`str` pattern raises `'matches' pattern must be str, not 'int'`. |
| `parameter` → `param` | Swept through **all** enforcement messages, type failures included. Half-sweeping would make the same feature speak two vocabularies depending on which check failed. |
| Register | **Boa speaks in contractions; CPython doesn't.** Boa's own messages use `can't` / `doesn't`. Every message with a CPython counterpart stays byte-exact, which means `cannot`. Deliberate and load-bearing: the contraction tells you Boa is talking, not relaying Python. **Do not normalize it.** |

---

## Grammar

```
annotation: ternary [ constraint ]
constraint: ('in' | 'not' 'in' | 'matches' | CMPOP) rangeExpr     # KI_SYNTAX only
```

The operand is **`rangeExpr()`, not `ternary()`** — deliberately tighter than
`when` matchers use. `rangeExpr` is the level `comparison()` feeds its
comparators, so `int in 0..150` works while `int > 0 and flag` stops at `and`
and becomes a clean parse error instead of silently swallowing the conjunction.

Two call sites swap `ternary()` → `annotationExpr()`: `paramAnnotation()`
(~Parser.kt:350) and the `AnnAssign` branch (~Parser.kt:785). The `-> returns`
annotation (~Parser.kt:182) should swap too.

---

## Messages — the complete locked set

| Failure | Message |
|---|---|
| variable, constraint | `200 violates 'age: int in 0..150'` |
| param, constraint | `200 violates param 'age: int in 0..150' of set_age()` |
| default, constraint | `default 200 violates param 'age: int in 0..150' of f()` |
| return, constraint | `200 violates return constraint: f() -> int in 0..150` |
| variable, type | `can't assign value of type 'str' to variable 'age: int'` |
| param, type | `can't pass value of type 'str' to param 'x: int' of double()` |
| default, type | `default value of type 'str' doesn't satisfy param 'x: int' of f()` |
| return, type | `can't return value of type 'str' from f() -> int` |

The value is rendered with `Py.repr`, so a string shows as `'oops' violates …`.
Distinguishing the two failure modes is a single test at each site:

```kotlin
if (t is BoaRule && t.base.matches(v)) /* constraint failed */ else /* type failed */
```

---

## Changed during implementation

1. **Adding a member to `MatcherKind` broke the build.** An enum addition is
   *not* additive in Kotlin: `Evaluator.matcherHits`'s exhaustive `when` failed
   to compile. `Evaluator.kt` was promoted from step 3 to step 2 to restore
   green, costing one extra round. `Parser.kt`'s `when` over `MatcherKind` has
   an `else` (line 645) and was unaffected. **Lesson recorded in the working
   agreements:** before claiming a change keeps the suite green, check for
   exhaustive `when`s over any enum being extended.
2. **`MatcherKind.CMP` was implemented in `matcherHits`, not stubbed.** The
   `when` grammar does not produce it yet, but this is its correct meaning in
   matcher position too, so wiring `when x: > 5:` later is a parser change
   alone. A stub would have been a shim with no endpoint.
3. **Rule constraints cannot route through `Evaluator.matcherHits`.** An earlier
   design note implied they would; early binding (F3) makes it impossible, since
   `matcherHits` evaluates `Node`s against an environment while a rule holds a
   value. The shared assets are `MatcherKind` and the parser's suffix reader;
   the dispatch is ~8 lines in `BoaRule` calling the same `Ops` helpers.
   Deliberate duplication, commented at both ends.
4. **`WhenMatcher.cmpOp` is a defaulted third field**, so every existing
   construction site in `Parser.kt` compiles untouched.
5. **A `BoaRule` cannot currently escape into user space**, since `TypeRule` is
   produced only in annotation position. `Py.repr`'s `is BoaType` arm would
   render one as `<class 'int in 0..150'>`, which is odd but unreachable. No
   plumbing added; recorded so it stays a decision.

---

## Remaining steps, specified

**Step 4 — `Evaluator.kt`, `is TypeRule ->` arm.** Evaluate `node.type`, require
a `BoaType` (`annotations must be types, not '…'` — the existing message),
evaluate `node.constraint.expr` to a value, construct
`BoaRule(base, kind, cmpOp, operand)`. Placed in `eval`'s `when`.

**Step 5 — `Parser.kt`, `annotationExpr()`.** Per the grammar above. Reuses
`cmpOpOrNull()` and the `in` / `not in` / `matches` detection lifted from
`whenMatcher()` (618–648). Gate on the parser's existing `kiSyntax` flag, the
same one `rangeExpr()` uses.

**Step 6 — `Interpreter.kt`.** Constraint-failure messages at four sites
(`assign` ~154, `assignAnnotated` ~174, the def-time default check ~496, the
entry check ~586, `checkedReturn` ~626), plus the `parameter` → `param` and
`cannot` → `can't` sweep.

**Steps 7–10 — the spec files.** 13 expectations reworded, inventoried:
`ParamEnforcementSpec.kt` 9, `VariablesAndTypingSpec.kt` 2 (lines 51, 59 — note
these assert via `render()`, so the `TypeError: ` prefix must be kept),
`FlowControlSpec.kt` 1 (line 131), `ClassesSpec.kt` 1 (in the new type-names
context). New rule tests belong in `ParamEnforcementSpec.kt`.

---

## Working agreements

Carried forward from C1, plus two added this session.

- Design before code; present forks and get explicit approval.
- **Action first, one line, then stop.** Every delivery opens with what to do —
  "replace `X.kt`, nothing else." Nothing after that line is an instruction.
- **Tag all non-action code.** Any code block that isn't the deliverable gets an
  explicit label: *What changed inside it*, *Illustration*, *Oracle output*,
  *For reference*. Untagged code means "this is the deliverable."
- **When a probe surfaces a defect with a bounded fix, fix it.** Documenting a
  fixable defect is not a deliverable — it is a bug with a paragraph attached,
  and the paragraph makes it *harder* to find later, because the file now reads
  as though someone considered it and chose it. If the fix is genuinely out of
  scope, say so explicitly and get a decision.
- Complete files only — every delivery is a drop-in replacement, never a diff or
  snippet. Name the file path at the top.
- One file at a time; wait for a compile confirmation before the next.
- **A delivery is unapplied until explicitly confirmed saved or compiled.**
- **Verify deliveries by semantic markers, not line counts.** Grep for the
  feature lines the file must carry, before presenting and after applying.
- Additive by default; any edit touching existing or shared code is called out
  and confirmed first. **Note that extending an enum is not additive** — check
  for exhaustive `when`s over it.
- Never assert a fix works without Dan confirming it compiles and runs.
- Read the available files before asking a question they would answer.
- No hacks, no workarounds, no interim shims. Fix the real thing.
- CPython behavior is pinned via oracle scripts before implementation.
- All shell automation in `python3`, never Perl. Every command runs from the
  repo root. Test suites are **cross-check suites**, never "batteries".
- Line counts quoted are newline counts (`wc -l`); IntelliJ shows one more.
- Claude handles all file manipulation and automation rather than providing
  shell commands to run manually — except where the repo itself is needed
  (git history, Windows testing), which must be stated plainly.
- **Claude should proactively flag any questions, comments, suggestions, or
  files it needs.**

---

## Open threads

Dan's priority order, as of this session:

1. **`boar.bat`** — written, awaiting Cal's Windows run. Two unknowns: whether
   `gradlew.bat` is committed, and whether the `javaPath` Gradle task works on
   Windows. A `.gitattributes` entry (`*.bat text eol=crlf`) was considered and
   deferred; `gradlew.bat` works without one because Git for Windows defaults
   `core.autocrlf=true`, which is a property of the machine, not the repo.
2. **Rule-style annotations** — this document, steps 4–10.
3. **E1 piece 3** — the `File "x.boa", line 7` + caret renderer. `locatedChunks`
   plumbing is done and pinned. Blocked on the REPL main and file runner being
   uploaded; **there is no file called `Run.kt`** — the REPL launches via
   `boar.sh`, and the piece-3 targets are known only by role.
4. **Oracle corpora for classes** — needs a *new* `gen_class_random.py` (class
   graphs, MRO diamonds, dispatch precedence), written fresh against
   `harness/oracle.py`, which is uploaded and defines the `#===` format.
   `harness/gen_attr_random.py` is empty in the working tree; it exists in
   commit `c990ace` and may be recoverable, but it is the wrong template for
   class corpora regardless.
5. **`io.kixi.boa.expr` → `lang`** rename.
6. **The manifest, and the 4a/4b split** — language-surface design vs.
   implementation-source layout. Dan wants to discuss the language-designer vs.
   language-user distinction.

Deferred from C1 and still open: type-level attribute access on builtin types,
data-descriptor precedence (C5), `__getattr__`/`__setattr__` hooks (C6),
bound-method `__func__`/`__self__`, `__format__` for instances (C4), `super()`
(C2), and the `Py.repr` rendering of a `BoaRule` should one ever escape.