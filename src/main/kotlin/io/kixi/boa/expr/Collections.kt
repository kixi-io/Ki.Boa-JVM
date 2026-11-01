package io.kixi.boa.expr

import java.math.BigInteger

/**
 * The Kotlin half of Python's `collections` (`_collections`, as in CPython):
 * `deque`, `defaultdict`, `OrderedDict`, `Counter` and `namedtuple`, with
 * CPython 3.12's behavior, reprs and messages. The module `collections`
 * itself is written in Boa (`lib/collections/__init__.boa`); it imports
 * these and adds `ChainMap`, `UserDict`, `UserList` and `UserString`.
 *
 * `Counter`, `OrderedDict` and `defaultdict` are dicts: Kotlin subclasses
 * of [BoaDict], so every dict method, operator and builtin takes them
 * (`isinstance(c, dict)`, `dict(c)`, `json.dumps(c)`), and each adds its own
 * name, repr, methods and operators as a [PyObject]. A namedtuple's
 * instances are tuples ([TupleBase]); its class is an ordinary class, so a
 * script subclasses it.
 */
internal object CollectionsModule {

    val DEQUE: LibraryType = LibraryType(
        "deque", "collections", cType = true, supertypes = listOf(BoaClass.OBJECT),
        matcher = { it is BoaDeque }, sample = { BoaDeque(null) },
        constructKw = { args, kwargs, _ -> BoaDeque.construct(args, kwargs) }
    )

    val ORDERED_DICT: LibraryType = LibraryType(
        "OrderedDict", "collections", cType = true, supertypes = listOf(Builtins.DICT),
        matcher = { it is OrderedDict }, sample = { OrderedDict() },
        constructKw = { args, kwargs, _ ->
            if (args.size > 1) throw TypeError("expected at most 1 arguments, got ${args.size}")
            OrderedDict().also { d -> NativeDict.fill(d, args, kwargs) }
        },
        classAttrs = { t -> mapOf("fromkeys" to NativeDict.fromKeys(t) { OrderedDict() }) }
    )

    val DEFAULT_DICT: LibraryType = LibraryType(
        "defaultdict", "collections", cType = true, supertypes = listOf(Builtins.DICT),
        matcher = { it is DefaultDict }, sample = { DefaultDict(null, NO_CALL) },
        constructKw = { args, kwargs, call ->
            val factory = args.firstOrNull()
            if (factory != null && !Builtins.isCallable(factory)) throw TypeError("first argument must be callable or None")
            val rest = args.drop(1)
            if (rest.size > 1) throw TypeError("dict expected at most 1 argument, got ${rest.size}")
            DefaultDict(factory, call).also { d -> NativeDict.fill(d, rest, kwargs) }
        },
        classAttrs = { t -> mapOf("fromkeys" to NativeDict.fromKeys(t) { DefaultDict(null, NO_CALL) }) }
    )

    val COUNTER: LibraryType = LibraryType(
        "Counter", "collections", cType = false, supertypes = listOf(Builtins.DICT),
        matcher = { it is Counter }, sample = { Counter(NO_CALL) },
        constructKw = { args, kwargs, call ->
            if (args.size > 1) throw TypeError(
                "Counter.__init__() takes from 1 to 2 positional arguments but ${args.size + 1} were given"
            )
            Counter(call).also { c -> c.update(args.firstOrNull(), kwargs) }
        },
        classAttrs = { _ ->
            mapOf("fromkeys" to BoaCallable("fromkeys", 0, -1, null, "fromkeys") { _, _, _ ->
                throw BoaError("NotImplementedError", "Counter.fromkeys() is undefined.  Use Counter(iterable) instead.")
            })
        }
    )

    val TUPLEGETTER: LibraryType = LibraryType(
        "_tuplegetter", "collections", cType = true, supertypes = listOf(BoaClass.OBJECT),
        matcher = { it is TupleGetter }, sample = { TupleGetter(0, null) },
        constructKw = { args, kwargs, _ ->
            if (kwargs.isNotEmpty()) throw TypeError("_tuplegetter() takes no keyword arguments")
            if (args.size != 2) throw TypeError("_tuplegetter expected 2 arguments, got ${args.size}")
            val i = Py.index(args[0]) ?: throw TypeError("'${Py.typeName(args[0])}' object cannot be interpreted as an integer")
            TupleGetter(i.toInt(), args[1])
        }
    )

    /** The names `_collections` binds. */
    fun attributes(): Map<String, Any?> = linkedMapOf(
        "deque" to DEQUE,
        "defaultdict" to DEFAULT_DICT,
        "OrderedDict" to ORDERED_DICT,
        "Counter" to COUNTER,
        "namedtuple" to NamedTuples.NAMEDTUPLE,
        "_tuplegetter" to TUPLEGETTER,
        "_count_elements" to BoaCallable("_count_elements", 2, 2) { a ->
            val d = a[0] as? BoaDict ?: throw TypeError("_count_elements() argument 1 must be dict")
            Counter.countElements(d, a[1])
            null
        },
        // The `collections.abc` classes (`lib/_collections_abc.boa`) attach their checks here.
        "_abc_setup" to Abcs.SETUP,
        "_generic_alias" to BoaCallable("_generic_alias", 2, 2) { a ->
            val cls = a[0] as? BoaType ?: throw TypeError("_generic_alias() argument 1 must be a type")
            GenericAlias(cls, if (a[1] is BoaTuple) (a[1] as BoaTuple).items else listOf(a[1]))
        }
    )

