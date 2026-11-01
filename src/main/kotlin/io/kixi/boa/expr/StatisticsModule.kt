package io.kixi.boa.expr

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

/**
 * Python's `statistics`, CPython 3.12's algorithms, so replicate statistics
 * agree with CPython to the last digit:
 *
 * - `mean`, `variance`, `pvariance`, `stdev`, `pstdev` and `harmonic_mean`
 *   sum exactly, as fractions ([Fraction]), and round once; the standard
 *   deviations take a correctly rounded square root of the exact fraction.
 *   The result keeps the data's type: ints give an int when exact, any
 *   float makes a float, and Ki's `Dec` gives a `Dec` (as Python's
 *   `Decimal` does).
 * - `fmean`, `geometric_mean`, `covariance`, `correlation` (`'linear'` and
 *   `'ranked'`) and `linear_regression` work in floats, with CPython's exact
 *   `math.fsum` and the extended precision of 3.12's `math.sumprod`.
 * - `median`, `median_low`, `median_high`, `median_grouped`, `mode`,
 *   `multimode`, `quantiles` (`'exclusive'` and `'inclusive'`).
 * - `StatisticsError`, a `ValueError`.
 *
 * Documented deviation: `NormalDist` is not provided.
 */
internal object StatisticsModule {

    /** The module's namespace, with a `StatisticsError` of its own. */
    fun attributes(): Map<String, Any?> = Stats().attributes()

    /** 3.12's `math.sumprod`, which the statistics functions use too. */
    private val shared by lazy { Stats() }
    fun sumprod(p: Any?, q: Any?): Any? = shared.sumprod(p, q)
}

/**
 * An exact rational, for the sums CPython's `statistics` keeps as
 * `Fraction`s: always in lowest terms with a positive denominator.
 */
internal class Fraction private constructor(val num: BigInteger, val den: BigInteger) : Comparable<Fraction> {

    /** The exact sum. */
    operator fun plus(o: Fraction): Fraction = of(num.multiply(o.den).add(o.num.multiply(den)), den.multiply(o.den))
    /** The exact difference. */
    operator fun minus(o: Fraction): Fraction = of(num.multiply(o.den).subtract(o.num.multiply(den)), den.multiply(o.den))
    /** The exact product. */
    operator fun times(o: Fraction): Fraction = of(num.multiply(o.num), den.multiply(o.den))
    /** The exact quotient. */
    operator fun div(o: Fraction): Fraction {
        if (o.num.signum() == 0) throw ZeroDivisionError("division by zero")
        return of(num.multiply(o.den), den.multiply(o.num))
    }

    override fun compareTo(other: Fraction): Int = num.multiply(other.den).compareTo(other.num.multiply(den))

    /** The sign: -1, 0 or 1. */
    fun signum(): Int = num.signum()

    /** The nearest float, as `float(Fraction)` rounds it. */
    fun toDouble(): Double = Num.trueDiv(num, den) as Double

    companion object {
        val ZERO = Fraction(BigInteger.ZERO, BigInteger.ONE)

        /** n/d in lowest terms. */
        fun of(n: BigInteger, d: BigInteger): Fraction {
            if (d.signum() == 0) throw ZeroDivisionError("division by zero")
            val g = n.gcd(d)
            var nn = n.divide(g)
            var dd = d.divide(g)
            if (dd.signum() < 0) { nn = nn.negate(); dd = dd.negate() }
            return Fraction(nn, dd)
        }

        /** The integer [n]. */
        fun of(n: Long): Fraction = Fraction(BigInteger.valueOf(n), BigInteger.ONE)

        /** A finite number's exact value: `x.as_integer_ratio()`. */
        fun exact(x: Any?): Fraction? = when (x) {
            is Boolean, is BigInteger -> Fraction(Py.asBigInt(x)!!, BigInteger.ONE)
            is Double -> if (x.isFinite()) TimedeltaValue.ratio(x).let { Fraction(it.first, it.second) } else null
            is BigDecimal -> if (x.scale() <= 0) Fraction(x.toBigIntegerExact(), BigInteger.ONE)
                             else of(x.unscaledValue(), BigInteger.TEN.pow(x.scale()))
            else -> null
        }
    }
}

