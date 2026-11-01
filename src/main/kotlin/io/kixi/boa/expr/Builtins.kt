package io.kixi.boa.expr

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode

/**
 * How builtins call back into arbitrary Boa callables (user functions
 * included): `(callee, positionalArgs) -> result`. The Evaluator supplies the
 * implementation; higher-order builtins like `map` and `sorted(key=)` capture
 * it, which keeps lazy iterators bound to the interpreter that created them.
 */
typealias BoaCall = (Any?, List<Any?>) -> Any?

/** Placeholder call hook for direct invocations from Kotlin (tests, tools). */
val NO_CALL: BoaCall = { _, _ ->
    throw IllegalStateException("builtin call hook unavailable outside an evaluator")
}

/**
 * A Boa type object — what `type(x)` returns and what names like `int` and
 * `str` resolve to. Calling a type object invokes its constructor; type
 * objects are also what annotations (`x: int = 5`) evaluate to.
 *
 * Constructors come in two shapes. [construct] is positional-only; the
 * Evaluator rejects keyword arguments to it with CPython's generic
 * `X() takes no keyword arguments`. Types whose CPython constructors accept
 * keywords (`dict`, `str`, `int`, `zip`, `enumerate`) — or that must call
 * user code (`map`, `filter`) — define [constructKw] instead, which receives
 * the keyword map and the [BoaCall] hook and does its own validation.
 *
 * Open since C1 because a user-defined class *is* a type, as in Python:
 * `BoaClass` extends this, overriding [matches] to walk its MRO, so
 * `isinstance(alice, Person)` routes through the exact code path
 * `isinstance(1, int)` does. Construction of class instances does **not**
 * go through [construct] / [constructKw] — it needs keyword arguments for
 * `__init__` and lives in `Evaluator.invokeCallee`'s `is BoaClass` branch.
 */
open class BoaType(
    val name: String,
    private val matcher: (Any?) -> Boolean,
    val construct: ((List<Any?>) -> Any?)? = null,
    val constructKw: ((List<Any?>, Map<String, Any?>, BoaCall) -> Any?)? = null
) {
    /** For subclasses that override [matches]; [matcher] is unused. */
    protected constructor(name: String) : this(name, { false })

    /** Backs `isinstance(v, this)`. `BoaClass` overrides it to walk the MRO. */
    open fun matches(v: Any?): Boolean = matcher(v)

    /** The name `repr()` shows (`<class 'collections.Counter'>`): [name], or with the type's module. */
    internal open val reprName: String get() = name

    override fun toString(): String = Py.repr(this)
}

/**
 * A builtin function, e.g. `len` or `sorted`.
 *
 * Two shapes, like [BoaType]'s constructors: the positional-only form rejects
 * all keywords with `name() takes no keyword arguments`, while the
 * keyword-aware form declares its accepted names ([kwNames]) — unknown ones
 * raise CPython's `'k' is an invalid keyword argument for name()` (using
 * [kwErrName], which exists because CPython's `sorted` reports `sort()`
 * there) — and receives the keyword map plus the [BoaCall] hook.
 *
 * Builtins whose CPython arity messages don't fit the generic
 * `takes ... arguments (N given)` template are constructed with wide bounds
 * and validate arity themselves.
 */
class BoaCallable(
    val name: String,
    private val minArgs: Int,
    private val maxArgs: Int,
    private val kwNames: Set<String>?,
    private val kwErrName: String = name,
    private val fn: (List<Any?>, Map<String, Any?>, BoaCall) -> Any?
) {
    /** Positional-only builtin: all keyword arguments are rejected. */
    constructor(name: String, minArgs: Int, maxArgs: Int, fn: (List<Any?>) -> Any?) :
            this(name, minArgs, maxArgs, null, name, { a, _, _ -> fn(a) })

    /** Positional-only builtin that can call back into user code. */
    constructor(name: String, minArgs: Int, maxArgs: Int, fn: (List<Any?>, BoaCall) -> Any?) :
            this(name, minArgs, maxArgs, null, name, { a, _, c -> fn(a, c) })

    operator fun invoke(
        args: List<Any?>,
        kwargs: Map<String, Any?> = emptyMap(),
        call: BoaCall = NO_CALL
    ): Any? {
        if (kwargs.isNotEmpty()) {
            val allowed = kwNames
                ?: throw TypeError("$name() takes no keyword arguments")
            for (k in kwargs.keys) if (k !in allowed)
                throw TypeError("'$k' is an invalid keyword argument for $kwErrName()")
        }
        if (args.size < minArgs || (maxArgs >= 0 && args.size > maxArgs)) {
            // CPython spells the count out for the exactly-one case:
            // `len() takes exactly one argument (2 given)`.
            val expected = if (minArgs == maxArgs) "exactly ${if (minArgs == 1) "one" else minArgs}"
            else if (maxArgs < 0) "at least $minArgs"
            else "$minArgs to $maxArgs"
            throw TypeError("$name() takes $expected argument${if (maxArgs == 1) "" else "s"} (${args.size} given)")
        }
        return fn(args, kwargs, call)
    }

    override fun toString(): String = Py.repr(this)
}

/**
 * Boa's builtin namespace: the Python core types and functions, plus the Ki
 * additions (currently `Dec`). The Ki names live in a separate map so the
 * Python-subset capability mode can withhold them — see `io.kixi.boa.Capabilities`.
 */
object Builtins {

    // ── type objects ────────────────────────────────────────────────────────

    val NONE_TYPE = BoaType("NoneType", { it == null })

    // isinstance(True, int) is True in Python: bool is a subtype of int.
    val INT = BoaType("int", { it is BigInteger || it is Boolean || (it is BoaInstance && it.payload is BigInteger) }, constructKw = ::ctorInt)
    val FLOAT = BoaType("float", { it is Double || (it is BoaInstance && it.payload is Double) }, ::ctorFloat)
    val BOOL = BoaType("bool", { it is Boolean }, { args ->
        atMostOne("bool", args)
        args.size == 1 && Py.truthy(args[0])
    })
    val STR = BoaType("str", { it is String || (it is BoaInstance && it.payload is String) }, constructKw = ::ctorStr)
    val LIST = BoaType("list", { it is List<*> && it !is BoaTuple }, ::ctorList)
    // An instance of a tuple subclass (a namedtuple) carries its tuple: BoaInstance.payload.
    val TUPLE = BoaType("tuple", { it is BoaTuple || (it is BoaInstance && it.payload is BoaTuple) }, { args ->
        atMostOne("tuple", args)
        BoaTuple(ctorList(args))
    })
    val DICT = BoaType("dict", { it is BoaDict }, constructKw = ::ctorDict)
    val SET = BoaType("set", { it is BoaSet && !it.frozen }, ::ctorSet)
    val FROZENSET = BoaType("frozenset", { it is BoaSet && it.frozen }, construct = { args ->
        atMostOne("frozenset", args)
        if (args.isNotEmpty() && args[0] is BoaSet && (args[0] as BoaSet).frozen) args[0]
        else BoaSet(frozen = true).also { s -> if (args.isNotEmpty()) for (item in iterate(args[0])) s.add(item) }
    })
    // A typing form (`list[int]`, `int | None`, `Optional[int]`) is not a type, as in CPython; `typing.Any` is a class.
    val TYPE = BoaType("type", { it is BoaType && (it !is BoaTypeForm || it === Typing.ANY) }, constructKw = { args, kwargs, call ->
        when {
            args.size == 1 && kwargs.isEmpty() -> typeOf(args[0])
            args.size == 3 -> ClassMachinery.typeOfThree(args, kwargs, call)
            else -> throw TypeError("type() takes 1 or 3 arguments")
        }
    })

    val RANGE = BoaType("range", { it is BoaRange }, ::ctorRange)

    /** What `type(f)` reports for user-defined functions (not constructible). */
    val FUNCTION = BoaType("function", { it is BoaFunction })

    /** What `type(x)` reports for builtins and bound methods alike, as in CPython. */
    val BUILTIN_FUNCTION_OR_METHOD = BoaType(
        "builtin_function_or_method",
        { it is BoaCallable || it is BoaBoundMethod }
    )

    /**
     * What `type(alice.greet)` reports for a bound method of a user-defined
     * class — `<class 'method'>`, as in CPython. Distinct from
     * [BUILTIN_FUNCTION_OR_METHOD], which covers bound methods of *builtin*
     * receivers ([BoaBoundMethod]); CPython draws the same line.
     */
    val METHOD = BoaType("method", { it is BoaMethod })

    /** Ki addition: arbitrary-precision decimal, backed by [BigDecimal]. */
    val DEC = BoaType("Dec", { it is BigDecimal }, ::ctorDec)

    /** Ki addition: an amount with a unit (`23cm`, `$8.02`), Ki.Core's [io.kixi.uom.Quantity]. */
    val QUANTITY = BoaType("Quantity", { it is io.kixi.uom.Quantity<*> }, { args -> Quantities.construct(args) })

    /** Ki addition: a value with its standard uncertainty (`5±1cm`), Ki.Core's [io.kixi.Measure]. */
    val MEASURE = BoaType("Measure", { it is io.kixi.Measure }, { args -> Quantities.constructMeasure(args) })

    /** `bytes`, immutable binary data ([BoaBytes]). */
    val BYTES = BoaType("bytes", { it is BoaBytes }, constructKw = { args, kwargs, _ -> BoaBytes.construct(args, kwargs) })

    /** `module`: what `type(math)` is. Modules are made by `import`, not by calling this. */
    val MODULE = BoaType("module", { it is BoaModule })

    /**
     * `super`. The zero-argument form needs the calling frame (the class the
     * method was defined in and its first argument), so `Evaluator`
     * intercepts `super()` before this constructor sees it; what reaches
     * here is the explicit form, `super(C, obj)`.
     */
    val SUPER = BoaType("super", { it is BoaSuper }, { args ->
        when (args.size) {
            0 -> throw RuntimeError("super(): no arguments")
            1 -> throw BoaUnsupported("super() with one argument is not supported")
            2 -> superOf(args[0], args[1])
            else -> throw TypeError("super() takes at most 2 arguments (${args.size} given)")
        }
    })

    /** `super(type, obj)`, with CPython's checks. */
    fun superOf(type: Any?, obj: Any?): BoaSuper {
        if (type !is BoaType) throw TypeError("super() argument 1 must be a type, not ${Py.typeName(type)}")
        val ok = type is BoaClass && when (obj) {
            is BoaInstance -> obj.cls.isSubclassOf(type)
            // A class deriving from [type], or (in a metaclass's method) an instance of it.
            is BoaClass -> obj.isSubclassOf(type) || obj.metaclass().isSubclassOf(type)
            else -> false
        }
        if (!ok) throw TypeError("super(type, obj): obj must be an instance or subtype of type")
        return BoaSuper(type as BoaClass, obj)
    }

