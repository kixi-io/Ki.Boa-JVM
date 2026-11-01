package io.kixi.boa.expr

import java.math.BigDecimal
import java.math.BigInteger

/**
 * The methods and data attributes of `int` and `float` (`(5).bit_length()`,
 * `x.is_integer()`, `n.to_bytes(2, 'big')`, `q.numerator`), and their class
 * methods (`int.from_bytes`, `float.fromhex`), as CPython 3.12 has them. A
 * bool is an int here, as in Python.
 */
internal object NumberMethods {

    private fun int(v: Any?): BigInteger = Py.asBigInt(v)!!
    private fun float(v: Any?): Double = v as Double

    private fun noArgs(qual: String, args: List<Any?>, kwargs: Map<String, Any?>) {
        if (kwargs.isNotEmpty()) throw TypeError("$qual() takes no keyword arguments")
        if (args.isNotEmpty()) throw TypeError("$qual() takes no arguments (${args.size} given)")
    }

    private fun byteOrder(fname: String, v: Any?): Boolean = when (v) {
        "big" -> true
        "little" -> false
        is String -> throw ValueError("byteorder must be either 'little' or 'big'")
        else -> throw TypeError("$fname() argument 'byteorder' must be str, not ${Py.typeName(v)}")
    }

    /** `float.as_integer_ratio()`: the exact fraction, in lowest terms. */
    private fun ratio(d: Double): BoaTuple {
        if (d.isNaN()) throw ValueError("cannot convert NaN to integer ratio")
        if (d.isInfinite()) throw OverflowError("cannot convert Infinity to integer ratio")
        val exact = BigDecimal(d)
        var num = exact.unscaledValue()
        var den = BigInteger.ONE
        val scale = exact.scale()
        if (scale > 0) den = BigInteger.TEN.pow(scale) else num = num.multiply(BigInteger.TEN.pow(-scale))
        val g = num.gcd(den)
        if (g.signum() != 0) { num = num.divide(g); den = den.divide(g) }
        return BoaTuple(listOf(num, den))
    }

    /** `float.hex()`: CPython's `0x1.8000000000000p+1` form. */
    private fun hex(d: Double): String {
        if (d.isNaN()) return "nan"
        if (d.isInfinite()) return if (d > 0) "inf" else "-inf"
        val sign = if (d < 0 || (d == 0.0 && 1.0 / d < 0)) "-" else ""
        val a = Math.abs(d)
        if (a == 0.0) return "${sign}0x0.0p+0"
        val bits = java.lang.Double.doubleToRawLongBits(a)
        val rawExp = ((bits ushr 52) and 0x7ff).toInt()
        val mantissa = bits and 0xfffffffffffffL
        val (lead, exp) = if (rawExp == 0) Pair(0, -1022) else Pair(1, rawExp - 1023)
        val digits = String.format("%013x", mantissa)
        return "${sign}0x$lead.${digits}p${if (exp >= 0) "+" else ""}$exp"
    }

    /** `float.fromhex(s)`, CPython's grammar: optional sign, `0x`, hex digits with a point, `p` exponent; `inf`/`nan`. */
    private fun fromHex(s: String): Double {
        val t = s.trim()
        val m = HEX_FLOAT.matchEntire(t) ?: run {
            val lower = t.lowercase()
            val body = lower.removePrefix("+").removePrefix("-")
            val neg = lower.startsWith("-")
            when (body) {
                "inf", "infinity" -> return if (neg) Double.NEGATIVE_INFINITY else Double.POSITIVE_INFINITY
                "nan" -> return Double.NaN
            }
            throw ValueError("invalid hexadecimal floating-point string")
        }
        val neg = m.groupValues[1] == "-"
        val intPart = m.groupValues[2]
        val frac = m.groupValues[3]
        if (intPart.isEmpty() && frac.isEmpty()) throw ValueError("invalid hexadecimal floating-point string")
        val exp = m.groupValues[4].takeIf { it.isNotEmpty() }?.toInt() ?: 0
        val mant = BigInteger((intPart + frac).ifEmpty { "0" }, 16)
        var value = BigDecimal(mant)
        val shift = exp - 4 * frac.length
        value = if (shift >= 0) value.multiply(BigDecimal(BigInteger.TWO.pow(shift)))
        else value.divide(BigDecimal(BigInteger.TWO.pow(-shift)))
        val d = value.toDouble()
        if (d.isInfinite()) throw OverflowError("hexadecimal value too large to represent as a float")
        return if (neg) -d else d
    }

    private val HEX_FLOAT = Regex("""([+-]?)(?:0[xX])?([0-9a-fA-F]*)(?:\.([0-9a-fA-F]*))?(?:[pP]([+-]?\d+))?""")

