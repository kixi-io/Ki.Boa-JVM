package io.kixi.boa

import io.kixi.Measure
import io.kixi.boa.expr.NameError
import io.kixi.boa.expr.SyntaxError
import io.kixi.uom.Quantity
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kixi.uom.Unit as KiUnit

/**
 * The embedding API a host such as a spreadsheet builds on
 * (`docs/BoaUnits-design.md` section 6): parse once, run many times; public
 * keyword sets; Ki.Core values crossing the Kotlin seam unchanged.
 */
class EmbeddingSpec : FunSpec({

    context("BoaProgram: parse once, run many times") {
        test("a program runs in any number of fresh interpreters") {
            val program = BoaProgram.compile("def tax(x):\n    return x * 0.1\nrate = 3")
            repeat(3) {
                val boa = Interpreter()
                boa.execProgram(program) shouldBe emptyList()
                boa.evalExpr("tax(100) + rate") shouldBe 13.0
            }
        }

        test("echoes match running the source") {
            val src = "x = 2\nx * 21\nfor i in range(2):\n    i"
            Interpreter().execProgram(BoaProgram.compile(src)) shouldBe Interpreter().execProgram(src)
        }

        test("a syntax error anywhere surfaces at compile time, before anything runs") {
            shouldThrow<SyntaxError> { BoaProgram.compile("x = 1\ny = (") }
        }

        test("pragmas apply in order, at compile time and at run time") {
            val program = BoaProgram.compile("a = 5cm\n# boa: python\nb = 1")
            program.statements.size shouldBe 2
            val boa = Interpreter()
            boa.execProgram(program)
            boa.capabilities.isPythonSubset shouldBe true
            shouldThrow<SyntaxError> { BoaProgram.compile("# boa: python\na = 5cm") }
        }

        test("a program runs under the capabilities it was compiled with") {
            val program = BoaProgram.compile("d = Dec('1.5')")            // KI_TYPES: Dec is a builtin
            val boa = Interpreter(Capabilities.PYTHON)
            boa.execProgram(program)
            boa["d"] shouldBe java.math.BigDecimal("1.5")
            shouldThrow<NameError> {
                Interpreter(Capabilities.PYTHON).execProgram(BoaProgram.compile("Dec('1')", Capabilities.PYTHON))
            }
        }

        test("Interpreter.compile uses the interpreter's current capabilities") {
            val boa = Interpreter(Capabilities.PYTHON)
            shouldThrow<SyntaxError> { boa.compile("x = 5cm") }
            boa.compile("x = 5").capabilities.isPythonSubset shouldBe true
        }
    }

    context("keywords for hosts") {
        test("hard keywords include as; soft keywords stay legal names") {
            Boa.KEYWORDS shouldContainAll listOf("True", "None", "and", "as", "def", "lambda", "return")
            Boa.KEYWORDS shouldNotContain "when"
            Boa.SOFT_KEYWORDS shouldBe sortedSetOf("matches", "say", "when")
            Interpreter().execProgram("when = 5\nsay = 6\nmatches = 7\nwhen + say + matches") shouldBe listOf("18")
        }
    }

    context("Ki.Core values across the Kotlin seam") {
        test("a host quantity is a Boa quantity, and comes back as itself") {
            val boa = Interpreter()
            val q = Quantity(150, KiUnit.getUnit("mM")!!)
            boa["c"] = q
            boa.exec("n = c * 1ℓ")
            boa.getKotlin("n").shouldBeInstanceOf<Quantity<*>>()
            boa.evalExpr("n == 150mmol") shouldBe true
            boa.getKotlin("c") shouldBeSameInstanceAs q
        }

        test("evalExpr returns Ki.Core objects") {
            Interpreter().evalExpr("\$8.02 + \$6").shouldBeInstanceOf<Quantity<*>>()
            Interpreter().evalExpr("0.512±0.008").shouldBeInstanceOf<Measure>()
        }
    }
})
