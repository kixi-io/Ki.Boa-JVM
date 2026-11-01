package io.kixi.boa.expr

/**
 * Boa's object model: user-defined classes, their instances, and the bound
 * methods that instance attribute access produces.
 *
 * Kept apart from `Values.kt` — which holds Python's builtin value types —
 * because the coupling runs the other way. [BoaClass], [BoaInstance] and
 * [BoaMethod] are inseparable from each other and depend on almost nothing in
 * the value zoo, while `BoaDict` and `BoaTuple` are entirely indifferent to
 * whether classes exist at all. CPython draws the same seam, keeping
 * `typeobject.c` separate from `listobject.c` and friends.
 *
 * ## A class is a type
 *
 * [BoaClass] extends [BoaType], which is what makes `isinstance(alice,
 * Person)`, `type(alice)`, `x: Person = alice` annotation enforcement, and
 * `when x: is Person` all work with no new plumbing — each of those already
 * routes through [BoaType.matches].
 *
 * ## What lives elsewhere
 *
 * Instantiation is *not* here. Calling a class runs `__init__`, which needs
 * the interpreter's keyword-aware call machinery, so it lives in
 * `Evaluator.invokeCallee` beside the existing user-function branch. This file
 * stays free of any dependency on the interpreter.
 */

/**
 * A user-defined class.
 *
 * @property bases The direct base classes, in declaration order. Empty only
 *                 for [OBJECT] itself; every other class gets at least
 *                 `object`, supplied by the interpreter when the source names
 *                 no bases.
 * @property dict  Names bound in the class body: methods, class attributes,
 *                 and anything else the body assigned.
 */