    /** The types of typing's forms (`types.GenericAlias`, `types.UnionType`), by name. */
    private val formTypes = java.util.concurrent.ConcurrentHashMap<String, BoaType>()

    fun typeOf(v: Any?): BoaType = when (v) {
        null -> NONE_TYPE
        is Boolean -> BOOL
        is BigInteger -> INT
        is Double -> FLOAT
        is BigDecimal -> DEC
        is io.kixi.uom.Quantity<*> -> QUANTITY
        is io.kixi.Measure -> MEASURE
        is String -> STR
        is BoaTuple -> TUPLE
        is List<*> -> LIST
        is BoaDict -> if (v is PyObject) v.pyType else DICT
        is BoaSet -> if (v.frozen) FROZENSET else SET
        is BoaRange -> RANGE
        is BoaFunction -> FUNCTION
        is BoaMethod -> METHOD
        is BoaIterator -> iteratorType(v.pyTypeName)
        is BoaDictView -> iteratorType(v.typeName)
        is BoaCallable, is BoaBoundMethod -> BUILTIN_FUNCTION_OR_METHOD
        is BoaModule -> MODULE
        is BoaSuper -> SUPER
        is PyObject -> v.pyType
        is io.kixi.boa.BoaHostObject -> io.kixi.boa.BoaHostObject.typeFor(v.typeName)
        is BoaTypeForm -> formTypes.computeIfAbsent(v.formType) { n ->
            BoaClass(n.substringAfterLast('.'), listOf(BoaClass.OBJECT), LinkedHashMap(), module = n.substringBeforeLast('.'))
        }
        // An instance's type is its class; a class's is its metaclass,
        // `type` itself (`<class 'type'>`) unless a script's metaclass made it.
        is BoaInstance -> v.cls
        is BoaClass -> v.meta ?: TYPE
        is BoaType -> TYPE
        else -> Bags.typeOf(v)?.let { Bags.typeObject(it) }
            ?: BoaType(Py.typeName(v), { x -> x != null && x.javaClass == v.javaClass })
    }

    // ── constructors ────────────────────────────────────────────────────────

    private fun ctorInt(args: List<Any?>, kwargs: Map<String, Any?>, call: BoaCall): Any {
        for (k in kwargs.keys) if (k != "base")
            throw TypeError("'$k' is an invalid keyword argument for int()")
        val total = args.size + kwargs.size
        if (total > 2) throw TypeError("int() takes at most 2 arguments ($total given)")
        val hasBase = args.size == 2 || kwargs.containsKey("base")
        if (!hasBase) return intFromValue(args)
        if (args.isEmpty()) throw TypeError("int() missing string argument")
        val baseVal = if (args.size == 2) args[1] else kwargs["base"]
        val base = Py.index(baseVal)?.toInt()
            ?: throw TypeError("'${Py.typeName(baseVal)}' object cannot be interpreted as an integer")
        if (base != 0 && (base < 2 || base > 36))
            throw ValueError("int() base must be >= 2 and <= 36, or 0")
        val v = args[0]
        if (v is BoaBytes) return fromBytes(v, "invalid literal for int() with base $base") { parseIntBase(it, base) }
        if (v !is String) throw TypeError("int() can't convert non-string with explicit base")
        return parseIntBase(v, base)
    }

    /**
     * `int(b'12')`, `float(b'0.5')`: bytes read as the ASCII text they hold,
     * as CPython reads them; an error shows the bytes (`b'x'`), not the text.
     */
    private fun <T> fromBytes(b: BoaBytes, message: String, parse: (String) -> T): T =
        try {
            parse(String(b.data, Charsets.ISO_8859_1))
        } catch (e: ValueError) {
            throw ValueError("$message: ${Py.repr(b)}")
        }

    /** Explicit-base parsing: prefixes, base 0 auto-detection, underscores. */
    private fun parseIntBase(s: String, declaredBase: Int): BigInteger {
        fun bad(): Nothing =
            throw ValueError("invalid literal for int() with base $declaredBase: ${Py.repr(s)}")
        var body = s.trim()
        if (body.isEmpty()) bad()
        var sign = BigInteger.ONE
        if (body.startsWith("+")) body = body.substring(1)
        else if (body.startsWith("-")) { sign = BigInteger.valueOf(-1); body = body.substring(1) }
        var base = declaredBase
        if (body.length >= 2 && body[0] == '0') {
            val prefBase = when (body[1].lowercaseChar()) {
                'b' -> 2; 'o' -> 8; 'x' -> 16; else -> 0
            }
            if (prefBase != 0 && (base == 0 || base == prefBase)) {
                base = prefBase
                body = body.substring(2)
                // one underscore is allowed right after the prefix: '0x_ff'
                if (body.startsWith("_")) body = body.substring(1)
            }
        }
        if (base == 0) {
            // Prefixless base 0 is decimal, but nonzero values may not have
            // leading zeros ('010' is invalid; '0' and '00' are fine).
            base = 10
            val digits = body.replace("_", "")
            if (digits.length > 1 && digits[0] == '0' && !digits.all { it == '0' }) bad()
        }
        if (body.isEmpty() || body.first() == '_' || body.last() == '_') bad()
        val sb = StringBuilder()
        var prevUnderscore = false
        for (c in body) {
            if (c == '_') {
                if (prevUnderscore) bad()
                prevUnderscore = true
                continue
            }
            prevUnderscore = false
            if (Character.digit(c, base) < 0) bad()
            sb.append(c)
        }
        return sign.multiply(BigInteger(sb.toString(), base))
    }

    private fun intFromValue(args: List<Any?>): Any {
        if (args.isEmpty()) return BigInteger.ZERO
        val v = args[0]
        return when (v) {
            is Boolean -> Py.asBigInt(v)!!
            is BigInteger -> v
            is Double -> {
                if (v.isNaN()) throw ValueError("cannot convert float NaN to integer")
                if (v.isInfinite()) throw OverflowError("cannot convert float infinity to integer")
                BigDecimal(v).setScale(0, RoundingMode.DOWN).toBigInteger()
            }
            is BigDecimal -> v.setScale(0, RoundingMode.DOWN).toBigInteger()
            is String -> parseIntLiteral(v)
            is BoaBytes -> fromBytes(v, "invalid literal for int() with base 10") { parseIntLiteral(it) }
            is BoaInstance -> SpecialMethods.toInt(v)
            else -> throw TypeError(
                "int() argument must be a string, a bytes-like object or a real number, not '${Py.typeName(v)}'"
            )
        }
    }

    private fun parseIntLiteral(s: String): BigInteger {
        val bad = { throw ValueError("invalid literal for int() with base 10: ${Py.repr(s)}") }
        val t = s.trim()
        if (t.isEmpty()) bad()
        var body = t
        var sign = BigInteger.ONE
        if (body.startsWith("+")) body = body.substring(1)
        else if (body.startsWith("-")) { sign = BigInteger.valueOf(-1); body = body.substring(1) }
        if (body.isEmpty() || !body[0].isDigit() || !body[body.length - 1].isDigit()) bad()
        // underscores allowed between digits only (like CPython)
        for (i in body.indices) {
            val c = body[i]
            if (c == '_') {
                if (!body[i - 1].isDigit() || !body[i + 1].isDigit()) bad()
            } else if (!c.isDigit()) bad()
        }
        return sign.multiply(BigInteger(body.replace("_", "")))
    }

    private fun ctorFloat(args: List<Any?>): Any {
        atMostOne("float", args)
        if (args.isEmpty()) return 0.0
        val v = args[0]
        return when (v) {
            is Boolean -> if (v) 1.0 else 0.0
            is Double -> v
            is BigInteger -> {
                val d = v.toDouble()
                if (d.isInfinite()) throw OverflowError("int too large to convert to float")
                d
            }
            is BigDecimal -> v.toDouble()
            is String -> parseFloatLiteral(v)
            is BoaBytes -> fromBytes(v, "could not convert string to float") { parseFloatLiteral(it) }
            is BoaInstance -> SpecialMethods.toFloat(v)
            else -> throw TypeError(
                "float() argument must be a string or a real number, not '${Py.typeName(v)}'"
            )
        }
    }

    private fun parseFloatLiteral(s: String): Double {
        val t = s.trim()
        val bad = { throw ValueError("could not convert string to float: ${Py.repr(s)}") }
        if (t.isEmpty()) bad()
        var body = t
        var sign = 1.0
        if (body.startsWith("+")) body = body.substring(1)
        else if (body.startsWith("-")) { sign = -1.0; body = body.substring(1) }
        val lower = body.lowercase()
        if (lower == "inf" || lower == "infinity") return sign * Double.POSITIVE_INFINITY
        if (lower == "nan") return Double.NaN
        if (body.isEmpty() || body.any { !(it.isDigit() || it == '.' || it == 'e' || it == 'E' || it == '+' || it == '-' || it == '_') }) bad()
        val d = body.replace("_", "").toDoubleOrNull() ?: bad()
        return sign * (d as Double)
    }

    private fun ctorStr(args: List<Any?>, kwargs: Map<String, Any?>, call: BoaCall): Any {
        for (k in kwargs.keys) if (k != "object" && k != "encoding" && k != "errors")
            throw TypeError("'$k' is an invalid keyword argument for str()")
        val total = args.size + kwargs.size
        if (total > 3) throw TypeError("str() takes at most 3 arguments ($total given)")
        if (kwargs.containsKey("object") && args.isNotEmpty())
            throw TypeError("argument for str() given by name ('object') and position (1)")
        val hasObject = args.isNotEmpty() || kwargs.containsKey("object")
        val obj = if (args.isNotEmpty()) args[0] else kwargs["object"]
        val decoding = args.size >= 2 ||
                kwargs.containsKey("encoding") || kwargs.containsKey("errors")
        if (decoding && hasObject) {
            // Boa has no bytes type, so every decode request fails like CPython's
            // str(str, encoding=...) / str(other, encoding=...).
            if (obj is String) throw TypeError("decoding str is not supported")
            throw TypeError("decoding to str: need a bytes-like object, ${Py.typeName(obj)} found")
        }
        return if (hasObject) Py.str(obj) else ""
    }

    private fun ctorDec(args: List<Any?>): Any {
        atMostOne("Dec", args)
        if (args.isEmpty()) return BigDecimal.ZERO
        val v = args[0]
        return when (v) {
            is BigDecimal -> v
            is Boolean -> if (v) BigDecimal.ONE else BigDecimal.ZERO
            is BigInteger -> BigDecimal(v)
            is Double -> BigDecimal(v) // exact binary value, like decimal.Decimal(float)
            is String -> try {
                BigDecimal(v.trim())
            } catch (e: NumberFormatException) {
                throw ValueError("could not convert string to Dec: ${Py.repr(v)}")
            }
            else -> throw TypeError("Dec() argument must be a string or a number, not '${Py.typeName(v)}'")
        }
    }

