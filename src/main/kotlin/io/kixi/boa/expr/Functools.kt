package io.kixi.boa.expr

import java.math.BigInteger

/** A [PyCallable] read through an instance: called with the instance first, as a bound method is. */
internal class BoundPyCallable(val func: PyCallable, val receiver: Any?) : PyCallable {
    override val pyType: BoaType get() = Builtins.typeOf(func)
    override fun pyRepr(): String = "<bound method ${func.pyRepr()} of ${Py.repr(receiver)}>"
    override fun attr(name: String): Any? = when (name) {
        "__self__" -> receiver
        "__func__" -> func
        else -> func.attr(name)
    }
    override fun pyCall(args: List<Any?>, kwargs: Map<String, Any?>, invoke: (Any?, List<Any?>, Map<String, Any?>) -> Any?): Any? =
        func.pyCall(listOf(receiver) + args, kwargs, invoke)
}

/**
 * Python's `functools` (`reduce`, `partial`, `wraps`, `lru_cache`, `cache`,
 * `cached_property`, `total_ordering`, `cmp_to_key`), CPython 3.12's
 * behavior and messages.
 */
internal object FunctoolsModule {

    // ── partial ─────────────────────────────────────────────────────────────

    /** `partial(f, 1, unit='mM')`: [func] with those arguments put first. A partial of a partial flattens, as in CPython. */
    class Partial(val func: Any?, val args: List<Any?>, val keywords: Map<String, Any?>) : PyCallable {
        override val pyType: BoaType get() = PARTIAL
        override fun pyRepr(): String = "functools.partial(" +
                (listOf(Py.repr(func)) + args.map { Py.repr(it) } + keywords.map { (k, v) -> "$k=${Py.repr(v)}" })
                    .joinToString(", ") + ")"
        override fun attr(name: String): Any? = when (name) {
            "func" -> func
            "args" -> BoaTuple(args)
            "keywords" -> BoaDict().also { d -> keywords.forEach { (k, v) -> d.setItem(k, v) } }
            else -> PyObject.NO_ATTR
        }
        override fun pyCall(args: List<Any?>, kwargs: Map<String, Any?>, invoke: (Any?, List<Any?>, Map<String, Any?>) -> Any?): Any? =
            invoke(func, this.args + args, LinkedHashMap(keywords).apply { putAll(kwargs) })
    }

    val PARTIAL = BoaType("functools.partial", { it is Partial }, null) { args, kwargs, _ ->
        if (args.isEmpty()) throw TypeError("type 'partial' takes at least one argument")
        val f = args[0]
        if (!isCallable(f)) throw TypeError("the first argument must be callable")
        if (f is Partial) Partial(f.func, f.args + args.drop(1), LinkedHashMap(f.keywords).apply { putAll(kwargs) })
        else Partial(f, args.drop(1), LinkedHashMap(kwargs))
    }

    private fun isCallable(v: Any?): Boolean = when (v) {
        is BoaFunction, is BoaCallable, is BoaBoundMethod, is BoaMethod, is BoaType,
        is BoaStaticMethod, is BoaClassMethod, is PyCallable -> true
        is BoaInstance -> v.cls.lookup("__call__") != null
        else -> false
    }

    // ── reduce ──────────────────────────────────────────────────────────────

    private val REDUCE = BoaCallable("reduce", 2, 3) { args, call ->
        val it = Py.iterator(args[1])
        var acc: Any?
        if (args.size == 3) acc = args[2]
        else if (it.hasNext()) acc = it.next()
        else throw TypeError("reduce() of empty iterable with no initial value")
        while (it.hasNext()) acc = call(args[0], listOf(acc, it.next()))
        acc
    }

    // ── wraps ───────────────────────────────────────────────────────────────

    private val ASSIGNMENTS = listOf("__module__", "__name__", "__qualname__", "__doc__", "__annotations__")

