package io.kixi.boa

import io.kixi.boa.expr.NameError
import io.kixi.boa.expr.TypeError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.math.BigInteger

class VariablesAndTypingSpec : FunSpec({

    test("plain assignment and reassignment") {
        val boa = Interpreter()
        boa.exec("x = 5")
        boa.exec("x = x * 10")
        boa.exec("x") shouldBe listOf("50")
    }

    test("chained assignment") {
        val boa = Interpreter()
        boa.exec("a = b = 7")
        boa.exec("a + b") shouldBe listOf("14")
    }

    test("augmented assignment on names and subscripts") {
        val boa = Interpreter()
        boa.exec("x = 3; x += 4; x **= 2")
        boa.exec("x") shouldBe listOf("49")
        boa.exec("d = {'n': 1}; d['n'] += 10")
        boa.exec("d['n']") shouldBe listOf("11")
        boa.exec("lst = [1, 2]; lst[0] -= 5")
        boa.exec("lst") shouldBe listOf("[-4, 2]")
    }

    test("unknown names raise Python's NameError") {
        val e = shouldThrow<NameError> { Interpreter().exec("missing + 1") }
        e.render() shouldBe "NameError: name 'missing' is not defined"
    }

    context("annotation enforcement (full Boa mode)") {

        test("matching annotated assignment binds and echoes normally") {
            val boa = Interpreter()
            boa.exec("x: int = 10")
            boa.exec("x") shouldBe listOf("10")
        }

        test("initial value must satisfy the annotation") {
            val e = shouldThrow<TypeError> { Interpreter().exec("y: str = 42") }
            e.render() shouldBe "TypeError: can't assign value of type 'int' to variable 'y: str'"
        }

        test("the constraint persists across later assignments") {
            val boa = Interpreter()
            boa.exec("x: int = 5")
            boa.exec("x = 7") // fine
            val e = shouldThrow<TypeError> { boa.exec("x = 'oops'") }
            e.render() shouldBe "TypeError: can't assign value of type 'str' to variable 'x: int'"
        }

        test("bool satisfies an int annotation (isinstance semantics)") {
            val boa = Interpreter()
            boa.exec("b: int = True")
            boa.exec("b") shouldBe listOf("True")
        }

        test("int satisfies a float annotation (PEP 484's numeric tower) and stays an int") {
            val boa = Interpreter()
            boa.exec("f: float = 1")
            boa.exec("f, type(f).__name__, isinstance(f, float)") shouldBe listOf("(1, 'int', False)")
            shouldThrow<TypeError> { boa.exec("f = '1.0'") }
        }

        test("bare annotation declares the constraint without binding") {
            val boa = Interpreter()
            boa.exec("n: int")
            shouldThrow<NameError> { boa.exec("n") }         // like Python
            shouldThrow<TypeError> { boa.exec("n = 'no'") }  // unlike Python: constraint is live
            boa.exec("n = 3")
            boa.exec("n") shouldBe listOf("3")
        }

        test("container annotations") {
            val boa = Interpreter()
            boa.exec("xs: list = [1, 2]")
            boa.exec("t: tuple = (1,)")
            boa.exec("d: dict = {}")
            boa.exec("s: set = {1}")
            shouldThrow<TypeError> { boa.exec("xs = (1, 2)") }
        }

        test("Ki Dec as an annotation") {
            val boa = Interpreter()
            boa.exec("price: Dec = Dec('19.99')")
            boa.exec("price * 3") shouldBe listOf("Dec('59.97')")
            shouldThrow<TypeError> { boa.exec("price = 19.99") } // float is not a Dec
        }

        test("a Dec's str is the number; its repr names the type") {
            // As Python's str(Decimal('1.50')) is '1.50'. The plain form, as the repr writes it.
            val boa = Interpreter()
            boa.exec("p = Dec('1.50')")
            boa.exec("str(p), repr(p), f'{p} mL', str([p])") shouldBe
                listOf("('1.50', \"Dec('1.50')\", '1.50 mL', \"[Dec('1.50')]\")")
            boa.exec("str(Dec('1E+3')), str(Dec('1e-7'))") shouldBe listOf("('1000', '0.0000001')")
        }
    }

    test("Kotlin interop: set, compute, get") {
        val boa = Interpreter()
        boa["radius"] = 3                       // Kotlin Int → Boa int
        boa.exec("area = 3.14159 * radius ** 2")
        boa.getKotlin("area") shouldBe 28.27431
        boa["big"] = BigInteger.TWO.pow(100)
        boa.exec("big += 1")
        boa.getKotlin("big") shouldBe BigInteger.TWO.pow(100).add(BigInteger.ONE)
        boa["price"] = BigDecimal("19.99")      // BigDecimal ↔ Dec
        boa.evalExpr("price * 2") shouldBe BigDecimal("39.98")
    }

    test("Kotlin interop: containers round-trip") {
        val boa = Interpreter()
        boa["tags"] = listOf("a", "b")
        boa.exec("tags += ['c']")
        boa.getKotlin("tags") shouldBe listOf("a", "b", "c")
        boa["point"] = Pair(1, 2)               // Pair → tuple
        boa.exec("swapped = point[1], point[0]")
        boa.getKotlin("swapped") shouldBe listOf(2L, 1L)
        boa["scores"] = mapOf("alice" to 10)
        boa.exec("scores['bob'] = 7")
        boa.getKotlin("scores") shouldBe linkedMapOf<Any?, Any?>("alice" to 10L, "bob" to 7L)
    }
})