    private fun asIndex(v: Any?): BigInteger =
        Py.index(v)
            ?: throw TypeError("'${Py.typeName(v)}' object cannot be interpreted as an integer")

    private fun ctorRange(args: List<Any?>): BoaRange {
        if (args.isEmpty()) throw TypeError("range expected at least 1 argument, got 0")
        if (args.size > 3) throw TypeError("range expected at most 3 arguments, got ${args.size}")
        val start = if (args.size == 1) BigInteger.ZERO else asIndex(args[0])
        val stop = if (args.size == 1) asIndex(args[0]) else asIndex(args[1])
        val step = if (args.size == 3) asIndex(args[2]) else BigInteger.ONE
        if (step.signum() == 0) throw ValueError("range() arg 3 must not be zero")
        return BoaRange(start, stop, step)
    }

    /**
     * The at-most-one-positional gate for the bare type constructors
     * (review issue #4). Without it, extras were silently ignored —
     * `bool(1, 2)` was False, `float(1, 2)` was 1.0, `list([1], [2])` was
     * [1]. CPython's message shape for these constructors has no parens
     * after the name: `bool expected at most 1 argument, got 2`. `int()`
     * and `str()` keep their own multi-argument checks, which already
     * match CPython's different wording for them.
     */
    private fun atMostOne(name: String, args: List<Any?>) {
        if (args.size > 1)
            throw TypeError("$name expected at most 1 argument, got ${args.size}")
    }

    /** Python iteration for constructors: materializes [Py.iterator]. */
    private fun iterate(v: Any?): List<Any?> {
        val out = ArrayList<Any?>()
        for (item in Py.iterator(v)) out.add(item)
        return out
    }

    private fun ctorList(args: List<Any?>): MutableList<Any?> {
        atMostOne("list", args)
        return if (args.isEmpty()) ArrayList() else ArrayList(iterate(args[0]))
    }

    private fun ctorSet(args: List<Any?>): BoaSet {
        atMostOne("set", args)
        val s = BoaSet()
        if (args.isNotEmpty()) for (item in iterate(args[0])) s.add(item)
        return s
    }

    private fun ctorDict(args: List<Any?>, kwargs: Map<String, Any?>, call: BoaCall): BoaDict {
        if (args.size > 1) throw TypeError("dict expected at most 1 argument, got ${args.size}")
        val d = BoaDict()
        if (args.isNotEmpty()) {
            when (val v = args[0]) {
                is BoaDict -> for ((k, value) in v.entries()) d.setItem(k, value)
                // A query row is a mapping of its columns, as sqlite3.Row is.
                is BoaRow -> for ((k, value) in v.asDict().entries()) d.setItem(k, value)
                // A mapping by `keys()` (a `Mapping` subclass, `ChainMap`, `UserDict`): Methods.dictMergeFrom.
                is BoaInstance -> Methods.dictMergeFrom(d, v)
                else -> {
                    // An iterable of key/value pairs — dict(zip(ks, vs)) and friends.
                    var i = 0
                    for (elem in Py.iterator(v)) {
                        val pair = try {
                            val out = ArrayList<Any?>(2)
                            val inner = Py.iterator(elem)
                            while (inner.hasNext()) out.add(inner.next())
                            out
                        } catch (e: TypeError) {
                            throw TypeError(
                                "cannot convert dictionary update sequence element #$i to a sequence"
                            )
                        }
                        if (pair.size != 2) throw ValueError(
                            "dictionary update sequence element #$i has length ${pair.size}; 2 is required"
                        )
                        d.setItem(pair[0], pair[1])
                        i++
                    }
                }
            }
        }
        // Keyword arguments are entries; they overwrite the positional source.
        for ((k, value) in kwargs) d.setItem(k, value)
        return d
    }

    // ── lazy iterators (map, filter, zip, enumerate, reversed, iter) ────────

    /** Canonical type object per iterator flavor, so type(x) identities hold. */
    private val iteratorTypes = java.util.concurrent.ConcurrentHashMap<String, BoaType>()

    internal fun iteratorType(n: String): BoaType = when (n) {
        "map" -> MAP
        "filter" -> FILTER
        "zip" -> ZIP
        "enumerate" -> ENUMERATE
        "reversed" -> REVERSED
        else -> iteratorTypes.computeIfAbsent(n) { name ->
            BoaType(name, { it is BoaIterator && it.pyTypeName == name })
        }
    }

    /**
     * Single-slot lookahead base for lazy builtin iterators. Subclasses
     * produce the next element — or [END] — in [compute]; callbacks and
     * strictness checks run inside it, so errors surface on `hasNext`,
     * exactly when CPython's iterator protocol would raise. Once [END] is
     * seen the iterator is permanently exhausted (a callable_iterator never
     * calls its function again after hitting the sentinel).
     */
    private val END = Any()

    private abstract class Lookahead : Iterator<Any?> {
        private var buffered = false
        private var done = false
        private var pending: Any? = null

        protected abstract fun compute(): Any?

        final override fun hasNext(): Boolean {
            if (done) return false
            if (!buffered) {
                val v = compute()
                if (v === END) {
                    done = true
                    return false
                }
                pending = v
                buffered = true
            }
            return true
        }

        final override fun next(): Any? {
            if (!hasNext()) throw NoSuchElementException()
            buffered = false
            val v = pending
            pending = null
            return v
        }
    }

    private fun mapIterator(f: Any?, iters: List<Iterator<Any?>>, call: BoaCall) =
        BoaIterator("map", object : Lookahead() {
            override fun compute(): Any? {
                val row = ArrayList<Any?>(iters.size)
                for (it in iters) {
                    if (!it.hasNext()) return END
                    row.add(it.next())
                }
                return call(f, row)
            }
        })

    private fun filterIterator(f: Any?, source: Iterator<Any?>, call: BoaCall) =
        BoaIterator("filter", object : Lookahead() {
            override fun compute(): Any? {
                while (source.hasNext()) {
                    val v = source.next()
                    val keep = if (f == null) Py.truthy(v)
                    else Py.truthy(call(f, listOf(v)))
                    if (keep) return v
                }
                return END
            }
        })

    private fun zipIterator(iters: List<Iterator<Any?>>, strict: Boolean) =
        BoaIterator("zip", object : Lookahead() {
            override fun compute(): Any? {
                if (iters.isEmpty()) return END
                val row = ArrayList<Any?>(iters.size)
                for (i in iters.indices) {
                    val it = iters[i]
                    if (!it.hasNext()) {
                        if (!strict) return END
                        if (i == 0) {
                            for (j in 1 until iters.size) if (iters[j].hasNext()) throw ValueError(
                                "zip() argument ${j + 1} is longer than ${argRange(j)}"
                            )
                            return END
                        }
                        throw ValueError("zip() argument ${i + 1} is shorter than ${argRange(i)}")
                    }
                    row.add(it.next())
                }
                return BoaTuple(row)
            }

            private fun argRange(k: Int) = if (k == 1) "argument 1" else "arguments 1-$k"
        })

    private fun enumerateIterator(source: Iterator<Any?>, start: BigInteger) =
        BoaIterator("enumerate", object : Lookahead() {
            private var count = start
            override fun compute(): Any? {
                if (!source.hasNext()) return END
                val pair = BoaTuple(listOf(count, source.next()))
                count = count.add(BigInteger.ONE)
                return pair
            }
        })

    private fun callableIterator(f: Any?, sentinel: Any?, call: BoaCall) =
        BoaIterator("callable_iterator", object : Lookahead() {
            override fun compute(): Any? {
                val v = call(f, emptyList())
                return if (Py.eq(sentinel, v)) END else v
            }
        })

    private fun reversedSnapshot(name: String, items: List<Any?>) =
        BoaIterator(name, object : Lookahead() {
            private var i = items.size - 1
            override fun compute(): Any? = if (i < 0) END else items[i--]
        })

    val MAP = BoaType(
        "map", { it is BoaIterator && it.pyTypeName == "map" },
        constructKw = { args, kwargs, call ->
            if (kwargs.isNotEmpty()) throw TypeError("map() takes no keyword arguments")
            if (args.size < 2) throw TypeError("map() must have at least two arguments.")
            mapIterator(args[0], args.drop(1).map { Py.iterator(it) }, call)
        }
    )

    val FILTER = BoaType(
        "filter", { it is BoaIterator && it.pyTypeName == "filter" },
        constructKw = { args, kwargs, call ->
            if (kwargs.isNotEmpty()) throw TypeError("filter() takes no keyword arguments")
            if (args.size != 2) throw TypeError("filter expected 2 arguments, got ${args.size}")
            filterIterator(args[0], Py.iterator(args[1]), call)
        }
    )

    val ZIP = BoaType(
        "zip", { it is BoaIterator && it.pyTypeName == "zip" },
        constructKw = { args, kwargs, _ ->
            if (kwargs.size > 1)
                throw TypeError("zip() takes at most 1 keyword argument (${kwargs.size} given)")
            for (k in kwargs.keys) if (k != "strict")
                throw TypeError("'$k' is an invalid keyword argument for zip()")
            zipIterator(args.map { Py.iterator(it) }, Py.truthy(kwargs["strict"] ?: false))
        }
    )

    val ENUMERATE = BoaType(
        "enumerate", { it is BoaIterator && it.pyTypeName == "enumerate" },
        constructKw = { args, kwargs, _ ->
            if (args.size > 2)
                throw TypeError("enumerate() takes at most 2 arguments (${args.size} given)")
            for (k in kwargs.keys) if (k != "iterable" && k != "start")
                throw TypeError("'$k' is an invalid keyword argument for enumerate()")
            // CPython reports a keyword that duplicates a positional — or that
            // is present while `iterable` is missing — as an *invalid* keyword.
            if (kwargs.containsKey("iterable") && args.isNotEmpty())
                throw TypeError("'iterable' is an invalid keyword argument for enumerate()")
            if (kwargs.containsKey("start") && args.size >= 2)
                throw TypeError("'start' is an invalid keyword argument for enumerate()")
            val hasIterable = args.isNotEmpty() || kwargs.containsKey("iterable")
            if (!hasIterable) {
                if (kwargs.containsKey("start"))
                    throw TypeError("'start' is an invalid keyword argument for enumerate()")
                throw TypeError("enumerate() missing required argument 'iterable'")
            }
            val iterable = if (args.isNotEmpty()) args[0] else kwargs["iterable"]
            val start = if (args.size < 2 && !kwargs.containsKey("start")) BigInteger.ZERO
            else {
                val s = if (args.size == 2) args[1] else kwargs["start"]
                Py.index(s) ?: throw TypeError(
                    "'${Py.typeName(s)}' object cannot be interpreted as an integer"
                )
            }
            enumerateIterator(Py.iterator(iterable), start)
        }
    )

