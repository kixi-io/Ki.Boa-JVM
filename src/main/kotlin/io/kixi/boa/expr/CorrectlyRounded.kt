package io.kixi.boa.expr

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

/**
 * `exp`, `log`, `sin`, `cos`, `acos` and `pow` rounded correctly: the
 * double nearest the exact value, the same on every JVM and platform. The
 * JVM's `Math` is allowed an error of one unit in the last place and its
 * results differ between processors (x86 and ARM intrinsics, `StrictMath`'s
 * fdlibm where there is none). CPython calls the C library, whose functions
 * on Linux are correctly rounded in all but a few cases in ten thousand, so
 * correct rounding is how `random`'s distributions and
 * `statistics.geometric_mean` reproduce CPython's numbers.
 *
 * Each function takes `Math`'s result as an estimate, computes the value to
 * 40 significant digits with `BigDecimal` series, and returns whichever of
 * the estimate and its two neighbours is nearest.
 */
internal object CorrectlyRounded {

    private val MC = MathContext(40, RoundingMode.HALF_EVEN)
    private val EPS = BigDecimal("1e-48")

    private val LN2 = BigDecimal(
        "0.69314718055994530941723212145817656807550013436025525412068000949339362196969471560586332699641868754"
    )
    private val PI = BigDecimal(
        "3.14159265358979323846264338327950288419716939937510582097494459230781640628620899862803482534211706798"
    )
    private val HALF_PI = PI.divide(BigDecimal.TWO)
    private val SQRT2 = Math.sqrt(2.0)

    /** The double nearest [v] among [y] (within one unit of it) and [y]'s neighbours. */
    private fun nearest(y: Double, v: BigDecimal): Double {
        var best = y
        var bestErr = BigDecimal(y).subtract(v).abs()
        for (c in doubleArrayOf(Math.nextDown(y), Math.nextUp(y))) {
            if (!c.isFinite()) continue
            val err = BigDecimal(c).subtract(v).abs()
            if (err < bestErr) { best = c; bestErr = err }
        }
        return best
    }

    /** e to the [x], for |x| below about 745. */
    internal fun expBig(x: BigDecimal): BigDecimal {
        val k = x.divide(LN2, MathContext(20)).setScale(0, RoundingMode.HALF_EVEN).toInt()
        val r = x.subtract(LN2.multiply(BigDecimal(k)), MC)
        var term = BigDecimal.ONE
        var sum = BigDecimal.ONE
        var n = 1
        while (true) {
            term = term.multiply(r, MC).divide(BigDecimal(n), MC)
            if (term.abs() < EPS) break
            sum = sum.add(term, MC)
            n++
        }
        val scale = BigDecimal(BigInteger.TWO.pow(Math.abs(k)))
        return if (k >= 0) sum.multiply(scale, MC) else sum.divide(scale, MC)
    }

    /** The natural log of a positive finite [u]: its binary exponent times ln 2, plus an atanh series. */
    private fun logBig(u: Double): BigDecimal {
        var e = Math.getExponent(u)
        if (e < java.lang.Double.MIN_EXPONENT) e = Math.getExponent(u * TWO_54) - 54
        var m = BigDecimal(u).let { if (e >= 0) it.divide(BigDecimal(BigInteger.TWO.pow(e))) else it.multiply(BigDecimal(BigInteger.TWO.pow(-e))) }
        if (m.toDouble() > SQRT2) { m = m.divide(BigDecimal.TWO); e++ }
        val z = m.subtract(BigDecimal.ONE).divide(m.add(BigDecimal.ONE), MC)
        val z2 = z.multiply(z, MC)
        var power = z
        var sum = z
        var k = 1
        while (true) {
            power = power.multiply(z2, MC)
            val term = power.divide(BigDecimal(2 * k + 1), MC)
            if (term.abs() < EPS) break
            sum = sum.add(term, MC)
            k++
        }
        return LN2.multiply(BigDecimal(e)).add(sum.multiply(BigDecimal.TWO), MC)
    }

    private const val TWO_54 = 18014398509481984.0