    /** `update_wrapper(wrapper, wrapped)`: copies the wrapped function's name, doc and attributes, and sets `__wrapped__`. */
    fun updateWrapper(wrapper: Any?, wrapped: Any?): Any? {
        for (n in ASSIGNMENTS) {
            val v = try { Methods.getAttr(wrapped, n) } catch (e: AttributeError) { continue }
            try { Methods.setAttr(wrapper, n, v) } catch (e: BoaError) { }
        }
        val from = try { Methods.getAttr(wrapped, "__dict__") } catch (e: AttributeError) { null }
        val to = try { Methods.getAttr(wrapper, "__dict__") } catch (e: AttributeError) { null }
        if (from is BoaDict && to is BoaDict) for (k in from.keys()) to.setItem(k, from.getItem(k))
        try { Methods.setAttr(wrapper, "__wrapped__", wrapped) } catch (e: BoaError) { }
        return wrapper
    }

    private val UPDATE_WRAPPER = BoaCallable("update_wrapper", 2, 2) { a -> updateWrapper(a[0], a[1]) }

    private val WRAPS = BoaCallable("wraps", 1, 1) { a ->
        val wrapped = a[0]
        BoaCallable("wraps.<decorator>", 1, 1) { w -> updateWrapper(w[0], wrapped) }
    }

    // ── lru_cache / cache ───────────────────────────────────────────────────

    /** The `CacheInfo(hits=1, misses=2, maxsize=128, currsize=2)` that `cache_info()` returns: a named tuple. */
    class CacheInfo(private val values: List<Any?>) : PyObject {
        override val pyType: BoaType get() = CACHE_INFO
        override fun pyRepr(): String = "CacheInfo(" + FIELDS.zip(values).joinToString(", ") { (k, v) -> "$k=${Py.repr(v)}" } + ")"
        override fun attr(name: String): Any? = FIELDS.indexOf(name).let { if (it < 0) PyObject.NO_ATTR else values[it] }
        override fun pyEq(other: Any?): Boolean = when (other) {
            is CacheInfo -> Py.eq(BoaTuple(values), BoaTuple(other.values))
            is BoaTuple -> Py.eq(BoaTuple(values), other)
            else -> false
        }
        override fun pyHash(): Int = Py.hash(BoaTuple(values))
        override fun pyLen(): BigInteger = BigInteger.valueOf(values.size.toLong())
        override fun pyIter(): Iterator<Any?> = values.iterator()
        override fun pyGetItem(index: Any?): Any? = Ops.getItem(BoaTuple(values), index)

        companion object {
            val FIELDS = listOf("hits", "misses", "maxsize", "currsize")
            val CACHE_INFO = BoaType("CacheInfo", { it is CacheInfo })
        }
    }

    /**
     * What `@lru_cache` gives: [func] called through a cache keyed by the
     * arguments (by Python equality and hash, so `f(1)` and `f(1.0)` share an
     * entry unless `typed=True`), least recently used entries dropped past
     * [maxsize]. Read through an instance it binds, so it caches methods too.
     */
    class LruCacheWrapper(val func: Any?, private val maxsize: Int?, private val typed: Boolean) : PyCallable, PyInstanceBinding {
        private val cache = LinkedHashMap<Any, Any?>(16, 0.75f, true)
        private var hits = 0L
        private var misses = 0L
        private val attributes = BoaDict()

        init {
            updateWrapper(this, func)
        }

        override val pyType: BoaType get() = LRU_WRAPPER
        override fun pyRepr(): String = "<functools._lru_cache_wrapper object at 0x${"%x".format(System.identityHashCode(this))}>"

        /**
         * CPython's `_make_key`: one int or str argument is its own key, anything
         * else a sequence of the arguments, so `f(4)` and `f(4.0)` are two entries.
         */
        private fun key(args: List<Any?>, kwargs: Map<String, Any?>): Any {
            if (kwargs.isEmpty() && args.size == 1 && (args[0] is BigInteger || args[0] is String)) return PyKeyOf(args[0])
            val parts = ArrayList<Any?>(args)
            if (kwargs.isNotEmpty()) {
                parts.add(KWD_MARK)
                for ((k, v) in kwargs) { parts.add(k); parts.add(v) }
            }
            if (typed) {
                for (a in args) parts.add(Py.typeName(a))
                for (v in kwargs.values) parts.add(Py.typeName(v))
            }
            Py.hash(BoaTuple(parts))   // unhashable arguments raise CPython's TypeError
            return SeqKey(BoaTuple(parts))
        }