    /** `name expected N arguments, got M`-style checks, in CPython's wordings per method. */
    internal fun noArgs(qual: String, args: List<Any?>, kwargs: Map<String, Any?>) {
        if (kwargs.isNotEmpty()) throw TypeError("$qual() takes no keyword arguments")
        if (args.isNotEmpty()) throw TypeError("$qual() takes no arguments (${args.size} given)")
    }

    internal fun exactlyOne(qual: String, args: List<Any?>, kwargs: Map<String, Any?>) {
        if (kwargs.isNotEmpty()) throw TypeError("$qual() takes no keyword arguments")
        if (args.size != 1) throw TypeError("$qual() takes exactly one argument (${args.size} given)")
    }

    /** A thread's values being rendered, so a container that holds itself prints `...`. */
    private val reprActive = ThreadLocal.withInitial { java.util.IdentityHashMap<Any, Boolean>() }

    /** [render] for [owner], or [recursive] while [owner] is already being rendered. */
    internal fun guardedRepr(owner: Any, recursive: String, render: () -> String): String {
        val active = reprActive.get()
        if (active.containsKey(owner)) return recursive
        active[owner] = true
        try {
            return render()
        } finally {
            active.remove(owner)
        }
    }

    /** A bound method whose body gets the call hook, for methods that call back into scripts. */
    internal fun bound(
        receiver: PyObject, name: String,
        body: (List<Any?>, Map<String, Any?>, BoaCall) -> Any?
    ): BoaBoundMethod = BoaBoundMethod(name, receiver.tpName, receiver) { _, a, k, c -> body(a, k, c) }
}

/**
 * A type of a library module written in Kotlin (`collections.deque`,
 * `collections.Counter`): a [NativeType] whose `__name__` is its own short
 * name and whose repr names its module (`<class 'collections.deque'>`), with
 * class-level attributes ([classAttrs]: `OrderedDict.fromkeys`).
 * [supertypes] are its built-in bases, for `issubclass(Counter, dict)`. It
 * is not a class a script may subclass (CPython allows that; Boa says so).
 *
 * @property cType True for a type CPython writes in C, whose name in error
 *                 messages carries its module (`'collections.deque' object`);
 *                 a type written in Python (`Counter`) is named plainly.
 * @property sample An empty value of the type, for `issubclass` against the
 *                  `collections.abc` classes.
 */
internal class LibraryType(
    name: String,
    private val module: String,
    cType: Boolean,
    private val supertypes: List<BoaType>,
    matcher: (Any?) -> Boolean,
    val sample: () -> Any?,
    constructKw: (List<Any?>, Map<String, Any?>, BoaCall) -> Any?,
    private val classAttrs: (LibraryType) -> Map<String, Any?> = { emptyMap() }
) : NativeType(name, name, matcher, constructKw) {

    /** CPython's `tp_name` of the type, which error messages about its values show. */
    val instanceName: String = if (cType) "$module.$name" else name

    private val attrs: Map<String, Any?> by lazy { classAttrs(this) }

    override val reprName: String get() = "$module.$name"
    override fun pyRepr(): String = "<class '$reprName'>"

    override fun attr(name: String): Any? = when {
        attrs.containsKey(name) -> attrs[name]
        name == "__module__" -> module
        name == "__qualname__" -> this.name
        else -> throw AttributeError("type object '$instanceName' has no attribute '$name'")
    }

    /** `issubclass(this, t)` among the built-in types. */
    fun isSubtypeOf(t: BoaType): Boolean = supertypes.any { it === t || (it is LibraryType && it.isSubtypeOf(t)) }
}

// ── deque ───────────────────────────────────────────────────────────────────

/**
 * `collections.deque`: a double-ended queue, optionally bounded by [maxlen]
 * (appending to a full deque drops an item from the other end). Every
 * structural change bumps [state], so an iterator over a deque that changes
 * raises CPython's `RuntimeError: deque mutated during iteration`.
 */
internal class BoaDeque(val maxlen: Int?) : PyObject {

    val items = ArrayDeque<Any?>()
    private var state = 0

    override val pyType: BoaType get() = CollectionsModule.DEQUE
    override val tpName: String get() = "collections.deque"

    fun append(x: Any?) {
        state++
        if (maxlen == 0) return
        if (items.size == maxlen) items.removeFirst()
        items.addLast(x)
    }

    fun appendLeft(x: Any?) {
        state++
        if (maxlen == 0) return
        if (items.size == maxlen) items.removeLast()
        items.addFirst(x)
    }

    fun extend(iterable: Any?) {
        // `d.extend(d)` extends by what the deque held when the call began.
        val source = if (iterable === this) items.toList().iterator() else Py.iterator(iterable)
        for (x in source) append(x)
    }