/** The functions of one interpreter's `statistics` module, raising its own [error] class. */
private class Stats {

    /** `statistics.StatisticsError`, made per interpreter so a script's changes to it stay its own. */
    val error = BoaClass("StatisticsError", listOf(Exceptions.VALUE_ERROR), LinkedHashMap(), module = "statistics")

    /** Raises this module's `StatisticsError`. */
    fun fail(message: String): Nothing = throw BoaRaise(Exceptions.create(error, listOf(message)))

    private val len = Builtins.python["len"] as BoaCallable
    private val sorted = Builtins.python["sorted"] as BoaCallable

    /** `len(v)`, Boa's builtin. */
    private fun lenOf(v: Any?): BigInteger = len(listOf(v)) as BigInteger

    @Suppress("UNCHECKED_CAST")
    /** `sorted(v)`, Boa's builtin. */
    private fun sortedOf(v: Any?): MutableList<Any?> = sorted(listOf(v)) as MutableList<Any?>

    /** The items of an iterable. */
    private fun list(v: Any?): List<Any?> = Py.iterator(v).asSequence().toList()

    // ── numeric types, as `_coerce` and `_convert` see them ─────────────────

    /** The data types `_sum` coerces to: int, float or Dec (Python's Decimal). */
    private enum class Kind(val pyName: String) { INT("int"), FLOAT("float"), DEC("Dec") }

    /** A data point's type, CPython's TypeError for a non-number. */
    private fun kindOf(x: Any?): Kind = when (x) {
        is Boolean, is BigInteger -> Kind.INT
        is Double -> Kind.FLOAT
        is BigDecimal -> Kind.DEC
        else -> throw TypeError("can't convert type '${Py.typeName(x)}' to numerator/denominator")
    }

    /** CPython's `_coerce(T, S)`: int gives way to the other; float and Dec do not mix. */
    private fun coerce(t: Kind, s: Kind): Kind = when {
        t == s -> t
        s == Kind.INT -> t
        t == Kind.INT -> s
        else -> throw TypeError("don't know how to coerce ${t.pyName} and ${s.pyName}")
    }

    /** CPython's `_convert(value, T)`: the exact fraction as the data's type. */
    private fun convert(v: Fraction, t: Kind): Any = when (t) {
        Kind.INT -> if (v.den == BigInteger.ONE) v.num else v.toDouble()
        Kind.FLOAT -> v.toDouble()
        Kind.DEC -> BigDecimal(v.num).divide(BigDecimal(v.den), DEC_CONTEXT)
    }

    /** The result of `_sum`: the type, the exact total (or [special], a NaN or infinity), the count. */
    private class Sum(val type: Kind, val total: Fraction, val special: Double?, val count: Long)

    /** CPython's `_sum`: an exact total of [values]; NaNs and infinities make the total a float. */
    private fun sum(values: Iterator<Any?>): Sum {
        var type = Kind.INT
        var total = Fraction.ZERO
        var special: Double? = null
        var count = 0L
        for (x in values) {
            val k = kindOf(x)
            type = coerce(type, k)
            count++
            val f = Fraction.exact(x)
            if (f == null) special = (special ?: 0.0) + (x as? Double ?: (x as BigDecimal).toDouble())
            else total += f
        }
        return Sum(type, total, special, count)
    }

    /** CPython's `_ss`: the type, the exact sum of squared deviations, the mean used, and the count. */
    private class SS(val type: Kind, val ssd: Fraction, val special: Double?, val count: Long)

