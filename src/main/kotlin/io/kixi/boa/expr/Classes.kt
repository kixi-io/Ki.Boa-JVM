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
    val module: String? = null,
    /**
     * The metaclass when it is not `type`: a script's class whose MRO holds
     * [TYPE] (`class EnumType(type)`), as `class Color(metaclass=EnumType)`
     * or a base with that metaclass makes it. Null means `type`, which is
     * every ordinary class's.
     */
    val meta: BoaClass? = null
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

    /** `__qualname__`: the dotted name of a nested class (`Outer.Inner`), else [name]. */
    var qualname: String = name
        internal set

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

    /**
     * True for the classes standing for a built-in type among a class's
     * bases: [TYPE] and `BuiltinBases`' `int`, `str` and `float`.
     */
    internal var isBuiltinBase: Boolean = false

    /**
     * The attribute names an instance may hold when every class in the MRO
     * declares `__slots__` without `'__dict__'` (`object` and the built-in
     * bases aside): such an instance has no `__dict__`, and assigning any
     * other name is CPython's AttributeError. Null when instances have a dict.
     */
    val slotNames: Set<String>? = computeSlots()

    /** The direct subclasses a script made, weakly held, for `__subclasses__()`. */
    private val subclassRefs = ArrayList<java.lang.ref.WeakReference<BoaClass>>()

    init {
        // CPython's type creation: a class that defines `__eq__` but not
        // `__hash__` gets `__hash__ = None`, so its instances (and those of
        // subclasses that do not define `__hash__`) are unhashable.
        if (dict.containsKey("__eq__") && !dict.containsKey("__hash__")) dict["__hash__"] = null
    }

    /** `type(cls)`: the metaclass, [TYPE] for an ordinary class. */
    fun metaclass(): BoaClass = meta ?: TYPE

    /**
     * `isinstance(v, this)`.
     *
     * [OBJECT] matches everything, since in Python every value is an
     * `object` — including ints, strings and builtin containers, which are
     * not [BoaInstance]s. A class matches a metaclass it is an instance of
     * (`isinstance(Color, EnumType)`); a built-in value matches the built-in
     * base standing for its type (`BuiltinBases`).
     */
    override fun matches(v: Any?): Boolean = when {
        this === OBJECT -> true
        v is BoaInstance && this in v.cls.mro -> true
        v is BoaClass && this in v.metaclass().mro -> true
        this === TYPE -> v is BoaType
        isBuiltinBase -> BuiltinBases.typeFor(this)?.matches(v) == true
        else -> virtual?.claims(v) == true
    }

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

    /** The live direct subclasses, oldest first, as `__subclasses__()` lists them. */
    fun subclasses(): List<BoaClass> = synchronized(subclassRefs) {
        subclassRefs.removeAll { it.get() == null }
        subclassRefs.mapNotNull { it.get() }
    }

    /**
     * Records this class with its bases for their `__subclasses__()`. Only a
     * script's classes keep the list: the built-in ones (`object`, the
     * exceptions) are shared by every interpreter, so they would collect the
     * classes of every script ever run.
     */
    internal fun registerWithBases() {
        for (b in bases) if (b.call != null) synchronized(b.subclassRefs) {
            b.subclassRefs.removeAll { it.get() == null }
            b.subclassRefs.add(java.lang.ref.WeakReference(this))
        }
    }

    private fun computeSlots(): Set<String>? {
        if (bases.isEmpty()) return null
        val names = HashSet<String>()
        for (c in mro) {
            if (c === OBJECT || c.isBuiltinBase) continue
            if (!c.dict.containsKey("__slots__")) return null
            val slots = c.dict["__slots__"]
            val each = if (slots is String) listOf(slots) else try {
                Py.iterator(slots).asSequence().toList()
            } catch (e: BoaError) {
                return null
            }
            for (n in each) {
                if (n !is String) return null
                if (n == "__dict__") return null
                names.add(n)
            }
        }
        return names
    }

    /** `<class 'Person'>`, or what a script's metaclass's `__repr__` says (`<enum 'Color'>`). */
    override fun toString(): String =
        (if (meta != null) SpecialMethods.classRepr(this) else null)
            ?: "<class '${module?.let { "$it." } ?: ""}$name'>"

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
         * when a class inherits them ([Dunders], [SpecialMethods]). It also
         * holds `__new__`, `__init__`, `__setattr__`, `__delattr__`,
         * `__getattribute__`, `__init_subclass__` and `__subclasshook__`
         * ([ClassMachinery.objectMethods]), which a class's own versions
         * reach with `super()` or `object.__setattr__(self, name, value)`.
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
            // The identity hash, which an instance of a class without its own `__hash__` has.
            o.dict["__hash__"] = BoaCallable("__hash__", 1, 1) { a ->
                java.math.BigInteger.valueOf(System.identityHashCode(a[0]).toLong())
            }
            ClassMachinery.objectMethods(o.dict)
        }

        /**
         * `type` as a class: the root of every metaclass (`class
         * EnumType(type)`), whose dict holds `type`'s methods (`__call__`,
         * `__new__`, `__init__`, `__prepare__`, `mro`, `__subclasses__`,
         * `__instancecheck__`, `__subclasscheck__`, `__setattr__`,
         * `__delattr__`; [ClassMachinery.typeMethods]). Scripts see it as the
         * builtin `type` itself (`Builtins.TYPE`): `Meta.__bases__` is
         * `(type,)` and `type.__new__(mcls, ...)` reaches these methods.
         */
        val TYPE: BoaClass = BoaClass("type", listOf(OBJECT), LinkedHashMap()).also { t ->
            t.isBuiltinBase = true
            ClassMachinery.typeMethods(t.dict)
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
 * [dict] holds the per-instance attributes: a plain Kotlin map until a
 * script asks for `obj.__dict__` or `vars(obj)`, then a view of that live
 * dict ([attrDict]), so `obj.__dict__['x'] = 1` sets the attribute and
 * `del obj.__dict__['x']` removes it. Reads and writes go through the
 * descriptor protocol first (`ClassMachinery`).
 */
class BoaInstance(cls: BoaClass) {

    /** The instance's class; `obj.__class__ = Other` reassigns it. */
    var cls: BoaClass = cls
        internal set

    /**
     * The built-in value an instance of a class deriving from a built-in
     * type stands for, set by that type's `__new__`: an int, str or float
     * (`class Level(int)`, an `IntEnum` member; `BuiltinBases`), or a
     * namedtuple's tuple ([TupleBase]). Null for every other instance.
     */
    internal var payload: Any? = null

    /** The live `__dict__`, once a script has asked for it. */
    private var pyDict: BoaDict? = null

    /** The attributes by name; a view of [attrDict] once that exists. */
    var dict: MutableMap<String, Any?> = LinkedHashMap()
        private set

    /** `obj.__dict__` and `vars(obj)`: the live dict of the attributes. */
    fun attrDict(): BoaDict {
        pyDict?.let { return it }
        val d = BoaDict()
        for ((k, v) in dict) d.setItem(k, v)
        pyDict = d
        dict = DictBackedAttributes(d)
        return d
    }

    /** `obj.__dict__ = d`: [d] becomes the instance's dict itself. */
    internal fun replaceDict(d: BoaDict) {
        pyDict = d
        dict = DictBackedAttributes(d)
    }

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

    /**
     * The class whose MRO is searched: [obj] itself when it is a class
     * deriving from [thisClass] (`super()` in a class method), else [obj]'s
     * type, which for a class is its metaclass (`super()` in a metaclass's
     * method, where `self` is a class).
     */
    val startClass: BoaClass get() = when (obj) {
        is BoaClass -> if (obj.isSubclassOf(thisClass)) obj else obj.metaclass()
        is BoaInstance -> obj.cls
        else -> BuiltinBases.classOf(obj) ?: BoaClass.OBJECT
    }

    /** CPython's `<super: <class 'B'>, <B object>>`. */
    override fun toString(): String = "<super: <class '${thisClass.name}'>, <${startClass.name} object>>"
}

/**
 * An instance's attributes as a Kotlin map over its live `__dict__`
 * ([BoaInstance.attrDict]): keys that are not strings (`vars(obj)[1] = 2`)
 * stay in the dict but are not attributes.
 */
private class DictBackedAttributes(private val d: BoaDict) : AbstractMutableMap<String, Any?>() {
    override fun containsKey(key: String): Boolean = d.contains(key)
    override fun get(key: String): Any? = d.getOrNull(key)
    override fun put(key: String, value: Any?): Any? {
        val old = d.getOrNull(key)
        d.setItem(key, value)
        return old
    }
    override fun remove(key: String): Any? {
        val old = d.getOrNull(key)
        d.delItem(key)
        return old
    }
    override fun clear() = d.clear()
    override val entries: MutableSet<MutableMap.MutableEntry<String, Any?>>
        get() {
            val snapshot = d.entries().filter { it.first is String }
            return object : AbstractMutableSet<MutableMap.MutableEntry<String, Any?>>() {
                override val size: Int get() = snapshot.size
                override fun add(element: MutableMap.MutableEntry<String, Any?>): Boolean =
                    throw UnsupportedOperationException()
                override fun iterator(): MutableIterator<MutableMap.MutableEntry<String, Any?>> =
                    object : MutableIterator<MutableMap.MutableEntry<String, Any?>> {
                        private var i = 0
                        private var last: String? = null
                        override fun hasNext(): Boolean = i < snapshot.size
                        override fun next(): MutableMap.MutableEntry<String, Any?> {
                            val (k, v) = snapshot[i++]
                            val key = k as String
                            last = key
                            return object : MutableMap.MutableEntry<String, Any?> {
                                override val key: String = key
                                override val value: Any? = v
                                override fun setValue(newValue: Any?): Any? = put(key, newValue)
                            }
                        }
                        override fun remove() {
                            d.delItem(last ?: throw IllegalStateException())
                        }
                    }
            }
        }
}

/**
 * A method of `object` or `type` written in Kotlin that needs keyword
 * arguments or the interpreter's calls (`type.__call__`, `type.__new__`,
 * `object.__init_subclass__`, `object.__setattr__`): [body] gets the
 * arguments, the receiver first, and a call hook that passes keywords on
 * ([callKw]). Read through an instance or a class it binds ([bind]).
 *
 * @property owner The class it belongs to, for its repr (`<slot wrapper
 *                 '__init__' of 'object' objects>`).
 */
internal class BoaNative(
    val name: String,
    val owner: String,
    private val body: (List<Any?>, Map<String, Any?>, BoaCall) -> Any?
) : PyCallable {
    override val pyType: BoaType get() = Builtins.BUILTIN_FUNCTION_OR_METHOD

    override fun pyRepr(): String =
        if (name == "__new__") String.format("<built-in method __new__ of type object at 0x%016x>", System.identityHashCode(this).toLong())
        else "<slot wrapper '$name' of '$owner' objects>"

    override fun attr(name: String): Any? = when (name) {
        "__name__" -> this.name
        "__qualname__" -> "$owner.${this.name}"
        else -> PyObject.NO_ATTR
    }

    override fun pyCall(
        args: List<Any?>,
        kwargs: Map<String, Any?>,
        invoke: (Any?, List<Any?>, Map<String, Any?>) -> Any?
    ): Any? = body(args, kwargs, KwCallHook(invoke))

    /** This method bound to [receiver], which its calls get as their first argument. */
    fun bind(receiver: Any?): BoundNative = BoundNative(this, receiver)
}

/** A [BoaNative] bound to its receiver: `obj.__setattr__`, `Color.__call__`. */
internal class BoundNative(val native: BoaNative, val receiver: Any?) : PyCallable {
    override val pyType: BoaType get() = Builtins.BUILTIN_FUNCTION_OR_METHOD

    override fun pyRepr(): String = String.format(
        if (receiver is BoaType) "<built-in method %s of %s object at 0x%016x>" else "<method-wrapper '%s' of %s object at 0x%016x>",
        native.name, Py.typeName(receiver), System.identityHashCode(receiver).toLong()
    )

    override fun attr(name: String): Any? = when (name) {
        "__name__" -> native.name
        "__self__" -> receiver
        else -> PyObject.NO_ATTR
    }

    override fun pyEq(other: Any?): Boolean =
        other is BoundNative && other.native === native && Py.identical(other.receiver, receiver)

    override fun pyHash(): Int = System.identityHashCode(native) * 31 + System.identityHashCode(receiver)

    override fun pyCall(
        args: List<Any?>,
        kwargs: Map<String, Any?>,
        invoke: (Any?, List<Any?>, Map<String, Any?>) -> Any?
    ): Any? = native.pyCall(listOf(receiver) + args, kwargs, invoke)
}

/**
 * A call hook that also passes keyword arguments: what the evaluator hands
 * builtins (`Evaluator.callHook`) and what a [BoaNative] gets, so Kotlin
 * code that runs a class's machinery (`__init__`, `__init_subclass__`,
 * `__new__`) can call with keywords through [callKw].
 */
internal class KwCallHook(private val fn: (Any?, List<Any?>, Map<String, Any?>) -> Any?) : (Any?, List<Any?>) -> Any? {
    override fun invoke(f: Any?, args: List<Any?>): Any? = fn(f, args, emptyMap())
    fun withKw(f: Any?, args: List<Any?>, kwargs: Map<String, Any?>): Any? = fn(f, args, kwargs)
}

/**
 * Calls [f] with [args] and [kwargs] through [this] hook; keywords need a
 * [KwCallHook], which every interpreter's hook is.
 */
internal fun BoaCall.callKw(f: Any?, args: List<Any?>, kwargs: Map<String, Any?>): Any? = when {
    kwargs.isEmpty() -> this(f, args)
    this is KwCallHook -> withKw(f, args, kwargs)
    else -> throw IllegalStateException("keyword arguments need the interpreter's call hook")
}

/**
 * CPython's `mappingproxy`, a read-only view of a mapping: a class's
 * namespace (`C.__dict__`, `vars(C)`), or a dict (`types.MappingProxyType(d)`,
 * an enum's `__members__`). Live: it shows later changes to what it views.
 */
internal class BoaMappingProxy private constructor(private val cls: BoaClass?, private val target: BoaDict?) : PyObject {

    constructor(cls: BoaClass) : this(cls, null)

    constructor(d: BoaDict) : this(null, d)

    override val pyType: BoaType get() = TYPE

    private fun snapshot(): BoaDict {
        if (target != null) return target
        val d = BoaDict()
        for ((k, v) in cls!!.dict) d.setItem(k, v)
        return d
    }

    override fun pyRepr(): String = "mappingproxy(${Py.repr(snapshot())})"

    /** `str()` of a mappingproxy is its mapping's. */
    override fun pyStr(): String = Py.str(snapshot())

    override fun pyLen(): java.math.BigInteger = java.math.BigInteger.valueOf((target?.size ?: cls!!.dict.size).toLong())

    override fun pyIter(): Iterator<Any?> = (target?.keys() ?: ArrayList<Any?>(cls!!.dict.keys)).iterator()

    override fun pyContains(item: Any?): Boolean =
        target?.contains(item) ?: (item is String && cls!!.dict.containsKey(item))

    override fun pyGetItem(index: Any?): Any? {
        if (target != null) return target.getItem(index)
        if (index is String && cls!!.dict.containsKey(index)) return cls.dict[index]
        throw KeyError(index)
    }

    override fun pyEq(other: Any?): Boolean = when (other) {
        is BoaMappingProxy -> snapshot().pyEquals(other.snapshot())
        is BoaDict -> snapshot().pyEquals(other)
        else -> false
    }

    override fun attr(name: String): Any? = when (name) {
        "get" -> method("get") { a, _ ->
            if (a.isEmpty() || a.size > 2) throw TypeError("get expected at least 1 argument, got ${a.size}")
            if (pyContains(a[0])) pyGetItem(a[0]) else a.getOrNull(1)
        }
        "keys" -> method("keys") { _, _ -> BoaDictView(BoaDictView.Kind.KEYS, snapshot()) }
        "values" -> method("values") { _, _ -> BoaDictView(BoaDictView.Kind.VALUES, snapshot()) }
        "items" -> method("items") { _, _ -> BoaDictView(BoaDictView.Kind.ITEMS, snapshot()) }
        "copy" -> method("copy") { _, _ -> snapshot().let { s -> BoaDict().also { c -> for ((k, v) in s.entries()) c.setItem(k, v) } } }
        else -> PyObject.NO_ATTR
    }

    override fun pySetItem(index: Any?, value: Any?): Boolean =
        throw TypeError("'mappingproxy' object does not support item assignment")

    override fun pyDelItem(index: Any?): Boolean =
        throw TypeError("'mappingproxy' object does not support item deletion")

    companion object {
        /** `types.MappingProxyType`: `MappingProxyType(mapping)`. */
        val TYPE = BoaType("mappingproxy", { it is BoaMappingProxy }, { args ->
            if (args.size != 1) throw TypeError("mappingproxy() takes exactly one argument (${args.size} given)")
            when (val m = args[0]) {
                is BoaDict -> BoaMappingProxy(m)
                is BoaMappingProxy -> m
                else -> throw TypeError("mappingproxy() argument must be a mapping, not ${Py.typeName(m)}")
            }
        })
    }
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
