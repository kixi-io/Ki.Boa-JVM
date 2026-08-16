package io.kixi.boa

import io.kixi.boa.expr.OverflowError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Cross-check suite for the int → float conversion boundary in mixed
 * arithmetic (`Num.toDouble`).
 *
 * Mixing an int with a float converts the int, and an int beyond double
 * range used to become `inf` silently — `10 ** 400 + 0.0` was `inf` where
 * CPython raises `OverflowError: int too large to convert to float`. The
 * guard lives on the conversion seam, so every mixed operator is covered at
 * once, while genuine *float* overflow after a successful conversion stays
 * IEEE `inf` and comparisons (exact, never converting) are untouched.
 *
 * Every expected value and message below was probed against CPython 3.12.3
 * in the session that surfaced the defect.
 */
class IntFloatBoundarySpec : FunSpec({

    val msg = "OverflowError: int too large to convert to float"

    fun Interpreter.overflow(src: String): String =
        shouldThrow<OverflowError> { exec(src) }.render()

    context("mixed arithmetic with an oversized int raises on every operator") {
        val boa = Interpreter()
        test("+ - * / // %") {
            boa.overflow("10 ** 400 + 0.0") shouldBe msg
            boa.overflow("0.0 - 10 ** 400") shouldBe msg
            boa.overflow("10 ** 400 * 1.0") shouldBe msg
            boa.overflow("10 ** 400 / 2.0") shouldBe msg
            boa.overflow("2.0 // 10 ** 400") shouldBe msg
            boa.overflow("10 ** 400 % 2.0") shouldBe msg
        }
        test("** in both float-producing forms") {
            boa.overflow("(10 ** 400) ** -1") shouldBe msg   // int pow, negative exponent
            boa.overflow("(10 ** 400) ** 2.0") shouldBe msg  // mixed pow
        }
        test("the sign of the int does not matter") {
            boa.overflow("-(10 ** 400) + 0.0") shouldBe msg
        }
    }

    context("the boundary sits exactly at double range") {
        val boa = Interpreter()
        test("10 ** 308 converts; 10 ** 309 does not") {
            boa.exec("10 ** 308 + 0.0") shouldBe listOf("1e+308")
            boa.overflow("10 ** 309 + 0.0") shouldBe msg
        }
    }

    context("the check is on the conversion, not the result") {
        val boa = Interpreter()
        test("a representable int whose mixed result overflows stays IEEE inf") {
            // 2 ** 1023 converts fine (~8.99e307); doubling it overflows the
            // *float* result, which CPython leaves as inf — no raise.
            boa.exec("2 ** 1023 * 2.0") shouldBe listOf("inf")
        }
        test("pure float overflow is unchanged") {
            boa.exec("1e308 * 10") shouldBe listOf("inf")
            boa.exec("1e308 + 1e308") shouldBe listOf("inf")
        }
    }

    context("paths that never convert are untouched") {
        val boa = Interpreter()
        test("comparisons are exact at any magnitude") {
            boa.exec("10 ** 400 > 1.5") shouldBe listOf("True")
        }
        test("int / int keeps its own correctly-rounded path") {
            boa.exec("10 ** 400 / 10 ** 399") shouldBe listOf("10.0")
        }
        test("float(huge) already raised and must keep raising") {
            boa.overflow("float(10 ** 400)") shouldBe msg
        }
    }
})