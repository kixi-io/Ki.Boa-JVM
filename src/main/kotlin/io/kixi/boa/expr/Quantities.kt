package io.kixi.boa.expr

import io.kixi.KiException
import io.kixi.Measure
import io.kixi.uom.Currency
import io.kixi.uom.IncompatibleUnitsException
import io.kixi.uom.Pressure
import io.kixi.uom.Quantity
import io.kixi.uom.Temperature
import io.kixi.uom.UndefinedUnitArithmeticException
import io.kixi.uom.UnitAlgebra
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap
import io.kixi.uom.Unit as KiUnit

/**
 * Boa's bridge to Ki.Core's units of measure: quantities (`23cm`, `$8.02`) and
 * measures (`0.0042±0.0006µM`). Every rule in `docs/BoaUnits-design.md`
 * sections 3 to 5 lives here, so the operator, value-protocol, builtin and
 * attribute layers each make one call and never reason about units
 * themselves.
 *
 * Boa holds Ki.Core's own objects ([Quantity], [Measure]) as its runtime
 * values, unwrapped, so a value handed to or received from a host is the
 * object every other Ki layer (KS, KD, RevDB) already understands. The
 * arithmetic is Ki.Core's too ([Quantity.plus], [UnitAlgebra],
 * [Measure.combine]); this object only translates numbers across the seam,
 * applies the Python-facing rules (equality by amount with a consistent
 * hash, Python error classes and wording), and formats values.
 *
 * Python has no units, so where a rule has no Python precedent it follows
 * KS (the design's rule of thumb).
 */
internal object Quantities {

    /** True for the values this object owns. */
    fun isUnitValue(v: Any?): Boolean = v is Quantity<*> || v is Measure

    /**
     * True when an arithmetic operator applies here: one operand is a
     * quantity or measure and the other is a number, quantity or measure.
     * Anything else (`"a" + 5cm`) falls through to the ordinary dispatch,
     * which raises CPython's own message for the pairing.
     */
    fun applies(l: Any?, r: Any?): Boolean =
        (isUnitValue(l) || isUnitValue(r)) && isOperand(l) && isOperand(r)

    private fun isOperand(v: Any?): Boolean = isUnitValue(v) || Py.isNumber(v)

    // ── numbers across the seam ─────────────────────────────────────────────

    /**
     * A Boa number as Ki.Core takes it: `int` as `Int` when it fits, else
     * `Long`, else an exact `Dec` (Ki.Core has no BigInteger amounts); `bool`
     * as 0/1; `float` and `Dec` unchanged. Null for a non-number.
     */
    fun toKi(v: Any?): Number? = when (v) {
        is Boolean -> if (v) 1 else 0
        is BigInteger -> when {
            v.bitLength() < 32 -> v.toInt()
            v.bitLength() < 64 -> v.toLong()
            else -> BigDecimal(v)
        }
        is Double -> v
        is BigDecimal -> v
        else -> null
    }

    /** A Ki.Core number as a Boa value: `Int`/`Long` are ints, `Float` a float, `Dec` stays. */
    fun fromKi(n: Number): Any = when (n) {
        is Int -> BigInteger.valueOf(n.toLong())
        is Long -> BigInteger.valueOf(n)
        is Short, is Byte -> BigInteger.valueOf(n.toLong())
        is Float -> n.toDouble()
        is Double -> n
        is BigDecimal -> n
        is BigInteger -> n
        else -> BigDecimal(n.toString())
    }

    /** A Dec without trailing zeros, never in exponent form (`0.300` is `0.3`, `1E+1` is `10`). */
    private fun canonical(d: BigDecimal): BigDecimal {
        val s = d.stripTrailingZeros()
        return if (s.scale() < 0) s.setScale(0) else s
    }

    /** A measure part (a number or a quantity) as a Boa value. */
    private fun partFromKi(v: Any): Any = if (v is Number) fromKi(v) else v

    // ── units ───────────────────────────────────────────────────────────────

    /**
     * The unit called [symbol] (ASCII aliases included) as it follows a
     * number in a literal, or null. The lexer reads quantity literals with
     * this, so a plain `L` is not a unit here: `1L` is a Long in KS and KD,
     * and a liter literal is `1.L` or `1ℓ`.
     */
    fun unitOrNull(symbol: String): KiUnit? =
        try {
            KiUnit.getUnit(symbol)
        } catch (e: RuntimeException) {
            null
        }