        override fun pyCall(args: List<Any?>, kwargs: Map<String, Any?>, invoke: (Any?, List<Any?>, Map<String, Any?>) -> Any?): Any? {
            if (maxsize == 0) {
                misses++
                return invoke(func, args, kwargs)
            }
            val k = key(args, kwargs)
            if (cache.containsKey(k)) {
                hits++
                return cache[k]
            }
            misses++
            val v = invoke(func, args, kwargs)
            cache[k] = v
            if (maxsize != null && cache.size > maxsize) cache.remove(cache.keys.first())
            return v
        }

        override fun bindTo(receiver: BoaInstance, call: BoaCall): Any? = BoundPyCallable(this, receiver)

        override fun attr(name: String): Any? = when (name) {
            "cache_info" -> method("cache_info") { _, _ ->
                CacheInfo(listOf(BigInteger.valueOf(hits), BigInteger.valueOf(misses),
                    maxsize?.let { BigInteger.valueOf(it.toLong()) }, BigInteger.valueOf(cache.size.toLong())))
            }
            "cache_clear" -> method("cache_clear") { _, _ -> cache.clear(); hits = 0; misses = 0; null }
            "cache_parameters" -> method("cache_parameters") { _, _ ->
                BoaDict().also {
                    it.setItem("maxsize", maxsize?.let { m -> BigInteger.valueOf(m.toLong()) })
                    it.setItem("typed", typed)
                }
            }
            "__dict__" -> attributes
            else -> if (attributes.contains(name)) attributes.getItem(name) else PyObject.NO_ATTR
        }

        override fun pySetAttr(name: String, value: Any?): Boolean {
            attributes.setItem(name, value)
            return true
        }

        companion object {
            val KWD_MARK = Any()
        }
    }

    /** A cache key with Python's equality and hash: one argument's own. */
    private class PyKeyOf(val value: Any?) {
        override fun equals(other: Any?): Boolean = other is PyKeyOf && Py.eq(value, other.value)
        override fun hashCode(): Int = Py.hash(value)
    }

    /** A cache key of several arguments (or one that is not an int or str), never equal to a [PyKeyOf]. */
    private class SeqKey(val value: BoaTuple) {
        override fun equals(other: Any?): Boolean = other is SeqKey && Py.eq(value, other.value)
        override fun hashCode(): Int = Py.hash(value)
    }

    val LRU_WRAPPER = BoaType("functools._lru_cache_wrapper", { it is LruCacheWrapper })

    private fun lruCache(maxsize: Any?, typed: Boolean): Any? {
        val size: Int? = when (maxsize) {
            null -> null
            is BigInteger -> maxOf(0, maxsize.toInt())
            is Boolean -> if (maxsize) 1 else 0
            else -> if (isCallable(maxsize)) return LruCacheWrapper(maxsize, 128, typed)
            else throw TypeError("Expected first argument to be an integer, a callable, or None")
        }
        return BoaCallable("lru_cache.<decorator>", 1, 1) { a -> LruCacheWrapper(a[0], size, typed) }
    }

    private val LRU_CACHE = BoaCallable("lru_cache", 0, 2, setOf("maxsize", "typed")) { args, kwargs, _ ->
        val maxsize = if (args.isNotEmpty()) args[0] else kwargs.getOrDefault("maxsize", BigInteger.valueOf(128))
        val typed = Py.truthy(if (args.size > 1) args[1] else kwargs["typed"] ?: false)
        lruCache(maxsize, typed)
    }

