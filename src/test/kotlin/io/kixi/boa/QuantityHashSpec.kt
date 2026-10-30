package io.kixi.boa

import io.kixi.Measure
import io.kixi.boa.expr.Py
import io.kixi.uom.Quantity
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import io.kixi.uom.Unit as KiUnit

/**
 * Python's hash contract for quantities: `a == b` implies `hash(a) == hash(b)`.
 *
 * Boa's `==` is Ki.Core's `Quantity.equivalent` (same amount, any unit) and
 * its hash rebuilds Ki.Core's exact base-scale rule from the units' public
 * fields (`Quantities.hash`). This spec walks **every registered unit pair**
 * of each dimension, so a unit added to Ki.Core, or a change to its base
 * scale, that breaks the agreement fails here rather than as a dict that
 * cannot find its key.
 */
class QuantityHashSpec : FunSpec({

    @Suppress("UNCHECKED_CAST")
    fun convert(q: Quantity<*>, to: KiUnit): Quantity<*>? =
        try {
            (q as Quantity<KiUnit>) convertTo to
        } catch (e: RuntimeException) {
            null
        }

    @Suppress("UNCHECKED_CAST")
    fun equivalent(a: Quantity<*>, b: Quantity<*>): Boolean =
        (a as Quantity<KiUnit>).equivalent(b as Quantity<KiUnit>)

    val units = KiUnit.allUnits().filter { it != KiUnit.ratio }
    val amounts: List<Number> = listOf(0, 1, 7, 250, -3, BigDecimal("0.125"), BigDecimal("98.6"), 2.5)

    test("every equivalent pair of registered units hashes alike") {
        var checked = 0
        for (from in units) for (to in units) {
            if (from.javaClass != to.javaClass) continue
            for (amount in amounts) {
                val a = Quantity(amount, from)
                val b = convert(a, to) ?: continue
                if (!equivalent(a, b)) continue      // a rounded conversion is not the same amount
                withClue("$a vs $b") {
                    Py.eq(a, b) shouldBe true
                    Py.hash(a) shouldBe Py.hash(b)
                }
                checked++
            }
        }
        checked shouldBeGreaterThan 1000
    }

    test("known equal amounts across scales, offsets and number types") {
        val pairs = listOf(
            "0°C" to "273.15K", "32°F" to "0°C", "212°F" to "100°C", "760mmHg" to "1atm",
            "1ℓ" to "1000mℓ", "1m" to "100cm", "1.0m" to "100cm", "1h" to "3600s",
            "1kg" to "1000g", "1M" to "1000mM", "2.5ETH" to "2.50ETH"
        )
        for ((x, y) in pairs) {
            val a = Interpreter().evalExpr(x)
            val b = Interpreter().evalExpr(y)
            withClue("$x vs $y") {
                Py.eq(a, b) shouldBe true
                Py.hash(a) shouldBe Py.hash(b)
            }
        }
    }

    test("measures: value as a reading, uncertainty as a difference") {
        val a = Interpreter().evalExpr("1±0.1cm") as Measure
        val b = Interpreter().evalExpr("10±1mm") as Measure
        Py.eq(a, b) shouldBe true
        Py.hash(a) shouldBe Py.hash(b)
        val c = Interpreter().evalExpr("0±0.5°C") as Measure
        val d = Interpreter().evalExpr("273.15±0.5K") as Measure
        Py.eq(c, d) shouldBe true
        Py.hash(c) shouldBe Py.hash(d)
    }
})