    fun extendLeft(iterable: Any?) {
        val source = if (iterable === this) items.toList().iterator() else Py.iterator(iterable)
        for (x in source) appendLeft(x)
    }

    fun clear() {
        state++
        items.clear()
    }

    fun copy(): BoaDeque = BoaDeque(maxlen).also { it.items.addAll(items) }

    fun rotate(n: Long) {
        val size = items.size
        if (size <= 1) return
        var k = (n % size).toInt()
        if (k < 0) k += size
        state++
        repeat(k) { items.addFirst(items.removeLast()) }
    }

    /** Runs [body] over the items, raising CPython's error if a comparison changes the deque. */
    private inline fun scan(body: (Int, Any?) -> Boolean): Int {
        val start = state
        val n = items.size
        for (i in 0 until n) {
            val x = items[i]
            val hit = body(i, x)
            if (state != start || items.size != n) throw RuntimeError("deque mutated during iteration")
            if (hit) return i
        }
        return -1
    }

    private fun index(v: Any?, what: String): Int {
        val i = Py.index(v) ?: throw TypeError("sequence index must be integer, not '${Py.typeName(v)}'")
        val size = items.size.toBigInteger()
        val j = if (i.signum() < 0) i.add(size) else i
        if (j.signum() < 0 || j >= size) throw IndexError("deque index out of range")
        return j.toInt()
    }

    override fun pyRepr(): String = CollectionsModule.guardedRepr(this, "[...]") {
        val body = "[" + items.joinToString(", ") { Py.repr(it) } + "]"
        if (maxlen == null) "deque($body)" else "deque($body, maxlen=$maxlen)"
    }

    override fun pyEq(other: Any?): Boolean {
        if (other !is BoaDeque) return false
        if (other === this) return true
        if (items.size != other.items.size) return false
        for (i in items.indices) if (!Py.elemEq(items[i], other.items[i])) return false
        return true
    }

    override fun pyRichCompare(op: CmpOp, other: Any?): Any? {
        if (other !is BoaDeque) return PyObject.NO_ATTR
        val n = minOf(items.size, other.items.size)
        for (i in 0 until n) {
            if (Py.elemEq(items[i], other.items[i])) continue
            return Ops.richCompare(op, items[i], other.items[i])
        }
        val a = items.size
        val b = other.items.size
        return when (op) {
            CmpOp.LT -> a < b
            CmpOp.LE -> a <= b
            CmpOp.GT -> a > b
            else -> a >= b
        }
    }

    override fun pyHash(): Int = throw TypeError("unhashable type: 'collections.deque'")

    override fun pyLen(): BigInteger = items.size.toBigInteger()

    override fun pyIter(): Iterator<Any?> = iterator("_deque_iterator", reversed = false)

    override fun pyReversed(): Any? = iterator("_deque_reverse_iterator", reversed = true)

    private fun iterator(name: String, reversed: Boolean): BoaIterator {
        val start = state
        val n = items.size
        return object : BoaIterator("collections.$name", emptyList<Any?>().iterator()) {
            private var i = 0
            override fun hasNext(): Boolean {
                if (state != start || items.size != n) throw RuntimeError("deque mutated during iteration")
                return i < n
            }
            override fun next(): Any? {
                if (!hasNext()) throw NoSuchElementException()
                val x = items[if (reversed) n - 1 - i else i]
                i++
                return x
            }
        }
    }

    override fun pyContains(item: Any?): Boolean = scan { _, x -> Py.elemEq(x, item) } >= 0

    override fun pyGetItem(index: Any?): Any? = items[index(index, "get")]

    override fun pySetItem(index: Any?, value: Any?): Boolean {
        items[index(index, "set")] = value
        return true
    }

    override fun pyDelItem(index: Any?): Boolean {
        val i = index(index, "del")
        state++
        items.removeAt(i)
        return true
    }

    override fun pySetAttr(name: String, value: Any?): Boolean {
        if (name == "maxlen") throw AttributeError("attribute 'maxlen' of 'collections.deque' objects is not writable")
        throw AttributeError("'collections.deque' object has no attribute '$name'")
    }

    override fun pyBinary(op: TokenType, other: Any?, reflected: Boolean): Any? = when (op) {
        TokenType.PLUS -> if (reflected) PyObject.NO_ATTR else {
            if (other !is BoaDeque) throw TypeError("can only concatenate deque (not \"${Py.typeName(other)}\") to deque")
            copy().also { it.extend(other) }
        }
        TokenType.STAR -> {
            if (other is String || other is BoaTuple || other is List<*> || other is BoaBytes)
                throw TypeError("can't multiply sequence by non-int of type '${if (reflected) tpName else Py.typeName(other)}'")
            val n = Py.index(other) ?: throw TypeError("can't multiply sequence by non-int of type '${Py.typeName(other)}'")
            copy().also { it.repeat(n) }
        }
        else -> PyObject.NO_ATTR
    }