    /** [SS] for [data], about the mean [c] when given (the deviations then computed as Python computes them), else exactly. */
    private fun ss(data: Any?, c: Any?): SS {
        if (c != null) {
            val squares = Py.iterator(data).asSequence().map {
                val d = Ops.binary(TokenType.MINUS, it, c)
                Ops.binary(TokenType.STAR, d, d)
            }.iterator()
            val s = sum(squares)
            return SS(s.type, s.total, s.special, s.count)
        }
        var type = Kind.INT
        var sx = Fraction.ZERO
        var sxx = Fraction.ZERO
        var special: Double? = null
        var count = 0L
        for (x in Py.iterator(data)) {
            type = coerce(type, kindOf(x))
            count++
            val f = Fraction.exact(x)
            if (f == null) special = (special ?: 0.0) + (x as? Double ?: (x as BigDecimal).toDouble())
            else { sx += f; sxx += f * f }
        }
        if (count == 0L) return SS(type, Fraction.ZERO, null, 0)
        if (special != null) return SS(type, Fraction.ZERO, special, count)
        val n = Fraction.of(count)
        return SS(type, (n * sxx - sx * sx) / n, null, count)
    }

    // ── square roots of fractions ───────────────────────────────────────────

    /** `isqrt(n // m)` rounded to odd: CPython's `_integer_sqrt_of_frac_rto`. */
    private fun sqrtRto(n: BigInteger, m: BigInteger): BigInteger {
        val a = n.divide(m).sqrt()
        return if (a.multiply(a).multiply(m) != n) a.or(BigInteger.ONE) else a
    }

    /** The correctly rounded float square root of n/m: CPython's `_float_sqrt_of_frac`. */
    fun floatSqrtOfFrac(n: BigInteger, m: BigInteger): Double {
        val q = Math.floorDiv(n.bitLength() - m.bitLength() - 109, 2)
        return if (q >= 0) {
            Num.trueDiv(sqrtRto(n, m.shiftLeft(2 * q)).shiftLeft(q), BigInteger.ONE) as Double
        } else {
            Num.trueDiv(sqrtRto(n.shiftLeft(-2 * q), m), BigInteger.ONE.shiftLeft(-q)) as Double
        }
    }

    /** The square root of n/m to `Dec`'s 28 digits, rounded half to even. */
    private fun decSqrtOfFrac(n: BigInteger, m: BigInteger): BigDecimal {
        if (n.signum() == 0) return BigDecimal("0.0")
        val wide = BigDecimal(n).divide(BigDecimal(m), MathContext(60, RoundingMode.HALF_EVEN))
        return wide.sqrt(DEC_CONTEXT)
    }

    /** The square root of a variance, as a float or, for Dec data, a Dec. */
    private fun root(mss: Fraction, type: Kind): Any =
        if (type == Kind.DEC) decSqrtOfFrac(mss.num, mss.den) else floatSqrtOfFrac(mss.num, mss.den)

    // ── float helpers: math.fsum and 3.12's math.sumprod ───────────────────

    /** A number as a float, as C's `PyFloat_AsDouble` converts it. */
    private fun toFloat(x: Any?): Double = when (x) {
        is Boolean, is BigInteger -> {
            val d = Py.asBigInt(x)!!.toDouble()
            if (d.isInfinite()) throw OverflowError("int too large to convert to float")
            d
        }
        is Double -> x
        is BigDecimal -> x.toDouble()
        else -> throw TypeError("must be real number, not ${Py.typeName(x)}")
    }

    /** `math.fsum`: the exact sum, rounded once; CPython's handling of infinities and NaNs. */
    private fun fsum(values: Iterator<Any?>, counter: (() -> Unit)? = null): Double {
        var exact = BigDecimal.ZERO
        var specialSum = 0.0
        var infSum = 0.0
        var special = false
        for (v in values) {
            counter?.invoke()
            val x = toFloat(v)
            if (!x.isFinite()) {
                special = true
                if (x.isInfinite()) infSum += x
                specialSum += x
            } else exact = exact.add(BigDecimal(x))
        }
        if (special) {
            if (infSum.isNaN()) throw ValueError("-inf + inf in fsum")
            return specialSum
        }
        val d = exact.toDouble()
        if (d.isInfinite()) throw OverflowError("intermediate overflow in fsum")
        return d
    }

    /** A double-length float: an unevaluated sum. */
    private class DL(val hi: Double, val lo: Double)
    /** A triple-length float, `math.sumprod`'s accumulator. */
    private class TL(val hi: Double, val lo: Double, val tiny: Double)