class BoaClass(
    name: String,
    val bases: List<BoaClass>,
    val dict: LinkedHashMap<String, Any?>,
    /** The module a built-in class lives in when it is not a builtin name (`io` for `io.UnsupportedOperation`). */
    val module: String? = null
) : BoaType(name) {

    /**
     * The method resolution order — this class first, then every ancestor in
     * C3 linearization order, exactly as CPython computes it.
     *
     * C3 rather than a depth-first walk from the start: the two agree for
     * single inheritance but diverge on diamonds, and a wrong MRO fails
     * silently by calling the wrong override. Doing it correctly once is
     * cheaper than shipping an approximation and unpicking it later.
     */
    val mro: List<BoaClass> = linearize(this, bases)

    /**
     * How the runtime calls this class's own methods when the value
     * protocol needs one (`__repr__` for `repr()`, a container's repr or
     * the REPL's echo; `__str__` for `print`; `__format__` for f-strings):
     * the call hook of the interpreter that defined the class, as a Python
     * function keeps its globals. So a Kotlin host that renders a Boa value
     * after the script has run still gets the class's own text. Null for
     * the built-in classes, whose behavior the runtime has.
     */
    internal var call: BoaCall? = null

    init {
        // CPython's type creation: a class that defines `__eq__` but not
        // `__hash__` gets `__hash__ = None`, so its instances (and those of
        // subclasses that do not define `__hash__`) are unhashable.
        if (dict.containsKey("__eq__") && !dict.containsKey("__hash__")) dict["__hash__"] = null
    }

    /**
     * `isinstance(v, this)`.
     *
     * [OBJECT] matches everything, since in Python every value is an
     * `object` — including ints, strings and builtin containers, which are
     * not [BoaInstance]s.
     */
    override fun matches(v: Any?): Boolean =
        this === OBJECT || (v is BoaInstance && this in v.cls.mro) || virtual?.claims(v) == true

    /**
     * What this class claims beyond its subclasses, as an abstract base
     * class's `__instancecheck__` and `__subclasscheck__` do: the
     * `collections.abc` classes claim built-in types and classes with the
     * right methods (`isinstance([], Sequence)`), and those registered with
     * them. Null for an ordinary class. Not inherited.
     */
    internal var virtual: VirtualSubclasses? = null

    /** `issubclass(this, other)`. */
    fun isSubclassOf(other: BoaClass): Boolean = other in mro

    /**
     * The first binding for [name] across the MRO, or null when no class in
     * the chain defines it. Note that a legitimately-`None` class attribute
     * is indistinguishable from absence here; callers that need to tell them
     * apart use [lookupOwner].
     */
    fun lookup(name: String): Any? {
        for (cls in mro) if (cls.dict.containsKey(name)) return cls.dict[name]
        return null
    }

    /**
     * The class in the MRO that actually defines [name], or null if none
     * does. Used when binding a method, so an inherited method reports its
     * *defining* class — `<bound method Animal.speak of <Dog object ...>>`,
     * matching CPython.
     */
    fun lookupOwner(name: String): BoaClass? {
        for (cls in mro) if (cls.dict.containsKey(name)) return cls
        return null
    }

    override fun toString(): String = "<class '${module?.let { "$it." } ?: ""}$name'>"

    companion object {

        /**
         * The root of every class hierarchy, and the implicit base of any
         * class declared without one.
         *
         * Its dict holds `__repr__`, `__str__` and `__format__`, and the
         * comparison methods and `__hash__` ([SpecialMethods.objectCompare]),
         * so `object.__repr__(self)`, `super().__eq__(other)`,
         * `__hash__ = object.__hash__` and `hasattr(x, '__eq__')` work as in
         * CPython; the value protocol itself takes the runtime's fast path
         * when a class inherits them ([Dunders], [SpecialMethods]).
         */
        val OBJECT = BoaClass("object", emptyList(), LinkedHashMap()).also { o ->
            o.dict["__repr__"] = BoaCallable("__repr__", 1, 1) { a ->
                (a[0] as? BoaInstance)?.toString() ?: Py.repr(a[0])
            }
            // `object.__str__` is `repr()`, which reaches the class's own `__repr__`.
            o.dict["__str__"] = BoaCallable("__str__", 1, 1) { a -> Py.repr(a[0]) }
            o.dict["__format__"] = BoaCallable("__format__", 2, 2) { a ->
                val spec = a[1] as? String
                    ?: throw TypeError("__format__() argument must be str, not ${Py.typeName(a[1])}")
                Dunders.objectFormat(a[0], spec)
            }
            for ((name, op) in listOf(
                "__eq__" to CmpOp.EQ, "__ne__" to CmpOp.NE, "__lt__" to CmpOp.LT,
                "__le__" to CmpOp.LE, "__gt__" to CmpOp.GT, "__ge__" to CmpOp.GE
            )) o.dict[name] = BoaCallable(name, 2, 2) { a -> SpecialMethods.objectCompare(a[0], op, a[1]) }
            // `object.__new__(cls)`: a new instance, which `super().__new__(cls)` reaches.
            o.dict["__new__"] = BoaCallable("__new__", 0, -1) { a -> objectNew(a) }
            // The identity hash, which an instance of a class without its own `__hash__` has.
            o.dict["__hash__"] = BoaCallable("__hash__", 1, 1) { a ->
                java.math.BigInteger.valueOf(System.identityHashCode(a[0]).toLong())
            }
        }

        /** `object.__new__(cls)`, with CPython's checks: the type first, no other arguments. */
        private fun objectNew(a: List<Any?>): BoaInstance {
            if (a.isEmpty()) throw TypeError("object.__new__(): not enough arguments")
            val cls = a[0] as? BoaClass ?: throw TypeError(
                (a[0] as? BoaType)?.let { "object.__new__(${it.name}) is not safe, use ${it.name}.__new__()" }
                    ?: "object.__new__(X): X is not a type object (${Py.typeName(a[0])})"
            )
            if (a.size > 1) throw TypeError("object.__new__() takes exactly one argument (the type to instantiate)")
            return BoaInstance(cls)
        }

        /**
         * C3 linearization — CPython's algorithm, and Dylan's before it.
         *
         * Merges the MROs of every base plus the base list itself, repeatedly
         * taking the first head that appears in no other sequence's tail. A
         * head that always appears in some tail means the hierarchy cannot be
         * ordered consistently, which is the `TypeError` CPython raises at
         * class-creation time.
         */
        private fun linearize(cls: BoaClass, bases: List<BoaClass>): List<BoaClass> {
            // Duplicate *identical* direct bases are rejected at class
            // creation (review issue #7): without this, the C3 merge's
            // head-in-no-tail test — `indexOf` finds only the first
            // occurrence — silently produces an MRO containing the base
            // twice. Identity, not name: CPython happily accepts two
            // distinct classes that happen to share a name.
            for (i in bases.indices) for (j in 0 until i)
                if (bases[i] === bases[j])
                    throw TypeError("duplicate base class ${bases[i].name}")

            if (bases.isEmpty()) return listOf(cls)

            val pending = ArrayList<ArrayList<BoaClass>>()
            for (base in bases) pending.add(ArrayList(base.mro))
            pending.add(ArrayList(bases))

            val result = ArrayList<BoaClass>()
            result.add(cls)

            while (true) {
                pending.removeAll { it.isEmpty() }
                if (pending.isEmpty()) return result

                var head: BoaClass? = null
                for (seq in pending) {
                    val candidate = seq[0]
                    // A valid head appears in no other sequence's tail.
                    if (pending.none { it.indexOf(candidate) > 0 }) {
                        head = candidate
                        break
                    }
                }

                if (head == null) {
                    // The embedded newline is CPython's, verbatim: its
                    // message really is "...method resolution\norder (MRO)
                    // for bases ..." — byte-exact includes the quirk.
                    throw TypeError(
                        "Cannot create a consistent method resolution\norder " +
                                "(MRO) for bases " + bases.joinToString(", ") { it.name }
                    )
                }

                result.add(head)
                for (seq in pending) {
                    if (seq.isNotEmpty() && seq[0] === head) seq.removeAt(0)
                }
            }
        }
    }
}