    val REVERSED = BoaType(
        "reversed", { it is BoaIterator && it.pyTypeName == "reversed" },
        { args ->
            if (args.size != 1) throw TypeError("reversed expected 1 argument, got ${args.size}")
            when (val v = args[0]) {
                is BoaTuple -> reversedSnapshot("reversed", v.items)
                is String -> reversedSnapshot("reversed", Str.codePoints(v))
                is List<*> -> reversedSnapshot("list_reverseiterator", v)
                is BoaRange -> reversedRange(v)
                is BoaDict -> reversedSnapshot("dict_reversekeyiterator", v.keys().toList())
                is BoaDictView -> reversedSnapshot(v.kind.reversedName, v.elements())
                is BoaInstance -> SpecialMethods.reversed(v)
                is BoaClass -> SpecialMethods.classReversed(v)
                is PyObject -> v.pyReversed() ?: throw TypeError("'${Py.typeName(v)}' object is not reversible")
                else -> throw TypeError("'${Py.typeName(v)}' object is not reversible")
            }
        }
    )

    /** Lazy reversal of a range: the mirrored range, without materializing. */
    private fun reversedRange(r: BoaRange): BoaIterator {
        val len = r.length
        val source: Iterator<Any?> = if (len.signum() == 0) emptyList<Any?>().iterator()
        else BoaRange(
            r.start.add(len.subtract(BigInteger.ONE).multiply(r.step)),
            r.start.subtract(r.step),
            r.step.negate()
        ).iterator()
        return BoaIterator("range_iterator", source)
    }

    // ── builtin functions ───────────────────────────────────────────────────

    private val LEN = BoaCallable("len", 1, 1) { args ->
        when (val v = args[0]) {
            is String -> BigInteger.valueOf(Str.len(v).toLong())
            is BoaTuple -> BigInteger.valueOf(v.size.toLong())
            is List<*> -> BigInteger.valueOf(v.size.toLong())
            is BoaDict -> BigInteger.valueOf(v.size.toLong())
            is BoaSet -> BigInteger.valueOf(v.size.toLong())
            is BoaDictView -> BigInteger.valueOf(v.size.toLong())
            is BoaRange -> v.length
            is BoaInstance -> SpecialMethods.len(v)
            is BoaClass -> SpecialMethods.classLen(v)
            is PyObject -> v.pyLen() ?: throw TypeError("object of type '${Py.typeName(v)}' has no len()")
            // A type bag value's `length` property, as a Python object's `__len__`.
            else -> (if (Bags.isValue(v)) Bags.length(v!!) else null)
                ?: throw TypeError("object of type '${Py.typeName(v)}' has no len()")
        }
    }

    private val REPR = BoaCallable("repr", 1, 1) { args -> Py.repr(args[0]) }

    /** `ascii()`: the repr with every non-ASCII character escaped, as CPython writes it. */
    private val ASCII = BoaCallable("ascii", 1, 1) { args -> Py.ascii(args[0]) }

    /**
     * `ord()` / `chr()` — the code-point ↔ int bridge, exact CPython 3.12
     * behavior including the details:
     *
     *  - `ord` measures its argument in *code points* ([Str.len]), so
     *    `ord("😀")` is 128512 rather than a two-character TypeError.
     *  - `chr` accepts the full code-point range `0..0x10FFFF` *including
     *    surrogates*: `chr(0xD800)` mints a lone surrogate, as CPython
     *    allows. (Their repr is a flagged open question — see delivery
     *    notes; CPython escapes lone surrogates, Boa currently prints the
     *    raw char.)
     *  - `chr(True)` is `'\x01'` (bool is an int); `chr(1.0)` raises
     *    CPython's `'float' object cannot be interpreted as an integer`.
     */
    private val ORD = BoaCallable("ord", 1, 1) { args ->
        val v = args[0]
        if (v !is String)
            throw TypeError("ord() expected string of length 1, but ${Py.typeName(v)} found")
        val n = Str.len(v)
        if (n != 1)
            throw TypeError("ord() expected a character, but string of length $n found")
        BigInteger.valueOf(v.codePointAt(0).toLong())
    }

    private val CHR_LIMIT = BigInteger.valueOf(0x110000L)

    private val CHR = BoaCallable("chr", 1, 1) { args ->
        val i = Py.index(args[0])
            ?: throw TypeError("'${Py.typeName(args[0])}' object cannot be interpreted as an integer")
        if (i.signum() < 0 || i >= CHR_LIMIT)
            throw ValueError("chr() arg not in range(0x110000)")
        String(Character.toChars(i.toInt()))
    }

    // ── vars, dir ───────────────────────────────────────────────────────────

    /**
     * `vars(obj)`: an instance's live `__dict__`, a class's (a read-only
     * `mappingproxy`), a function's; a module's attributes as a dict (a snapshot).
     */
    fun varsOf(v: Any?): Any? {
        val d = BoaDict()
        val attrs: Map<String, Any?> = when (v) {
            is BoaModule -> v.attrs
            is BoaInstance -> return Methods.getAttr(v, "__dict__")
            is BoaClass -> return BoaMappingProxy(v)
            is BoaFunction -> return v.attributes
            is SimpleNamespace -> return v.attrs
            else -> throw TypeError("vars() argument must have __dict__ attribute")
        }
        for ((k, x) in attrs) d.setItem(k, x)
        return d
    }

    /** What `object` itself has, as CPython 3.12's `dir()` of an instance lists it. */
    private val OBJECT_NAMES = listOf(
        "__class__", "__delattr__", "__dir__", "__doc__", "__eq__", "__format__", "__ge__",
        "__getattribute__", "__getstate__", "__gt__", "__hash__", "__init__", "__init_subclass__", "__le__",
        "__lt__", "__ne__", "__new__", "__reduce__", "__reduce_ex__", "__repr__", "__setattr__",
        "__sizeof__", "__str__", "__subclasshook__"
    )

    /**
     * `dir(obj)`: a module's names; a class's, with its bases' and
     * `object`'s, as CPython lists them; an instance's own and its class's.
     * For a builtin value, its public methods and attributes (CPython also
     * lists their special methods).
     */
    fun dirOf(v: Any?): MutableList<Any?> {
        val names = LinkedHashSet<String>()
        when (v) {
            is BoaModule -> { names.addAll(v.attrs.keys); names.add("__name__") }
            is BoaClass -> {
                for (c in v.mro) names.addAll(c.dict.keys)
                names.addAll(OBJECT_NAMES); names.addAll(listOf("__dict__", "__module__", "__weakref__"))
            }
            is BoaInstance -> {
                names.addAll(v.dict.keys)
                for (c in v.cls.mro) names.addAll(c.dict.keys)
                names.addAll(OBJECT_NAMES); names.addAll(listOf("__dict__", "__module__", "__weakref__"))
            }
            is BoaFunction -> names.addAll(listOf("__annotations__", "__defaults__", "__dict__", "__doc__",
                "__module__", "__name__", "__qualname__") + v.attributes.keys().map { it as String })
            else -> names.addAll(Methods.publicNames(v))
        }
        return names.sorted().toMutableList()
    }

    // ── pow, divmod, bin, hex, oct, slice, exit ──────────────────────────────

    /**
     * `pow(base, exp, mod=None)`: `base ** exp`, or with [mod] modular
     * exponentiation over ints (a negative exponent takes the modular inverse,
     * Python 3.8+), the result taking the modulus's sign as `%` does.
     */
    private val POW = BoaCallable("pow", 0, 3, setOf("base", "exp", "mod")) { args, kwargs, _ ->
        val names = listOf("base", "exp", "mod")
        val v = arrayOfNulls<Any?>(3)
        val given = BooleanArray(3)
        for (i in args.indices) { v[i] = args[i]; given[i] = true }
        for ((k, x) in kwargs) {
            val i = names.indexOf(k)
            if (given[i]) throw TypeError("argument for pow() given by name ('$k') and position (${i + 1})")
            v[i] = x; given[i] = true
        }
        for (i in 0..1) if (!given[i]) throw TypeError("pow() missing required argument '${names[i]}' (pos ${i + 1})")
        if (!given[2] || v[2] == null) return@BoaCallable Ops.binary(TokenType.DSTAR, v[0], v[1])
        val b = Py.asBigInt(v[0]); val e = Py.asBigInt(v[1]); val m = Py.asBigInt(v[2])
        if (b == null || e == null || m == null)
            throw TypeError("pow() 3rd argument not allowed unless all arguments are integers")
        if (m.signum() == 0) throw ValueError("pow() 3rd argument cannot be 0")
        val am = m.abs()
        val base = if (e.signum() < 0) try {
            b.mod(am).modInverse(am)
        } catch (x: ArithmeticException) {
            throw ValueError("base is not invertible for the given modulus")
        } else b
        val r = if (am == BigInteger.ONE) BigInteger.ZERO else base.mod(am).modPow(e.abs(), am)
        if (m.signum() < 0 && r.signum() != 0) r.add(m) else r
    }

    /**
     * `divmod(a, b)`: `(a // b, a % b)`, with CPython's messages for zero and
     * for types; an instance's class answers with `__divmod__` or
     * `__rdivmod__` ([SpecialMethods.divmod]).
     */
    private val DIVMOD = BoaCallable("divmod", 2, 2) { a ->
        val (x, y) = a
        if (x is BoaInstance || y is BoaInstance) return@BoaCallable SpecialMethods.divmod(x, y)
        if ((x is Double || y is Double) && Py.isNumber(x) && Py.isNumber(y) && (y == 0.0 || Py.asBigInt(y) == BigInteger.ZERO))
            throw ZeroDivisionError("float divmod()")
        val q = try { Ops.binary(TokenType.DSLASH, x, y) } catch (e: TypeError) {
            if (e.detail.startsWith("unsupported operand type(s) for //"))
                throw TypeError("unsupported operand type(s) for divmod(): '${Py.typeName(x)}' and '${Py.typeName(y)}'")
            throw e
        }
        BoaTuple(listOf(q, Ops.binary(TokenType.PERCENT, x, y)))
    }

    private fun intForBase(v: Any?): BigInteger = Py.index(v)
        ?: throw TypeError("'${Py.typeName(v)}' object cannot be interpreted as an integer")

    private fun inBase(name: String, prefix: String, radix: Int) = BoaCallable(name, 1, 1) { a ->
        val i = intForBase(a[0])
        (if (i.signum() < 0) "-" else "") + prefix + i.abs().toString(radix)
    }