    /** Error-free sum (Algorithm 3.1 in CPython's `sumprod`). */
    private fun dlSum(a: Double, b: Double): DL {
        val x = a + b
        val z = x - a
        val y = (a - (x - z)) + (b - z)
        return DL(x, y)
    }

    /** Error-free product, by fused multiply-add. */
    private fun dlMul(x: Double, y: Double): DL {
        val z = x * y
        return DL(z, Math.fma(x, y, -z))
    }

    /** [t] plus x * y, in triple length (CPython's `tl_fma`). */
    private fun tlFma(x: Double, y: Double, t: TL): TL {
        val pr = dlMul(x, y)
        val sm = dlSum(t.hi, pr.hi)
        val r1 = dlSum(t.lo, pr.lo)
        val r2 = dlSum(r1.hi, sm.lo)
        return TL(sm.hi, r2.hi, t.tiny + r1.lo + r2.lo)
    }

    /** A triple-length total as one float (CPython's `tl_to_d`). */
    private fun tlToD(t: TL): Double {
        val last = dlSum(t.lo, t.hi)
        return t.tiny + last.lo + last.hi
    }

    /**
     * `math.sumprod(p, q)` as CPython 3.12 computes it: a leading run of
     * int pairs summed exactly, then float (and float-with-int) pairs in
     * triple-length precision, then anything else with `+` and `*`.
     */
    internal fun sumprod(p: Any?, q: Any?): Any? {
        val pi = Py.iterator(p)
        val qi = Py.iterator(q)
        var total: Any? = BigInteger.ZERO
        var intPath = true
        var intTotal: BigInteger? = null
        var fltPath = true
        var fltTotal: TL? = null
        while (true) {
            val pDone = !pi.hasNext()
            val qDone = !qi.hasNext()
            if (pDone != qDone) throw ValueError("Inputs are not the same length")
            val finished = pDone
            val a = if (finished) null else pi.next()
            val b = if (finished) null else qi.next()
            if (intPath) {
                if (!finished && a is BigInteger && b is BigInteger && a.bitLength() < 64 && b.bitLength() < 64) {
                    val prod = a.multiply(b)
                    val next = (intTotal ?: BigInteger.ZERO).add(prod)
                    if (prod.bitLength() < 64 && next.bitLength() < 64) { intTotal = next; continue }
                }
                intPath = false
                intTotal?.let { total = Ops.binary(TokenType.PLUS, total, it); intTotal = null }
            }
            if (fltPath) {
                if (!finished) {
                    val pair: Pair<Double, Double>? = when {
                        a is Double && b is Double -> a to b
                        a is Double && (b is BigInteger || b is Boolean) ->
                            Py.asBigInt(b)!!.toDouble().let { if (it.isInfinite()) null else a to it }
                        b is Double && (a is BigInteger || a is Boolean) ->
                            Py.asBigInt(a)!!.toDouble().let { if (it.isInfinite()) null else it to b }
                        else -> null
                    }
                    if (pair != null) {
                        val next = tlFma(pair.first, pair.second, fltTotal ?: TL(0.0, 0.0, 0.0))
                        if (next.hi.isFinite()) { fltTotal = next; continue }
                    }
                }
                fltPath = false
                fltTotal?.let { total = Ops.binary(TokenType.PLUS, total, tlToD(it)); fltTotal = null }
            }
            if (finished) return total
            total = Ops.binary(TokenType.PLUS, total, Ops.binary(TokenType.STAR, a, b))
        }
    }

    /** A float division with Python's ZeroDivisionError. */
    private fun div(a: Double, b: Double): Double {
        if (b == 0.0) throw ZeroDivisionError("float division by zero")
        return a / b
    }

    // ── the functions ───────────────────────────────────────────────────────

    /** `mean(data)`: the exact mean in the data's type. */
    private fun mean(data: Any?): Any {
        val s = sum(Py.iterator(data))
        if (s.count < 1) fail("mean requires at least one data point")
        s.special?.let { return it / s.count }
        return convert(s.total / Fraction.of(s.count), s.type)
    }

