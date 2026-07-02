package io.kixi.boa

import io.kixi.boa.expr.IndentationError
import io.kixi.boa.expr.SyntaxError
import io.kixi.boa.expr.TypeError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Curated tests for flow control: `if`/`elif`/`else`, `while` and `for` (with
 * `else` clauses), `break`/`continue`/`pass`, the `range` type, indentation
 * diagnostics, and the shared input machinery ([Input]). The bulk of behavioral
 * parity is covered by the CPython cross-check batteries; these tests pin the
 * design decisions and error surfaces directly.
 */
class FlowControlSpec : FunSpec({

    fun run(src: String): List<String> = Interpreter().execProgram(src)

    // ── branching ───────────────────────────────────────────────────────────

    test("if / elif / else selects the first true branch") {
        run(
            """
            x = 7
            if x > 10:
                'big'
            elif x > 5:
                'medium'
            else:
                'small'
            """.trimIndent()
        ) shouldBe listOf("'medium'")
    }

    test("inline suites execute like their block forms") {
        run("if 2 > 1: 'yes'") shouldBe listOf("'yes'")
        run("x = 0\nif x: 'no'\nelse: 'yes'") shouldBe listOf("'yes'")
    }

    test("nested compound statements are rejected in inline suites, per Python") {
        shouldThrow<SyntaxError> { run("if True: if True: 1") }
    }

    // ── loops ───────────────────────────────────────────────────────────────

    test("while loop with break skips the else clause") {
        run(
            """
            n = 0
            while True:
                n += 1
                if n == 3:
                    break
            else:
                'unreachable'
            n
            """.trimIndent()
        ) shouldBe listOf("3")
    }

    test("loop else runs when a loop finishes without break") {
        run(
            """
            for ch in 'abc':
                pass
            else:
                'exhausted'
            """.trimIndent()
        ) shouldBe listOf("'exhausted'")
    }

    test("continue skips to the next iteration") {
        run(
            """
            acc = 0
            for i in range(6):
                if i % 2 == 0:
                    continue
                acc += i
            acc
            """.trimIndent()
        ) shouldBe listOf("9")
    }

    test("break only exits the innermost loop") {
        run(
            """
            out = []
            for i in range(3):
                for j in range(3):
                    if j > i:
                        break
                    out += [(i, j)]
            len(out)
            """.trimIndent()
        ) shouldBe listOf("6")
    }

    test("the loop variable persists after the loop, like Python") {
        run("for i in range(4):\n    pass\ni") shouldBe listOf("3")
    }

    test("break / continue outside a loop fail at parse time with CPython's messages") {
        shouldThrow<SyntaxError> { run("break") }.detailShouldBe("'break' outside loop")
        shouldThrow<SyntaxError> { run("continue") }
            .detailShouldBe("'continue' not properly in loop")
        // A loop's else clause is outside the loop for break purposes.
        shouldThrow<SyntaxError> {
            run("for i in range(2):\n    pass\nelse:\n    break")
        }.detailShouldBe("'break' outside loop")
    }

    test("tuple targets in for loops are a flagged deferral") {
        shouldThrow<SyntaxError> { run("for a, b in [(1, 2)]:\n    pass") }
            .detailShouldBe("Boa does not yet support tuple targets in 'for' (planned)")
    }

    test("iterating a non-iterable raises CPython's TypeError") {
        shouldThrow<TypeError> { run("for x in 5:\n    pass") }
            .messageShouldEndWith("'int' object is not iterable")
    }

    // ── annotations meet loops (Boa-specific) ───────────────────────────────

    test("annotated loop variables are enforced on every iteration in full mode") {
        run("i: int = 0\nfor i in [1, 2, 3]:\n    pass\ni") shouldBe listOf("3")
        shouldThrow<TypeError> { run("i: int = 0\nfor i in ['a']:\n    pass") }
            .messageShouldEndWith(
                "cannot assign value of type 'str' to variable 'i: int'"
            )
    }

    // ── indentation diagnostics ─────────────────────────────────────────────

    test("IndentationError kinds match CPython's taxonomy") {
        shouldThrow<IndentationError> { run("if True:\nx = 1") }
        shouldThrow<IndentationError> { run("  x = 1") }
            .detailShouldBe("unexpected indent")
        shouldThrow<IndentationError> { run("if True:\n        a = 1\n    b = 2") }
            .detailShouldBe("unindent does not match any outer indentation level")
    }

    test("blank and comment-only lines never affect block structure") {
        run(
            "total = 0\nfor i in range(3):\n\n    # a comment\n    total += i\ntotal"
        ) shouldBe listOf("3")
    }

    // ── range ───────────────────────────────────────────────────────────────

    test("range equality and hash follow CPython's sequence semantics") {
        run("range(0) == range(2, 2, 3)") shouldBe listOf("True")
        run("range(0, 4, 4) == range(0, 2, 17)") shouldBe listOf("True")
        run("range(0, 5, 1) == range(0, 5, 2)") shouldBe listOf("False")
        run("range(3) == [0, 1, 2]") shouldBe listOf("False")
        run("hash(range(5)) == hash(range(0, 5, 1))") shouldBe listOf("True")
    }

    test("slicing a range yields a range") {
        run("range(10)[::-1]") shouldBe listOf("range(9, -1, -1)")
        run("range(1, 20, 3)[1:4]") shouldBe listOf("range(4, 13, 3)")
    }

    test("range is lazy: huge ranges support len, membership and indexing") {
        run("len(range(10 ** 12))") shouldBe listOf("1000000000000")
        run("10 ** 11 in range(0, 10 ** 12, 7)") shouldBe listOf("False")
        run("range(10 ** 12)[-1]") shouldBe listOf("999999999999")
    }

    test("range membership is equality-based, so integral floats match") {
        run("5.0 in range(10)") shouldBe listOf("True")
        run("5.5 in range(10)") shouldBe listOf("False")
        run("'a' in range(10)") shouldBe listOf("False")
    }

    // ── input machinery ─────────────────────────────────────────────────────

    test("Input.Buffer holds compound statements open until a blank line") {
        val b = Input.Buffer()
        b.push("for i in range(3):") shouldBe false
        b.push("    i") shouldBe false
        b.push("") shouldBe true
        Interpreter().exec(b.take()) shouldBe listOf("0", "1", "2")
    }

    test("Input.Buffer treats inline compounds like the CPython REPL (blank line ends them)") {
        val b = Input.Buffer()
        b.push("if True: 1") shouldBe false
        b.push("") shouldBe true
    }

    test("Input.Buffer joins bracketed lines") {
        val b = Input.Buffer()
        b.push("x = [1,") shouldBe false
        b.push("2]") shouldBe true
        Interpreter().exec(b.take())
    }

    test("Input.fileChunks keeps elif/else and interior comments with their statement") {
        Input.fileChunks(
            listOf("if x:", "    1", "# note", "    2", "else:", "    3", "y = 4")
        ) shouldBe listOf("if x:\n    1\n# note\n    2\nelse:\n    3", "y = 4")
    }

    test("Input.fileChunks isolates top-level comments so pragmas can apply between statements") {
        Input.fileChunks(
            listOf("x = 1", "# boa: python", "y = 2")
        ) shouldBe listOf("x = 1", "# boa: python", "y = 2")
    }
})

private fun SyntaxError.detailShouldBe(expected: String) {
    detail shouldBe expected
}

private fun TypeError.messageShouldEndWith(expected: String) {
    render() shouldBe "TypeError: $expected"
}