    /**
     * The unit named on its own, with no number before it: the target of
     * `as` and `.to()`, and `Quantity(5, "mL")`'s unit. A plain `L` is the
     * liter here (`2500mL as L`), since nothing makes it a Long
     * (`Unit.getStandaloneUnit`).
     */
    private fun unit(symbol: String): KiUnit =
        try {
            KiUnit.getStandaloneUnit(symbol)
        } catch (e: RuntimeException) {
            null
        } ?: throw ValueError("unknown unit '$symbol'")

    /** A unit as messages show it: `cm (Length)`, or a currency's code. */
    private fun describe(u: KiUnit): String =
        if (u is Currency) u.symbol else "${u.symbol} (${u.dimensionName})"

    /**
     * The currency prefixes Boa reads (`$8.02`). KS's `Ξ` (ether) is left out:
     * it is a legal Python identifier start, so `Ξ2 = 5` is valid Python.
     * Shared by the lexer and [repr], so a repr always reads back.
     */
    const val READABLE_PREFIXES = "$€¥£₿"

    /** The currency a prefix character introduces (`$` is USD), or null. */
    fun currencyForPrefix(c: Char): Currency? =
        if (c !in READABLE_PREFIXES) null
        else try {
            Currency.fromPrefix(c)
        } catch (e: RuntimeException) {
            null
        }

    // ── arithmetic ──────────────────────────────────────────────────────────

    /**
     * A binary operator with a quantity or measure on at least one side (see
     * [applies]), or one of the two unit operators (`±`, `⚭`), which always
     * come here.
     */
    @Suppress("UNCHECKED_CAST")
    fun binary(op: TokenType, l: Any?, r: Any?): Any {
        if (op == TokenType.PLUSMINUS) return plusMinus(l, r)
        val sym = symbolOf(op)
        if (op == TokenType.COMBINE) {
            if (l !is Quantity<*> || r !is Quantity<*>) unsupported(sym, l, r)
            return ki(sym, l, r) { UnitAlgebra.multiply(l, r) }
        }
        if (l is Measure || r is Measure) return measureOp(op, sym, l, r)
        val lq = l as? Quantity<KiUnit>
        val rq = r as? Quantity<KiUnit>
        return when (op) {
            TokenType.PLUS -> when {
                lq != null && rq != null -> ki(sym, l, r) { lq + rq }
                lq != null -> scalar(lq, toKi(r)!!, '+', sym, l, r)
                else -> scalar(rq!!, toKi(l)!!, '+', sym, l, r)        // n + q is q + n
            }
            TokenType.MINUS -> when {
                lq != null && rq != null -> ki(sym, l, r) { lq - rq }
                lq != null -> scalar(lq, toKi(r)!!, '-', sym, l, r)
                else -> scalar(-rq!!, toKi(l)!!, '+', sym, l, r)       // n - q is (-q) + n
            }
            TokenType.STAR -> when {
                lq != null && rq != null -> ki(sym, l, r) { UnitAlgebra.multiply(lq, rq) }
                lq != null -> scalar(lq, toKi(r)!!, '*', sym, l, r)
                else -> scalar(rq!!, toKi(l)!!, '*', sym, l, r)
            }
            TokenType.SLASH -> when {
                lq != null && rq != null -> {
                    val q = ki(sym, l, r) { UnitAlgebra.divide(lq, rq) }
                    // Same dimension: a plain number (300mm / 1m is 0.3, not 0.300), as in KS.
                    if (q.unit != KiUnit.ratio) q
                    else (q.value as? BigDecimal)?.let { canonical(it) } ?: fromKi(q.value)
                }
                lq != null -> scalar(lq, toKi(r)!!, '/', sym, l, r)
                else -> unsupported(sym, l, r)                          // n / q: no reciprocal units
            }
            TokenType.PERCENT ->
                if (lq != null && rq == null) scalar(lq, toKi(r)!!, '%', sym, l, r)
                else unsupported(sym, l, r)
            else -> unsupported(sym, l, r)                              // //, ** (deferred)
        }
    }