    /** `fmean(data, weights)`: a float mean, weighted with `sumprod`. */
    private fun fmean(data: Any?, weights: Any?): Double {
        if (weights == null) {
            var n = 0L
            val total = fsum(Py.iterator(data)) { n++ }
            if (n == 0L) fail("fmean requires at least one data point")
            return total / n
        }
        val w = if (weights is List<*> || weights is BoaTuple) weights else list(weights)
        val num = try {
            sumprod(data, w)
        } catch (e: ValueError) {
            fail("data and weights must be the same length")
        }
        val den = fsum(Py.iterator(w))
        if (den == 0.0) fail("sum of weights must be non-zero")
        return div(toFloat(num), den)
    }

    /** `geometric_mean(data)`: exp of the mean log. */
    private fun geometricMean(data: Any?): Double {
        val logs = Py.iterator(data).asSequence().map {
            val x = toFloat(it)
            if (!(x > 0 || x.isNaN())) throw ValueError("math domain error")
            CorrectlyRounded.log(x)
        }.iterator()
        return try {
            CorrectlyRounded.exp(fmean(BoaIterator("map", logs), null))
        } catch (e: BoaError) {
            if (e is ValueError || (e is BoaRaise && e.instance.cls.isSubclassOf(Exceptions.VALUE_ERROR)))
                fail("geometric mean requires a non-empty dataset containing positive numbers")
            throw e
        }
    }

    /** [x], or a StatisticsError when it is negative. */
    private fun failNeg(x: Any?, msg: String): Any? {
        if (Ops.compare(CmpOp.LT, x, BigInteger.ZERO)) fail(msg)
        return x
    }

    /** `harmonic_mean(data, weights)`, checking values in the order CPython does (a zero before a negative gives 0). */
    private fun harmonicMean(data0: Any?, weights0: Any?): Any? {
        val data = if (data0 is BoaIterator || data0 is BoaGenerator) list(data0) else data0
        val errmsg = "harmonic mean does not support negative values"
        val n = lenOf(data).toLong()
        if (n < 1) fail("harmonic_mean requires at least one data point")
        if (n == 1L && weights0 == null) {
            val x = Ops.getItem(data, BigInteger.ZERO)
            if (!Py.isNumber(x)) throw TypeError("unsupported type")
            if (Ops.compare(CmpOp.LT, x, BigInteger.ZERO)) fail(errmsg)
            return x
        }
        val weights: List<Any?>
        val sumWeights: Fraction
        if (weights0 == null) {
            weights = List(n.toInt()) { BigInteger.ONE }
            sumWeights = Fraction.of(n)
        } else {
            weights = list(weights0)
            if (weights.size.toLong() != n) fail("Number of weights does not match data size")
            sumWeights = sum(weights.map { failNeg(it, errmsg) }.iterator()).total
        }
        val di = Py.iterator(data)
        val terms = ArrayList<Any?>()
        for (w in weights) {
            if (!di.hasNext()) break
            val x = failNeg(di.next(), errmsg)
            terms.add(
                if (Py.truthy(w)) try {
                    Ops.binary(TokenType.SLASH, w, x)
                } catch (e: ZeroDivisionError) {
                    return BigInteger.ZERO
                } else BigInteger.ZERO
            )
        }
        val s = sum(terms.iterator())
        if (s.special == null && s.total.signum() <= 0) fail("Weighted sum must be positive")
        s.special?.let { return sumWeights.toDouble() / it }
        return convert(sumWeights / s.total, s.type)
    }

    /** `median`, `median_low` (`"low"`) and `median_high` (`"high"`). */
    private fun median(data: Any?, which: String): Any? {
        val xs = sortedOf(data)
        val n = xs.size
        if (n == 0) fail("no median for empty data")
        return when (which) {
            "low" -> if (n % 2 == 1) xs[n / 2] else xs[n / 2 - 1]
            "high" -> xs[n / 2]
            else -> if (n % 2 == 1) xs[n / 2]
                    else Ops.binary(TokenType.SLASH, Ops.binary(TokenType.PLUS, xs[n / 2 - 1], xs[n / 2]), BigInteger.TWO)
        }
    }

