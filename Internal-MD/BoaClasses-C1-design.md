# Boa Classes — C1 Complete

Record of the first classes slice in Ki.Boa-JVM: what shipped, what changed during
implementation and why, and what the next sessions pick up. C1 is **implemented,
compiled, and tested** — `person.boa` runs as written. Session 3 additionally
shipped E1 pieces 1–2 (located chunks) and parameter/return annotation
enforcement. Session 4 confirmed the `Py.typeName` class-model polish landed
and green, and re-pinned two spec assertions that had drifted from the locked
enforcement-message register.

> **On the sections below.** Unlike earlier revisions, every per-area section
> describes the code **as shipped** — there is no "supersedes" layering. The
> superseded `BoaType.call` sketch in an earlier revision was mistaken for the
> plan mid-session and cost real time; history now lives only in *Changed during
> implementation*, and the body is always current.

---

## Status

| File | State |
|---|---|
| `Token.kt` | ✅ (session 3: `pos` redocumented as a chunk offset) |
| `Lexer.kt` | ✅ (already mapped `class` → `CLASS`; no C1 change needed) |
| `Node.kt` | ✅ (session 3: `Attribute` KDoc updated post-C1) |
| `Capabilities.kt` | ✅ |
| `Classes.kt` *(new)* | ✅ |
| `Builtins.kt` | ✅ |
| `Methods.kt` | ✅ (including the post-C1 `builtinAttrError` cleanup) |
| `Parser.kt` | ✅ |
| `Input.kt` | ✅ (R1 + session 3's `locatedChunks`) |
| `Values.kt` | ✅ (`qualname`, `Py.eq` `BoaMethod` fix, enforcement fields; session 4: class-model `typeName` arms confirmed) |
| `Interpreter.kt` | ✅ (classes + session 3's enforcement) |
| `Evaluator.kt` | ✅ |
| `ClassesSpec.kt` *(new)* | ✅ green (session 4: one assertion re-pinned to the locked register — see *Changed*, item 21) |
| `LocatedChunksSpec.kt` *(new)* | ✅ 13 tests, green |
| `ParamEnforcementSpec.kt` *(new)* | ✅ 17 tests, green |
| `FunctionSpec.kt` | ✅ rule-annotation test re-pinned (see *Changed*, item 18) |
| `FlowControlSpec.kt` | ✅ (session 4: loop-var enforcement assertion re-pinned — see *Changed*, item 21) |

Full suite after session 3: **394 tests, zero failures.**
Full suite after session 4: **all green** — two register-drift assertions fixed,
no tests added. (The exact total wasn't captured this session; the doc and the
rules-slice record disagree — 394 vs 415 — and the next run should note the
number from `build/reports/tests/test/index.html` to settle it.)

---

## Changed during implementation

Historical log, all sessions, each entry carrying its rationale so the reasoning
survives the conversations.

**Session 1 (design + first files):**

1. **Construction stays in `Evaluator.invokeCallee`; `BoaType` gets no `call`
   member.** `BoaCall` is positional-only, while `Person(name="Alice")` must reach
   `__init__` with keywords. `functionCaller` and full kwargs are already in hand
   in `invokeCallee`.
2. **C3 linearization pulled forward from C2 into C1.** Depth-first agrees with C3
   for single inheritance but fails *silently* on diamonds by calling the wrong
   override. ~25 lines in `Classes.kt`. (`super()` remains C2.)
3. **The new types live in `Classes.kt`, not `Values.kt`.** `BoaClass`,
   `BoaInstance`, `BoaMethod` are mutually inseparable and indifferent to the value
   zoo; CPython draws the same seam (`typeobject.c` vs `listobject.c`).
4. **`Values.kt` off the critical path via self-contained `toString()`s** —
   `Py.repr`'s `else -> v.toString()` fallback makes correct reprs free. (Never
   delegate to `Py.repr` from a `toString()`: infinite recursion via that same
   fallback.)

**Session 2 (implementation to green):**

5. **The class dict is the class-body frame's *live* map, not a copy.** Under
   `CLASS_SCOPE`, methods close over the class-body frame; if the class dict were
   a snapshot, `Person.limit = 20` (or `setattr`/`delattr`) would update attribute
   access while bare-name reads inside methods saw def-time values forever. One
   map (`Environment.varsMap()`) keeps the class namespace and the enclosing-scope
   view a single thing. Pinned by ClassesSpec's "the class dict is the live scope".
6. **`Environment` gained `qualnamePrefix` alongside `opaqueToClosures`.** Class
   frames carry `"Person"` (chaining to `"A.B"` for nesting); `defineFunction`
   builds `Person.greet` from it. Prefix-at-definition rather than
   stamp-at-class-build, because stamping would mis-rename a module-level `f`
   merely *assigned* into a class body (`class A: g = f`), which CPython does not.
7. **The Lambda branch got the same treatment as `def`** — closure from
   `env.closureBase`, qualname from the prefix. Not cosmetic: without it, a lambda
   in a class body under `# boa: python` captures the class frame and reads the
   class attribute where CPython reads the global, breaking the subset guarantee.
8. **`calleeDesc` needs no `BoaClass` case** — `is BoaType -> "${f.name}()"`
   already renders `Person()`. It did gain `is BoaMethod` and switched
   `BoaFunction` to qualname (CPython 3.10+).
9. **Base validation trades CPython behavior for actionable messages** (see
   *Decisions locked*). Builtin-type bases and non-class bases are rejected
   clearly rather than reproducing CPython's metaclass-path confusion.
10. **`BoaClass.OBJECT` is guarded immutable.** It is a JVM-wide singleton shared
    by every interpreter; a write to it would leak state across scripts — across
    *Runs* in an embedding host. CPython forbids the same thing
    (`cannot set 'x' attribute of immutable type 'object'`).
11. **A `METHOD` type object was added** (`type(alice.greet)` → `<class 'method'>`
    per the repr table) — without it `typeOf` fell through to the ad-hoc branch.
12. **`setAttrError` retired in two steps (Option A).** `setAttr`/`delAttr` were
    added beside it first (so the trio compiled and checkpointed before Parser/
    Interpreter work), the Interpreter switched its call site, and a final
    cleanup demoted it to `private fun builtinAttrError` — still the single home
    of the read-only / no-attribute / `readonly attribute` messages, delegated to
    by both `setAttr` and `delAttr`.
13. **`Parser.kt`'s inline call-argument block became `callArguments()`** — the
    one non-additive touch, logic byte-identical, shared by call sites and
    `classdef` bases so both keep one grammar and one set of ordering errors.
14. **`Py.eq` gained `a is BoaMethod && b is BoaMethod -> a == b`.** Found by
    ClassesSpec on its first run: `BoaMethod.equals` existed but `==` fell into
    the identity fallback, so `p.greet == p.greet` was `False`. `Py.hash` already
    fell back to `hashCode()`, so hashing was consistent once equality was wired.
15. **R1 shipped**: `def` and `class` in `Input.LineInfo.startsCompound`, so the
    inline one-liners (`def f(): return 1`, `class A: pass`) prompt until a blank
    line at the REPL, like CPython. REPL-only — `fileChunks` never reads
    `startsCompound`, so script execution is untouched.

**Session 3 (E1 pieces 1–2 + parameter enforcement):**

16. **E1's "non-additive signature change" dissolved.** `fileChunks` kept its
    exact signature as a one-line delegation over the new
    `Input.locatedChunks()` (chunks carrying 1-based start lines), so all
    three call sites — two of them in files never uploaded — compile
    untouched. `Token.pos` redocumented as a chunk *offset* (piece 1).
    Piece 3 (the `File "x.boa", line 7` renderer) is pure front-end work:
    `startLine` + offset-within-chunk is everything it needs.
17. **Parameter/return enforcement shipped**, per six approved decisions:
    entry checks at call time (`cannot pass value of type 'str' to parameter
    'x: int' of Person.__init__()`), annotated parameters seed the frame's
    `declared` map so body reassignment rides the existing variable
    machinery, defaults checked at def time (`default value of type 'str'
    does not satisfy parameter 'x: int' of f()`), return annotations checked
    on every exit including the implicit `None` (`cannot return value of type
    'NoneType' from f() -> int`), `*args`/`**kwargs` annotations
    evaluated-and-discarded, and the Python subset untouched. Enforcement is
    captured at the *def site* and travels with the function.
18. **Rule-style annotations collided with enforcement.** FunctionSpec's
    `def set_age(age: int in 0..150)` test assumed "enforcement comes later";
    the annotation *evaluates* to a bool, and the def-time must-be-a-type
    check (the same rule variables follow) now rejects it. Resolved by
    pinning the interim rejection in the test; rule-style annotations — a
    constraint to *honor*, not an expression to evaluate — are now a named
    future design session (open threads).
19. **The `Py.eq` `BoaMethod` fix regressed and was re-landed.** A workspace
    rollback on the assistant side silently produced an enforcement-round
    `Values.kt` without the arm, and line-count checks didn't catch it.
    Re-applied; ClassesSpec's equality test now guards it. Process fix in the
    working agreements: semantic-marker verification on every delivery.

**Session 4 (typeName polish confirmed + register drift):**

20. **`Py.typeName` class-model arms confirmed landed and green** (formerly
    open thread 1). `BoaInstance` → the class's plain name (tp_name style,
    unqualified even for nested classes — CPython says `'B'`, not `'A.B'`),
    `BoaMethod` → `"method"` (agreeing with the `METHOD` type object so
    `type(alice.greet)` and error text can never drift), and `BoaClass`
    deliberately arm-less, falling through to `"type"` — CPython-correct
    until metaclasses exist (`len(Person)` → `object of type 'type' has no
    len()`). `BoaRule` also falls through to `"type"`; unreachable in
    practice, since rules only arise in annotation position and never leak
    as expression values. All four cases verified against CPython 3.12.3
    probes. Call sites carry their own quoting, so no message string changed
    anywhere.
