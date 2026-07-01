package io.kixi.boa.expr

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.math.BigInteger

/**
 * Every expected value and error message in this suite was produced by CPython
 * (see /packaging or the project README for how they were generated) so the
 * tests assert Boa matches Python 3 exactly.
 */
class ExprTest : StringSpec({

    // expr to Python repr of eval(expr)
    val cases = listOf(
        "1 + 2" to "3",
        "2 - 5" to "-3",
        "3 * 4" to "12",
        "7 / 2" to "3.5",
        "8 / 2" to "4.0",
        "7 // 2" to "3",
        "-7 // 2" to "-4",
        "7 // -2" to "-4",
        "-7 // -2" to "3",
        "7 % 3" to "1",
        "-7 % 3" to "2",
        "7 % -3" to "-2",
        "-7 % -3" to "-1",
        "2 ** 10" to "1024",
        "2 ** 0" to "1",
        "2 ** -1" to "0.5",
        "2 ** -3" to "0.125",
        "-3 ** 2" to "-9",
        "(-3) ** 2" to "9",
        "2 ** 3 ** 2" to "512",
        "1 + 2 * 3" to "7",
        "(1 + 2) * 3" to "9",
        "10 / 4 + 1" to "3.5",
        "1 / 3" to "0.3333333333333333",
        "2 / 3" to "0.6666666666666666",
        "10 // 3" to "3",
        "10.0 // 3" to "3.0",
        "5.5 % 2" to "1.5",
        "-5.5 % 2" to "0.5",
        "0x1F + 1" to "32",
        "0o17" to "15",
        "0b1010" to "10",
        "1_000_000" to "1000000",
        "1_000.5" to "1000.5",
        "2.5 * 4" to "10.0",
        "3.0 + 2" to "5.0",
        "100 - 250" to "-150",
        "-  -5" to "5",
        "+ -3" to "-3",
        "2 ** 100" to "1267650600228229401496703205376",
        "1.5e3" to "1500.0",
        "2.5e-2" to "0.025",
        ".5 + .25" to "0.75",
        "1. + 2." to "3.0",
        "3 * (4 + 5) - 6 / 2" to "24.0",
        "((2))" to "2",
        "-(3 + 4)" to "-7",
        "10 % 3 % 2" to "1",
        "4 ** 0.5" to "2.0",
        "27 ** (1/3)" to "3.0",
        "1000000 * 1000000" to "1000000000000",
    )

    for ((expr, expected) in cases) {
        "eval: $expr == $expected" {
            Evaluator.evalToString(expr) shouldBe expected
        }
    }

    // expr to (kind, detail) of the expected ZeroDivisionError
    val errorCases = listOf(
        Triple("1 / 0", "ZeroDivisionError", "division by zero"),
        Triple("1.0 / 0", "ZeroDivisionError", "float division by zero"),
        Triple("1 // 0", "ZeroDivisionError", "integer division or modulo by zero"),
        Triple("1 % 0", "ZeroDivisionError", "integer modulo by zero"),
        Triple("0 ** -1", "ZeroDivisionError", "0.0 cannot be raised to a negative power"),
    )

    for ((expr, kind, detail) in errorCases) {
        "error: $expr -> $kind: $detail" {
            val ex = shouldThrow<BoaError> { Evaluator.eval(expr) }
            ex.kind shouldBe kind
            ex.detail shouldBe detail
        }
    }

    // syntax errors
    listOf("1 +", "* 3", "(1 + 2", "1 2", "@", "1 ** ").forEach { bad ->
        "syntax error: '$bad'" {
            shouldThrow<SyntaxError> { Evaluator.eval(bad) }
        }
    }

    // type preservation
    "integer arithmetic stays int" {
        Evaluator.eval("2 + 2 * 3").shouldBeInstanceOf<BigInteger>()
    }
    "true division always yields float" {
        Evaluator.eval("4 / 2").shouldBeInstanceOf<Double>()
    }
    "int op float promotes to float" {
        Evaluator.eval("1 + 2.0").shouldBeInstanceOf<Double>()
    }
})
