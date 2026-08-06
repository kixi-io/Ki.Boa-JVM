# Boa Classes — C1 Complete

Record of the first classes slice in Ki.Boa-JVM: what shipped, what changed during
implementation and why, and what the next sessions pick up. C1 is **implemented,
compiled, and tested** — `person.boa` runs as written.

> **On the sections below.** Unlike earlier revisions, every per-area section
> describes the code **as shipped** — there is no "supersedes" layering. The
> superseded `BoaType.call` sketch in an earlier revision was mistaken for the
> plan mid-session and cost real time; history now lives only in *Changed during
> implementation*, and the body is always current.

---

## Status

| File | State |
|---|---|
| `Token.kt` | ✅ |
| `Lexer.kt` | ✅ (already mapped `class` → `CLASS`; no C1 change needed) |
| `Node.kt` | ✅ |
| `Capabilities.kt` | ✅ |
| `Classes.kt` *(new)* | ✅ |
| `Builtins.kt` | ✅ |
| `Methods.kt` | ✅ (including the post-C1 `builtinAttrError` cleanup) |
| `Parser.kt` | ✅ |
| `Input.kt` | ✅ (R1 folded in) |
| `Values.kt` | ✅ (`qualname` + the `Py.eq` `BoaMethod` fix) |
| `Interpreter.kt` | ✅ |
| `Evaluator.kt` | ✅ |
| `ClassesSpec.kt` *(new)* | ✅ 44 tests, green |

Full pre-existing Kotest suite: **green, zero exceptions** — the `Parser.kt`
argument-parser extraction, the `Input.kt` R1 change, and the `setAttrError`
retirement all held.

---

## Changed during implementation

Historical log, both sessions, each entry carrying its rationale so the reasoning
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
scope-analysis fields. *(Outstanding: the `Attribute` KDoc still says settable
attributes await classes — see open threads.)*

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
feature is that one indirection), `qualnamePrefix`, and `varsMap()`.
`execClassDef`: reject keywords (`BoaUnsupported`, metaclass named specifically,
rejected before evaluation) → evaluate/validate bases with `*` unpacking, implicit
`object` supplied here so the AST records what was written → run the body in a
class frame (empty `localNames` = module-like resolution; opacity keyed off
`CLASS_SCOPE`; prefix chained) → build `BoaClass` over the live map → bind the
name normally. Class bodies never echo. `defineFunction` captures
`env.closureBase` and passes the qualname; `callFunction`/`takesMessage` report
`fn.qualname`. `assignTo`'s `Attribute` case calls `Methods.setAttr`, which also
lights up `self.n += 1` through the pre-existing AugAssign read path.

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

`BoaFunction` gained `val qualname: String = name` (trailing, defaulted — both
construction sites compiled unchanged) and its repr reports it. `Py.eq` gained the
`BoaMethod` arm. `Py.truthy`/`Py.eq`/`Py.hash` treat instances as always-truthy,
identity-equal, identity-hashed — correct Python defaults until C3's hooks.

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
| `Py.typeName(alice)` | ⚠️ still the Java class name — see open threads |

---

## Deferrals, and what each does instead

| Deferred | C1 behavior |
|---|---|
| `metaclass=` and other class keywords | `NotImplementedError` (via `BoaUnsupported`); metaclass named specifically |
| Builtin-type bases (`class MyList(list)`) | `TypeError: inheriting from builtin type 'list' is not supported` |
| `__new__` | Not consulted; allocation is direct. Documented. |
| `super()` | `NameError` until C2 |
| Data-descriptor precedence | Instance dict wins |
| `__slots__` | Ignored (a plain class attribute) |
| `__getattr__` / `__setattr__` hooks | Not consulted (C6) |
| Decorators on `class` or `def` | `SyntaxError` until C5 |

---

## Testing

`ClassesSpec.kt` shipped: 44 tests in 8 contexts (definition/reprs, instances and
the attribute protocol, `__init__` calling with all four CPython error shapes,
method binding, inheritance/MRO, class-body scope both modes, qualnames, the six
builtins). Two tests carry design weight: **"diamond resolves in C3 order"** is a
C3-vs-depth-first discriminator (a DFS implementation cannot pass it), and
**"the class dict is the live scope"** pins *Changed* item 5. The strict-subset
scope test drives `Interpreter(Capabilities.PYTHON)` directly and asserts via
`getKotlin`, since `say` doesn't exist in the subset.

The spec earned its keep immediately: first run caught the `Py.eq` gap
(*Changed*, item 14) that every smoke test missed.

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

1. **`Py.typeName` polish (`Values.kt`).** Still reports Java class names for
   `BoaInstance`/`BoaMethod`, so `p()` on an instance says
   `'BoaInstance' object is not callable` instead of `'Person'`. Small additive
   fix; the only reason it isn't done is that it was flagged mid-session-2 and
   parked for this doc. **Recommended as the first item next session.**
2. **`Node.kt` `Attribute` KDoc touch-up.** Still says "nothing user-defined has
   settable attributes until classes land." One paragraph, requested by the
   original Methods section, never delivered.
3. **Oracle corpora for classes** — see *Testing*. Needs `harness/oracle.py` and
   `gen_attr_random.py` uploaded.
4. **`Input.fileChunks` signature change** (E1 piece 2) is non-additive with three
   call sites. Needs confirmation. E1 (error locations) otherwise unchanged and
   increasingly worth it now that multi-line class bodies are common.
5. **`io.kixi.boa.expr` is misnamed.** It holds the entire runtime; `runtime` or
   `lang` would be honest. Breaks every import including LabNexus's, for zero
   functional gain. Not now; recorded so it stays a decision rather than an
   accident.
6. **Parameter-annotation enforcement.** `TYPE_ENFORCEMENT` covers variables but
   not parameters. Safe direction (evaluated-and-discarded, exactly CPython);
   better designed alongside methods than bolted on.
7. **The manifest, and the 4a/4b split.** Unfinished conversation: separating
   *language-surface* design (Python first, Kotlin/Swift fallback) from
   *implementation-source* layout (Kotlin conventions); Boa's eventual
   `import`/module system belongs to the first. Dan agreed with most but not all
   and wants to discuss the language-designer vs. language-user distinction.

---

## Working agreements

- Design before code; present forks and get explicit approval.
- Complete files only — every delivery is a drop-in replacement, never a diff or
  snippet. Name the file path at the top.
- One file at a time; wait for a compile confirmation before the next.
- **A delivery is unapplied until explicitly confirmed saved or compiled.** Never
  infer application from adjacent evidence — a REPL transcript exercising file A
  proves nothing about file B. (Two incidents this session; both cost a round of
  phantom debugging.)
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