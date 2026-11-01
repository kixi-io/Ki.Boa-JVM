package io.kixi.boa.expr

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

/**
 * The rest of Python 3.12's `math` (`MathModule` has the common functions):
 * `gamma` and `lgamma` as CPython computes them (its own Lanczos code, with
 * the correctly rounded `exp`, `log`, `pow` and `sin` that match glibc),
 * `erf` and `erfc` correctly rounded (glibc's are within an ulp), `dist` and
 * `hypot` correctly rounded (CPython's are, almost always), and `isqrt`,
 * `cbrt`, `exp2`, `expm1`, `log1p`, `frexp`, `ldexp`, `modf`, `acosh`,
 * `asinh`, `atanh`, `nextafter`, `ulp`, `remainder`, `sumprod`.
 */
internal object MathExtra {

    private val MC = MathContext(50, RoundingMode.HALF_EVEN)

    private fun real(v: Any?): Double = when (v) {
        is Boolean -> if (v) 1.0 else 0.0
        is BigInteger -> v.toDouble().also { if (it.isInfinite()) throw OverflowError("int too large to convert to float") }
        is Double -> v
        is BigDecimal -> v.toDouble()
        else -> throw TypeError("must be real number, not ${Py.typeName(v)}")
    }

    private fun domain(): Nothing = throw ValueError("math domain error")
    private fun range(): Nothing = throw OverflowError("math range error")

    // ── gamma, lgamma (CPython's m_tgamma, m_lgamma) ───────────────────────

    private const val LANCZOS_G = 6.024680040776729583740234375
    private const val LANCZOS_G_MINUS_HALF = 5.524680040776729583740234375
    private const val PI = 3.141592653589793238462643383279502884197
    private const val LOGPI = 1.144729885849400174143427351353058711647

    private val NUM = doubleArrayOf(
        23531376880.410759688572007674451636754734846804940,
        42919803642.649098768957899047001988850926355848959,
        35711959237.355668049440185451547166705960488635843,
        17921034426.037209699919755754458931112671403265390,
        6039542586.3520280050642916443072979210699388420708,
        1439720407.3117216736632230727949123939715485786772,
        248874557.86205415651146038641322942321632125127801,
        31426415.585400194380614231628318205362874684987640,
        2876370.6289353724412254090516208496135991145378768,
        186056.26539522349504029498971604569928220784236328,
        8071.6720023658162106380029022722506138218516325024,
        210.82427775157934587250973392071336271166969580291,
        2.5066282746310002701649081771338373386264310793408
    )
    private val DEN = doubleArrayOf(
        0.0, 39916800.0, 120543840.0, 150917976.0, 105258076.0, 45995730.0,
        13339535.0, 2637558.0, 357423.0, 32670.0, 1925.0, 66.0, 1.0
    )
    private val GAMMA_INTEGRAL = doubleArrayOf(
        1.0, 1.0, 2.0, 6.0, 24.0, 120.0, 720.0, 5040.0, 40320.0, 362880.0,
        3628800.0, 39916800.0, 479001600.0, 6227020800.0, 87178291200.0,
        1307674368000.0, 20922789888000.0, 355687428096000.0,
        6402373705728000.0, 121645100408832000.0, 2432902008176640000.0,
        51090942171709440000.0, 1124000727777607680000.0
    )

    private fun lanczosSum(x: Double): Double {
        var num = 0.0
        var den = 0.0
        if (x < 5.0) {
            for (i in NUM.indices.reversed()) { num = num * x + NUM[i]; den = den * x + DEN[i] }
        } else {
            for (i in NUM.indices) { num = num / x + NUM[i]; den = den / x + DEN[i] }
        }
        return num / den
    }

    private fun sinpi(x: Double): Double {
        val y = Math.abs(x) % 2.0
        val r = when (Math.round(2.0 * y).toInt()) {
            0 -> CorrectlyRounded.sin(PI * y)
            1 -> CorrectlyRounded.cos(PI * (y - 0.5))
            2 -> CorrectlyRounded.sin(PI * (1.0 - y))
            3 -> -CorrectlyRounded.cos(PI * (y - 1.5))
            else -> CorrectlyRounded.sin(PI * (y - 2.0))
        }
        return Math.copySign(1.0, x) * r
    }

