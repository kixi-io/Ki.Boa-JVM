package io.kixi.boa

import io.kixi.boa.expr.NameError
import io.kixi.boa.expr.SyntaxError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class CapabilitiesSpec : FunSpec({

    context("pragma parsing") {
        test("non-pragma comments are ignored") {
            Capabilities.parsePragma("# just a comment").shouldBeNull()
            Capabilities.parsePragma("x = 1  # boa-ish but not a pragma").shouldBeNull()
        }

        test("modes") {
            Capabilities.parsePragma("# boa: python")!!.isPythonSubset.shouldBeTrue()
            Capabilities.parsePragma("#boa:full")!!.has(BoaFeature.KI_TYPES).shouldBeTrue()
        }

        test("explicit feature list") {
            val c = Capabilities.parsePragma("# boa: ki_types")!!
            c.has(BoaFeature.KI_TYPES).shouldBeTrue()
            c.has(BoaFeature.TYPE_ENFORCEMENT).shouldBeFalse()
        }

        test("subtraction from full") {
            val c = Capabilities.parsePragma("# boa: full -type_enforcement")!!
            c.has(BoaFeature.KI_TYPES).shouldBeTrue()
            c.has(BoaFeature.TYPE_ENFORCEMENT).shouldBeFalse()
        }

        test("unknown features are rejected") {
            shouldThrow<SyntaxError> { Capabilities.parsePragma("# boa: warp_drive") }
        }
    }

    context("python subset semantics") {
        test("annotations are evaluated but not enforced") {
            val boa = Interpreter(Capabilities.PYTHON)
            boa.exec("x: int = 5")
            boa.exec("x = 'a string now'") // plain Python: fine
            boa.exec("x") shouldBe listOf("'a string now'")
        }

        test("bare annotation does not bind or constrain (like CPython)") {
            val boa = Interpreter(Capabilities.PYTHON)
            boa.exec("y: str")
            shouldThrow<NameError> { boa.exec("y") }
            boa.exec("y = 42") // no constraint recorded
            boa.exec("y") shouldBe listOf("42")
        }

        test("Ki names are withheld") {
            val e = shouldThrow<NameError> { Interpreter(Capabilities.PYTHON).exec("Dec('1')") }
            e.render() shouldBe "NameError: name 'Dec' is not defined"
        }
    }

    context("pragmas switch a running scope") {
        test("python → full restores Ki names and enforcement") {
            val boa = Interpreter()
            boa.exec("# boa: python")
            shouldThrow<NameError> { boa.exec("Dec('1')") }
            boa.exec("# boa: full")
            boa.exec("Dec('1') + 1") shouldBe listOf("Dec('2')")
        }

        test("a '# boa: python' file is simultaneously valid CPython") {
            // The pragma is an ordinary comment to CPython, so a constrained
            // file runs identically under both — the interop contract.
            val boa = Interpreter()
            val out = boa.execProgram(
                """
                # boa: python
                total = 0
                total += 2 ** 10
                total
                """.trimIndent()
            )
            out shouldBe listOf("1024")
        }
    }
})