    private val BIN = inBase("bin", "0b", 2)
    private val HEX = inBase("hex", "0x", 16)
    private val OCT = inBase("oct", "0o", 8)

    /**
     * `slice(stop)`, `slice(start, stop[, step])`: what `xs[a:b:c]` passes as
     * the index. The bounds are kept as given (`slice('A', 'C')`); a sequence
     * reads them as ints when it is sliced ([Ops.BoaSlice]).
     */
    val SLICE = BoaType("slice", { it is Ops.BoaSlice }, construct = { args ->
        if (args.isEmpty()) throw TypeError("slice expected at least 1 argument, got 0")
        if (args.size > 3) throw TypeError("slice expected at most 3 arguments, got ${args.size}")
        if (args.size == 1) Ops.BoaSlice(null, args[0], null)
        else Ops.BoaSlice(args[0], args[1], if (args.size == 3) args[2] else null)
    })

    /** `exit()` / `quit()`: raise SystemExit, as `sys.exit` does. */
    private fun exiter(name: String) = BoaCallable(name, 0, 1) { a ->
        throw BoaRaise(SysModule.systemExit(a.firstOrNull()))
    }

    private val ABS = BoaCallable("abs", 1, 1) { args ->
        when (val v = args[0]) {
            is Boolean -> Py.asBigInt(v)
            is BigInteger -> v.abs()
            is Double -> Math.abs(v)
            is BigDecimal -> v.abs()
            is BoaInstance -> SpecialMethods.abs(v)
            else -> Quantities.abs(v)
                ?: throw TypeError("bad operand type for abs(): '${Py.typeName(v)}'")
        }
    }

    private val ROUND = BoaCallable(
        "round", 0, -1, setOf("number", "ndigits")
    ) { args, kwargs, _ ->
        val total = args.size + kwargs.size
        if (total > 2) throw TypeError("round() takes at most 2 arguments ($total given)")
        if (kwargs.containsKey("number") && args.isNotEmpty())
            throw TypeError("argument for round() given by name ('number') and position (1)")
        if (!(args.isNotEmpty() || kwargs.containsKey("number")))
            throw TypeError("round() missing required argument 'number' (pos 1)")
        val v = if (args.isNotEmpty()) args[0] else kwargs["number"]
        val nd = if (args.size == 2) args[1] else kwargs["ndigits"]
        // A class's `__round__` gets ndigits as it was given, unconverted.
        if (v is BoaInstance) return@BoaCallable SpecialMethods.round(v, nd)
        val ndigits = if (nd == null) null
        else Py.index(nd)?.toInt()
            ?: throw TypeError("'${Py.typeName(nd)}' object cannot be interpreted as an integer")
        when (v) {
            is Boolean, is BigInteger -> if (ndigits == null || ndigits >= 0) Py.asBigInt(v) ?: v else {
                // round(1234, -2) == 1200 — banker's rounding at the given power of ten
                BigDecimal(Py.asBigInt(v)).setScale(ndigits, RoundingMode.HALF_EVEN).toBigInteger()
            }
            is Double -> {
                if (v.isNaN() || v.isInfinite()) {
                    if (ndigits == null) {
                        if (v.isNaN()) throw ValueError("cannot convert float NaN to integer")
                        throw OverflowError("cannot convert float infinity to integer")
                    }
                    v
                } else if (ndigits == null) {
                    BigDecimal(v).setScale(0, RoundingMode.HALF_EVEN).toBigInteger()
                } else {
                    BigDecimal(v).setScale(ndigits, RoundingMode.HALF_EVEN).toDouble()
                }
            }
            is BigDecimal ->
                if (ndigits == null) v.setScale(0, RoundingMode.HALF_EVEN).toBigInteger()
                else v.setScale(ndigits, RoundingMode.HALF_EVEN)
            else -> throw TypeError("type ${Py.typeName(v)} doesn't define __round__ method")
        }
    }

    private fun minMax(name: String, want: Int): BoaCallable =
        BoaCallable(name, 0, -1, setOf("key", "default")) { args, kwargs, call ->
            if (args.isEmpty())
                throw TypeError("$name expected at least 1 argument, got 0")
            val hasDefault = kwargs.containsKey("default")
            if (hasDefault && args.size > 1) throw TypeError(
                "Cannot specify a default for $name() with multiple positional arguments"
            )
            val key = kwargs["key"]  // key=None behaves like no key, as in CPython
            val op = if (want > 0) CmpOp.GT else CmpOp.LT
            val source = if (args.size == 1) Py.iterator(args[0]) else args.iterator()
            var best: Any? = null
            var bestKey: Any? = null
            var seen = false
            for (item in source) {
                val k = if (key == null) item else call(key, listOf(item))
                if (!seen || Ops.compare(op, k, bestKey)) {
                    best = item
                    bestKey = k
                    seen = true
                }
            }
            if (seen) best
            else if (hasDefault) kwargs["default"]
            else throw ValueError("$name() iterable argument is empty")
        }

    private val SUM = BoaCallable("sum", 0, -1, setOf("start")) { args, kwargs, _ ->
        if (args.isEmpty())
            throw TypeError("sum() takes at least 1 positional argument (0 given)")
        val total = args.size + kwargs.size
        if (total > 2) throw TypeError("sum() takes at most 2 arguments ($total given)")
        var acc: Any? = when {
            args.size == 2 -> args[1]
            kwargs.containsKey("start") -> kwargs["start"]
            else -> BigInteger.ZERO
        }
        if (acc is String)
            throw TypeError("sum() can't sum strings [use ''.join(seq) instead]")
        sumFrom(acc, Py.iterator(args[0]))
    }

    /**
     * CPython 3.12's `sum`, stage for stage, because the float stage is not
     * plain `+`: while the total is an int, int and bool items add exactly;
     * once it is a float, float items add with Neumaier's compensated
     * summation (so `sum([0.1] * 10)` is `1.0`, as in 3.12) and int items as
     * doubles; the compensation is applied when the floats end, and any
     * other item continues with ordinary `+`.
     */
    private fun sumFrom(start: Any?, items: Iterator<Any?>): Any? {
        var acc = start
        if (acc is BigInteger) {
            while (items.hasNext()) {
                val item = items.next()
                if (item is BigInteger || item is Boolean) {
                    acc = (acc as BigInteger).add(Py.asBigInt(item))
                    continue
                }
                acc = Ops.binary(TokenType.PLUS, acc, item)
                break
            }
        }
        if (acc is Double) {
            var f: Double = acc
            var c = 0.0
            var rest: Any? = null
            var hasRest = false
            while (items.hasNext()) {
                val item = items.next()
                when {
                    item is Double -> {
                        val t = f + item
                        c += if (Math.abs(f) >= Math.abs(item)) (f - t) + item else (item - t) + f
                        f = t
                    }
                    item is Boolean -> f += if (item) 1.0 else 0.0
                    item is BigInteger && item.bitLength() < 64 -> f += item.toLong().toDouble()
                    else -> {
                        rest = item
                        hasRest = true
                        break
                    }
                }
            }
            if (c != 0.0 && c.isFinite()) f += c
            acc = f
            if (!hasRest) return acc
            acc = Ops.binary(TokenType.PLUS, acc, rest)
        }
        while (items.hasNext()) acc = Ops.binary(TokenType.PLUS, acc, items.next())
        return acc
    }

    /**
     * Builds the `print` builtin over a redirectable sink.
     *
     * [out] receives the text **exactly as `print` would have written it to
     * stdout**, including the terminator, so `print("a", end="")` delivers
     * `"a"` with no newline and `print("a")` delivers `"a\n"`. A sink is
     * therefore a character stream, not a line stream: an embedder that
     * needs lines must accumulate until it sees `\n` and flush any
     * remainder when execution ends. This differs from
     * [Interpreter.sayOut], which always receives a complete line.
     *
     * The `flush` keyword is accepted for CPython compatibility and
     * ignored: the stdout sink always flushes, and flushing is meaningless
     * for a redirected sink.
     *
     * @see Interpreter.printOut for the per-interpreter binding that makes
     *      redirection reachable from Boa code.
     */
    internal fun printCallable(out: (String) -> Unit, stdout: () -> Any? = { null }): BoaCallable = BoaCallable(
        "print", 0, -1, setOf("sep", "end", "file", "flush")
    ) { args, kwargs, call ->
        val sep = kwargs["sep"]
        if (sep != null && sep !is String)
            throw TypeError("sep must be None or a string, not ${Py.typeName(sep)}")
        val end = kwargs["end"]
        if (end != null && end !is String)
            throw TypeError("end must be None or a string, not ${Py.typeName(end)}")
        // `file=` writes through the target's own `write`, as CPython's print does;
        // so does a script's own `sys.stdout` (`contextlib.redirect_stdout`).
        val file = kwargs["file"] ?: stdout()
        val write = file?.let { Methods.getAttr(it, "write", -1) }
        val text = args.joinToString(if (sep == null) " " else sep as String) { Py.str(it) } +
                (if (end == null) "\n" else end as String)
        if (write != null) call(write, listOf(text)) else out(text)
        null
    }

    /**
     * The default `print`, writing to stdout. Registered in [python], so
     * this is what resolves for any interpreter that has not shadowed the
     * name (see [Interpreter.printOut]), and what the REPL, the script
     * runner, and the test suite all use.
     */
    private val PRINT = printCallable({
        kotlin.io.print(it)
        System.out.flush()
    })

    private val ISINSTANCE = BoaCallable("isinstance", 2, 2) { args ->
        val v = args[0]
        fun check(t: BoaType): Boolean {
            (t as? BoaTypeForm)?.instanceCheckError?.let { throw TypeError(it) }
            return ClassMachinery.isInstance(v, t)
        }
        when (val t = args[1]) {
            is BoaType -> check(t)
            is BoaTuple -> t.items.any { item ->
                check(item as? BoaType
                    ?: throw TypeError("isinstance() arg 2 must be a type, a tuple of types, or a union"))
            }
            else -> throw TypeError("isinstance() arg 2 must be a type, a tuple of types, or a union")
        }
    }

