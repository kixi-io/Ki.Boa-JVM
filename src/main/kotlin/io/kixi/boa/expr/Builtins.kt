package io.kixi.boa.expr

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode

/**
 * A Boa type object — what `type(x)` returns and what names like `int` and
 * `str` resolve to. Calling a type object invokes its constructor; type
 * objects are also what annotations (`x: int = 5`) evaluate to.
 */
class BoaType(
    val name: String,
    val matches: (Any?) -> Boolean,
    val construct: ((List<Any?>) -> Any?)? = null
) {
    override fun toString(): String = Py.repr(this)
}

/** A builtin function, e.g. `len` or `print`. */
class BoaCallable(
    val name: String,
    private val minArgs: Int,
    private val maxArgs: Int,
    private val fn: (List<Any?>) -> Any?
) {
    operator fun invoke(args: List<Any?>): Any? {
        if (args.size < minArgs || (maxArgs >= 0 && args.size > maxArgs)) {
            val expected = if (minArgs == maxArgs) "exactly $minArgs"
            else if (maxArgs < 0) "at least $minArgs"
            else "$minArgs to $maxArgs"
            throw TypeError("$name() takes $expected argument${if (maxArgs == 1) "" else "s"} (${args.size} given)")
        }
        return fn(args)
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
    val INT = BoaType("int", { it is BigInteger || it is Boolean }, ::ctorInt)
    val FLOAT = BoaType("float", { it is Double }, ::ctorFloat)
    val BOOL = BoaType("bool", { it is Boolean }, { args -> args.size == 1 && Py.truthy(args[0]) })
    val STR = BoaType("str", { it is String }, { args -> if (args.isEmpty()) "" else Py.str(args[0]) })
    val LIST = BoaType("list", { it is List<*> && it !is BoaTuple }, ::ctorList)
    val TUPLE = BoaType("tuple", { it is BoaTuple }, { args -> BoaTuple(ctorList(args)) })
    val DICT = BoaType("dict", { it is BoaDict }, ::ctorDict)
    val SET = BoaType("set", { it is BoaSet }, ::ctorSet)
    val TYPE = BoaType("type", { it is BoaType }, { args ->
        if (args.size == 1) typeOf(args[0])
        else throw TypeError("type() takes 1 argument in Boa")
    })

    val RANGE = BoaType("range", { it is BoaRange }, ::ctorRange)

    /** What `type(f)` reports for user-defined functions (not constructible). */
    val FUNCTION = BoaType("function", { it is BoaFunction })

    /** Ki addition: arbitrary-precision decimal, backed by [BigDecimal]. */
    val DEC = BoaType("Dec", { it is BigDecimal }, ::ctorDec)

    fun typeOf(v: Any?): BoaType = when (v) {
        null -> NONE_TYPE
        is Boolean -> BOOL
        is BigInteger -> INT
        is Double -> FLOAT
        is BigDecimal -> DEC
        is String -> STR
        is BoaTuple -> TUPLE
        is List<*> -> LIST
        is BoaDict -> DICT
        is BoaSet -> SET
        is BoaRange -> RANGE
        is BoaFunction -> FUNCTION
        is BoaType -> TYPE
        else -> BoaType(Py.typeName(v), { x -> x != null && x.javaClass == v.javaClass })
    }

    // ── constructors ────────────────────────────────────────────────────────

    private fun ctorInt(args: List<Any?>): Any {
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

    private fun ctorDec(args: List<Any?>): Any {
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
        Py.asBigInt(v)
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

    /** Python iteration for constructors: materializes [Py.iterator]. */
    private fun iterate(v: Any?): List<Any?> {
        val out = ArrayList<Any?>()
        for (item in Py.iterator(v)) out.add(item)
        return out
    }

    private fun ctorList(args: List<Any?>): MutableList<Any?> =
        if (args.isEmpty()) ArrayList() else ArrayList(iterate(args[0]))

    private fun ctorSet(args: List<Any?>): BoaSet {
        val s = BoaSet()
        if (args.isNotEmpty()) for (item in iterate(args[0])) s.add(item)
        return s
    }

    private fun ctorDict(args: List<Any?>): BoaDict {
        val d = BoaDict()
        if (args.isNotEmpty()) {
            val v = args[0]
            if (v !is BoaDict) throw TypeError("'${Py.typeName(v)}' object is not iterable")
            for ((k, value) in v.entries()) d.setItem(k, value)
        }
        return d
    }

    // ── builtin functions ───────────────────────────────────────────────────

    private val LEN = BoaCallable("len", 1, 1) { args ->
        when (val v = args[0]) {
            is String -> BigInteger.valueOf(v.codePointCount(0, v.length).toLong())
            is BoaTuple -> BigInteger.valueOf(v.size.toLong())
            is List<*> -> BigInteger.valueOf(v.size.toLong())
            is BoaDict -> BigInteger.valueOf(v.size.toLong())
            is BoaSet -> BigInteger.valueOf(v.size.toLong())
            is BoaRange -> v.length
            else -> throw TypeError("object of type '${Py.typeName(v)}' has no len()")
        }
    }

    private val REPR = BoaCallable("repr", 1, 1) { args -> Py.repr(args[0]) }

    private val ABS = BoaCallable("abs", 1, 1) { args ->
        when (val v = args[0]) {
            is Boolean -> Py.asBigInt(v)
            is BigInteger -> v.abs()
            is Double -> Math.abs(v)
            is BigDecimal -> v.abs()
            else -> throw TypeError("bad operand type for abs(): '${Py.typeName(v)}'")
        }
    }

    private val ROUND = BoaCallable("round", 1, 2) { args ->
        val v = args[0]
        val nd = if (args.size == 2) args[1] else null
        val ndigits = if (nd == null) null
        else Py.asBigInt(nd)?.toInt()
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

    private fun minMax(name: String, want: Int): BoaCallable = BoaCallable(name, 1, -1) { args ->
        val items = if (args.size == 1) iterate(args[0]) else args
        if (items.isEmpty()) throw ValueError("$name() iterable argument is empty")
        var best = items[0]
        for (i in 1 until items.size) {
            val cand = items[i]
            if (Ops.compare(if (want > 0) CmpOp.GT else CmpOp.LT, cand, best)) best = cand
        }
        best
    }

    private val SUM = BoaCallable("sum", 1, 2) { args ->
        var acc: Any? = if (args.size == 2) args[1] else BigInteger.ZERO
        for (item in iterate(args[0])) acc = Ops.binary(TokenType.PLUS, acc, item)
        acc
    }

    private val PRINT = BoaCallable("print", 0, -1) { args ->
        println(args.joinToString(" ") { Py.str(it) })
        null
    }

    private val ISINSTANCE = BoaCallable("isinstance", 2, 2) { args ->
        val v = args[0]
        when (val t = args[1]) {
            is BoaType -> t.matches(v)
            is BoaTuple -> t.items.any { item ->
                (item as? BoaType
                    ?: throw TypeError("isinstance() arg 2 must be a type, a tuple of types, or a union"))
                    .matches(v)
            }
            else -> throw TypeError("isinstance() arg 2 must be a type, a tuple of types, or a union")
        }
    }

    private val HASH = BoaCallable("hash", 1, 1) { args ->
        BigInteger.valueOf(Py.hash(args[0]).toLong())
    }

    // ── namespaces ──────────────────────────────────────────────────────────

    /** Names available in every mode — the Python subset. */
    val python: Map<String, Any> = linkedMapOf(
        "int" to INT, "float" to FLOAT, "bool" to BOOL, "str" to STR,
        "list" to LIST, "tuple" to TUPLE, "dict" to DICT, "set" to SET,
        "range" to RANGE, "type" to TYPE,
        "len" to LEN, "repr" to REPR, "abs" to ABS, "round" to ROUND,
        "min" to minMax("min", -1), "max" to minMax("max", 1), "sum" to SUM,
        "print" to PRINT, "isinstance" to ISINSTANCE, "hash" to HASH
    )

    /** Ki additions — only visible when the `KI_TYPES` capability is enabled. */
    val ki: Map<String, Any> = linkedMapOf(
        "Dec" to DEC
    )
}