    override fun pyInPlace(op: TokenType, other: Any?): Any? = when (op) {
        TokenType.PLUS -> { extend(other); this }
        TokenType.STAR -> {
            val n = Py.index(other) ?: throw TypeError("can't multiply sequence by non-int of type '${Py.typeName(other)}'")
            repeat(n); this
        }
        else -> PyObject.NO_ATTR
    }

    /** `d *= n`: the items [n] times over, the oldest dropped past [maxlen]. */
    private fun repeat(n: BigInteger) {
        if (n.signum() <= 0) return clear()
        val snapshot = items.toList()
        if (n.bitLength() > 31 || snapshot.size.toLong() * n.toLong() > Int.MAX_VALUE && maxlen == null)
            throw BoaError("MemoryError", "")
        for (k in 1 until n.toInt()) for (x in snapshot) append(x)
        if (maxlen != null) while (items.size > maxlen) items.removeFirst()
    }

    override fun attr(name: String): Any? = when (name) {
        "maxlen" -> maxlen?.toBigInteger()
        "append" -> method(name) { a, k -> CollectionsModule.exactlyOne("deque.append", a, k); append(a[0]); null }
        "appendleft" -> method(name) { a, k -> CollectionsModule.exactlyOne("deque.appendleft", a, k); appendLeft(a[0]); null }
        "extend" -> method(name) { a, k -> CollectionsModule.exactlyOne("deque.extend", a, k); extend(a[0]); null }
        "extendleft" -> method(name) { a, k -> CollectionsModule.exactlyOne("deque.extendleft", a, k); extendLeft(a[0]); null }
        "pop" -> method(name) { a, k ->
            CollectionsModule.noArgs("deque.pop", a, k)
            if (items.isEmpty()) throw IndexError("pop from an empty deque")
            state++
            items.removeLast()
        }
        "popleft" -> method(name) { a, k ->
            CollectionsModule.noArgs("deque.popleft", a, k)
            if (items.isEmpty()) throw IndexError("pop from an empty deque")
            state++
            items.removeFirst()
        }
        "clear" -> method(name) { a, k -> CollectionsModule.noArgs("deque.clear", a, k); clear(); null }
        "copy", "__copy__" -> method(name) { a, k -> CollectionsModule.noArgs("deque.$name", a, k); copy() }
        "count" -> method(name) { a, k ->
            CollectionsModule.exactlyOne("deque.count", a, k)
            var n = 0L
            scan { _, x -> if (Py.elemEq(x, a[0])) n++; false }
            n.toBigInteger()
        }
        "index" -> method(name) { a, k ->
            if (k.isNotEmpty()) throw TypeError("index() takes no keyword arguments")
            if (a.isEmpty()) throw TypeError("index() takes at least 1 argument (0 given)")
            if (a.size > 3) throw TypeError("index() takes at most 3 arguments (${a.size} given)")
            val size = items.size
            fun bound(v: Any?): Int {
                val i = Py.index(v) ?: throw TypeError("slice indices must be integers or have an __index__ method")
                val j = if (i.signum() < 0) i.add(size.toBigInteger()) else i
                return j.max(BigInteger.ZERO).min(size.toBigInteger()).toInt()
            }
            val start = if (a.size > 1) bound(a[1]) else 0
            val stop = if (a.size > 2) bound(a[2]) else size
            val begin = state
            var found = -1
            for (i in start until stop) {
                val hit = Py.elemEq(items[i], a[0])
                if (state != begin || items.size != size) throw RuntimeError("deque mutated during iteration")
                if (hit) { found = i; break }
            }
            if (found < 0) throw ValueError("${Py.repr(a[0])} is not in deque")
            found.toBigInteger()
        }
        "insert" -> method(name) { a, k ->
            if (k.isNotEmpty()) throw TypeError("insert() takes no keyword arguments")
            if (a.size != 2) throw TypeError("insert() takes exactly 2 arguments (${a.size} given)")
            val i = Py.index(a[0]) ?: throw TypeError("'${Py.typeName(a[0])}' object cannot be interpreted as an integer")
            if (maxlen != null && items.size >= maxlen) throw IndexError("deque already at its maximum size")
            val size = items.size.toBigInteger()
            val j = (if (i.signum() < 0) i.add(size) else i).max(BigInteger.ZERO).min(size).toInt()
            state++
            items.add(j, a[1])
            null
        }
        "remove" -> method(name) { a, k ->
            CollectionsModule.exactlyOne("deque.remove", a, k)
            val i = scan { _, x -> Py.elemEq(x, a[0]) }
            if (i < 0) throw ValueError("${Py.repr(a[0])} is not in deque")
            state++
            items.removeAt(i)
            null
        }
        "reverse" -> method(name) { a, k -> CollectionsModule.noArgs("deque.reverse", a, k); items.reverse(); null }
        "rotate" -> method(name) { a, k ->
            if (k.isNotEmpty()) throw TypeError("deque.rotate() takes no keyword arguments")
            if (a.size > 1) throw TypeError("deque.rotate expected at most 1 argument, got ${a.size}")
            val n = if (a.isEmpty()) BigInteger.ONE
            else Py.index(a[0]) ?: throw TypeError("'${Py.typeName(a[0])}' object cannot be interpreted as an integer")
            rotate(n.mod(maxOf(items.size, 1).toBigInteger()).toLong())
            null
        }
        else -> throw AttributeError("'collections.deque' object has no attribute '$name'")
    }