    /**
     * `issubclass(cls, classinfo)`. User classes (exceptions included) by
     * their MRO; among the built-in types, `bool` is a subclass of `int` and
     * everything of `object`.
     */
    private val ISSUBCLASS = BoaCallable("issubclass", 2, 2) { args ->
        val c = args[0] as? BoaType ?: throw TypeError("issubclass() arg 1 must be a class")
        fun sub(t: Any?): Boolean = when (t) {
            is BoaTypeForm if t.subclassCheckError != null -> throw TypeError(t.subclassCheckError!!)
            is BoaType -> ClassMachinery.subclassHook(c, t) ?: (t === BoaClass.OBJECT || c === t ||
                    (c is BoaClass && t is BoaClass && c.isSubclassOf(t)) ||
                    (c is BoaClass && BuiltinBases.classFor(t)?.let { c.isSubclassOf(it) } == true) ||
                    (c === BOOL && t === INT) ||
                    // A tuple subclass (namedtuple), a Kotlin dict subclass (Counter),
                    // an abstract base class's virtual subclasses (`issubclass(list, Sequence)`).
                    (c is BoaClass && t === TUPLE && TupleBase.CLASS in c.mro) ||
                    (c is LibraryType && c.isSubtypeOf(t)) ||
                    (t is BoaClass && t.virtual?.claimsClass(c) == true) ||
                    (c is Bags.BagType && t is Bags.BagType &&
                            t.valueType.kotlinClass.java.isAssignableFrom(c.valueType.kotlinClass.java)))
            else -> throw TypeError("issubclass() arg 2 must be a class, a tuple of classes, or a union")
        }
        when (val t = args[1]) {
            is BoaTuple -> t.items.any { sub(it) }
            else -> sub(t)
        }
    }

    private val HASH = BoaCallable("hash", 1, 1) { args ->
        when (val v = args[0]) {
            // The value CPython gives for the class's `__hash__`, not just its Kotlin fold.
            is BoaInstance -> SpecialMethods.hashValue(v)
            is Boolean, is BigInteger, is Double, is java.math.BigDecimal -> numericHash(v)
            else -> BigInteger.valueOf(Py.hash(v).toLong())
        }
    }

    private val HASH_MODULUS: BigInteger = BigInteger.ONE.shiftLeft(61).subtract(BigInteger.ONE)

    /**
     * CPython's hash of a number (`sys.hash_info`): its value modulo the
     * Mersenne prime 2**61 - 1, so equal numbers of any type hash equal
     * (`hash(1.5) == hash(Decimal('1.5'))`); -1 becomes -2.
     */
    fun numericHash(v: Any?): BigInteger {
        val h: BigInteger = when (v) {
            is Boolean -> return if (v) BigInteger.ONE else BigInteger.ZERO
            is BigInteger -> {
                if (v.bitLength() < 61) return if (v == BigInteger.ONE.negate()) BigInteger.valueOf(-2) else v
                v.abs().mod(HASH_MODULUS).let { if (v.signum() < 0) it.negate() else it }
            }
            // A Dec's value u * 10**-s, as CPython hashes a Decimal: u times 10**-s mod the modulus.
            is java.math.BigDecimal -> {
                val u = v.unscaledValue()
                val s = v.scale()
                val scale = if (s <= 0) BigInteger.TEN.modPow(BigInteger.valueOf(-s.toLong()), HASH_MODULUS)
                else BigInteger.TEN.modPow(BigInteger.valueOf(s.toLong()), HASH_MODULUS).modInverse(HASH_MODULUS)
                u.abs().mod(HASH_MODULUS).multiply(scale).mod(HASH_MODULUS).let { if (u.signum() < 0) it.negate() else it }
            }
            is Double -> when {
                v.isNaN() -> return BigInteger.valueOf(System.identityHashCode(v).toLong())
                v.isInfinite() -> return BigInteger.valueOf(if (v > 0) 314159L else -314159L)
                v == 0.0 -> BigInteger.ZERO
                v == Math.rint(v) && Math.abs(v) < 1e18 -> return numericHash(BigInteger.valueOf(v.toLong()))
                else -> {
                    val bits = java.lang.Double.doubleToRawLongBits(Math.abs(v))
                    val rawExp = ((bits ushr 52) and 0x7ff).toInt()
                    val frac = bits and 0xfffffffffffffL
                    val mant = BigInteger.valueOf(if (rawExp == 0) frac else frac or (1L shl 52))
                    val exp = (if (rawExp == 0) -1074 else rawExp - 1075)
                    val shift = if (exp >= 0) exp % 61 else (61 - ((-exp) % 61)) % 61
                    val r = mant.mod(HASH_MODULUS).shiftLeft(shift).mod(HASH_MODULUS)
                    if (v < 0) r.negate() else r
                }
            }
            else -> throw IllegalArgumentException("not a number: $v")
        }
        return if (h == BigInteger.ONE.negate()) BigInteger.valueOf(-2) else h
    }

    private val SORTED = BoaCallable(
        "sorted", 0, -1, setOf("key", "reverse"), kwErrName = "sort"  // CPython's quirk
    ) { args, kwargs, call ->
        if (args.size != 1)
            throw TypeError("sorted expected 1 argument, got ${args.size}")
        val items = ArrayList<Any?>()
        for (v in Py.iterator(args[0])) items.add(v)
        val key = kwargs["key"]  // key=None behaves like no key
        val reverse = Py.truthy(kwargs["reverse"] ?: false)
        val keys: List<Any?> = if (key == null) items
        else items.map { call(key, listOf(it)) }
        // Stable sort on `<` only, like list.sort; reverse=True swaps the
        // operands rather than the result, preserving the order of equal keys.
        val order = items.indices.sortedWith(Comparator { a, b ->
            val x = if (reverse) keys[b] else keys[a]
            val y = if (reverse) keys[a] else keys[b]
            when {
                Ops.compare(CmpOp.LT, x, y) -> -1
                Ops.compare(CmpOp.LT, y, x) -> 1
                else -> 0
            }
        })
        order.mapTo(ArrayList()) { items[it] }
    }

    private fun anyAll(name: String, want: Boolean): BoaCallable =
        BoaCallable(name, 0, -1) { args ->
            if (args.size != 1)
                throw TypeError("$name() takes exactly one argument (${args.size} given)")
            var result = !want
            for (v in Py.iterator(args[0])) {
                if (Py.truthy(v) == want) {  // short-circuits, leaving the rest unconsumed
                    result = want
                    break
                }
            }
            result
        }

    internal val ITER = BoaCallable("iter", 0, -1) { args: List<Any?>, call: BoaCall ->
        if (args.isEmpty()) throw TypeError("iter expected at least 1 argument, got 0")
        if (args.size > 2) throw TypeError("iter expected at most 2 arguments, got ${args.size}")
        if (args.size == 2) {
            val f = args[0]
            if (!isCallable(f)) throw TypeError("iter(object, sentinel): object must be callable")
            callableIterator(f, args[1], call)
        } else when (val v = args[0]) {
            is BoaIterator -> v  // an iterator is its own iterator
            is String -> BoaIterator(
                if (v.all { it.code < 128 }) "str_ascii_iterator" else "str_iterator",
                v.map { it.toString() }.iterator()
            )
            is BoaTuple -> BoaIterator("tuple_iterator", v.items.iterator())
            is List<*> -> BoaIterator("list_iterator", v.iterator())
            is BoaSet -> BoaIterator("set_iterator", v.items().iterator())
            is BoaDict -> BoaIterator("dict_keyiterator", v.keys().iterator())
            is BoaDictView -> BoaIterator(v.kind.iterName, v.elements().iterator())
            is BoaRange -> BoaIterator("range_iterator", v.iterator())
            is BoaInstance -> SpecialMethods.iter(v)
            is BoaClass -> SpecialMethods.classIter(v)
            is PyObject -> v.pyIter()?.let { it as? BoaIterator ?: BoaIterator("iterator", it) }
                ?: throw TypeError("'${Py.typeName(v)}' object is not iterable")
            else -> throw TypeError("'${Py.typeName(v)}' object is not iterable")
        }
    }

    private val NEXT = BoaCallable("next", 0, -1) { args ->
        if (args.isEmpty()) throw TypeError("next expected at least 1 argument, got 0")
        if (args.size > 2) throw TypeError("next expected at most 2 arguments, got ${args.size}")
        val target = args[0]
        if (target is BoaGenerator) {
            // Resumes the generator; when it returns, StopIteration carries its return value.
            return@BoaCallable if (args.size == 2) target.nextOr(args[1]) else target.send(null)
        }
        if (target is BoaInstance) return@BoaCallable SpecialMethods.next(target, args)
        if (target is PyIterator) {
            // A file is its own iterator: `next(f)` reads its next line.
            val v = target.pyNext()
            return@BoaCallable if (v !== PyIterator.EXHAUSTED) v else if (args.size == 2) args[1] else throw StopIteration()
        }
        val it = target as? BoaIterator
            ?: throw TypeError("'${Py.typeName(args[0])}' object is not an iterator")
        if (it.hasNext()) it.next()
        else if (args.size == 2) args[1]
        else throw StopIteration()
    }

    // ── attributes and identity (C1 classes) ────────────────────────────────
    //
    // The four attribute builtins are thin wrappers over the attribute
    // protocol in `Methods` — the same entry points the `.` operator uses —
    // so `getattr(x, 'n')` and `x.n` can never disagree. `setattr` and
    // `delattr` call `Methods.setAttr` / `Methods.delAttr`, which land with
    // the Methods.kt delivery; until then this file does not compile (the
    // Classes/Builtins/Methods trio is one compile unit).
    //
    // Non-str attribute names raise `attribute name must be string, not 'X'`
    // across all four, matching current CPython's PyObject_GetAttr wording.
    // CPython has varied the exact phrasing per builtin across versions;
    // pin these against the oracle harness when class corpora exist.

    /** Coerces an attribute-name argument, with CPython's TypeError. */
    private fun attrName(v: Any?): String =
        v as? String
            ?: throw TypeError("attribute name must be string, not '${Py.typeName(v)}'")

    private val GETATTR = BoaCallable("getattr", 0, -1) { args ->
        if (args.size < 2) throw TypeError("getattr expected at least 2 arguments, got ${args.size}")
        if (args.size > 3) throw TypeError("getattr expected at most 3 arguments, got ${args.size}")
        val name = attrName(args[1])
        if (args.size == 3) {
            try {
                Methods.getAttr(args[0], name, -1)
            } catch (e: BoaError) {
                // Any AttributeError, a script's own `raise AttributeError(...)` included.
                if (!SpecialMethods.raised(e, Exceptions.ATTRIBUTE_ERROR)) throw e
                args[2]
            }
        } else Methods.getAttr(args[0], name, -1)
    }

    private val SETATTR = BoaCallable("setattr", 0, -1) { args ->
        if (args.size != 3) throw TypeError("setattr expected 3 arguments, got ${args.size}")
        Methods.setAttr(args[0], attrName(args[1]), args[2])
        null
    }

    private val HASATTR = BoaCallable("hasattr", 0, -1) { args ->
        if (args.size != 2) throw TypeError("hasattr expected 2 arguments, got ${args.size}")
        val name = attrName(args[1])
        try {
            Methods.getAttr(args[0], name, -1)
            true
        } catch (e: BoaError) {
            if (!SpecialMethods.raised(e, Exceptions.ATTRIBUTE_ERROR)) throw e
            false
        }
    }