/**
 * An instance of a [BoaClass].
 *
 * [dict] holds the per-instance attributes. Attribute *reads* fall through to
 * the class MRO when the instance dict misses; attribute *writes* always land
 * here, never on the class — the data-descriptor precedence that would change
 * that arrives with the descriptor protocol.
 */
class BoaInstance(val cls: BoaClass) {

    val dict = LinkedHashMap<String, Any?>()

    /**
     * The built-in value an instance of a subclass of a built-in type
     * carries, set by that type's `__new__`: a namedtuple's tuple
     * ([TupleBase]). Null for an ordinary instance.
     */
    internal var payload: Any? = null

    /**
     * CPython's default instance repr, minus the module prefix.
     *
     * CPython renders `<__main__.Person object at 0x...>`; Boa has no module
     * system, so the prefix is omitted — the same deviation, documented for
     * the same reason, as `Evaluator.calleeDesc`.
     *
     * The address is the JVM identity hash rather than a real memory address,
     * which is the closest honest analogue: distinct objects get distinct
     * values and the value is stable for an object's lifetime, which is all
     * the repr promises.
     */
    override fun toString(): String =
        "<${cls.name} object at 0x%012x>".format(System.identityHashCode(this))
}

/**
 * What `super()` and `super(C, obj)` return: attribute lookup that starts
 * *after* [thisClass] in the MRO of [obj]'s class, binding what it finds to
 * [obj] (see `Methods.getAttr`). So `super().__init__(msg)` in an
 * `AssayError(ValueError)` method reaches `ValueError`'s (that is,
 * `BaseException`'s) `__init__` with `self` already bound.
 *
 * @property obj An instance of [thisClass] (or of a subclass), or a class
 *               that is [thisClass] or a subclass of it.
 */
class BoaSuper(val thisClass: BoaClass, val obj: Any?) {

    /** The class whose MRO is searched: [obj]'s class, or [obj] itself when it is a class. */
    val startClass: BoaClass get() = if (obj is BoaClass) obj else (obj as BoaInstance).cls

    /** CPython's `<super: <class 'B'>, <B object>>`. */
    override fun toString(): String = "<super: <class '${thisClass.name}'>, <${startClass.name} object>>"
}

/**
 * A user-defined method bound to its receiver — the value `alice.greet`
 * produces.
 *
 * Distinct from `BoaBoundMethod`, which wraps a *builtin* method: that type
 * dispatches straight into a Kotlin lambda and reprs as
 * `<built-in method ...>`, while this one carries a [BoaFunction] that the
 * interpreter's ordinary call machinery invokes with [receiver] prepended.
 *
 * @property owner The class in the MRO that defines [func], which is not
 *                 necessarily the receiver's own class. An inherited method
 *                 reports where it was defined, as CPython does.
 */