    /** `median_grouped(data, interval)`: the median interpolated within its bin. */
    private fun medianGrouped(data: Any?, interval0: Any?): Double {
        val xs = sortedOf(data)
        val n = xs.size
        if (n == 0) fail("no median for empty data")
        val x0 = xs[n / 2]
        var i = 0
        while (i < n && Ops.compare(CmpOp.LT, xs[i], x0)) i++
        var j = i
        while (j < n && !Ops.compare(CmpOp.LT, x0, xs[j])) j++
        val toFloat = Builtins.FLOAT.construct!!
        val (interval, x) = try {
            (toFloat(listOf(interval0)) as Double) to (toFloat(listOf(x0)) as Double)
        } catch (e: ValueError) {
            throw TypeError("Value cannot be converted to a float")
        }
        val lower = x - interval / 2.0
        return lower + interval * (n / 2.0 - i) / (j - i)
    }

    /** Each value's count, in first-seen order, with Python's key equality (a `Counter`). */
    private fun counts(data: Any?): BoaDict {
        val d = BoaDict()
        for (x in Py.iterator(data)) d.setItem(x, ((d.getOrNull(x) as? BigInteger) ?: BigInteger.ZERO).add(BigInteger.ONE))
        return d
    }

    /** `mode(data)`: the first of the most common values. */
    private fun mode(data: Any?): Any? {
        val entries = counts(data).entries()
        if (entries.isEmpty()) fail("no mode for empty data")
        var best = entries[0]
        for (e in entries) if ((e.second as BigInteger) > (best.second as BigInteger)) best = e
        return best.first
    }

    /** `multimode(data)`: every most common value, in first-seen order. */
    private fun multimode(data: Any?): MutableList<Any?> {
        val entries = counts(data).entries()
        if (entries.isEmpty()) return ArrayList()
        val max = entries.maxOf { it.second as BigInteger }
        return entries.filter { it.second == max }.mapTo(ArrayList()) { it.first }
    }

    /** `quantiles(data, n=, method=)`, interpolated with exact integer positions. */
    private fun quantiles(data: Any?, nArg: Any?, method: Any?): MutableList<Any?> {
        if (Ops.compare(CmpOp.LT, nArg, BigInteger.ONE)) fail("n must be at least 1")
        val xs = sortedOf(data)
        val ld = xs.size.toLong()
        if (ld < 2) fail("must have at least two data points")
        val n = Py.asBigInt(nArg)?.toLong() ?: throw TypeError("'${Py.typeName(nArg)}' object cannot be interpreted as an integer")
        val out = ArrayList<Any?>()
        /** A Python int. */
        fun b(v: Long): BigInteger = BigInteger.valueOf(v)
        /** The cut point between [lo] and [hi], [delta] n-ths of the way. */
        fun interp(lo: Any?, hi: Any?, delta: Long): Any? = Ops.binary(
            TokenType.SLASH,
            Ops.binary(TokenType.PLUS, Ops.binary(TokenType.STAR, lo, b(n - delta)), Ops.binary(TokenType.STAR, hi, b(delta))),
            b(n)
        )
        when (method) {
            "inclusive" -> {
                val m = ld - 1
                for (i in 1 until n) {
                    val j = Math.floorDiv(i * m, n)
                    val delta = Math.floorMod(i * m, n)
                    out.add(interp(xs[j.toInt()], xs[(j + 1).toInt()], delta))
                }
            }
            "exclusive" -> {
                val m = ld + 1
                for (i in 1 until n) {
                    var j = Math.floorDiv(i * m, n)
                    j = if (j < 1) 1 else if (j > ld - 1) ld - 1 else j
                    val delta = i * m - j * n
                    out.add(interp(xs[(j - 1).toInt()], xs[j.toInt()], delta))
                }
            }
            else -> throw ValueError("Unknown method: ${Py.repr(method)}")
        }
        return out
    }

