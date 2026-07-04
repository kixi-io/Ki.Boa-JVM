package io.kixi.boa

import io.kixi.boa.expr.SyntaxError
import io.kixi.boa.expr.TypeError
import io.kixi.boa.expr.ValueError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * The `say` statement — KS's paren-free output, Pythonized.
 * One value expression, str()-rendered; lists are the multi-value idiom;
 * trailing color/bold/italic options add ANSI styling.
 */
class SaySpec : FunSpec({

    context("Values") {

        test("string literal") {
            runBoa("say \"hello world\"") shouldBe "hello world"
        }

        test("integer literal") {
            runBoa("say 42") shouldBe "42"
        }

        test("float literal") {
            runBoa("say 2.718") shouldBe "2.718"
        }

        test("boolean literals") {
            runBoa("""
                say True
                say False
            """.trimIndent()) shouldBe "True\nFalse"
        }

        test("None literal") {
            runBoa("say None") shouldBe "None"
        }

        test("expression value") {
            runBoa("say 2 + 3 * 4") shouldBe "14"
        }

        test("variable value") {
            runBoa("""
                x = 5
                say x
            """.trimIndent()) shouldBe "5"
        }

        test("str rendering, not repr — no quotes") {
            runBoa("say \"hi\"") shouldBe "hi"           // repr would be 'hi'
        }

        test("list is the multi-value idiom") {
            runBoa("say [1, 2, 3]") shouldBe "[1, 2, 3]"
        }

        test("tuple value") {
            runBoa("say (1, 2)") shouldBe "(1, 2)"
        }

        test("range literal value") {
            runBoa("say 1..3") shouldBe "range(1, 4)"
        }

        test("say output is printed, not echoed — None result stays silent") {
            // A say statement is not an expression statement: exactly one line out.
            runBoa("say \"once\"") shouldBe "once"
        }
    }

    context("Statement positions") {

        test("after a semicolon") {
            runBoa("x = 1; say x") shouldBe "1"
        }

        test("two says on one line") {
            runBoa("say 1; say 2") shouldBe "1\n2"
        }

        test("inside an indented block") {
            runBoa("""
                for i in 1..3:
                    say i
            """.trimIndent()) shouldBe "1\n2\n3"
        }

        test("inline suite") {
            runBoa("if True: say \"yes\"") shouldBe "yes"
        }

        test("inline when branch suite") {
            runBoa("""
                when 2:
                    1: say "one"
                    2: say "two"
                    else: say "other"
            """.trimIndent()) shouldBe "two"
        }
    }

    context("Options") {

        test("color") {
            runBoa("say \"alert\", color=\"red\"") shouldBe
                "\u001B[38;5;1malert\u001B[0m"
        }

        test("bold") {
            runBoa("say \"loud\", bold=True") shouldBe "\u001B[1mloud\u001B[0m"
        }

        test("italic") {
            runBoa("say \"slanted\", italic=True") shouldBe "\u001B[3mslanted\u001B[0m"
        }

        test("color + bold combine in order") {
            runBoa("say \"both\", color=\"red\", bold=True") shouldBe
                "\u001B[38;5;1;1mboth\u001B[0m"
        }

        test("falsy style options are no-ops") {
            runBoa("say \"plain\", bold=False, italic=0") shouldBe "plain"
        }

        test("color=None is a no-op") {
            runBoa("say \"plain\", color=None") shouldBe "plain"
        }

        test("options may be computed expressions") {
            runBoa("""
                c = "red"
                say "x", color=c, bold=1 < 2
            """.trimIndent()) shouldBe "\u001B[38;5;1;1mx\u001B[0m"
        }

        test("trailing comma allowed") {
            runBoa("say 1,") shouldBe "1"
        }

        test("unknown color raises ValueError") {
            val e = shouldThrow<ValueError> { runBoa("say \"x\", color=\"mauve\"") }
            e.detail shouldContain "unknown say color 'mauve'"
        }

        test("non-str color raises TypeError") {
            shouldThrow<TypeError> { runBoa("say \"x\", color=3") }
        }

        test("duplicate option raises SyntaxError") {
            val e = shouldThrow<SyntaxError> {
                runBoa("say \"x\", color=\"red\", color=\"blue\"")
            }
            e.detail shouldContain "duplicate say option 'color'"
        }

        test("second value raises SyntaxError pointing at the list idiom") {
            val e = shouldThrow<SyntaxError> { runBoa("say 1, 2") }
            e.detail shouldContain "single value"
        }

        test("value after an option raises SyntaxError") {
            shouldThrow<SyntaxError> { runBoa("say 1, bold=True, 2") }
        }
    }

    context("Soft keyword") {

        test("say remains a legal identifier") {
            runBoa("""
                say = 5
                say
            """.trimIndent()) shouldBe "5"
        }

        test("say statement wins over a shadowing variable (match-style trade-off)") {
            runBoa("""
                say = 5
                say 99
            """.trimIndent()) shouldBe "99"
        }

        test("annotated assignment to 'say' still parses") {
            runBoa("""
                say: int = 7
                say
            """.trimIndent()) shouldBe "7"
        }
    }

    context("Capability gating") {

        test("python mode rejects say with CPython's error") {
            val e = shouldThrow<SyntaxError> {
                runBoa("""
                    # boa: python
                    say 1
                """.trimIndent())
            }
            e.detail shouldBe "invalid syntax"
        }

        test("full mode restores say") {
            runBoa("""
                # boa: python
                x = 1
                # boa: full
                say x
            """.trimIndent()) shouldBe "1"
        }
    }

    context("Redirection") {

        test("sayOut sink receives output") {
            val interp = Interpreter()
            val captured = ArrayList<String>()
            interp.sayOut = { captured.add(it) }
            interp.exec("say \"routed\"") { }
            captured shouldBe listOf("routed")
        }
    }
})