class BoaMethod(
    val func: BoaFunction,
    val receiver: Any?,
    val owner: BoaClass
) {

    /**
     * Python's bound-method equality: two bindings are equal when they wrap
     * the same function and the same receiver, but they are never *identical*
     * — each attribute access mints a fresh binding. So `a.greet == a.greet`
     * is True while `a.greet is a.greet` is False, matching CPython and the
     * behavior already pinned for builtin bound methods.
     */
    override fun equals(other: Any?): Boolean =
        other is BoaMethod &&
                other.func === func &&
                Py.identical(other.receiver, receiver)

    override fun hashCode(): Int =
        System.identityHashCode(func) * 31 + System.identityHashCode(receiver)

    override fun toString(): String =
        "<bound method ${owner.name}.${func.name} of ${Py.repr(receiver)}>"
}

/**
 * A rule-style annotation's runtime value — `age: int in 0..150`,
 * `name: str matches r"\w+"`, `n: int > 0`.
 *
 * A rule **is a [BoaType]**, which is the whole design. Every enforcement path
 * in the runtime already funnels through [BoaType.matches] — the `declared`
 * map behind variable annotations, `BoaFunction.paramTypes`, `returnType`,
 * `isinstance`, and `when x: is T` — so a rule works in all of them with no
 * new plumbing. That is the same property that made [BoaClass] free, and the
 * reason a rule is not a separate field carried alongside a type.
 *
 * ## Order is load-bearing
 *
 * [matches] checks [base] *before* the constraint. That guarantees a
 * `matches` constraint only ever sees a `str` when its base type is `str`,
 * and it is what lets the interpreter tell the two failure modes apart: if
 * `base.matches(v)` is true but [matches] is false, the constraint is what
 * failed, and the error says so.
 *
 * ## Early binding
 *
 * [operand] is a *value*, evaluated once when the annotation was, not a Node
 * re-evaluated per check. A rule is therefore self-contained and matches
 * without an environment — which is why it cannot route through
 * `Evaluator.matcherHits` despite sharing [MatcherKind] with it. The
 * consequence to know: `x: str in allowed` captures `allowed` as it was at
 * the annotation, exactly as a parameter default captures its value.
 *
 * @property base    The base type, checked first.
 * @property kind    Which constraint this is; [MatcherKind.EQ], `IS` and
 *                   `IS_NOT` are not produced — the base type slot already
 *                   says what `is` would.
 * @property cmpOp   Set only for [MatcherKind.CMP].
 * @property operand The already-evaluated right-hand side of the constraint.
 */