    /** `q op n`, with Ki.Core's overload for [n]'s number type. */
    private fun scalar(q: Quantity<KiUnit>, n: Number, op: Char, sym: String, l: Any?, r: Any?): Any {
        if ((op == '/' || op == '%') && isZero(n))
            throw ZeroDivisionError(if (op == '/') "division by zero" else "modulo by zero")
        return ki(sym, l, r) {
            when (n) {
                is Int -> when (op) { '+' -> q + n; '-' -> q - n; '*' -> q * n; '/' -> q / n; else -> q % n }
                is Long -> when (op) { '+' -> q + n; '-' -> q - n; '*' -> q * n; '/' -> q / n; else -> q % n }
                is Double -> when (op) { '+' -> q + n; '-' -> q - n; '*' -> q * n; '/' -> q / n; else -> q % n }
                is BigDecimal -> when (op) { '+' -> q + n; '-' -> q - n; '*' -> q * n; '/' -> q / n; else -> q % n }
                else -> throw IllegalStateException("unexpected Ki number ${n.javaClass}")
            }
        }
    }

    private fun isZero(n: Number): Boolean = when (n) {
        is BigDecimal -> n.signum() == 0
        is Double -> n == 0.0
        else -> n.toLong() == 0L
    }

    /** Arithmetic with a measure on either side: first-order propagation ([Measure.combine]). */
    private fun measureOp(op: TokenType, sym: String, l: Any?, r: Any?): Any {
        val c = when (op) {
            TokenType.PLUS -> '+'
            TokenType.MINUS -> '-'
            TokenType.STAR -> '*'
            TokenType.SLASH -> '/'
            else -> unsupported(sym, l, r)
        }
        return ki(sym, l, r) { Measure.combine(c, kiPart(l), kiPart(r)) }
    }

    /** `value ± uncertainty`: numbers or quantities; the unit may be written once, after the uncertainty. */
    private fun plusMinus(l: Any?, r: Any?): Measure {
        if (!(l is Quantity<*> || Py.isNumber(l)) || !(r is Quantity<*> || Py.isNumber(r))) {
            if (l is Measure || r is Measure)
                throw TypeError("a measure has one uncertainty: write (a ± b) ± c to combine two")
            unsupported("±", l, r)
        }
        return ki("±", l, r) { Measure.of(kiPart(l), kiPart(r)) }
    }

    private fun kiPart(v: Any?): Any = toKi(v) ?: v!!

    /** `-q`, `+q` (null for any other unary operator: the caller raises Python's error). */
    fun unary(op: TokenType, v: Any?): Any? = when (op) {
        TokenType.MINUS -> when (v) {
            is Quantity<*> -> ki("-", v, null) { -(v as Quantity<KiUnit>) }
            is Measure -> ki("-", v, null) { -v }
            else -> null
        }
        TokenType.PLUS -> v
        else -> null
    }

    /** `abs(q)`; null for a measure, which has no absolute value. */
    fun abs(v: Any?): Any? =
        if (v is Quantity<*>) ki("abs", v, null) { v.abs() } else null

    // ── conversion ──────────────────────────────────────────────────────────

    /** `v as cm` and `v.to("cm")`. */
    @Suppress("UNCHECKED_CAST")
    fun convert(v: Any?, symbol: String): Any {
        val target = unit(symbol)
        val from = unitOf(v) ?: throw TypeError(
            "can't convert '${Py.typeName(v)}' to $symbol: only a Quantity or Measure has a unit"
        )
        return try {
            ki("as", v, null) {
                if (v is Measure) v.to(target) else (v as Quantity<KiUnit>) convertTo target
            }
        } catch (e: IncompatibleConversion) {
            throw TypeError("can't convert ${describe(from)} to ${describe(target)}")
        }
    }

    /** Raised inside [ki] for a failed `as`, so [convert] can name both units. */
    private class IncompatibleConversion : RuntimeException()

    // ── equality, hashing, order ────────────────────────────────────────────

    /**
     * `==` when either side is a quantity or measure: by amount (`10cm == 100mm`,
     * as in KS). Different dimensions, different currencies, or a unit value
     * against anything else: false, never an error. A NaN amount is unequal
     * to everything, as Python's NaN is.
     */
    @Suppress("UNCHECKED_CAST")
    fun eq(a: Any?, b: Any?): Boolean = when {
        a is Quantity<*> && b is Quantity<*> ->
            !isNaN(a.value) && !isNaN(b.value) &&
                    (a as Quantity<KiUnit>).equivalent(b as Quantity<KiUnit>)
        a is Measure && b is Measure ->
            try {
                a.compareTo(b) == 0
            } catch (e: RuntimeException) {
                false
            }
        else -> false
    }

    private fun isNaN(n: Number): Boolean = n is Double && n.isNaN() || n is Float && n.isNaN()