    /**
     * Boa has no `del` statement, so this builtin is the *only* way to
     * delete an attribute in C1. A `del` statement is a separate, unrelated
     * gap — not part of the classes track.
     */
    private val DELATTR = BoaCallable("delattr", 0, -1) { args ->
        if (args.size != 2) throw TypeError("delattr expected 2 arguments, got ${args.size}")
        Methods.delAttr(args[0], attrName(args[1]))
        null
    }

    /**
     * True for everything the Evaluator's `invokeCallee` can invoke: user
     * functions, builtins, bound methods of either flavor, type objects
     * (classes included, since `BoaClass : BoaType`), Kotlin callables
     * (`functools.partial`, [PyCallable]), and instances whose class
     * defines `__call__`.
     */
    private val CALLABLE = BoaCallable("callable", 0, -1) { args ->
        if (args.size != 1)
            throw TypeError("callable() takes exactly one argument (${args.size} given)")
        isCallable(args[0])
    }

    /** `callable(v)`: see [CALLABLE]. */
    internal fun isCallable(v: Any?): Boolean = when (v) {
        is BoaFunction, is BoaCallable, is BoaBoundMethod, is BoaMethod, is BoaType, is PyCallable -> true
        is BoaInstance -> SpecialMethods.callable(v)
        else -> false
    }

    /**
     * Object identity as a non-negative int, from
     * [System.identityHashCode] — the same value the `<Person object at
     * 0x...>` and bound-method reprs render, so `hex(id(x))` matches what
     * repr shows. Masked to 32 bits because `identityHashCode` is not
     * guaranteed non-negative, and Python ids never are negative.
     *
     * Documented deviation: two ids may collide for distinct live objects
     * (identityHashCode is not unique, unlike a CPython address). `is`
     * does not route through this — identity comparison uses reference
     * identity directly — so the collision is visible only to code
     * comparing `id()` results, which is un-Pythonic to begin with.
     */
    private val ID = BoaCallable("id", 0, -1) { args ->
        if (args.size != 1)
            throw TypeError("id() takes exactly one argument (${args.size} given)")
        BigInteger.valueOf(System.identityHashCode(args[0]).toLong() and 0xFFFFFFFFL)
    }

    // ── namespaces ──────────────────────────────────────────────────────────

    // ── format ──────────────────────────────────────────────────────────────

    /**
     * `format(value[, spec])`: the builtin behind f-string format specs and
     * `str.format`, and a Python builtin in its own right.
     *
     * The whole of Python's format mini-language, as CPython 3.12 reads it:
     *
     * ```
     * [[fill]align][sign]["z"]["#"]["0"][width][grouping]["." precision][type]
     * ```
     *
     * with any code point as the fill, `align` one of `< > ^ =`, `sign` one
     * of `+ - space`, grouping `,` or `_`, and the types of `int`
     * (`b c d o x X n`), `float` (`e E f F g G n %`, or none) and `str`
     * (`s`, or none). `n` uses no grouping, as CPython does under its default
     * C locale. The rules, the layout and every error message are CPython's
     * (`Python/formatter_unicode.c`); see [formatValue].
     */
    private val FORMAT = BoaCallable("format", 1, 2, emptySet()) { args, kwargs, _ ->
        if (kwargs.isNotEmpty()) throw TypeError("format() takes no keyword arguments")
        val spec = if (args.size > 1) {
            args[1] as? String
                ?: throw TypeError("format() argument 2 must be str, not ${Py.typeName(args[1])}")
        } else ""
        formatValue(args[0], spec)
    }

    /**
     * Renders [value] according to [spec]: `format()`, every f-string field
     * ([FormatValue]) and every `str.format` field.
     *
     * A class instance formats itself (`__format__`, or `object`'s rule).
     * `str`, `int`, `bool` and `float` follow CPython exactly, floats through
     * [FloatFormat] (correctly rounded, half-even on the double's exact
     * value: `format(2.675, '.2f')` is `'2.67'`). `Dec` keeps Boa's decimal
     * rules: `f`, `%` and a bare precision round its exact value half-even,
     * `e` and `g` go through the float, and it is laid out as numbers are.
     * Ki quantities, measures and type bag values format their `str()` as a
     * string does. Every other built-in type (None, list, dict, bytes, ...)
     * takes only the empty spec, as `object.__format__` does in CPython.
     */
    internal fun formatValue(value: Any?, spec: String): String {
        if (value is BoaInstance) return Dunders.format(value, spec)
        if (value is PyObject) value.pyFormat(spec)?.let { return it }
        if (spec.isEmpty()) return Py.str(value)
        return when (value) {
            is String -> formatString(value, FormatSpec.parse(spec, "str", 's', '<'), "str")
            is Boolean, is BigInteger -> formatInt(Py.asBigInt(value)!!, FormatSpec.parse(spec, Py.typeName(value), 'd', '>'), Py.typeName(value))
            is Double -> formatFloat(value, FormatSpec.parse(spec, "float", '\u0000', '>'), "float")
            is BigDecimal -> formatDec(value, FormatSpec.parse(spec, "Dec", '\u0000', '>'))
            else -> if (Quantities.isUnitValue(value) || Bags.isValue(value)) {
                val name = Py.typeName(value)
                formatString(Py.str(value), FormatSpec.parse(spec, name, 's', '<'), name)
            } else Dunders.objectFormat(value, spec)
        }
    }

    /**
     * A parsed format spec, CPython's `InternalFormatSpec`. [fill] is a code
     * point; [width] and [precision] are -1 when absent; [grouping] is `,`,
     * `_`, or [UNDER_FOUR] for `_` with `b o x X` (every four digits); [type]
     * is a code point, 0 when absent.
     */
    private class FormatSpec(
        val fill: Int, val align: Char, val sign: Char, val noNeg0: Boolean, val alternate: Boolean,
        val width: Int, val grouping: Char, val precision: Int, val type: Int
    ) {
        companion object {
            const val UNDER_FOUR = '4'

            /**
             * Parses [spec] for a value of type [typeName], CPython's
             * `parse_internal_render_format_spec`: the type defaults to
             * [defaultType] and the alignment to [defaultAlign] (`>` for
             * numbers, where a `0` before the width means `=` alignment with
             * zeros).
             */
            fun parse(spec: String, typeName: String, defaultType: Char, defaultAlign: Char): FormatSpec {
                val s = Str.cpArray(spec)
                val end = s.size
                var pos = 0
                var fill = ' '.code
                var align = defaultAlign
                var fillGiven = false
                var alignGiven = false
                fun isAlign(c: Int) = c == '<'.code || c == '>'.code || c == '^'.code || c == '='.code
                if (end - pos >= 2 && isAlign(s[pos + 1])) {
                    align = s[pos + 1].toChar(); fill = s[pos]; fillGiven = true; alignGiven = true; pos += 2
                } else if (end - pos >= 1 && isAlign(s[pos])) {
                    align = s[pos].toChar(); alignGiven = true; pos++
                }
                var sign = '\u0000'
                if (pos < end && (s[pos] == '+'.code || s[pos] == '-'.code || s[pos] == ' '.code)) { sign = s[pos].toChar(); pos++ }
                var noNeg0 = false
                if (pos < end && s[pos] == 'z'.code) { noNeg0 = true; pos++ }
                var alternate = false
                if (pos < end && s[pos] == '#'.code) { alternate = true; pos++ }
                if (!fillGiven && pos < end && s[pos] == '0'.code) {
                    fill = '0'.code
                    if (!alignGiven && defaultAlign == '>') align = '='
                    pos++
                }
                val (widthDigits, widthValue) = integer(s, pos)
                pos += widthDigits
                val width = if (widthDigits == 0) -1 else widthValue
                var grouping = '\u0000'
                if (pos < end && s[pos] == ','.code) { grouping = ','; pos++ }
                if (pos < end && s[pos] == '_'.code) {
                    if (grouping != '\u0000') throw ValueError("Cannot specify both ',' and '_'.")
                    grouping = '_'; pos++
                }
                if (pos < end && s[pos] == ','.code && grouping == '_') throw ValueError("Cannot specify both ',' and '_'.")
                var precision = -1
                if (pos < end && s[pos] == '.'.code) {
                    pos++
                    val (precDigits, precValue) = integer(s, pos)
                    pos += precDigits
                    if (precDigits == 0) throw ValueError("Format specifier missing precision")
                    precision = precValue
                }
                if (end - pos > 1) throw ValueError("Invalid format specifier '$spec' for object of type '$typeName'")
                val type = if (end - pos == 1) s[pos] else defaultType.code
                if (grouping != '\u0000') {
                    when (type) {
                        'd'.code, 'e'.code, 'f'.code, 'g'.code, 'E'.code, 'G'.code, '%'.code, 'F'.code, 0 -> {}
                        'b'.code, 'o'.code, 'x'.code, 'X'.code ->
                            if (grouping == '_') grouping = UNDER_FOUR else badGrouping(grouping, type)
                        else -> badGrouping(grouping, type)
                    }
                }
                return FormatSpec(fill, align, sign, noNeg0, alternate, width, grouping, precision, type)
            }

            /** CPython's `Cannot specify ',' with 'x'.` for a grouping the type does not take. */
            private fun badGrouping(grouping: Char, type: Int): Nothing = throw ValueError(
                if (type in 33..127) "Cannot specify '$grouping' with '${type.toChar()}'."
                else "Cannot specify '$grouping' with '\\x${Integer.toHexString(type)}'."
            )

            /**
             * A run of decimal digits (any Unicode Nd digits, as CPython reads
             * them) at [from]: how many there were and their value. Beyond
             * CPython's `Py_ssize_t` it is CPython's ValueError; beyond what a
             * JVM string can hold, a MemoryError.
             */
            private fun integer(s: IntArray, from: Int): Pair<Int, Int> {
                var acc = 0L
                var pos = from
                while (pos < s.size && Str.isDecimal(s[pos])) {
                    val d = Character.digit(s[pos], 10)
                    if (acc > (Long.MAX_VALUE - d) / 10) throw ValueError("Too many decimal digits in format string")
                    acc = acc * 10 + d
                    pos++
                }
                if (acc > Int.MAX_VALUE) throw BoaRaise(Exceptions.create(Exceptions.MEMORY_ERROR, emptyList()))
                return (pos - from) to acc.toInt()
            }
        }
    }

    /** CPython's `Unknown format code 'q' for object of type 'int'`. */
    private fun unknownCode(type: Int, typeName: String): Nothing = throw ValueError(
        if (type in 33..127) "Unknown format code '${type.toChar()}' for object of type '$typeName'"
        else "Unknown format code '\\x${Integer.toHexString(type)}' for object of type '$typeName'"
    )