    val INT: Map<String, (Any?, List<Any?>, Map<String, Any?>, BoaCall) -> Any?> = linkedMapOf(
        "as_integer_ratio" to { r, a, k, _ -> noArgs("int.as_integer_ratio", a, k); BoaTuple(listOf(int(r), BigInteger.ONE)) },
        "bit_count" to { r, a, k, _ -> noArgs("int.bit_count", a, k); BigInteger.valueOf(int(r).abs().bitCount().toLong()) },
        "bit_length" to { r, a, k, _ -> noArgs("int.bit_length", a, k); BigInteger.valueOf(int(r).abs().bitLength().toLong()) },
        "conjugate" to { r, a, k, _ -> noArgs("int.conjugate", a, k); int(r) },
        "is_integer" to { r, a, k, _ -> noArgs("int.is_integer", a, k); true },
        "to_bytes" to { r, a, k, _ ->
            val p = Args("to_bytes", listOf("length", "byteorder", "signed"), 0, a, k,
                mapOf("length" to BigInteger.ONE, "byteorder" to "big", "signed" to false))
            val length = p.int("length")!!
            if (length.signum() < 0) throw ValueError("length argument must be non-negative")
            val big = byteOrder("to_bytes", p["byteorder"])
            val signed = p.bool("signed")
            val v = int(r)
            if (!signed && v.signum() < 0) throw OverflowError("can't convert negative int to unsigned")
            val n = length.toInt()
            val raw = v.toByteArray()                       // two's complement, big-endian, minimal
            val bitsNeeded = if (signed) v.bitLength() + 1 else v.bitLength()
            if (bitsNeeded > n * 8) throw OverflowError("int too big to convert")
            val out = ByteArray(n) { if (v.signum() < 0) 0xff.toByte() else 0 }
            val src = if (raw.size > n) raw.copyOfRange(raw.size - n, raw.size) else raw
            System.arraycopy(src, 0, out, n - src.size, src.size)
            if (!big) out.reverse()
            BoaBytes(out)
        }
    )

    val FLOAT: Map<String, (Any?, List<Any?>, Map<String, Any?>, BoaCall) -> Any?> = linkedMapOf(
        "as_integer_ratio" to { r, a, k, _ -> noArgs("float.as_integer_ratio", a, k); ratio(float(r)) },
        "conjugate" to { r, a, k, _ -> noArgs("float.conjugate", a, k); float(r) },
        "hex" to { r, a, k, _ -> noArgs("float.hex", a, k); hex(float(r)) },
        "is_integer" to { r, a, k, _ ->
            noArgs("float.is_integer", a, k)
            val d = float(r)
            !d.isInfinite() && !d.isNaN() && d == Math.floor(d)
        }
    )

    /** `x.real`, `x.imag`, `n.numerator`, `n.denominator`; NO_ATTR when [v] is no number or [name] none of these. */
    fun dataAttribute(v: Any?, name: String): Any? = when {
        v is Boolean || v is BigInteger -> when (name) {
            "real", "numerator" -> int(v)
            "imag" -> BigInteger.ZERO
            "denominator" -> BigInteger.ONE
            else -> PyObject.NO_ATTR
        }
        v is Double -> when (name) {
            "real" -> v
            "imag" -> 0.0
            else -> PyObject.NO_ATTR
        }
        else -> PyObject.NO_ATTR
    }

    private val FROM_BYTES = BoaCallable("from_bytes", 0, 3, setOf("bytes", "byteorder", "signed")) { a, k, _ ->
        val p = Args("from_bytes", listOf("bytes", "byteorder", "signed"), 1, a, k, mapOf("byteorder" to "big", "signed" to false))
        val data = when (val b = p["bytes"]) {
            is BoaBytes -> b.data
            is List<*> -> ByteArray(b.size) { i -> (Py.asBigInt(b[i]) ?: throw TypeError("'${Py.typeName(b[i])}' object cannot be interpreted as an integer")).toInt().toByte() }
            else -> throw TypeError("cannot convert '${Py.typeName(b)}' object to bytes")
        }
        val bytes = if (byteOrder("from_bytes", p["byteorder"])) data else data.reversedArray()
        if (bytes.isEmpty()) BigInteger.ZERO
        else if (p.bool("signed")) BigInteger(bytes) else BigInteger(1, bytes)
    }

    private val FROM_HEX = BoaCallable("fromhex", 1, 1) { a ->
        fromHex(a[0] as? String ?: throw TypeError("bad argument type for built-in operation"))
    }

    /** `int.from_bytes`, `float.fromhex`: class methods of the number types, or null. */
    fun classMethod(t: BoaType, name: String): Any? = when {
        (t === Builtins.INT || t === Builtins.BOOL) && name == "from_bytes" -> FROM_BYTES
        t === Builtins.FLOAT && name == "fromhex" -> FROM_HEX
        else -> null
    }
}

/**
 * A builtin type's method read from the type (`str.upper`, `list.append`,
 * `dict.get`): called with the instance first, as CPython's method
 * descriptors are, so `map(str.upper, names)` and `sorted(xs, key=str.lower)`
 * work.
 */
internal class MethodDescriptor(
    private val type: BoaType,
    private val name: String,
    private val impl: (Any?, List<Any?>, Map<String, Any?>, BoaCall) -> Any?
) : PyCallable {
    override val pyType: BoaType get() = TYPE

    override fun pyRepr(): String = "<method '$name' of '${type.name}' objects>"

    override fun attr(name: String): Any? = when (name) {
        "__name__" -> this.name
        "__qualname__" -> "${type.name}.${this.name}"
        "__objclass__" -> type
        else -> PyObject.NO_ATTR
    }

    override fun pyEq(other: Any?): Boolean = other is MethodDescriptor && other.type === type && other.name == name
    override fun pyHash(): Int = type.hashCode() * 31 + name.hashCode()

    override fun pyCall(args: List<Any?>, kwargs: Map<String, Any?>, invoke: (Any?, List<Any?>, Map<String, Any?>) -> Any?): Any? {
        if (args.isEmpty()) throw TypeError("unbound method ${type.name}.$name() needs an argument")
        val self = args[0]
        if (!type.matches(self)) throw TypeError(
            "descriptor '$name' for '${type.name}' objects doesn't apply to a '${Py.typeName(self)}' object"
        )
        return impl(self, args.drop(1), kwargs) { f, a -> invoke(f, a, emptyMap()) }
    }

    companion object {
        val TYPE = BoaType("method_descriptor", { it is MethodDescriptor })
    }
}