21. **Two spec assertions were pinning the superseded session-3 message
    register.** ClassesSpec's "enforcement messages name user classes" and
    FlowControlSpec's "annotated loop variables are enforced on every
    iteration in full mode" expected `cannot`/`parameter`; the runtime speaks
    the locked contraction register (`can't`, `param` — `cannot` is reserved
    for byte-exact CPython counterparts, and neither message has one). The
    runtime was correct; both assertions updated, one word-level change per
    file. Likely cause: the rules-slice versions of those two spec files
    never landed in the tree (the documented browser-dedup failure mode). A
    tree-wide grep for the old register
    (`cannot assign|cannot pass|cannot return|to parameter '` under
    `src/test/`) is the drift check going forward.

---

## Decisions locked

| Topic | Decision |
|---|---|
| Class/type unification | `BoaType` is `open`; `BoaClass : BoaType`. A class *is* a type, as in Python, KS and Kotlin. |
| Bound methods | `BoaMethod` in `Classes.kt`, Python reprs and identity rules (`==` true for same func + receiver, `is` always false across accesses). `BoaBoundMethod` (builtins) untouched. |
| Class dict | The class-body frame's live map — see *Changed*, item 5. |
| Dunder protocol | Full, including numeric/reflected/in-place. Split across C3–C4 for reviewability, not scope. |
| Inheritance | Multiple, C3 linearization, in C1. Inconsistent hierarchies fail at class creation with CPython's TypeError. |
| Base validation | Bases must be `BoaClass`. Builtin-type base → `inheriting from builtin type 'X' is not supported` (deviation: CPython allows; deferred). Non-class base → `base must be a class, not 'X'` (deviation: clearer than CPython's `'int' object is not callable`). Duplicate → CPython's `duplicate base class X`. |
| Qualnames | Class-frame prefix at definition time; nested classes chain (`A.B.m`). Deviations: functions nested in functions keep plain names (CPython: `outer.<locals>.inner`); no module prefix anywhere (no module system). |
| Signature enforcement | Under `TYPE_ENFORCEMENT` only, captured at the def site: entry checks, def-time default checks, body reassignment via the variable machinery, return checks on every exit. `*args`/`**kwargs` and the Python subset evaluate-and-discard. Non-type annotations rejected at the def — same rule as variables. |
| Decorators | Real `@` syntax and a real descriptor protocol (C5). No special-casing of the three names. |
| Class body scope | `BoaFeature.CLASS_SCOPE`. On in `FULL` (methods close over the class body), off in `PYTHON` (CPython-exact, via `Environment.closureBase`). |
| Attribute annotations | C1 evaluates and discards, exactly like CPython. Enforcement later, behind `TYPE_ENFORCEMENT`. |
| Repr | `<Person object at 0x...>` — no module prefix, consistent with `Evaluator.calleeDesc`. Address is the JVM identity hash; `id()` reports the same value. |
| Exceptions | Separate track after classes. `BoaClass` designed so builtin exceptions can later become classes. |

---

## As built, by area

### Grammar and `Parser.kt`

```
classdef: 'class' NAME [ '(' [arglist] ')' ] ':' suite
```

`class` was already a hard keyword in `Lexer.KEYWORDS`. `statementFull` dispatches
`CLASS` → `classDef()`, whose base list reuses `callArguments()` verbatim, so
`class A(B, C)`, `class A(*bases)` and `class A(B, metaclass=M)` all parse; keyword
arguments are carried on the node and rejected at *runtime* with an actionable
message. A class body resets **both** `loopDepth` and `funcDepth`, so `return` /
`break` directly in a class body raise CPython's exact SyntaxErrors. (Documented
deviation: `nonlocal` directly in a class body nested in a function is rejected;
CPython technically permits it, and the class-body frame could not honor it.)
`collectBindings` adds the class *name* to the enclosing scope without descending
into the body. Deliberately no scope analysis — a class body resolves names like a
module, so there is no `localNames` to compute.