    companion object {
        /** `deque(iterable=(), maxlen=None)`, with CPython's checks. */
        fun construct(args: List<Any?>, kwargs: Map<String, Any?>): BoaDeque {
            for (k in kwargs.keys) if (k != "iterable" && k != "maxlen")
                throw TypeError("'$k' is an invalid keyword argument for deque()")
            if (args.size + kwargs.size > 2) throw TypeError("deque() takes at most 2 arguments (${args.size + kwargs.size} given)")
            val iterable = if (args.isNotEmpty()) args[0] else kwargs["iterable"]
            val m = if (args.size > 1) args[1] else kwargs["maxlen"]
            val maxlen = when (m) {
                null -> null
                is BigInteger, is Boolean -> {
                    val n = Py.asBigInt(m)!!
                    if (n.signum() < 0) throw ValueError("maxlen must be non-negative")
                    if (n.bitLength() > 31) throw OverflowError("Python int too large to convert to C ssize_t")
                    n.toInt()
                }
                else -> throw TypeError("an integer is required")
            }
            val d = BoaDeque(maxlen)
            if (iterable != null) d.extend(iterable)
            return d
        }
    }
}

// ── dict subclasses ─────────────────────────────────────────────────────────

/**
 * A dict subclass written in Kotlin: a [BoaDict] to every part of the
 * runtime, with its own type, name, repr and methods; the rest of its
 * methods are `dict`'s ([Methods.dictMethod]).
 */
internal abstract class NativeDict(val type: LibraryType) : BoaDict(), PyObject {

    override val pyType: BoaType get() = type
    override val tpName: String get() = type.instanceName

    /** This type's own method or attribute [name], or [PyObject.NO_ATTR]. */
    protected abstract fun own(name: String): Any?

    /** An empty dict of this type with this one's settings (a defaultdict's factory). */
    abstract fun fresh(): NativeDict

    override fun attr(name: String): Any? {
        val v = own(name)
        if (v !== PyObject.NO_ATTR) return v
        return Methods.dictMethod(this, name) ?: throw AttributeError("'$tpName' object has no attribute '$name'")
    }

    override fun pySetAttr(name: String, value: Any?): Boolean = false

    /** The entries as a dict literal shows them: `{'a': 1}`. */
    protected fun dictText(entries: List<Pair<Any?, Any?>> = entries()): String =
        CollectionsModule.guardedRepr(this, "{...}") {
            "{" + entries.joinToString(", ") { Py.repr(it.first) + ": " + Py.repr(it.second) } + "}"
        }

    /** A copy of this dict, its type and settings kept (`od.copy()`, `dd.copy()`). */
    fun copyOf(): NativeDict = fresh().also { c -> for ((k, v) in entries()) c.setItem(k, v) }

    /** `d | other` and `other | d` for a dict [other]: this type, the right operand's entries winning. */
    protected fun merge(other: Any?, reflected: Boolean): Any? {
        if (other !is BoaDict) return PyObject.NO_ATTR
        val out = fresh()
        val (first, second) = if (reflected) other to this else this to other
        for ((k, v) in first.entries()) out.setItem(k, v)
        for ((k, v) in second.entries()) out.setItem(k, v)
        return out
    }

    companion object {
        /** `dict.__init__`'s filling: a mapping or pairs ([Methods.dictMergeFrom]), then the keywords. */
        fun fill(d: BoaDict, args: List<Any?>, kwargs: Map<String, Any?>) {
            if (args.isNotEmpty()) Methods.dictMergeFrom(d, args[0])
            for ((k, v) in kwargs) d.setItem(k, v)
        }

        /** `T.fromkeys(iterable, value=None)`, a class method that also reads through an instance. */
        fun fromKeys(t: LibraryType, make: () -> BoaDict): BoaCallable =
            BoaCallable("fromkeys", 0, -1, null, "fromkeys") { a, k, _ ->
                if (k.isNotEmpty()) throw TypeError("${t.name}.fromkeys() takes no keyword arguments")
                if (a.isEmpty() || a.size > 2) throw TypeError(
                    "fromkeys expected ${if (a.isEmpty()) "at least 1 argument" else "at most 2 arguments"}, got ${a.size}"
                )
                val d = make()
                for (key in Py.iterator(a[0])) d.setItem(key, a.getOrNull(1))
                d
            }
    }
}

/**
 * `collections.OrderedDict`: a dict that remembers its order as every dict
 * does, compares order-sensitively with another OrderedDict, and adds
 * `move_to_end` and `popitem(last=False)`. Its views are `odict_keys` and
 * friends; its repr is 3.12's `OrderedDict({'a': 1})`.
 */
internal class OrderedDict : NativeDict(CollectionsModule.ORDERED_DICT) {

    override val viewPrefix: String get() = "odict"

