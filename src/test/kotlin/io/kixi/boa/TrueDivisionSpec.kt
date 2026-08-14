package io.kixi.boa

import io.kixi.boa.expr.OverflowError
import io.kixi.boa.expr.ZeroDivisionError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Cross-check suite for `int / int` true division (review issue #3,
 * `Num.intTrueDiv`).
 *
 * Every expected value was probed against CPython 3.12.3, and the underlying
 * algorithm was brute-verified against CPython's native division over 400k
 * random operand pairs before porting. These transcripts pin the edges that
 * the old double-conversion path got wrong — quotients of operands past
 * 1e308, overflow detection, subnormal results, and the sign of zero — plus
 * the everyday cases that must not move.
 */
class TrueDivisionSpec : FunSpec({

    context("everyday quotients are unchanged") {
        val boa = Interpreter()
        test("small operands") {
            boa.exec("4 / 2") shouldBe listOf("2.0")
            boa.exec("7 / 3") shouldBe listOf("2.3333333333333335")
            boa.exec("-7 / 3") shouldBe listOf("-2.3333333333333335")
            boa.exec("True / 2") shouldBe listOf("0.5")
        }
    }

    context("operands beyond float range divide exactly") {
        val boa = Interpreter()
        test("huge over huge lands on the true quotient") {
            // Old path: inf / inf = nan.
            boa.exec("10 ** 400 / 10 ** 399") shouldBe listOf("10.0")
        }
        test("a representable quotient of a too-big numerator") {
            // Old path: inf.
            boa.exec("2 ** 1024 / 2") shouldBe listOf("8.98846567431158e+307")
        }
        test("ties round half to even") {
            boa.exec("(2 ** 53 + 1) / 2 ** 53") shouldBe listOf("1.0")
        }
    }

    context("overflow raises, matching CPython") {
        val boa = Interpreter()
        test("a quotient past the float range is an OverflowError") {
            shouldThrow<OverflowError> { boa.exec("2 ** 1024 / 1") }
                .render() shouldBe
                    "OverflowError: integer division result too large for a float"
            shouldThrow<OverflowError> { boa.exec("10 ** 400 / 2") }
                .render() shouldBe
                    "OverflowError: integer division result too large for a float"
        }
    }

    context("tiny quotients underflow gradually") {
        val boa = Interpreter()
        test("subnormal results are correctly rounded") {
            boa.exec("1 / 10 ** 309") shouldBe listOf("1e-309")
        }
        test("full underflow keeps the sign of zero") {
            boa.exec("1 / 10 ** 1000") shouldBe listOf("0.0")
            boa.exec("-1 / 10 ** 1000") shouldBe listOf("-0.0")
        }
    }

    context("division by zero messages are preserved") {
        val boa = Interpreter()
        test("int, huge int, and float dividends") {
            shouldThrow<ZeroDivisionError> { boa.exec("1 / 0") }
                .render() shouldBe "ZeroDivisionError: division by zero"
            shouldThrow<ZeroDivisionError> { boa.exec("10 ** 400 / 0") }
                .render() shouldBe "ZeroDivisionError: division by zero"
            shouldThrow<ZeroDivisionError> { boa.exec("1.0 / 0") }
                .render() shouldBe "ZeroDivisionError: float division by zero"
        }
    }
})