    fun gamma(x: Double): Double {
        if (!x.isFinite()) {
            if (x.isNaN() || x > 0.0) return x
            domain()
        }
        if (x == 0.0) domain()
        if (x == Math.floor(x)) {
            if (x < 0.0) domain()
            if (x <= GAMMA_INTEGRAL.size) return GAMMA_INTEGRAL[x.toInt() - 1]
        }
        val absx = Math.abs(x)
        if (absx < 1e-20) {
            val r = 1.0 / x
            if (r.isInfinite()) range()
            return r
        }
        if (absx > 200.0) {
            if (x < 0.0) return 0.0 / sinpi(x)
            range()
        }
        val y = absx + LANCZOS_G_MINUS_HALF
        var z = if (absx > LANCZOS_G_MINUS_HALF) (y - absx) - LANCZOS_G_MINUS_HALF else (y - LANCZOS_G_MINUS_HALF) - absx
        z = z * LANCZOS_G / y
        var r: Double
        if (x < 0.0) {
            r = -PI / sinpi(absx) / absx * CorrectlyRounded.exp(y) / lanczosSum(absx)
            r -= z * r
            if (absx < 140.0) r /= CorrectlyRounded.pow(y, absx - 0.5)
            else {
                val sqrtpow = CorrectlyRounded.pow(y, absx / 2.0 - 0.25)
                r /= sqrtpow
                r /= sqrtpow
            }
        } else {
            r = lanczosSum(absx) / CorrectlyRounded.exp(y)
            r += z * r
            if (absx < 140.0) r *= CorrectlyRounded.pow(y, absx - 0.5)
            else {
                val sqrtpow = CorrectlyRounded.pow(y, absx / 2.0 - 0.25)
                r *= sqrtpow
                r *= sqrtpow
            }
        }
        if (r.isInfinite()) range()
        return r
    }

    fun lgamma(x: Double): Double {
        if (!x.isFinite()) return if (x.isNaN()) x else Double.POSITIVE_INFINITY
        if (x == Math.floor(x) && x <= 2.0) {
            if (x <= 0.0) domain()
            return 0.0
        }
        val absx = Math.abs(x)
        if (absx < 1e-20) return -CorrectlyRounded.log(absx)
        var r = CorrectlyRounded.log(lanczosSum(absx)) - LANCZOS_G
        r += (absx - 0.5) * (CorrectlyRounded.log(absx + LANCZOS_G - 0.5) - 1)
        if (x < 0.0) r = LOGPI - CorrectlyRounded.log(Math.abs(sinpi(absx))) - CorrectlyRounded.log(absx) - r
        if (r.isInfinite()) range()
        return r
    }

    // ── erf, erfc (correctly rounded) ───────────────────────────────────────

    private val SQRT_PI: BigDecimal = BigDecimal(
        "3.14159265358979323846264338327950288419716939937510582097494459230781640628620899862803482534211706798"
    ).sqrt(MC)

    /** erf(x) for 0 <= x < 3: the Maclaurin series. */
    private fun erfSeries(x: BigDecimal): BigDecimal {
        val x2 = x.multiply(x, MC)
        var term = x                     // x^(2n+1) / n!, signed
        var sum = x
        var n = 0
        val eps = BigDecimal("1e-60")
        while (true) {
            n++
            term = term.multiply(x2, MC).divide(BigDecimal(n), MC).negate()
            val t = term.divide(BigDecimal(2 * n + 1), MC)
            sum = sum.add(t, MC)
            if (t.abs() < eps) break
        }
        return sum.multiply(BigDecimal.TWO, MC).divide(SQRT_PI, MC)
    }

    /** erfc(x) for x >= 3: exp(-x²)/√π over a continued fraction, evaluated from the tail. */
    private fun erfcFraction(x: BigDecimal): BigDecimal {
        var f = x
        for (k in 400 downTo 1) f = x.add(BigDecimal(k).divide(BigDecimal.TWO, MC).divide(f, MC), MC)
        return CorrectlyRounded.expBig(x.multiply(x, MC).negate()).divide(SQRT_PI.multiply(f, MC), MC)
    }

    fun erf(x: Double): Double {
        if (x.isNaN()) return x
        if (x.isInfinite()) return Math.copySign(1.0, x)
        if (x == 0.0) return x
        val a = BigDecimal(Math.abs(x))
        val v = if (Math.abs(x) < 3.0) erfSeries(a) else if (Math.abs(x) > 6.5) BigDecimal.ONE
        else BigDecimal.ONE.subtract(erfcFraction(a), MC)
        val d = v.toDouble()
        return if (x < 0) -d else d
    }

