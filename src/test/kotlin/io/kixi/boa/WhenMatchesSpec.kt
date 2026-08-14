package io.kixi.boa

import io.kixi.boa.expr.TypeError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Cross-check suite for the `matches` matcher's fall-through semantics
 * (review issue #5, `Evaluator.regexMatch`).
 *
 * A non-str *subject* doesn't match a `matches` branch — the branch falls
 * through, enabling heterogeneous `when` dispatch, mirroring how a Python
 * `match` pattern or Kotlin `when` branch that can't apply simply doesn't,
 * and agreeing with `BoaRule.constraintHolds` on the rule side. A non-str
 * *pattern* stays a loud TypeError: that's a coding error in the branch, not
 * a dispatch miss. `matches` is a Boa extension, so these are Boa-defined
 * semantics — pinned by design decision rather than a CPython oracle.
 *
 * Grammar note these transcripts respect: in `when`, `else` is a *branch
 * inside the indented block*, not a column-0 clause like `if`/`else`.
 */
class WhenMatchesSpec : FunSpec({

    fun run(src: String): List<String> = Interpreter().execProgram(src)

    context("non-str subjects fall through") {
        test("heterogeneous dispatch reaches the right branch per subject type") {
            val program = """
                def kind(x):
                    y = when x:
                        matches r"\d+": 'digits'
                        is int: 'number'
                        else: 'other'
                    return y
                kind(42)
                kind('123')
                kind('abc')
                kind(None)
            """.trimIndent()
            run(program) shouldBe listOf("'number'", "'digits'", "'other'", "'other'")
        }
        test("an unmatched non-str subject lands in else, not in an error") {
            run(
                """
                when 3.5:
                    matches r"x": 'pattern'
                    else: 'fell through'
                """.trimIndent()
            ) shouldBe listOf("'fell through'")
        }
        test("a statement when with no else may match nothing and do nothing") {
            run(
                """
                when 42:
                    matches r"\d+": 'digits'
                'after'
                """.trimIndent()
            ) shouldBe listOf("'after'")
        }
    }

    context("str subjects still match normally") {
        test("full-match semantics are unchanged") {
            run(
                """
                when '2026':
                    matches r"\d+": 'digits'
                    else: 'other'
                """.trimIndent()
            ) shouldBe listOf("'digits'")
            run(
                """
                when '20 26':
                    matches r"\d+": 'digits'
                    else: 'other'
                """.trimIndent()
            ) shouldBe listOf("'other'")
        }
    }

    context("non-str patterns stay loud") {
        test("a non-str pattern is a TypeError even when the subject is non-str") {
            shouldThrow<TypeError> {
                run(
                    """
                    when 42:
                        matches 5: 'never'
                        else: 'unreached'
                    """.trimIndent()
                )
            }.render() shouldBe "TypeError: 'matches' pattern must be str, not 'int'"
        }
    }
})