    /**
     * Order within a dimension, or null when neither side is a unit value of
     * the same kind (the caller raises Python's generic TypeError).
     */
    @Suppress("UNCHECKED_CAST")
    fun compare(a: Any?, b: Any?): Int? = when {
        a is Quantity<*> && b is Quantity<*> ->
            try {
                (a as Quantity<KiUnit>).compareTo(b as Quantity<KiUnit>)
            } catch (e: IncompatibleUnitsException) {
                throw TypeError("can't compare ${describe(a.unit)} with ${describe(b.unit)}")
            }
        a is Measure && b is Measure ->
            try {
                a.compareTo(b)
            } catch (e: IncompatibleUnitsException) {
                throw TypeError("can't compare measures in ${describe(a.unit!!)} and ${describe(b.unit!!)}")
            } catch (e: IllegalArgumentException) {
                throw TypeError(message(e))
            }
        else -> null
    }

    /**
     * A hash that agrees with [eq]: the amount on its dimension's exact base
     * scale, reduced to a fraction, so `10cm`, `100mm` and `0.1m` hash alike.
     * The base scale is Ki.Core's own rule (`Quantity.BaseScale`:
     * `(value + offset) × numerator ÷ denominator`), rebuilt here from the
     * units' public fields; `QuantityHashSpec` checks it against
     * `Quantity.equivalent` for every registered unit pair, so a change on
     * Ki.Core's side cannot drift past the tests.
     */
    fun hash(v: Any): Int = when (v) {
        is Quantity<*> -> quantityHash(v, reading = true)
        is Measure -> 31 * partHash(v.value, reading = true) + partHash(v.uncertainty, reading = false)
        else -> v.hashCode()
    }

    private fun partHash(v: Any, reading: Boolean): Int = when (v) {
        is Quantity<*> -> quantityHash(v, reading)
        is Number -> numberHash(v)
        else -> v.hashCode()
    }

    private fun numberHash(n: Number): Int =
        if (n is Double && !n.isFinite() || n is Float && !n.isFinite()) n.toDouble().hashCode()
        else decOf(n).stripTrailingZeros().hashCode()

    /**
     * [reading] keeps the unit's offset (a temperature reading, `0°C` is
     * `273.15K`); without it the amount is a difference (an uncertainty,
     * where `0.5°C` is `0.9°F`), as `Quantity.compareDifference` has it.
     */
    private fun quantityHash(q: Quantity<*>, reading: Boolean): Int {
        val u: KiUnit = q.unit
        val key = (if (u is Currency) "Currency:" + u.symbol else u.javaClass.name).hashCode()
        val n = q.value
        if (n is Double && !n.isFinite() || n is Float && !n.isFinite())
            return 31 * key + n.toDouble().hashCode()           // ±inf: the same in every unit
        val s = baseScale(u) ?: return key                      // a host unit with its own conversion
        val amount = if (reading) decOf(n).add(s.offset) else decOf(n)
        return 31 * key + ratioHash(amount.multiply(s.numerator), s.denominator)
    }

    /** The hash of the exact rational [num] / [den], in lowest terms. */
    private fun ratioHash(num: BigDecimal, den: BigDecimal): Int {
        // num / den = (un / ud) × 10^(den.scale - num.scale)
        var p = num.unscaledValue()
        var q = den.unscaledValue()
        val shift = den.scale() - num.scale()
        if (shift > 0) p = p.multiply(BigInteger.TEN.pow(shift))
        else if (shift < 0) q = q.multiply(BigInteger.TEN.pow(-shift))
        if (p.signum() == 0) return 0
        if (q.signum() < 0) {
            p = p.negate()
            q = q.negate()
        }
        val g = p.gcd(q)
        return 31 * p.divide(g).hashCode() + q.divide(g).hashCode()
    }

    /** A number as Ki.Core compares it: a float counts as the decimal it prints as. */
    private fun decOf(n: Number): BigDecimal = when (n) {
        is BigDecimal -> n
        is Int -> BigDecimal.valueOf(n.toLong())
        is Long -> BigDecimal.valueOf(n)
        else -> BigDecimal(n.toString())
    }

    private class BaseScale(val offset: BigDecimal, val numerator: BigDecimal, val denominator: BigDecimal)

    private val genericConversion = ConcurrentHashMap<Class<*>, Boolean>()

    /** Ki.Core's base-scale rule for [u], or null for a unit with its own conversion. */
    private fun baseScale(u: KiUnit): BaseScale? = when (u) {
        is Temperature -> BaseScale(u.offset, BigDecimal.ONE, u.degreesPerKelvin)
        is Pressure -> BaseScale(BigDecimal.ZERO, u.pascals, u.per)
        else -> if (usesGenericConversion(u)) BaseScale(u.offset, u.factor, BigDecimal.ONE) else null
    }