    fun erfc(x: Double): Double {
        if (x.isNaN()) return x
        if (x == Double.POSITIVE_INFINITY) return 0.0
        if (x == Double.NEGATIVE_INFINITY) return 2.0
        val a = BigDecimal(Math.abs(x))
        val c = when {
            Math.abs(x) < 3.0 -> BigDecimal.ONE.subtract(erfSeries(a), MC)
            Math.abs(x) > 27.5 -> BigDecimal.ZERO
            else -> erfcFraction(a)
        }
        return (if (x < 0) BigDecimal.TWO.subtract(c, MC) else c).toDouble()
    }

    // ── asinh, acosh, atanh ─────────────────────────────────────────────────
    //
    // fdlibm's algorithms, which glibc uses too, over the correctly rounded
    // log (as glibc's) and fdlibm's log1p (StrictMath's):
    //   Copyright (C) 1993 by Sun Microsystems, Inc. All rights reserved.
    //   Developed at SunPro, a Sun Microsystems, Inc. business.
    //   Permission to use, copy, modify, and distribute this
    //   software is freely granted, provided that this notice
    //   is preserved.

    private const val LN2 = 6.93147180559945286227e-01

    /** The high 32 bits of |x|, as fdlibm reads them. */
    private fun highWord(x: Double): Int = (java.lang.Double.doubleToRawLongBits(x) ushr 32).toInt() and 0x7fffffff

    fun asinh(x: Double): Double {
        val ix = highWord(x)
        if (ix < 0x3e300000) return x                                  // |x| < 2**-28
        val w = if (ix > 0x41b00000) {                                 // |x| > 2**28
            if (ix >= 0x7ff00000) return x + x                        // inf or NaN
            CorrectlyRounded.log(Math.abs(x)) + LN2
        } else {
            val xa = Math.abs(x)
            if (ix > 0x40000000) CorrectlyRounded.log(2.0 * xa + 1.0 / (Math.sqrt(xa * xa + 1.0) + xa))
            else {
                val t = xa * xa
                StrictMath.log1p(xa + t / (1.0 + Math.sqrt(1.0 + t)))
            }
        }
        return Math.copySign(w, x)
    }

    fun acosh(x: Double): Double {
        val hx = java.lang.Double.doubleToRawLongBits(x)
        return when {
            hx > 0x4000000000000000L -> when {
                hx >= 0x7ff0000000000000L -> x + x
                hx >= 0x41b0000000000000L -> CorrectlyRounded.log(x) + LN2
                else -> CorrectlyRounded.log(2.0 * x - 1.0 / (x + Math.sqrt(x * x - 1.0)))
            }
            hx > 0x3ff0000000000000L -> { val t = x - 1.0; StrictMath.log1p(t + Math.sqrt(2.0 * t + t * t)) }
            hx == 0x3ff0000000000000L -> 0.0
            x.isNaN() -> x
            else -> domain()
        }
    }

    fun atanh(x: Double): Double {
        if (x.isNaN()) return x
        val xa = Math.abs(x)
        val t = when {
            xa < 0.5 -> {
                if (xa < 3.725290298461914E-9) return x                   // 2**-28
                val t2 = xa + xa
                0.5 * StrictMath.log1p(t2 + t2 * xa / (1.0 - xa))
            }
            xa < 1.0 -> 0.5 * StrictMath.log1p((xa + xa) / (1.0 - xa))
            else -> domain()
        }
        return Math.copySign(t, x)
    }

    // ── norms ───────────────────────────────────────────────────────────────

    /** √(Σ xᵢ²), correctly rounded; ∞ if any is infinite, else NaN if any is NaN. */
    fun norm(xs: List<Double>): Double {
        if (xs.any { it.isInfinite() }) return Double.POSITIVE_INFINITY
        if (xs.any { it.isNaN() }) return Double.NaN
        var sum = BigDecimal.ZERO
        for (x in xs) { val b = BigDecimal(x); sum = sum.add(b.multiply(b)) }
        if (sum.signum() == 0) return 0.0
        return sum.sqrt(MC).toDouble()
    }

    // ── the module's functions ──────────────────────────────────────────────

    private fun f1(name: String, op: (Double) -> Any?) = name to BoaCallable(name, 1, 1) { a -> op(real(a[0])) }