    /** A str under [f]: truncation by precision, then padding; CPython's `format_string_internal`. */
    private fun formatString(value: String, f: FormatSpec, typeName: String): String {
        if (f.type != 's'.code) unknownCode(f.type, typeName)
        if (f.sign == ' ') throw ValueError("Space not allowed in string format specifier")
        if (f.sign != '\u0000') throw ValueError("Sign not allowed in string format specifier")
        if (f.noNeg0) throw ValueError("Negative zero coercion (z) not allowed in string format specifier")
        if (f.alternate) throw ValueError("Alternate form (#) not allowed in string format specifier")
        if (f.align == '=') throw ValueError("'=' alignment not allowed in string format specifier")
        var len = Str.len(value)
        val body = if (f.precision in 0 until len) Str.sub(value, 0, f.precision).also { len = f.precision } else value
        val total = maxOf(f.width, len)
        val left = when (f.align) {
            '>' -> total - len
            '^' -> (total - len) / 2
            else -> 0
        }
        return Str.fill(f.fill, left) + body + Str.fill(f.fill, total - len - left)
    }

    /** An int or bool under [f], CPython's `format_long_internal`; float types convert first. */
    private fun formatInt(n: BigInteger, f: FormatSpec, typeName: String): String {
        when (f.type) {
            'b'.code, 'c'.code, 'd'.code, 'o'.code, 'x'.code, 'X'.code, 'n'.code -> {}
            'e'.code, 'E'.code, 'f'.code, 'F'.code, 'g'.code, 'G'.code, '%'.code ->
                return formatFloat(Num.toDouble(n), f, "float")
            else -> unknownCode(f.type, typeName)
        }
        if (f.precision != -1) throw ValueError("Precision not allowed in integer format specifier")
        if (f.noNeg0) throw ValueError("Negative zero coercion (z) not allowed in integer format specifier")
        if (f.type == 'c'.code) {
            if (f.sign != '\u0000') throw ValueError("Sign not allowed with integer format specifier 'c'")
            if (f.alternate) throw ValueError("Alternate form (#) not allowed with integer format specifier 'c'")
            if (n.bitLength() > 63) throw OverflowError("Python int too large to convert to C long")
            if (n.signum() < 0 || n > BigInteger.valueOf(0x10FFFF)) throw OverflowError("%c arg not in range(0x110000)")
            return layoutNumber(false, "", "", false, Str.chr(n.toInt()), f, upper = false)
        }
        val radix = when (f.type) { 'b'.code -> 2; 'o'.code -> 8; 'x'.code, 'X'.code -> 16; else -> 10 }
        val prefix = if (f.alternate) when (radix) { 2 -> "0b"; 8 -> "0o"; 16 -> "0x"; else -> "" } else ""
        return layoutNumber(n.signum() < 0, prefix, n.abs().toString(radix), false, "", f, upper = f.type == 'X'.code)
    }

    /** A float under [f], CPython's `format_float_internal`. */
    private fun formatFloat(d: Double, f: FormatSpec, typeName: String): String {
        var type = f.type.toChar()
        when (f.type) {
            0, 'e'.code, 'E'.code, 'f'.code, 'F'.code, 'g'.code, 'G'.code, 'n'.code, '%'.code -> {}
            else -> unknownCode(f.type, typeName)
        }
        var precision = f.precision
        var defaultPrecision = 6
        var addDot0 = false
        if (type == '\u0000') { addDot0 = true; type = 'r'; defaultPrecision = 0 }
        if (type == 'n') type = 'g'
        var value = d
        var pct = false
        if (type == '%') { type = 'f'; value *= 100; pct = true }
        if (precision < 0) precision = defaultPrecision else if (type == 'r') type = 'g'
        var text = FloatFormat.render(value, type, precision, f.alternate, addDot0, f.noNeg0)
        if (pct) text += "%"
        return layoutDecimalText(text, f)
    }

    /**
     * A `Dec` under [f], with Boa's decimal rules (see [formatValue]); only
     * the layout is shared with int and float.
     */
    private fun formatDec(v: BigDecimal, f: FormatSpec): String {
        val type = f.type
        val text: String = when (type) {
            'f'.code, 'F'.code -> v.setScale(if (f.precision < 0) 6 else f.precision, RoundingMode.HALF_EVEN).toPlainString()
            '%'.code -> v.multiply(BigDecimal(100))
                .setScale(if (f.precision < 0) 6 else f.precision, RoundingMode.HALF_EVEN).toPlainString() + "%"
            'e'.code, 'E'.code, 'g'.code, 'G'.code ->
                FloatFormat.render(v.toDouble(), type.toChar(), if (f.precision < 0) 6 else f.precision, f.alternate)
            0 -> if (f.precision >= 0) v.setScale(f.precision, RoundingMode.HALF_EVEN).toPlainString() else v.toPlainString()
            else -> unknownCode(type, "Dec")
        }
        // `z`: a value that rounds to zero loses its minus sign.
        val shown = if (f.noNeg0 && text.startsWith("-") && text.none { it in '1'..'9' }) text.substring(1) else text
        return layoutDecimalText(shown, f)
    }

    /** Lays out a number already written as text (`-12.5e+03`, `inf`, `50.0%`): CPython's `parse_number`. */
    private fun layoutDecimalText(text: String, f: FormatSpec): String {
        val negative = text.startsWith("-")
        val body = if (negative) text.substring(1) else text
        var k = 0
        while (k < body.length && body[k] in '0'..'9') k++
        val hasDecimal = k < body.length && body[k] == '.'
        val remainder = body.substring(if (hasDecimal) k + 1 else k)
        return layoutNumber(negative, "", body.substring(0, k), hasDecimal, remainder, f, upper = false)
    }

    /**
     * Places a number's parts in the field, CPython's `calc_number_widths`
     * and `fill_number`:
     * `[left pad][sign][prefix][sign pad][grouped digits][.][remainder][right pad]`.
     * With `0` as the fill and `=` alignment the zeros go into the digits
     * themselves, so they are grouped too (`format(1234, '08,')` is
     * `'0,001,234'`). [upper] uppercases the prefix and digits (`X`).
     */
    private fun layoutNumber(
        negative: Boolean, prefix: String, digits: String, hasDecimal: Boolean, remainder: String,
        f: FormatSpec, upper: Boolean
    ): String {
        val signText = when {
            negative -> "-"
            f.sign == '+' -> "+"
            f.sign == ' ' -> " "
            else -> ""
        }
        val nonDigits = signText.length + prefix.length + (if (hasDecimal) 1 else 0) + Str.len(remainder)
        val minWidth = if (f.fill == '0'.code && f.align == '=') f.width - nonDigits else 0
        var grouped = if (digits.isEmpty()) "" else group(
            digits, minWidth,
            when (f.grouping) { ',' -> ","; '_', FormatSpec.UNDER_FOUR -> "_"; else -> "" },
            when (f.grouping) { ',', '_' -> 3; FormatSpec.UNDER_FOUR -> 4; else -> 0 }
        )
        var pre = prefix
        if (upper) { pre = pre.uppercase(); grouped = grouped.uppercase() }
        val padding = f.width - (nonDigits + grouped.length)
        var left = 0
        var middle = 0
        var right = 0
        if (padding > 0) when (f.align) {
            '<' -> right = padding
            '^' -> { left = padding / 2; right = padding - left }
            '=' -> middle = padding
            else -> left = padding
        }
        return Str.fill(f.fill, left) + signText + pre + Str.fill(f.fill, middle) + grouped +
                (if (hasDecimal) "." else "") + remainder + Str.fill(f.fill, right)
    }

    /**
     * [digits] with [sep] every [size] digits from the right (none when
     * [size] is 0), zero-padded to at least [minWidth] characters counting
     * the separators: CPython's `_PyUnicode_InsertThousandsGrouping`.
     */
    private fun group(digits: String, minWidth: Int, sep: String, size: Int): String {
        var min = maxOf(0, minWidth)
        if (size == 0) {
            val len = maxOf(digits.length, min, 1)
            return "0".repeat(len - digits.length) + digits
        }
        val groups = ArrayList<String>()
        var remaining = digits.length
        var end = digits.length
        while (true) {
            val len = minOf(size, maxOf(remaining, min, 1))
            val zeros = maxOf(0, len - remaining)
            val chars = maxOf(0, minOf(remaining, len))
            groups.add("0".repeat(zeros) + digits.substring(end - chars, end))
            end -= chars
            remaining -= chars
            min -= len
            if (remaining <= 0 && min <= 0) break
            min -= sep.length
        }
        return groups.asReversed().joinToString(sep)
    }

    /** Names available in every mode — the Python subset. */
    val python: Map<String, Any> = linkedMapOf(
        "int" to INT, "float" to FLOAT, "bool" to BOOL, "str" to STR,
        "staticmethod" to Descriptors.STATICMETHOD, "classmethod" to Descriptors.CLASSMETHOD,
        "property" to Descriptors.PROPERTY,
        "list" to LIST, "tuple" to TUPLE, "dict" to DICT, "set" to SET,
        "range" to RANGE, "type" to TYPE, "object" to BoaClass.OBJECT,
        "map" to MAP, "filter" to FILTER, "zip" to ZIP,
        "enumerate" to ENUMERATE, "reversed" to REVERSED,
        "len" to LEN, "repr" to REPR, "ascii" to ASCII, "abs" to ABS, "round" to ROUND,
        "ord" to ORD, "chr" to CHR,
        "min" to minMax("min", -1), "max" to minMax("max", 1), "sum" to SUM,
        "sorted" to SORTED, "any" to anyAll("any", true), "all" to anyAll("all", false),
        "iter" to ITER, "next" to NEXT,
        "print" to PRINT, "isinstance" to ISINSTANCE, "hash" to HASH,
        "format" to FORMAT,
        "getattr" to GETATTR, "setattr" to SETATTR,
        "hasattr" to HASATTR, "delattr" to DELATTR,
        "callable" to CALLABLE, "id" to ID,
        "issubclass" to ISSUBCLASS, "super" to SUPER,
        "bytes" to BYTES, "open" to Open.OPEN,
        "Ellipsis" to BoaEllipsis, "frozenset" to FROZENSET,
        "pow" to POW, "divmod" to DIVMOD, "bin" to BIN, "hex" to HEX, "oct" to OCT,
        "slice" to SLICE, "exit" to exiter("exit"), "quit" to exiter("quit"),
        "NotImplemented" to BoaNotImplemented
    ).apply { putAll(Exceptions.builtins) }

    /** Ki additions — only visible when the `KI_TYPES` capability is enabled. */
    val ki: Map<String, Any> = linkedMapOf(
        "Dec" to DEC,
        "Quantity" to QUANTITY,
        "Measure" to MEASURE
    )
}