    private fun usesGenericConversion(u: KiUnit): Boolean =
        genericConversion.computeIfAbsent(u.javaClass) { c ->
            c.getMethod("convertValue", BigDecimal::class.java, KiUnit::class.java).declaringClass ==
                    KiUnit::class.java
        }

    // ── values ──────────────────────────────────────────────────────────────

    fun typeName(v: Any?): String = if (v is Measure) "Measure" else "Quantity"

    /** A quantity is falsy when its amount is zero; a measure is always truthy. */
    fun truthy(v: Any?): Boolean = if (v is Quantity<*>) !isZero(v.value) else true

    /**
     * Python's repr, which reads back under KI_SYNTAX: `23cm`, `2.5cm`,
     * `$8.02`, `0.0042±0.0006µM`. Ki.Core's own `toString` appends number-type
     * suffixes (`23cm:i`), which Boa does not read (they collide with slices
     * and dict displays), so amounts are formatted here.
     */
    fun repr(v: Any): String = when (v) {
        is Quantity<*> -> {
            val u = v.unit
            val text = amountText(v.value)
            val prefix = (u as? Currency)?.prefixSymbol
            when {
                // A currency whose prefix Boa does not read (Ξ): the suffix form, 2.5ETH.
                u is Currency && (prefix == null || prefix !in READABLE_PREFIXES) -> text + u.symbol
                // The sign goes first, so -$5 reads back (Ki.Core writes $-5).
                u is Currency && text.startsWith("-") -> "-" + u.formatQuantity(text.drop(1), "")
                else -> u.formatQuantity(text, "")
            }
        }
        is Measure -> {
            val value = v.value
            if (value is Quantity<*>) {
                val u = v.uncertainty as Quantity<*>
                amountText(value.value) + "±" + amountText(u.value) + value.unit.symbol
            } else {
                amountText(value as Number) + "±" + amountText(v.uncertainty as Number)
            }
        }
        else -> v.toString()
    }

    private fun amountText(n: Number): String = when (n) {
        is BigDecimal -> if (n.signum() == 0) "0" else n.stripTrailingZeros().toPlainString()
        is Double -> Num.repr(n)
        is Float -> Num.repr(n.toDouble())
        else -> n.toString()
    }

    /** Marks a name that is not one of a unit value's data attributes. */
    val NO_ATTRIBUTE = Any()

    /** The data attribute [name] of [v], or [NO_ATTRIBUTE]. */
    fun attribute(v: Any, name: String): Any? = when (v) {
        is Quantity<*> -> when (name) {
            "value" -> fromKi(v.value)
            "unit" -> v.unit.symbol
            else -> NO_ATTRIBUTE
        }
        is Measure -> when (name) {
            "value" -> partFromKi(v.value)
            "uncertainty" -> partFromKi(v.uncertainty)
            "relative" -> v.relative
            "unit" -> v.unit?.symbol
            else -> NO_ATTRIBUTE
        }
        else -> NO_ATTRIBUTE
    }

    /** The data attribute names, for the read-only error on assignment. */
    fun isDataAttribute(v: Any?, name: String): Boolean = when (v) {
        is Quantity<*> -> name == "value" || name == "unit"
        is Measure -> name in setOf("value", "uncertainty", "relative", "unit")
        else -> false
    }

    // ── construction ────────────────────────────────────────────────────────

    /**
     * `Quantity("5cm")`, `Quantity("$8.02")`, `Quantity(5, "cm")`. Text reads
     * through Boa's own literal grammar (the lexer), so the constructor and
     * the literal can never disagree.
     */
    fun construct(args: List<Any?>): Quantity<*> {
        if (args.isEmpty() || args.size > 2)
            throw TypeError("Quantity() takes 1 or 2 arguments (${args.size} given)")
        if (args.size == 2) {
            // An int amount is an exact Dec, as the literal's is (Quantity(5, "cm") is 5cm).
            val amount = (args[0] as? BigInteger)?.let { BigDecimal(it) } ?: toKi(args[0]) ?: throw TypeError(
                "Quantity() amount must be a number, not '${Py.typeName(args[0])}'"
            )
            val symbol = args[1] as? String ?: throw TypeError(
                "Quantity() unit must be str, not '${Py.typeName(args[1])}'"
            )
            return Quantity(amount, unit(symbol))
        }
        val v = args[0]
        if (v is Quantity<*>) return v
        if (v !is String) throw TypeError(
            "Quantity() argument must be a str or a Quantity, not '${Py.typeName(v)}'"
        )
        return parse(v) ?: throw ValueError("invalid quantity literal: ${Py.repr(v)}")
    }