    /** `variance`, `pvariance`, `stdev` and `pstdev`, from the exact sum of squared deviations. */
    private fun variance(data: Any?, c: Any?, sample: Boolean, root: Boolean): Any {
        val s = ss(data, c)
        val name = when {
            sample && root -> "stdev"
            sample -> "variance"
            root -> "pstdev"
            else -> "pvariance"
        }
        if (sample && s.count < 2) fail("$name requires at least two data points")
        if (!sample && s.count < 1) fail("$name requires at least one data point")
        val d = if (sample) s.count - 1 else s.count
        s.special?.let {
            if (root) throw AttributeError("'float' object has no attribute 'numerator'")
            return it / d
        }
        val mss = s.ssd / Fraction.of(d)
        return if (root) root(mss, s.type) else convert(mss, s.type)
    }

    /** The common length of two inputs, with the checks the paired functions make. */
    private fun pairCheck(x: Any?, y: Any?, what: String): Long {
        val n = lenOf(x).toLong()
        if (lenOf(y).toLong() != n) fail("$what requires that both inputs have same number of data points")
        if (n < 2) fail("$what requires at least two data points")
        return n
    }

    /** Each value minus the `fsum` mean. */
    private fun centered(x: Any?, n: Long): MutableList<Any?> {
        val bar = fsum(Py.iterator(x)) / n
        return Py.iterator(x).asSequence().mapTo(ArrayList()) { Ops.binary(TokenType.MINUS, it, bar) }
    }

    /** `covariance(x, y)`: the sample covariance. */
    private fun covariance(x: Any?, y: Any?): Any? {
        val n = pairCheck(x, y, "covariance")
        val sxy = sumprod(centered(x, n), centered(y, n))
        return Ops.binary(TokenType.SLASH, sxy, BigInteger.valueOf(n - 1))
    }

    /** CPython's `_rank` with ties averaged, ranks starting at [start]. */
    private fun rank(data: Any?, start: Double): MutableList<Any?> {
        val values = list(data)
        val order = values.indices.sortedWith { a, b ->
            when {
                Ops.compare(CmpOp.LT, values[a], values[b]) -> -1
                Ops.compare(CmpOp.LT, values[b], values[a]) -> 1
                else -> a.compareTo(b)
            }
        }
        val result = MutableList<Any?>(values.size) { BigInteger.ZERO }
        var i = start - 1
        var k = 0
        while (k < order.size) {
            var e = k + 1
            while (e < order.size && Py.eq(values[order[e]], values[order[k]])) e++
            val size = e - k
            val r = i + (size + 1) / 2.0
            for (g in k until e) result[order[g]] = r
            i += size
            k = e
        }
        return result
    }

    /** `correlation(x, y, method=)`: Pearson's r, or Spearman's on ranks. */
    private fun correlation(x0: Any?, y0: Any?, method: Any?): Double {
        val n = pairCheck(x0, y0, "correlation")
        if (method != "linear" && method != "ranked") throw ValueError("Unknown method: ${Py.repr(method)}")
        val x: List<Any?>
        val y: List<Any?>
        if (method == "ranked") {
            val start = (n - 1) / -2.0
            x = rank(x0, start)
            y = rank(y0, start)
        } else {
            x = centered(x0, n)
            y = centered(y0, n)
        }
        val sxy = toFloat(sumprod(x, y))
        val sxx = toFloat(sumprod(x, x))
        val syy = toFloat(sumprod(y, y))
        val den = Math.sqrt(sxx * syy)
        if (den == 0.0) fail("at least one of the inputs is constant")
        return sxy / den
    }

    private val REGRESSION = StructSeqType("LinearRegression", listOf("slope", "intercept"))

    /** `linear_regression(x, y, proportional=)`: least-squares slope and intercept. */
    private fun linearRegression(x0: Any?, y0: Any?, proportional: Boolean): StructSeq {
        val n = pairCheck(x0, y0, "linear regression")
        var x: Any? = x0
        var y: Any? = y0
        var xbar = 0.0
        var ybar = 0.0
        if (!proportional) {
            xbar = fsum(Py.iterator(x0)) / n
            ybar = fsum(Py.iterator(y0)) / n
            x = Py.iterator(x0).asSequence().mapTo(ArrayList()) { Ops.binary(TokenType.MINUS, it, xbar) }
            y = Py.iterator(y0).asSequence().mapTo(ArrayList()) { Ops.binary(TokenType.MINUS, it, ybar) }
        }
        val sxy = toFloat(Ops.binary(TokenType.PLUS, sumprod(x, y), 0.0))
        val sxx = sumprod(x, x)
        val sxxF = toFloat(sxx)
        if (sxxF == 0.0) fail("x is constant")
        val slope = sxy / sxxF
        val intercept = if (proportional) 0.0 else ybar - slope * xbar
        return REGRESSION.of(slope, intercept)
    }

