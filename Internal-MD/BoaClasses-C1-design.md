# Boa Classes — C1 Design

Design spec for the first classes slice in Ki.Boa-JVM. No implementation until this is approved.

> **On the code blocks.** These are design sketches, not implementations, but they are
> valid Kotlin so the IDE can analyze the file. Bodies that C1 will fill in are written
> as `TODO("...")`, which type-checks anywhere because it returns `Nothing`.

---

## Decisions locked in discussion

| Topic | Decision |
|---|---|
| Class/type unification | `BoaType` becomes `open`; `BoaClass : BoaType`. A class *is* a type, as in Python, KS and Kotlin. |
| Bound methods | New `BoaMethod`, Python reprs and identity rules. `BoaBoundMethod` (builtins) untouched. |
| Dunder protocol | Full, including numeric/reflected/in-place. Split across C3–C4 for reviewability, not scope. |
| Inheritance | Multiple, C3 linearization, from the start. |
| Decorators | Real `@` syntax and a real descriptor protocol (C5). No special-casing of the three names. |
| Class body scope | New `BoaFeature.CLASS_SCOPE`. On in `FULL` (methods close over the class body), off in `PYTHON` (CPython-exact). |
| Attribute annotations | C1 evaluates and discards, exactly like CPython. Enforcement later, behind `TYPE_ENFORCEMENT`. |
| Repr | `<Person object at 0x...>` — no module prefix, consistent with `Evaluator.calleeDesc`. |
| Exceptions | Separate track after classes. `BoaClass` designed so builtin exceptions can later become classes. |

---

## Sequencing recommendation

Two approved items are orthogonal to classes. I recommend doing **E1 first**:

- **E1 — error locations.** Currently `BoaError.render()` is `"$kind: $detail"` and drops `pos`;
  `Token.pos` is an offset into the chunk (documented, wrongly, as a column); nothing tracks line
  numbers. Class bodies are the first genuinely multi-line construct users will write by hand, and
  every syntax error in one will point nowhere. Fixing locations first makes all of C1–C6
  materially easier to debug — for you and for me.
- **R1 — REPL inline compounds.** Add `def` and `class` to `Input.LineInfo.startsCompound` so
  `def f(): return 1` and `class A: pass` prompt for a blank line like CPython. One line, no
  dependencies.

Then **C1 → C2 → C3 → C4 → C5 → C6**.

---

## E1 — error locations (detail)

Three pieces:

1. **Honest position semantics.** `Token.pos` is an offset into the source handed to the `Lexer`,
   not a column. Redocument it as such; no call site changes, they are already correct.
2. **Chunk-to-file mapping.** `Input.fileChunks` returns `List<String>`, discarding where each
   chunk started. Change it to carry a starting line number alongside each chunk so the runner can
   translate a chunk offset into `file:line:col`. **Non-additive**, three call sites (file runner,
   REPL, the `AttrMethodsSpec` harness).
3. **CPython-style rendering.** `BoaError.render()` stays byte-identical — the cross-check corpora
   pin its exact output. Add a separate detailed renderer used by the REPL and file runner:

   ```
     File "person.boa", line 7
       say f"Hi, I'm {self.nam}"
                          ^
   AttributeError: 'Person' object has no attribute 'nam'
   ```

No traceback yet — a call stack needs the exceptions work. This is location, not history.

---

## C1 — grammar and object model

### Scope

`class` statement, single and multiple bases parsed, class body execution, instances, methods,
`__init__`, attribute get/set, `object`, `type()`/`isinstance()`, default `repr`/`str`. MRO
*structure* is in place, but linearization and `super()` land in C2.

At the end of C1, `person.boa` runs as written.

### Grammar

```
classdef: 'class' NAME [ '(' [arglist] ')' ] ':' suite
```

`arglist` reuses the existing call-argument parser, so `class A(B, C)`, `class A(*bases)` and
`class A(B, metaclass=M)` all parse. Keyword arguments are parsed and rejected at runtime (see
*Deferrals*) rather than producing a `SyntaxError` the user cannot interpret.

`class` becomes a **hard keyword** in `Lexer.KEYWORDS`, as in Python. Any existing script using
`class` as an identifier breaks — correct and intended.

### AST — `Node.kt` (`io.kixi.boa.expr`)