    override fun fresh(): NativeDict = OrderedDict()

    override fun pyRepr(): String = when {
        size == 0 -> "OrderedDict()"
        // An OrderedDict inside itself prints as `...`, as CPython's does.
        else -> CollectionsModule.guardedRepr(this, "...") {
            "OrderedDict({" + entries().joinToString(", ") { Py.repr(it.first) + ": " + Py.repr(it.second) } + "})"
        }
    }

    override fun pyEquals(other: BoaDict): Boolean {
        if (!super.pyEquals(other)) return false
        if (other !is OrderedDict) return true
        val a = keys()
        val b = other.keys()
        for (i in a.indices) if (!Py.elemEq(a[i], b[i])) return false
        return true
    }

    override fun pyBinary(op: TokenType, other: Any?, reflected: Boolean): Any? =
        if (op == TokenType.PIPE) merge(other, reflected) else PyObject.NO_ATTR

    override fun own(name: String): Any? = when (name) {
        "move_to_end" -> method(name) { a, k ->
            val args = Args("move_to_end", listOf("key", "last"), 1, a, k, mapOf("last" to true))
            if (!moveToEnd(args["key"], args.bool("last"))) throw KeyError(args["key"])
            null
        }
        "popitem" -> method(name) { a, k ->
            val args = Args("popitem", listOf("last"), 0, a, k, mapOf("last" to true))
            val (key, value) = (if (args.bool("last")) popLastEntry() else popFirstEntry())
                ?: throw KeyError("dictionary is empty")
            BoaTuple(listOf(key, value))
        }
        "copy", "__copy__" -> method(name) { a, k -> CollectionsModule.noArgs("OrderedDict.$name", a, k); copyOf() }
        "fromkeys" -> type.attr("fromkeys")
        else -> PyObject.NO_ATTR
    }
}

/**
 * `collections.defaultdict`: `d[key]` for a missing key stores and returns
 * `default_factory()` (CPython's `__missing__`); with no factory it is a
 * KeyError. [call] is the hook of the interpreter that made it, which calls
 * the factory.
 */
internal class DefaultDict(var factory: Any?, private val call: BoaCall) : NativeDict(CollectionsModule.DEFAULT_DICT) {

    override fun fresh(): NativeDict = DefaultDict(factory, call)

    override fun getItem(key: Any?): Any? = if (contains(key)) super.getItem(key) else missing(key)

    /** `__missing__(key)`: the factory's value, stored under [key]. */
    private fun missing(key: Any?): Any? {
        val f = factory ?: throw KeyError(key)
        val v = call(f, emptyList())
        setItem(key, v)
        return v
    }

    override fun pyRepr(): String {
        val f = CollectionsModule.guardedRepr(this, "...") { Py.repr(factory) }
        return "defaultdict($f, ${dictText()})"
    }

    override fun pyBinary(op: TokenType, other: Any?, reflected: Boolean): Any? =
        if (op == TokenType.PIPE) merge(other, reflected) else PyObject.NO_ATTR

    override fun pySetAttr(name: String, value: Any?): Boolean {
        if (name != "default_factory") throw AttributeError("'collections.defaultdict' object has no attribute '$name'")
        factory = value
        return true
    }

    override fun own(name: String): Any? = when (name) {
        "default_factory" -> factory
        "__missing__" -> method(name) { a, k -> CollectionsModule.exactlyOne("defaultdict.__missing__", a, k); missing(a[0]) }
        "copy", "__copy__" -> method(name) { a, k -> CollectionsModule.noArgs("defaultdict.$name", a, k); copyOf() }
        "fromkeys" -> type.attr("fromkeys")
        else -> PyObject.NO_ATTR
    }
}

/**
 * `collections.Counter`, CPython 3.12's pure-Python class: a dict of counts
 * where a missing key counts 0, with `most_common`, `elements`, `total`,
 * counting `update` and `subtract`, multiset operators (`+ - | &`, unary
 * `+` and `-`, their in-place forms) and inclusion comparisons. The counts
 * are any values (`Ops` does the arithmetic). [call] is the creating
 * interpreter's hook, for reading a script's mapping by its `items()`.
 */
internal class Counter(private val call: BoaCall) : NativeDict(CollectionsModule.COUNTER) {

    override fun fresh(): NativeDict = Counter(call)

    override fun getItem(key: Any?): Any? = if (contains(key)) super.getItem(key) else BigInteger.ZERO

    /** `del c[key]` without a KeyError for a missing key. */
    override fun pyDelItem(index: Any?): Boolean {
        delItem(index)
        return true
    }

    /** The entries of [m] as a mapping (a dict, or a script's mapping by `items()`), or null when it is none. */
    private fun mappingItems(m: Any?): List<Pair<Any?, Any?>>? = when {
        m is BoaDict -> m.entries()
        m is BoaInstance && Abcs.isInstance("Mapping", m) -> items(m)
        else -> null
    }

