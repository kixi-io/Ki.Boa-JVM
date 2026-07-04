package io.kixi.boa

import io.kixi.boa.expr.TypeError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Pins Python's *in-place* augmented-assignment semantics for lists, found via
 * benchmarking: `lst += x` dispatches to `__iadd__` in Python, which mutates
 * the existing list (observable through aliases, O(1) amortized per element)
 * and accepts any iterable — unlike binary `+`, which requires a list and
 * builds a new one. Same story for `lst *= n`.
 */
class AugAssignInPlaceSpec : FunSpec({

    fun run(src: String): List<String> = Interpreter().execProgram(src)

    test("list += mutates in place, observably through aliases") {
        run(
            """
            a = [1]
            b = a
            b += [2]
            a
            a is b
            """.trimIndent()
        ) shouldBe listOf("[1, 2]", "True")
    }

    test("list += accepts any iterable (extend), unlike binary +") {
        run("lst = [1]\nlst += (2, 3)\nlst += 'ab'\nlst += range(2)\nlst") shouldBe
            listOf("[1, 2, 3, 'a', 'b', 0, 1]")
        shouldThrow<TypeError> { run("[1] + (2, 3)") }
        shouldThrow<TypeError> { run("lst = [1]\nlst += 5") }
    }

    test("list *= repeats in place; zero or negative clears") {
        run(
            """
            a = [1, 2]
            b = a
            b *= 3
            a
            b *= 0
            a
            """.trimIndent()
        ) shouldBe listOf("[1, 2, 1, 2, 1, 2]", "[]")
    }

    test("building a list with += in a loop is linear, not quadratic") {
        // 200k appends complete in bounded time only with in-place extend.
        run(
            """
            out = []
            for i in range(200000):
                out += [i]
            len(out)
            out[199999]
            """.trimIndent()
        ) shouldBe listOf("200000", "199999")
    }

    test("+= on immutable types still rebinds (strings, tuples, numbers)") {
        run("s = 'a'\nt = s\ns += 'b'\nt\ns") shouldBe listOf("'a'", "'ab'")
        run("a = (1,)\nb = a\na += (2,)\nb\na") shouldBe listOf("(1,)", "(1, 2)")
    }
})