class BoaRule(
    val base: BoaType,
    val kind: MatcherKind,
    val cmpOp: CmpOp?,
    val operand: Any?
) : BoaType(render(base, kind, cmpOp, operand)) {

    /**
     * Compiled once, at annotation time, so a malformed pattern is reported
     * where it was written rather than on the first call that happens to
     * check it.
     */
    private val regex: Regex? = if (kind == MatcherKind.MATCHES) compile(operand) else null

    override fun matches(v: Any?): Boolean = base.matches(v) && constraintHolds(v)

    /**
     * The constraint alone, with [base] assumed already satisfied.
     *
     * A non-`str` reaching a `matches` constraint simply fails it rather than
     * raising: a rule answers "does this value satisfy the annotation", and
     * turning a constraint violation into a different error class would hide
     * that. Only reachable with a base type looser than `str`
     * (`x: object matches r"\d+"`), since `str` bases are screened by
     * [matches].
     */
    fun constraintHolds(v: Any?): Boolean = when (kind) {
        MatcherKind.IN -> Ops.contains(operand, v)
        MatcherKind.NOT_IN -> !Ops.contains(operand, v)
        MatcherKind.MATCHES -> v is String && regex!!.matches(v)
        MatcherKind.CMP -> Ops.compare(
            cmpOp ?: throw IllegalStateException("CMP rule without an operator"),
            v,
            operand
        )
        else -> throw IllegalStateException("$kind is not a constraint kind")
    }

    companion object {

        private fun compile(operand: Any?): Regex {
            val pattern = operand as? String ?: throw TypeError(
                "'matches' pattern must be str, not '${Py.typeName(operand)}'"
            )
            return try {
                Regex(pattern)
            } catch (e: Exception) {
                throw ValueError("invalid regex pattern: ${e.message?.lineSequence()?.first()}")
            }
        }

        /**
         * How the rule names itself — the text every enforcement message
         * interpolates, e.g. `int in 0..150` in
         * `200 violates 'age: int in 0..150'`.
         *
         * Rendered from the *evaluated* operand, so a constraint written
         * against a variable shows the values it actually checked rather than
         * the variable's name. The one place that would read badly is a range:
         * `0..150` evaluates to `range(0, 151)`, so [operandText] renders
         * unit-step ranges back to `a..b` form. That form is inclusive, so
         * `0..<150` renders as `0..149` — an equivalent span, not the
         * original spelling.
         */
        private fun render(
            base: BoaType,
            kind: MatcherKind,
            cmpOp: CmpOp?,
            operand: Any?
        ): String {
            val suffix = when (kind) {
                MatcherKind.IN -> "in ${operandText(operand)}"
                MatcherKind.NOT_IN -> "not in ${operandText(operand)}"
                MatcherKind.MATCHES -> "matches ${Py.repr(operand)}"
                MatcherKind.CMP -> "${cmpOp!!.sym} ${operandText(operand)}"
                else -> throw IllegalStateException("$kind is not a constraint kind")
            }
            return "${base.name} $suffix"
        }

        private fun operandText(v: Any?): String =
            if (v is BoaRange && v.step == java.math.BigInteger.ONE)
                "${v.start}..${v.stop.subtract(java.math.BigInteger.ONE)}"
            else Py.repr(v)
    }
}

/**
 * A class's own `__repr__`, `__str__` and `__format__`, called when the value
 * protocol meets one of its instances: `repr()`, a container's repr and the
 * REPL's echo ([Py.repr]); `str()`, `print` and an exception's message
 * ([Py.str]); `format()` and f-strings (`Builtins.formatValue`).
 *
 * Each is found along the instance's MRO as CPython finds it. When the class
 * takes it from `object` or a built-in exception class, the runtime's own
 * rendering is used: the same text, without a call.
 */
internal object Dunders {

    /** [v]'s [name] with the hook to call it, or null when it comes from a built-in class. */
    private fun method(v: BoaInstance, name: String): Pair<Any?, BoaCall>? {
        val owner = v.cls.lookupOwner(name) ?: return null
        if (owner === BoaClass.OBJECT || Exceptions.isBuiltin(owner)) return null
        val call = owner.call ?: v.cls.call ?: return null
        return owner.dict[name] to call
    }

    /** `repr(v)` by the class's `__repr__`, or null when it has none of its own. */
    fun repr(v: BoaInstance): String? = text(v, "__repr__")

    /** `str(v)` by the class's `__str__`, or null when it has none of its own. */
    fun str(v: BoaInstance): String? = text(v, "__str__")

    private fun text(v: BoaInstance, name: String): String? {
        val (f, call) = method(v, name) ?: return null
        val result = call(f, listOf(v))
        return result as? String ?: throw TypeError("$name returned non-string (type ${Py.typeName(result)})")
    }

    /** `format(v, spec)` by the class's `__format__`, or `object`'s rule when it has none. */
    fun format(v: BoaInstance, spec: String): String {
        val (f, call) = method(v, "__format__") ?: return objectFormat(v, spec)
        val result = call(f, listOf(v, spec))
        return result as? String ?: throw TypeError("__format__ must return a str, not ${Py.typeName(result)}")
    }

    /** `object.__format__`: `str(v)` for an empty spec; any other spec is CPython's TypeError. */
    fun objectFormat(v: Any?, spec: String): String {
        if (spec.isNotEmpty()) throw TypeError("unsupported format string passed to ${Py.typeName(v)}.__format__")
        return Py.str(v)
    }
}