```kotlin
/**
 * `class Name(bases, **keywords):` — [keywords] carries `metaclass=` and
 * friends, which C1 parses and rejects at runtime so the node shape does not
 * change when metaclasses land.
 *
 * Unlike [FunctionDef] there is no scope analysis: a class body resolves names
 * like a module (no UnboundLocalError, falls through to enclosing scopes), so
 * it needs no `localNames`.
 */
data class ClassDef(
    val name: String,
    val bases: List<Node>,          // may contain Starred
    val keywords: List<Keyword>,
    val body: List<Stmt>,
    val pos: Int
) : Stmt
```

### `BoaType` — `Builtins.kt`

The one structural change. `matches` and construction become open members so `BoaClass` can
override them; neither can be supplied as a super-constructor lambda, because both need `this`.

```kotlin
open class BoaType(
    val name: String,
    private val matcher: (Any?) -> Boolean,
    val construct: ((List<Any?>) -> Any?)? = null,
    val constructKw: ((List<Any?>, Map<String, Any?>, BoaCall) -> Any?)? = null
) {

    /** For subclasses that override [matches] and [call]; [matcher] is unused. */
    protected constructor(name: String) : this(name, { false })

    /** Backs `isinstance(v, this)`. [BoaClass] overrides it to walk the MRO. */
    open fun matches(v: Any?): Boolean = matcher(v)

    /**
     * Invoking the type object — i.e. construction. Moved here from
     * `Evaluator.invokeCallee`, whose `is BoaType` branch becomes a one-line
     * delegation, so [BoaClass] can override construction without duplicating
     * the keyword-rejection rules.
     */
    open fun call(args: List<Any?>, kwargs: Map<String, Any?>, hook: BoaCall): Any? {
        val ctorKw = constructKw
        if (ctorKw != null) return ctorKw(args, kwargs, hook)
        if (kwargs.isNotEmpty()) throw TypeError("$name() takes no keyword arguments")
        val ctor = construct ?: throw TypeError("cannot create '$name' instances")
        return ctor(args)
    }

    override fun toString(): String = Py.repr(this)
}
```

**Source compatibility, verified:** all 20 `BoaType(...)` construction sites in `Builtins.kt` pass
the matcher **positionally**, so renaming the parameter to `matcher` touches nothing. All 6
`.matches(...)` sites (`Builtins`, `Evaluator` ×2, `Interpreter` ×2) already use call syntax, so
promoting the `val` to a `fun` is invisible to them.

### Runtime values — `Values.kt`

```kotlin
/** A user-defined class. Being a [BoaType] is what makes `isinstance`,
 *  annotations and `when x: is Person` work with no new plumbing. */
class BoaClass(
    name: String,
    val bases: List<BoaClass>,
    val dict: LinkedHashMap<String, Any?>   // methods and class attributes
) : BoaType(name) {

    /** C1: this, then bases depth-first. C2 replaces it with C3 linearization. */
    val mro: List<BoaClass> = TODO("linearize(this, bases)")

    override fun matches(v: Any?): Boolean = v is BoaInstance && this in v.cls.mro

    override fun call(args: List<Any?>, kwargs: Map<String, Any?>, hook: BoaCall): Any? =
        TODO("allocate a BoaInstance, then run __init__ if the MRO provides one")

    /** First binding for [name] across the MRO, or null when absent. */
    fun lookup(name: String): Any? = TODO("walk mro, checking each class's dict")

    override fun toString(): String = Py.repr(this)
}

/** An instance of a [BoaClass]. */
class BoaInstance(val cls: BoaClass) {
    val dict = LinkedHashMap<String, Any?>()
    override fun toString(): String = Py.repr(this)
}

/**
 * A user-defined method bound to its receiver — the value `alice.greet`
 * produces. Distinct from [BoaBoundMethod], which wraps a *builtin* method and
 * has a different repr and dispatch path.
 */
class BoaMethod(val func: BoaFunction, val receiver: Any?) {

    override fun equals(other: Any?): Boolean =
        other is BoaMethod && other.func === func && Py.identical(other.receiver, receiver)

    override fun hashCode(): Int =
        System.identityHashCode(func) * 31 + System.identityHashCode(receiver)

    override fun toString(): String = Py.repr(this)
}
```

Calling a `BoaMethod` prepends the receiver and delegates to the existing
`Interpreter.callFunction`, so argument binding, closures, the recursion limit and every arity
message are shared with plain functions.

**`BoaFunction` gains a `qualname`** (defaulting to `name`), set to `Person.greet` for functions
defined in a class body. `Interpreter.takesMessage` and the `TypeError` messages in `callFunction`
switch to `qualname`, which is what CPython 3.10+ reports:
`Person.greet() takes 1 positional argument but 2 were given`. Additive field, one-line changes at
the message sites.