### AST — `Node.kt`

`ClassDef(name, bases, keywords, body, pos)` — `bases` may contain `Starred`;
`keywords` ships now so the node shape doesn't change when metaclasses land; no
scope-analysis fields. The `Attribute` KDoc describes the post-C1 protocol.

### `Input.kt`

`LineInfo`/`Buffer` drive the REPL (R1: `def`/`class` in `startsCompound`, so
inline one-liners prompt until a blank line). `locatedChunks(lines)` returns
`LocatedChunk(src, startLine)` — the same chunking algorithm with 1-based line
tracking threaded through — and `fileChunks` is exactly
`locatedChunks(...).map { it.src }`, pinned by LocatedChunksSpec.

### `Builtins.kt`

`BoaType` is `open`: private `matcher`, `open fun matches`, protected `(name)`
constructor for subclasses that override matching. `typeOf` gained
`is BoaInstance -> v.cls` and `is BoaMethod -> METHOD`; `is BoaType -> TYPE`
already yields `type(Person)` → `<class 'type'>`. New builtins: `object`
(→ `BoaClass.OBJECT`), `getattr`, `setattr`, `hasattr`, `delattr`, `callable`,
`id`. The four attribute builtins are thin wrappers over `Methods`, so
`getattr(x, 'n')` and `x.n` are one code path. `id()` masks `identityHashCode` to
32 bits (non-negative, matches repr addresses; collision possible for distinct
objects — documented, `is` does not route through it). (`super`/`issubclass` C2;
`dir`/`vars` C6.)