    /** `other.items()` as pairs, for the in-place operators (CPython's AttributeError when it has none). */
    private fun items(other: Any?): List<Pair<Any?, Any?>> {
        if (other is BoaDict) return other.entries()
        val view = call(Methods.getAttr(other, "items"), emptyList())
        return Py.iterator(view).asSequence().map { pair ->
            val p = Py.iterator(pair).asSequence().toList()
            if (p.size != 2) throw ValueError(
                if (p.size < 2) "not enough values to unpack (expected 2, got ${p.size})"
                else "too many values to unpack (expected 2)"
            )
            p[0] to p[1]
        }.toList()
    }

    private fun get0(key: Any?): Any? = if (contains(key)) getOrNull(key) else BigInteger.ZERO

    /** `update(iterable=None, /, **kwds)`: counts added from a mapping, or each element of an iterable counted. */
    fun update(iterable: Any?, kwargs: Map<String, Any?>) {
        if (iterable != null) {
            val m = mappingItems(iterable)
            when {
                m == null -> countElements(this, iterable)
                size == 0 -> if (iterable is BoaDict) for ((k, v) in m) setItem(k, v) else Methods.dictMergeFrom(this, iterable)
                else -> for ((k, v) in m) setItem(k, Ops.binary(TokenType.PLUS, v, get0(k)))
            }
        }
        if (kwargs.isNotEmpty()) update(BoaDict().also { d -> kwargs.forEach { (k, v) -> d.setItem(k, v) } }, emptyMap())
    }

    /** `subtract(iterable=None, /, **kwds)`: counts taken away, which may go to zero or below. */
    fun subtract(iterable: Any?, kwargs: Map<String, Any?>) {
        if (iterable != null) {
            val m = mappingItems(iterable)
            if (m != null) for ((k, v) in m) setItem(k, Ops.binary(TokenType.MINUS, get0(k), v))
            else for (x in Py.iterator(iterable)) setItem(x, Ops.binary(TokenType.MINUS, get0(x), BigInteger.ONE))
        }
        if (kwargs.isNotEmpty()) subtract(BoaDict().also { d -> kwargs.forEach { (k, v) -> d.setItem(k, v) } }, emptyMap())
    }

    /** The items by count, largest first; equal counts keep their order (`sorted(..., reverse=True)`). */
    private fun byCount(): List<Pair<Any?, Any?>> {
        val es = entries()
        return es.indices.sortedWith { a, b ->
            when {
                Ops.compare(CmpOp.LT, es[b].second, es[a].second) -> -1
                Ops.compare(CmpOp.LT, es[a].second, es[b].second) -> 1
                else -> 0
            }
        }.map { es[it] }
    }

    override fun pyRepr(): String {
        if (size == 0) return "Counter()"
        val ordered = try {
            byCount()
        } catch (e: BoaError) {
            if (!SpecialMethods.raised(e, Exceptions.TYPE_ERROR)) throw e
            entries()
        }
        return "Counter(${dictText(ordered)})"
    }

    /** CPython 3.10's equality: a missing element counts as zero. */
    override fun pyEquals(other: BoaDict): Boolean {
        if (other !is Counter) return super.pyEquals(other)
        return allPairs(other) { a, b -> Py.eq(a, b) }
    }

    /** `all(test(self[e], other[e]) for c in (self, other) for e in c)`. */
    private fun allPairs(other: Counter, test: (Any?, Any?) -> Boolean): Boolean {
        for (k in keys()) if (!test(getItem(k), other.getItem(k))) return false
        for (k in other.keys()) if (!test(getItem(k), other.getItem(k))) return false
        return true
    }

    override fun pyRichCompare(op: CmpOp, other: Any?): Any? {
        if (other !is Counter) return PyObject.NO_ATTR
        val le = { allPairs(other) { a, b -> Ops.compare(CmpOp.LE, a, b) } }
        val ge = { allPairs(other) { a, b -> Ops.compare(CmpOp.GE, a, b) } }
        return when (op) {
            CmpOp.LE -> le()
            CmpOp.LT -> le() && !pyEquals(other)
            CmpOp.GE -> ge()
            else -> ge() && !pyEquals(other)
        }
    }

    private fun positive(v: Any?): Boolean = Ops.compare(CmpOp.GT, v, BigInteger.ZERO)
    private fun negative(v: Any?): Boolean = Ops.compare(CmpOp.LT, v, BigInteger.ZERO)

    override fun pyBinary(op: TokenType, other: Any?, reflected: Boolean): Any? {
        if (other !is Counter || reflected) return PyObject.NO_ATTR
        val out = Counter(call)
        when (op) {
            TokenType.PLUS -> {
                for ((k, v) in entries()) Ops.binary(TokenType.PLUS, v, other.getItem(k)).let { if (positive(it)) out.setItem(k, it) }
                for ((k, v) in other.entries()) if (!contains(k) && positive(v)) out.setItem(k, v)
            }
            TokenType.MINUS -> {
                for ((k, v) in entries()) Ops.binary(TokenType.MINUS, v, other.getItem(k)).let { if (positive(it)) out.setItem(k, it) }
                for ((k, v) in other.entries()) if (!contains(k) && negative(v))
                    out.setItem(k, Ops.binary(TokenType.MINUS, BigInteger.ZERO, v))
            }
            TokenType.PIPE -> {
                for ((k, v) in entries()) {
                    val o = other.getItem(k)
                    val n = if (Ops.compare(CmpOp.LT, v, o)) o else v
                    if (positive(n)) out.setItem(k, n)
                }
                for ((k, v) in other.entries()) if (!contains(k) && positive(v)) out.setItem(k, v)
            }
            TokenType.AMP -> for ((k, v) in entries()) {
                val o = other.getItem(k)
                val n = if (Ops.compare(CmpOp.LT, v, o)) v else o
                if (positive(n)) out.setItem(k, n)
            }
            else -> return PyObject.NO_ATTR
        }
        return out
    }