    fun attributes(): Map<String, Any?> = linkedMapOf(
        f1("gamma") { gamma(it) },
        f1("lgamma") { lgamma(it) },
        f1("erf") { erf(it) },
        f1("erfc") { erfc(it) },
        f1("cbrt") { StrictMath.cbrt(it) },
        f1("exp2") { x -> CorrectlyRounded.pow(2.0, x).also { if (it.isInfinite() && x.isFinite()) range() } },
        f1("expm1") { x -> StrictMath.expm1(x).also { if (it.isInfinite() && x.isFinite()) range() } },
        f1("log1p") { x -> if (x <= -1.0) domain() else StrictMath.log1p(x) },
        f1("acosh") { acosh(it) },
        f1("asinh") { asinh(it) },
        f1("atanh") { atanh(it) },
        f1("ulp") { x -> if (x.isNaN() || x.isInfinite()) Math.abs(x) else Math.ulp(x) },
        f1("frexp") { x ->
            if (x.isNaN() || x.isInfinite() || x == 0.0) BoaTuple(listOf(x, BigInteger.ZERO))
            else {
                var e = Math.getExponent(x) + 1
                var m = Math.scalb(x, -e)
                if (Math.getExponent(x) == java.lang.Double.MIN_EXPONENT - 1) {      // subnormal
                    val norm = x * Math.pow(2.0, 54.0)
                    e = Math.getExponent(norm) + 1 - 54
                    m = Math.scalb(norm, -(Math.getExponent(norm) + 1))
                }
                BoaTuple(listOf(m, BigInteger.valueOf(e.toLong())))
            }
        },
        f1("modf") { x ->
            when {
                x.isInfinite() -> BoaTuple(listOf(Math.copySign(0.0, x), x))
                x.isNaN() -> BoaTuple(listOf(x, x))
                else -> {
                    val i = if (x < 0) Math.ceil(x) else Math.floor(x)
                    BoaTuple(listOf(Math.copySign(x - i, x), i))
                }
            }
        },
        "ldexp" to BoaCallable("ldexp", 2, 2) { a ->
            val x = real(a[0])
            val i = Py.index(a[1]) ?: throw TypeError("Expected an int as second argument to ldexp.")
            if (x == 0.0 || !x.isFinite()) x
            else {
                val e = i.max(BigInteger.valueOf(-5000)).min(BigInteger.valueOf(5000)).toInt()
                val r = Math.scalb(x, e)
                if (r.isInfinite()) range()
                r
            }
        },
        "isqrt" to BoaCallable("isqrt", 1, 1) { a ->
            val n = Py.index(a[0]) ?: throw TypeError("'${Py.typeName(a[0])}' object cannot be interpreted as an integer")
            if (n.signum() < 0) throw ValueError("isqrt() argument must be nonnegative")
            n.sqrt()
        },
        "remainder" to BoaCallable("remainder", 2, 2) { a ->
            val x = real(a[0])
            val y = real(a[1])
            if (x.isNaN() || y.isNaN()) Double.NaN
            else if (x.isInfinite() || y == 0.0) domain()
            else if (y.isInfinite()) x
            else Math.IEEEremainder(x, y)
        },
        "nextafter" to BoaCallable("nextafter", 2, 2, setOf("steps"), "nextafter") { a, kw, _ ->
            val x = real(a[0])
            val y = real(a[1])
            val steps = kw["steps"]?.let {
                Py.index(it) ?: throw TypeError("'${Py.typeName(it)}' object cannot be interpreted as an integer")
            }
            if (steps == null) Math.nextAfter(x, y)
            else {
                if (steps.signum() < 0) throw ValueError("steps must be a non-negative integer")
                var r = x
                var n = steps.min(BigInteger.valueOf(1L shl 62)).toLong()
                while (n > 0 && r != y && !r.isNaN()) { r = Math.nextAfter(r, y); n-- }
                r
            }
        },
        "dist" to BoaCallable("dist", 2, 2) { a ->
            val p = Py.iterator(a[0]).asSequence().toList()
            val q = Py.iterator(a[1]).asSequence().toList()
            if (a[0] !is BoaTuple && a[0] !is List<*> || a[1] !is BoaTuple && a[1] !is List<*>)
                throw TypeError("dist(): arguments must be sequences")
            if (p.size != q.size) throw ValueError("both points must have the same number of dimensions")
            norm(p.indices.map { i -> real(p[i]) - real(q[i]) })
        },
        "hypot" to BoaCallable("hypot", 0, -1) { a -> norm(a.map { real(it) }) },
        "sumprod" to BoaCallable("sumprod", 2, 2) { a -> StatisticsModule.sumprod(a[0], a[1]) }
    )
}