### `Classes.kt`

`BoaClass : BoaType` with `bases`, `dict`, C3 `mro` (computed in the constructor —
inconsistent hierarchies raise there), `lookup`, `lookupOwner`, `isSubclassOf`,
and `OBJECT` whose `matches` returns true for everything. `BoaInstance(cls)` with a
per-instance `dict`. `BoaMethod(func, receiver, owner)` — `owner` is the *defining*
class, so inherited methods repr as `<bound method Animal.speak of <Dog ...>>`;
equality is same-function-and-same-receiver, identity never survives re-access.

### `Methods.kt`

`getAttr` resolves `BoaInstance` (instance dict, then MRO via `lookupOwner` + a
direct dict read — `lookup` can't distinguish a stored `None` from a miss;
class-found `BoaFunction`s bind into `BoaMethod`; instance-dict functions return
unbound, as CPython's descriptor-free instance dicts do) and `BoaClass` (MRO,
unbound, `type object 'Person' has no attribute 'x'` on miss) ahead of the builtin
tables. Error messages use `cls.name`, never `Py.typeName`. `setAttr` writes
instance/class dicts (`OBJECT` guarded); `delAttr` is `containsKey`-then-`remove`,
instance deletion never touches the class, and is reachable only through
`delattr()` (Boa has no `del` statement — a separate gap). Builtin receivers fall
through to the private `builtinAttrError`, whose messages CPython reuses for
deletion byte-for-byte. Instance dict always wins until descriptors (C5) — a real
deviation, not an oversight.

### `Interpreter.kt`

`Environment` gained `opaqueToClosures` + `closureBase` (the entire `CLASS_SCOPE`
feature is that one indirection), `qualnamePrefix`, `varsMap()`, and
`declareType()` (how parameter annotations arm the variable machinery).
`execClassDef`: reject keywords (`BoaUnsupported`, metaclass named specifically,
rejected before evaluation) → evaluate/validate bases with `*` unpacking, implicit
`object` supplied here so the AST records what was written → run the body in a
class frame (empty `localNames` = module-like resolution; opacity keyed off
`CLASS_SCOPE`; prefix chained) → build `BoaClass` over the live map → bind the
name normally. Class bodies never echo. `defineFunction` captures
`env.closureBase`, passes the qualname, and under enforcement captures
`paramTypes`/`returnType` and runs def-time default checks.
`callFunction`/`takesMessage` report `fn.qualname`; `callFunction` runs entry
checks over the bound slots and routes both exits through `checkedReturn`.
`assignTo`'s `Attribute` case calls `Methods.setAttr`, which also lights up
`self.n += 1` through the pre-existing AugAssign read path.

