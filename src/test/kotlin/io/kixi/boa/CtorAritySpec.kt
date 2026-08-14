package io.kixi.boa

import io.kixi.boa.expr.TypeError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Cross-check suite for bare type constructor arity (review issue #4,
 * `Builtins.atMostOne`).
 *
 * Extra positional arguments used to be silently ignored — `bool(1, 2)` was
 * `False`, `float(1, 2)` was `1.0`, `list([1], [2])` was `[1]` — a
 * wrong-answer class rather than a crash class. Every CPython-counterpart
 * message below was probed against CPython 3.12.3 and is byte-exact; the
 * `Dec` message is Boa-defined, following the same shape since `Dec` mirrors
 * `float`'s constructor.
 */
class CtorAritySpec : FunSpec({

    fun Interpreter.err(src: String): String =
        shouldThrow<TypeError> { exec(src) }.render()

    context("extra positional arguments raise, matching CPython") {
        val boa = Interpreter()
        test("single-argument constructors") {
            boa.err("bool(1, 2)") shouldBe "TypeError: bool expected at most 1 argument, got 2"
            boa.err("float(1, 2)") shouldBe "TypeError: float expected at most 1 argument, got 2"
            boa.err("list([1], [2])") shouldBe "TypeError: list expected at most 1 argument, got 2"
            boa.err("set([1], [2])") shouldBe "TypeError: set expected at most 1 argument, got 2"
            boa.err("tuple([1], [2])") shouldBe "TypeError: tuple expected at most 1 argument, got 2"
        }
        test("Dec follows the same shape (Boa-defined message)") {
            boa.err("Dec('1', '2')") shouldBe "TypeError: Dec expected at most 1 argument, got 2"
        }
        test("int and str keep their own already-exact wording") {
            boa.err("int(1, 2, 3)") shouldBe "TypeError: int() takes at most 2 arguments (3 given)"
            boa.err("str(1, 2, 3, 4)") shouldBe "TypeError: str() takes at most 3 arguments (4 given)"
        }
    }

    context("legitimate forms are unchanged") {
        val boa = Interpreter()
        test("zero-argument constructors") {
            boa.exec("bool()") shouldBe listOf("False")
            boa.exec("float()") shouldBe listOf("0.0")
            boa.exec("list()") shouldBe listOf("[]")
            boa.exec("tuple()") shouldBe listOf("()")
            boa.exec("set()") shouldBe listOf("set()")
        }
        test("one-argument constructors") {
            boa.exec("bool(0)") shouldBe listOf("False")
            boa.exec("bool('x')") shouldBe listOf("True")
            boa.exec("float(3)") shouldBe listOf("3.0")
            boa.exec("list('ab')") shouldBe listOf("['a', 'b']")
            boa.exec("tuple([1, 2])") shouldBe listOf("(1, 2)")
            boa.exec("int('ff', 16)") shouldBe listOf("255")
        }
    }
})