    private val CACHE = BoaCallable("cache", 1, 1) { a -> LruCacheWrapper(a[0], null, false) }

    // ── cached_property ─────────────────────────────────────────────────────

    /** `@cached_property`: computed on first read through an instance, then kept in the instance's dict. */
    class CachedProperty(val func: Any?) : PyObject, PyInstanceBinding {
        var attrName: String? = null
        override val pyType: BoaType get() = CACHED_PROPERTY
        override fun pyRepr(): String = "<functools.cached_property object at 0x${"%x".format(System.identityHashCode(this))}>"
        override fun attr(name: String): Any? = when (name) {
            "func" -> func
            "attrname" -> attrName
            "__doc__" -> try { Methods.getAttr(func, "__doc__") } catch (e: AttributeError) { null }
            else -> PyObject.NO_ATTR
        }
        override fun bindTo(receiver: BoaInstance, call: BoaCall): Any? {
            val name = attrName ?: (func as? BoaFunction)?.name ?: throw TypeError(
                "Cannot use cached_property instance without calling __set_name__ on it."
            )
            val v = call(func, listOf(receiver))
            receiver.dict[name] = v
            return v
        }
    }

    val CACHED_PROPERTY = BoaType("functools.cached_property", { it is CachedProperty }, { a ->
        if (a.size != 1) throw TypeError("cached_property() takes 1 argument (${a.size} given)")
        CachedProperty(a[0]).also { cp -> cp.attrName = (a[0] as? BoaFunction)?.name }
    })

    // ── total_ordering ──────────────────────────────────────────────────────

    /** A comparison `total_ordering` adds, computed from the class's own; binds as a method. */
    private class DerivedComparison(
        private val name: String,
        private val compute: (self: Any?, other: Any?, invoke: (Any?, List<Any?>, Map<String, Any?>) -> Any?) -> Any?
    ) : PyCallable, PyInstanceBinding {
        override val pyType: BoaType get() = Builtins.FUNCTION
        override fun pyRepr(): String = "<function total_ordering.<locals>.$name at 0x${"%x".format(System.identityHashCode(this))}>"
        override fun attr(name: String): Any? = if (name == "__name__") this.name else PyObject.NO_ATTR
        override fun pyCall(args: List<Any?>, kwargs: Map<String, Any?>, invoke: (Any?, List<Any?>, Map<String, Any?>) -> Any?): Any? {
            if (args.size != 2 || kwargs.isNotEmpty()) throw TypeError("$name() takes 2 positional arguments but ${args.size} were given")
            return compute(args[0], args[1], invoke)
        }
        override fun bindTo(receiver: BoaInstance, call: BoaCall): Any? = BoundPyCallable(this, receiver)
    }