    // ── the module's namespace ──────────────────────────────────────────────

    /** A module function, binding its arguments as a Python function's. */
    private fun f(name: String, body: (PyArgs) -> Any?, params: List<String>, defaults: Map<String, Any?> = emptyMap(),
                  keywordOnly: Map<String, Any?> = emptyMap(), positionalOnly: Boolean = false): BoaCallable =
        BoaCallable(name, 0, -1, params.toSet() + keywordOnly.keys) { a, kw, _ ->
            if (positionalOnly) kw.keys.filter { it in params }.takeIf { it.isNotEmpty() }?.let { names ->
                throw TypeError("$name() got some positional-only arguments passed as keyword arguments: '${names.joinToString(", ")}'")
            }
            body(PyArgs(name, params, defaults, a, kw, keywordOnly, method = false))
        }

    /** The module's namespace. */
    fun attributes(): Map<String, Any?> = linkedMapOf(
        "StatisticsError" to error,
        "mean" to f("mean", { mean(it["data"]) }, listOf("data")),
        "fmean" to f("fmean", { fmean(it["data"], it["weights"]) }, listOf("data", "weights"), mapOf("weights" to null)),
        "geometric_mean" to f("geometric_mean", { geometricMean(it["data"]) }, listOf("data")),
        "harmonic_mean" to f("harmonic_mean", { harmonicMean(it["data"], it["weights"]) }, listOf("data", "weights"), mapOf("weights" to null)),
        "median" to f("median", { median(it["data"], "") }, listOf("data")),
        "median_low" to f("median_low", { median(it["data"], "low") }, listOf("data")),
        "median_high" to f("median_high", { median(it["data"], "high") }, listOf("data")),
        "median_grouped" to f("median_grouped", { medianGrouped(it["data"], it["interval"]) }, listOf("data", "interval"),
            mapOf("interval" to 1.0)),
        "mode" to f("mode", { mode(it["data"]) }, listOf("data")),
        "multimode" to f("multimode", { multimode(it["data"]) }, listOf("data")),
        "quantiles" to f("quantiles", { quantiles(it["data"], it["n"], it["method"]) }, listOf("data"),
            keywordOnly = mapOf("n" to BigInteger.valueOf(4), "method" to "exclusive")),
        "variance" to f("variance", { variance(it["data"], it["xbar"], sample = true, root = false) }, listOf("data", "xbar"), mapOf("xbar" to null)),
        "pvariance" to f("pvariance", { variance(it["data"], it["mu"], sample = false, root = false) }, listOf("data", "mu"), mapOf("mu" to null)),
        "stdev" to f("stdev", { variance(it["data"], it["xbar"], sample = true, root = true) }, listOf("data", "xbar"), mapOf("xbar" to null)),
        "pstdev" to f("pstdev", { variance(it["data"], it["mu"], sample = false, root = true) }, listOf("data", "mu"), mapOf("mu" to null)),
        "covariance" to f("covariance", { covariance(it["x"], it["y"]) }, listOf("x", "y"), positionalOnly = true),
        "correlation" to f("correlation", { correlation(it["x"], it["y"], it["method"]) }, listOf("x", "y"),
            keywordOnly = mapOf("method" to "linear"), positionalOnly = true),
        "linear_regression" to f("linear_regression", { linearRegression(it["x"], it["y"], Py.truthy(it["proportional"])) },
            listOf("x", "y"), keywordOnly = mapOf("proportional" to false), positionalOnly = true),
    )

    companion object {
        /** Python's default `decimal` context, which Ki's `Dec` arithmetic also uses. */
        val DEC_CONTEXT = MathContext(28, RoundingMode.HALF_EVEN)
    }
}