    /** sin of a small [r] (|r| below 1), by its Taylor series. */
    private fun sinSeries(r: BigDecimal): BigDecimal {
        val r2 = r.multiply(r, MC)
        var term = r
        var sum = r
        var n = 1
        while (true) {
            term = term.multiply(r2, MC).divide(BigDecimal((2 * n) * (2 * n + 1)), MC).negate()
            if (term.abs() < EPS) break
            sum = sum.add(term, MC)
            n++
        }
        return sum
    }

    /** cos of a small [r] (|r| below 1), by its Taylor series. */
    private fun cosSeries(r: BigDecimal): BigDecimal {
        val r2 = r.multiply(r, MC)
        var term = BigDecimal.ONE
        var sum = BigDecimal.ONE
        var n = 1
        while (true) {
            term = term.multiply(r2, MC).divide(BigDecimal((2 * n - 1) * (2 * n)), MC).negate()
            if (term.abs() < EPS) break
            sum = sum.add(term, MC)
            n++
        }
        return sum
    }

    /** sin (when [sine]) or cos of [x] (|x| up to 1e6), reduced by multiples of pi/2. */
    private fun trigBig(x: BigDecimal, sine: Boolean): BigDecimal {
        val q = x.divide(HALF_PI, MathContext(20)).setScale(0, RoundingMode.HALF_EVEN)
        val r = x.subtract(HALF_PI.multiply(q), MathContext(60))
        val quadrant = Math.floorMod(q.toLong(), 4L).toInt()
        val s = if (sine) quadrant else (quadrant + 1) % 4
        return when (s) {
            0 -> sinSeries(r)
            1 -> cosSeries(r)
            2 -> sinSeries(r).negate()
            else -> cosSeries(r).negate()
        }
    }

    /** `math.exp(x)`, correctly rounded. */
    fun exp(x: Double): Double {
        val y = Math.exp(x)
        if (!x.isFinite() || x == 0.0 || y == 0.0 || y.isInfinite()) return y
        return nearest(y, expBig(BigDecimal(x)))
    }

    /** `math.log(x)` for a positive [x], correctly rounded; anything else as `Math.log` gives it. */
    fun log(x: Double): Double {
        val y = Math.log(x)
        if (!(x > 0) || x.isInfinite() || x == 1.0) return y
        return nearest(y, logBig(x))
    }

    /** `math.sin(x)`, correctly rounded for |x| up to 1e6. */
    fun sin(x: Double): Double {
        val y = Math.sin(x)
        if (!x.isFinite() || x == 0.0 || Math.abs(x) > 1e6) return y
        return nearest(y, trigBig(BigDecimal(x), sine = true))
    }

    /** `math.cos(x)`, correctly rounded for |x| up to 1e6. */
    fun cos(x: Double): Double {
        val y = Math.cos(x)
        if (!x.isFinite() || Math.abs(x) > 1e6) return y
        return nearest(y, trigBig(BigDecimal(x), sine = false))
    }

    /** `math.acos(x)`, correctly rounded: Newton's method on cos from `Math`'s estimate. */
    fun acos(x: Double): Double {
        val y = Math.acos(x)
        if (!(x > -1.0 && x < 1.0)) return y
        val f = BigDecimal(x)
        var v = BigDecimal(y)
        repeat(3) {
            val s = trigBig(v, sine = true)
            if (s.signum() == 0) return y
            v = v.add(trigBig(v, sine = false).subtract(f).divide(s, MC), MC)
        }
        return nearest(y, v)
    }

    /**
     * `x ** p` for floats, correctly rounded when [x] is positive and the
     * result a normal finite number; otherwise Python's rules and errors
     * (`Num.pow`: `0.0 ** -1`, a negative base to a fractional power).
     */
    fun pow(x: Double, p: Double): Double {
        val y = Num.pow(x, p) as Double
        if (!(x > 0) || x.isInfinite() || !p.isFinite() || x == 1.0 || p == 0.0 || y == 0.0 || y.isInfinite()) return y
        return nearest(y, expBig(BigDecimal(p).multiply(logBig(x), MathContext(60))))
    }
}