    /** [text] as a quantity literal (an optional leading `-`), or null. */
    private fun parse(text: String): Quantity<*>? {
        val tokens = try {
            Lexer(text.trim()).tokenize()
        } catch (e: BoaError) {
            return null
        }.filter { it.type != TokenType.NEWLINE && it.type != TokenType.EOF }
        return when {
            tokens.size == 1 && tokens[0].type == TokenType.QUANTITY -> tokens[0].value as Quantity<*>
            tokens.size == 2 && tokens[0].type == TokenType.MINUS && tokens[1].type == TokenType.QUANTITY ->
                unary(TokenType.MINUS, tokens[1].value) as Quantity<*>
            else -> null
        }
    }

    /** `Measure(5, 1)`, `Measure(5cm, 1mm)`, `Measure("0.512±0.008")`. */
    fun constructMeasure(args: List<Any?>): Measure {
        if (args.size == 1 && args[0] is Measure) return args[0] as Measure
        if (args.size == 1 && args[0] is String) {
            val text = args[0] as String
            return try {
                Measure.parse(text.trim())
            } catch (e: RuntimeException) {
                throw ValueError("invalid measure literal: ${Py.repr(text)}")
            }
        }
        if (args.size != 2)
            throw TypeError("Measure() takes 1 or 2 arguments (${args.size} given)")
        return plusMinus(args[0], args[1])
    }

    // ── errors ──────────────────────────────────────────────────────────────

    private fun symbolOf(op: TokenType): String = when (op) {
        TokenType.PLUS -> "+"; TokenType.MINUS -> "-"; TokenType.STAR -> "*"
        TokenType.SLASH -> "/"; TokenType.DSLASH -> "//"; TokenType.PERCENT -> "%"
        TokenType.DSTAR -> "** or pow()"; TokenType.COMBINE -> "⚭"; TokenType.PLUSMINUS -> "±"
        else -> op.name
    }

    private fun unsupported(sym: String, l: Any?, r: Any?): Nothing =
        throw TypeError("unsupported operand type(s) for $sym: '${Py.typeName(l)}' and '${Py.typeName(r)}'")

    /**
     * Runs Ki.Core arithmetic, turning its exceptions into Python's error
     * classes: a unit mismatch is a TypeError (as pint's `DimensionalityError`
     * is), a malformed measure a ValueError, division by a zero quantity a
     * ZeroDivisionError, an amount too large for its number type an
     * OverflowError.
     */
    private inline fun <T> ki(sym: String, l: Any?, r: Any?, block: () -> T): T = try {
        block()
    } catch (e: BoaError) {
        throw e
    } catch (e: IncompatibleUnitsException) {
        if (sym == "as") throw IncompatibleConversion()
        throw TypeError(incompatible(sym, l, r, e))
    } catch (e: UndefinedUnitArithmeticException) {
        throw TypeError(message(e))
    } catch (e: ArithmeticException) {
        val m = e.message ?: ""
        if (m.contains("zero", ignoreCase = true)) throw ZeroDivisionError("division by zero")
        throw OverflowError(message(e))
    } catch (e: IllegalArgumentException) {
        throw ValueError(message(e))
    } catch (e: KiException) {
        throw ValueError(message(e))
    }

    private fun incompatible(sym: String, l: Any?, r: Any?, e: IncompatibleUnitsException): String {
        val lu = unitOf(l)
        val ru = unitOf(r)
        return when {
            lu != null && ru != null -> "incompatible units for $sym: ${describe(lu)} and ${describe(ru)}"
            else -> message(e)
        }
    }

    private fun unitOf(v: Any?): KiUnit? = when (v) {
        is Quantity<*> -> v.unit
        is Measure -> v.unit
        else -> null
    }

    /** A Ki.Core message in Python's register: first letter lowercase unless it starts an acronym. */
    private fun message(e: Throwable): String {
        val m = e.message ?: e.javaClass.simpleName
        return if (m.length > 1 && m[0].isUpperCase() && m[1].isLowerCase())
            m[0].lowercaseChar() + m.substring(1) else m
    }
}