### `Evaluator.kt`

`invokeCallee` gained `is BoaMethod` (prepend receiver, delegate) and
`is BoaClass` — **ordered before `is BoaType`, which is load-bearing**: allocate
`BoaInstance`, run `__init__` from anywhere in the MRO with the instance prepended
and full kwargs; no-`__init__` classes give CPython's `Person() takes no
arguments`; `__init__` is re-dispatched through `invokeCallee` itself, so a
non-function `__init__` fails with the ordinary not-callable error; non-`None`
returns raise `__init__() should return None, not 'X'`. `__new__` is not
consulted in C1 (documented). Since the `callHook` routes through `invokeCallee`,
builtins can instantiate classes (`map(Person, xs)`) for free. The Lambda branch
uses `closureBase` + qualname (see *Changed*, item 7).

### `Values.kt`

`BoaFunction` gained `qualname` (defaulting to `name`), `paramTypes`, and
`returnType` — the latter two populated only under `TYPE_ENFORCEMENT`; its repr
reports the qualname. `Py.eq` gained the `BoaMethod` arm (guarded by ClassesSpec).
`Py.truthy`/`Py.eq`/`Py.hash` treat instances as always-truthy, identity-equal,
identity-hashed — correct Python defaults until C3's hooks.

---

## Reprs and type names

| Expression | Output |
|---|---|
| `Person` | `<class 'Person'>` |
| `type(alice)` | `<class 'Person'>` |
| `alice` | `<Person object at 0x00007f...>` |
| `alice.greet` | `<bound method Person.greet of <Person object at 0x...>>` |
| `Person.greet` | `<function Person.greet at 0x...>` |
| `type(alice.greet)` | `<class 'method'>` |
| `Py.typeName(alice)` | `Person` — the class's plain name (session 4) |

---

## Deferrals, and what each does instead

| Deferred | Current behavior |
|---|---|
| `metaclass=` and other class keywords | `NotImplementedError` (via `BoaUnsupported`); metaclass named specifically |
| Builtin-type bases (`class MyList(list)`) | `TypeError: inheriting from builtin type 'list' is not supported` |
| `__new__` | Not consulted; allocation is direct. Documented. |
| `super()` | `NameError` until C2 |
| Data-descriptor precedence | Instance dict wins |
| `__slots__` | Ignored (a plain class attribute) |
| `__getattr__` / `__setattr__` hooks | Not consulted (C6) |
| Decorators on `class` or `def` | `SyntaxError` until C5 |
| Rule-style annotations (`age: int in 0..150`) | `TypeError: annotations must be types, not 'bool'` under enforcement, pinned in FunctionSpec — see open threads |
| `*args` / `**kwargs` annotation enforcement | Evaluated and discarded (per-element enforcement is a design question) |

---

## Testing

`ClassesSpec.kt`: 44 tests in 8 contexts (definition/reprs, instances and
the attribute protocol, `__init__` calling with all four CPython error shapes,
method binding, inheritance/MRO, class-body scope both modes, qualnames, the six
builtins). Two tests carry design weight: **"diamond resolves in C3 order"** is a
C3-vs-depth-first discriminator (a DFS implementation cannot pass it), and
**"the class dict is the live scope"** pins *Changed* item 5. The strict-subset
scope test drives `Interpreter(Capabilities.PYTHON)` directly and asserts via
`getKotlin`, since `say` doesn't exist in the subset.

The spec earned its keep immediately: first run caught the `Py.eq` gap
(*Changed*, item 14) that every smoke test missed — and caught its *regression*
(*Changed*, item 19) in session 3.

Session 3 added `LocatedChunksSpec.kt` (13 tests: start lines across blocks,
trivia, and continuations, plus the `fileChunks` ≡ `locatedChunks` equivalence
guarantee) and `ParamEnforcementSpec.kt` (17 tests: entry/def-time/body/return
checks with exact messages, and the unenforced perimeter — `*args`, lambdas, and
the subset's evaluate-and-discard).

Existing cross-check corpora: green — every `AttributeError` case has a builtin
receiver, and builtins still reject attribute assignment.

**Outstanding request (unchanged, matters more than any hand-written suite):**
`harness/oracle.py` and `harness/gen_attr_random.py`, so class corpora — MRO
order, dispatch precedence, every error message — can be generated from real
CPython the way the attr corpora were.

---

## Later slices

- **C2 — inheritance.** Zero-arg and two-arg `super()`, `issubclass`, class
  attribute shadowing. (C3 linearization already landed in C1.)
- **C3 — dunders I.** `__repr__`, `__str__`, `__eq__`, `__ne__`, `__hash__`,
  `__bool__`, `__len__`, ordering, `__contains__`, `__iter__`/`__next__`,
  `__getitem__`/`__setitem__`/`__delitem__`, `__call__`.
- **C4 — dunders II.** Numeric: binary, reflected, in-place, unary, `__index__`,
  `__int__`/`__float__`/`__format__`.
- **C5 — decorators and descriptors.** `@` token, decorator lists,
  `__get__`/`__set__`/`__delete__`, `property`, `staticmethod`, `classmethod`.
- **C6 — attribute hooks.** `__getattr__`, `__setattr__`, `__getattribute__`,
  `__delattr__`, `__dict__`, `dir`, `vars`.

Then the exceptions track: `raise`, `try`/`except`/`else`/`finally`, and the
`BoaError` hierarchy exposed as Boa classes.

---

## Open threads

*(Former thread 1 — the `Py.typeName` polish — closed in session 4; see
*Changed*, item 20.)*

1. **Rule-style annotations** (`def set_age(age: int in 0..150)`) need their
   own design session: parse `type <constraint>` as a constraint to honor
   rather than an expression to evaluate, and decide how it composes with
   `TYPE_ENFORCEMENT`. The interim rejection is pinned in FunctionSpec.
2. **E1 piece 3 — the detailed error renderer** (`File "x.boa", line 7` +
   caret) in the REPL and file runner. Blocked only on those front-end files
   being uploaded; the `locatedChunks` plumbing is done and pinned.
3. **Oracle corpora for classes** — `gen_attr_random.py` turned out to have
   been committed empty (session-4 `git show` check), so nothing to recover:
   write `gen_class_random.py` fresh (MRO diamonds, dispatch precedence,
   attribute errors), reading `oracle.py` plus one existing attr corpus file
   as the format reference. Needs an attr corpus file uploaded; matters more
   than any hand-written suite. (`gen_lambda_random.py` is also empty;
   lambdas are green, so no action, recorded only.)
4. **`io.kixi.boa.expr` is misnamed.** It holds the entire runtime; `runtime`
   or `lang` would be honest. Breaks every import including LabNexus's, for
   zero functional gain. Not now; recorded so it stays a decision rather than
   an accident.
5. **The manifest, and the 4a/4b split.** Unfinished conversation: separating
   *language-surface* design (Python first, Kotlin/Swift fallback) from
   *implementation-source* layout (Kotlin conventions); Boa's eventual
   `import`/module system belongs to the first. Dan agreed with most but not
   all and wants to discuss the language-designer vs. language-user
   distinction.

---

## Working agreements

- Design before code; present forks and get explicit approval.
- Complete files only — every delivery is a drop-in replacement, never a diff or
  snippet. Name the file path at the top.
- One file at a time; wait for a compile confirmation before the next.
- **A delivery is unapplied until explicitly confirmed saved or compiled.** Never
  infer application from adjacent evidence — a REPL transcript exercising file A
  proves nothing about file B. (Two incidents in session 2; both cost a round of
  phantom debugging.)
- **Verify deliveries by semantic markers, not line counts.** Before presenting
  and after applying, grep for the feature lines the file must carry (e.g. the
  `Py.eq` `BoaMethod` arm, the seven-parameter `BoaFunction`). Line counts and
  even a clean diff against one snapshot missed a real regression in session 3;
  markers would not have. Same-named downloads also dedupe in the browser's
  Downloads folder (`Values (2).kt`), so always verify the file *after* it lands
  in the tree.
- Additive by default; any edit touching existing or shared code is called out and
  confirmed first.
- Never assert a fix works without Dan confirming it compiles and runs — Kotlin
  cannot be compiled on this side.
- Read the available files before asking a question they would answer.
- No hacks, no workarounds, no interim shims. Fix the real thing. (Two-step
  retirements with a named endpoint — `setAttrError` → `builtinAttrError` — are
  sequencing, not shims.)
- Line counts quoted from this side are newline counts (`wc -l`); IntelliJ shows
  one more for the empty final line. Off-by-one is expected, not drift.