    private val TOTAL_ORDERING = BoaCallable("total_ordering", 1, 1) { a ->
        val cls = a[0] as? BoaClass ?: throw TypeError("total_ordering requires a class")
        val defined = listOf("__lt__", "__le__", "__gt__", "__ge__").filter { n ->
            val owner = cls.lookupOwner(n)
            owner != null && owner !== BoaClass.OBJECT
        }
        val root = defined.firstOrNull()
            ?: throw ValueError("must define at least one ordering operation: < > <= >=")
        val notImplemented = Builtins.python["NotImplemented"]
        fun op(self: Any?, name: String, other: Any?, invoke: (Any?, List<Any?>, Map<String, Any?>) -> Any?): Any? =
            invoke(Methods.getAttr(self, name), listOf(other), emptyMap())
        fun derive(name: String, body: (Any?, Any?, (Any?, List<Any?>, Map<String, Any?>) -> Any?) -> Any?) {
            if (name !in defined) cls.dict[name] = DerivedComparison(name, body)
        }
        fun ni(v: Any?) = notImplemented != null && v === notImplemented
        when (root) {
            "__lt__" -> {
                derive("__gt__") { s, o, inv -> val r = op(s, "__lt__", o, inv); if (ni(r)) r else !Py.truthy(r) && !Py.eq(s, o) }
                derive("__le__") { s, o, inv -> val r = op(s, "__lt__", o, inv); if (ni(r)) r else Py.truthy(r) || Py.eq(s, o) }
                derive("__ge__") { s, o, inv -> val r = op(s, "__lt__", o, inv); if (ni(r)) r else !Py.truthy(r) }
            }
            "__le__" -> {
                derive("__ge__") { s, o, inv -> val r = op(s, "__le__", o, inv); if (ni(r)) r else !Py.truthy(r) || Py.eq(s, o) }
                derive("__lt__") { s, o, inv -> val r = op(s, "__le__", o, inv); if (ni(r)) r else Py.truthy(r) && !Py.eq(s, o) }
                derive("__gt__") { s, o, inv -> val r = op(s, "__le__", o, inv); if (ni(r)) r else !Py.truthy(r) }
            }
            "__gt__" -> {
                derive("__lt__") { s, o, inv -> val r = op(s, "__gt__", o, inv); if (ni(r)) r else !Py.truthy(r) && !Py.eq(s, o) }
                derive("__ge__") { s, o, inv -> val r = op(s, "__gt__", o, inv); if (ni(r)) r else Py.truthy(r) || Py.eq(s, o) }
                derive("__le__") { s, o, inv -> val r = op(s, "__gt__", o, inv); if (ni(r)) r else !Py.truthy(r) }
            }
            else -> {
                derive("__le__") { s, o, inv -> val r = op(s, "__ge__", o, inv); if (ni(r)) r else !Py.truthy(r) || Py.eq(s, o) }
                derive("__gt__") { s, o, inv -> val r = op(s, "__ge__", o, inv); if (ni(r)) r else Py.truthy(r) && !Py.eq(s, o) }
                derive("__lt__") { s, o, inv -> val r = op(s, "__ge__", o, inv); if (ni(r)) r else !Py.truthy(r) }
            }
        }
        cls
    }

    // ── cmp_to_key ──────────────────────────────────────────────────────────

    /** A key `cmp_to_key(compare)` makes: ordered by what `compare(a, b)` returns. */
    private class CmpKey(val obj: Any?, private val cmp: Any?, private val call: BoaCall) : PyObject {
        override val pyType: BoaType get() = CMP_KEY
        override fun pyRepr(): String = "<functools.KeyWrapper object at 0x${"%x".format(System.identityHashCode(this))}>"
        override fun pyCompare(other: Any?): Int? {
            if (other !is CmpKey) return null
            val r = call(cmp, listOf(obj, other.obj))
            return when {
                Ops.compare(CmpOp.LT, r, BigInteger.ZERO) -> -1
                Ops.compare(CmpOp.GT, r, BigInteger.ZERO) -> 1
                else -> 0
            }
        }
        override fun pyEq(other: Any?): Boolean = pyCompare(other) == 0
        override fun pyHash(): Int = throw TypeError("unhashable type: 'functools.KeyWrapper'")

        companion object {
            val CMP_KEY = BoaType("functools.KeyWrapper", { it is CmpKey })
        }
    }

    private val CMP_TO_KEY = BoaCallable("cmp_to_key", 1, 1) { a, call ->
        val cmp = a[0]
        BoaCallable("K", 1, 1) { k -> CmpKey(k[0], cmp, call) }
    }

    fun attributes(): Map<String, Any?> = linkedMapOf(
        "reduce" to REDUCE,
        "partial" to PARTIAL,
        "wraps" to WRAPS,
        "update_wrapper" to UPDATE_WRAPPER,
        "WRAPPER_ASSIGNMENTS" to BoaTuple(ASSIGNMENTS),
        "WRAPPER_UPDATES" to BoaTuple(listOf("__dict__")),
        "lru_cache" to LRU_CACHE,
        "cache" to CACHE,
        "cached_property" to CACHED_PROPERTY,
        "total_ordering" to TOTAL_ORDERING,
        "cmp_to_key" to CMP_TO_KEY
    )
}