    override fun pyUnary(op: TokenType): Any? {
        val out = Counter(call)
        when (op) {
            TokenType.PLUS -> for ((k, v) in entries()) if (positive(v)) out.setItem(k, v)
            TokenType.MINUS -> for ((k, v) in entries()) if (negative(v)) out.setItem(k, Ops.binary(TokenType.MINUS, BigInteger.ZERO, v))
            else -> return PyObject.NO_ATTR
        }
        return out
    }

    /** CPython's in-place operators read `other.items()` whatever it is, then keep the positive counts. */
    override fun pyInPlace(op: TokenType, other: Any?): Any? {
        when (op) {
            TokenType.PLUS -> for ((k, v) in items(other)) setItem(k, Ops.binary(TokenType.PLUS, getItem(k), v))
            TokenType.MINUS -> for ((k, v) in items(other)) setItem(k, Ops.binary(TokenType.MINUS, getItem(k), v))
            TokenType.PIPE -> for ((k, v) in items(other)) if (Ops.compare(CmpOp.GT, v, getItem(k))) setItem(k, v)
            TokenType.AMP -> for ((k, v) in entries()) {
                val ov = Ops.getItem(other, k)
                if (Ops.compare(CmpOp.LT, ov, v)) setItem(k, ov)
            }
            else -> return PyObject.NO_ATTR
        }
        for (k in entries().filter { !positive(it.second) }.map { it.first }) delItem(k)
        return this
    }

    override fun own(name: String): Any? = when (name) {
        "most_common" -> method(name) { a, k ->
            val args = Args("most_common", listOf("n"), 0, a, k)
            val n = args["n"]
            val all = byCount()
            val chosen = if (n == null) all else {
                val count = Py.index(n) ?: throw TypeError("'${Py.typeName(n)}' object cannot be interpreted as an integer")
                if (count.signum() <= 0) emptyList() else all.take(count.min(Int.MAX_VALUE.toBigInteger()).toInt())
            }
            chosen.mapTo(ArrayList<Any?>()) { BoaTuple(listOf(it.first, it.second)) }
        }
        "elements" -> method(name) { a, k ->
            CollectionsModule.noArgs("Counter.elements", a, k)
            val es = entries()
            BoaIterator("itertools.chain", sequence {
                for ((key, count) in es) {
                    val n = Py.index(count) ?: throw TypeError("'${Py.typeName(count)}' object cannot be interpreted as an integer")
                    var i = BigInteger.ZERO
                    while (i < n) { yield(key); i = i.add(BigInteger.ONE) }
                }
            }.iterator())
        }
        "total" -> method(name) { a, k ->
            CollectionsModule.noArgs("Counter.total", a, k)
            entries().fold(BigInteger.ZERO as Any?) { acc, e -> Ops.binary(TokenType.PLUS, acc, e.second) }
        }
        "update", "subtract" -> method(name) { a, k ->
            if (a.size > 1) throw TypeError(
                "Counter.$name() takes from 1 to 2 positional arguments but ${a.size + 1} were given"
            )
            if (name == "update") update(a.firstOrNull(), k) else subtract(a.firstOrNull(), k)
            null
        }
        "__missing__" -> method(name) { a, k ->
            if (k.isNotEmpty() || a.size != 1) throw TypeError(
                if (a.size > 1) "Counter.__missing__() takes 2 positional arguments but ${a.size + 1} were given"
                else "Counter.__missing__() missing 1 required positional argument: 'key'"
            )
            BigInteger.ZERO
        }
        "copy", "__copy__" -> method(name) { a, k ->
            if (a.isNotEmpty()) throw TypeError("Counter.$name() takes 1 positional argument but ${a.size + 1} were given")
            if (k.isNotEmpty()) throw TypeError("Counter.$name() got an unexpected keyword argument '${k.keys.first()}'")
            copyOf()
        }
        "fromkeys" -> type.attr("fromkeys")
        else -> PyObject.NO_ATTR
    }

    companion object {
        /** `_count_elements(mapping, iterable)`: each element's count in [d] goes up by one. */
        fun countElements(d: BoaDict, iterable: Any?) {
            for (x in Py.iterator(iterable)) {
                val cur = if (d.contains(x)) d.getOrNull(x) else BigInteger.ZERO
                d.setItem(x, Ops.binary(TokenType.PLUS, cur, BigInteger.ONE))
            }
        }
    }
}