### Attribute protocol

`Methods.getAttr(receiver, name, pos)` gains a leading branch:

- `receiver is BoaInstance` → instance `dict`, then `cls.lookup(name)`. A `BoaFunction` found on
  the class is wrapped in `BoaMethod(func, receiver)`; anything else is returned as-is. Miss →
  `AttributeError: 'Person' object has no attribute 'x'`.
- `receiver is BoaClass` → `lookup(name)` across the MRO, returned **unbound** (a plain
  `BoaFunction`), which is what `Person.greet` gives in Python 3. Miss →
  `AttributeError: type object 'Person' has no attribute 'x'`.

`Methods.setAttrError` is **renamed to `setAttr`** and gains the instance and class branches. Every
existing path keeps its current behavior, so the pinned corpora stay green.
`Interpreter.assignTo`'s `is Attribute ->` branch routes to `setAttr`.

**No `del obj.x`** — Boa has no `del` statement at all. C1 offers deletion through the `delattr()`
builtin only. A `del` statement is a separate, unrelated gap deserving its own slice.

Data-descriptor precedence (a data descriptor on the class beating the instance dict) is **not**
implemented in C1; it arrives with the descriptor protocol in C5. Until then the instance dict
always wins. Flagged because it is a real deviation, not an oversight.

### Class body execution and `CLASS_SCOPE`

Executing a `ClassDef`:

1. Evaluate `bases` (defaulting to `[object]`); reject `keywords`.
2. Create a class-body `Environment` — child of the current frame, `localNames = emptySet()`. That
   alone gives module-like resolution, with no change to `Environment.lookup`.
3. Run the body in that frame.
4. Build the `BoaClass` from the frame's bindings.
5. Bind the class name in the defining frame.

`Environment` gains one constructor flag and one derived property:

```kotlin
class Environment(
    private val owner: Interpreter,
    val parent: Environment? = null,
    private val localNames: Set<String> = emptySet(),
    private val globalDecls: Set<String> = emptySet(),
    private val nonlocalDecls: Set<String> = emptySet(),
    /** A class-body frame under `# boa: python`, which methods must not capture. */
    private val opaqueToClosures: Boolean = false
) {

    /** The frame a nested `def` captures as its closure. */
    internal val closureBase: Environment
        get() = if (opaqueToClosures) parent!! else this

    // ... existing members unchanged
}
```

`defineFunction` captures `env.closureBase` instead of `env`. That single indirection is the entire
feature.

`BoaFeature.CLASS_SCOPE("class_scope")` is added to `Capabilities.kt`, included in `FULL`, absent
from `PYTHON`. Enum KDoc: *methods defined in a class body may read class-level names directly;
with the feature off they resolve to the enclosing scope, exactly as CPython does.*

### Builtins added

`object`, `getattr`, `setattr`, `hasattr`, `delattr`, `callable`, `id`.

(`super` and `issubclass` land in C2 with the MRO; `dir` and `vars` in C6 with `__dict__`.)

`Builtins.typeOf` gains `is BoaInstance -> v.cls`. The existing `is BoaType -> TYPE` already gives
`type(Person)` → `<class 'type'>` for free, since `BoaClass` is a `BoaType`.

`isinstance` needs **no change** — it already routes through `BoaType.matches`.

### Reprs and type names

| Expression | Output |
|---|---|
| `Person` | `<class 'Person'>` |
| `type(alice)` | `<class 'Person'>` |
| `alice` | `<Person object at 0x00007f...>` |
| `alice.greet` | `<bound method Person.greet of <Person object at 0x...>>` |
| `Person.greet` | `<function Person.greet at 0x...>` |
| `type(alice.greet)` | `<class 'method'>` |
| `Py.typeName(alice)` | `Person` |

`Py.truthy`, `Py.eq` and `Py.hash` treat instances as always-truthy, identity-equal and
identity-hashed in C1 — the correct Python defaults. C3 puts the `__bool__` / `__len__` /
`__eq__` / `__hash__` hooks in front of them.

### Deferrals, and what each does instead

| Deferred | C1 behavior |
|---|---|
| `metaclass=` and other class keywords | `NotImplementedError: metaclass is not supported` |
| `__new__` | Not consulted; allocation is direct. Documented. |
| `super()` | `NameError` until C2 |
| Data-descriptor precedence | Instance dict wins |
| `__slots__` | Ignored (treated as a plain class attribute) |
| `__getattr__` / `__setattr__` hooks | Not consulted (C6) |
| Decorators on `class` or `def` | `SyntaxError` until C5 |

### Files touched

**New files:** none. `BoaClass` / `BoaInstance` / `BoaMethod` sit in `Values.kt` beside
`BoaFunction`; `ClassDef` in `Node.kt`.

**Additive:** `Token.kt` (CLASS), `Lexer.kt` (keyword), `Node.kt` (`ClassDef`), `Capabilities.kt`
(`CLASS_SCOPE`), `Values.kt` (three classes, `BoaFunction.qualname`), `Builtins.kt` (seven
builtins, `typeOf` branch).

**Non-additive, confirm before I touch them:**

| File | Change |
|---|---|
| `Builtins.kt` | `BoaType` → `open`; `matches` val → open fun; new open `call`; protected secondary constructor |
| `Evaluator.kt` | `invokeCallee`'s `is BoaType` branch delegates to `BoaType.call`; gains `BoaMethod`; `calleeDesc` gains `BoaMethod` / `BoaClass` |
| `Methods.kt` | `setAttrError` → `setAttr`, gains branches; `getAttr` gains branches |
| `Parser.kt` | `statement()` gains a `CLASS` branch |
| `Interpreter.kt` | `execStmt` gains `ClassDef`; `assignTo` routes to `setAttr`; `defineFunction` uses `closureBase`; `takesMessage` uses `qualname`; `Environment` gains `opaqueToClosures` |
| `Values.kt` | `Py.typeName` and `Py.repr` gain instance / class / method branches |

Delivery order, one complete file at a time with confirmation between each:
`Token.kt` → `Lexer.kt` → `Node.kt` → `Capabilities.kt` → `Values.kt` → `Builtins.kt` →
`Methods.kt` → `Parser.kt` → `Interpreter.kt` → `Evaluator.kt`.

### Testing

A new `ClassesSpec.kt` following `FunctionSpec`'s shape — Kotest `FunSpec`, `runBoa` / `runAll` /
`err` helpers, contexts grouped by theme.

The existing cross-check corpora stay green: every `AttributeError` case in `attr_cases.txt` and
`attr_random_cases.txt` has a *builtin* receiver, and builtins still reject attribute assignment
after C1. Verified against `attr_expected.txt` case 30 and `attr_random_expected.txt` case 24.

**Request:** `harness/oracle.py` and `harness/gen_attr_random.py`. If class expectations can be
generated from real CPython the way the attr corpora were, then MRO order, dunder dispatch
precedence and every error message get validated against Python rather than against my
recollection of Python. For a feature this size that matters more than any hand-written suite.

---

## Later slices

- **C2 — inheritance.** C3 linearization, zero-arg and two-arg `super()`, `issubclass`, MRO
  conflict errors, class attribute shadowing.
- **C3 — dunders I.** `__repr__`, `__str__`, `__eq__`, `__ne__`, `__hash__`, `__bool__`, `__len__`,
  ordering, `__contains__`, `__iter__` / `__next__`, `__getitem__` / `__setitem__` / `__delitem__`,
  `__call__`.
- **C4 — dunders II.** Numeric: binary, reflected, in-place, unary, `__index__`, `__int__` /
  `__float__` / `__format__`.
- **C5 — decorators and descriptors.** `@` token, decorator lists, `__get__` / `__set__` /
  `__delete__`, `property`, `staticmethod`, `classmethod`.
- **C6 — attribute hooks.** `__getattr__`, `__setattr__`, `__getattribute__`, `__delattr__`,
  `__dict__`, `dir`, `vars`.

Then the exceptions track: `raise`, `try` / `except` / `else` / `finally`, and the `BoaError`
hierarchy exposed as Boa classes.

---

## Open questions

1. **E1 first, or straight into C1?** My recommendation is E1, for the debugging reason above, but
   it delays `person.boa` by a slice.
2. **`Input.fileChunks` signature change** (chunks carrying line numbers) is non-additive with
   three call sites. Confirm before I touch it.
3. **`setAttrError` → `setAttr` rename.** Cleaner than a second entry point, but it is a rename in
   a file the cross-check suite leans on.
4. **Moving construction into `BoaType.call`.** It shrinks `Evaluator.invokeCallee` and is what
   makes `BoaClass` a clean subclass, but it relocates existing working logic. Confirm.