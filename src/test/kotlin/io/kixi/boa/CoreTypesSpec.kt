package io.kixi.boa

import io.kixi.boa.expr.*
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.math.BigInteger

/**
 * Curated behavioral tests for the core Python types. The heavy lifting is in
 * [CPythonCrossCheckSpec] (700+ CPython-validated lines); these tests pin the
 * behaviors we most care about with readable names, plus the error surface.
 */
class CoreTypesSpec : FunSpec({

    fun echo(src: String): List<String> = Interpreter().execProgram(src.trimIndent())

    test("numeric cross-type equality and hashing") {
        echo("1 == 1.0 == True") shouldBe listOf("True")
        echo("hash(1) == hash(1.0) == hash(True)") shouldBe listOf("True")
        echo("d = {1: 'a'}\nd[1.0] = 'b'\nd") shouldBe listOf("{1: 'b'}")
        echo("{1, 1.0, True}") shouldBe listOf("{1}")
    }

    test("bool is an int in arithmetic but a bool in bitwise ops") {
        echo("True + True") shouldBe listOf("2")
        echo("True * 3") shouldBe listOf("3")
        echo("True | False") shouldBe listOf("True")
        echo("True | 2") shouldBe listOf("3")
    }

    test("str repr chooses quotes like CPython") {
        echo("'it\\'s'") shouldBe listOf("\"it's\"")
        echo("'plain'") shouldBe listOf("'plain'")
        echo("'a\\nb'") shouldBe listOf("'a\\nb'")
    }

    test("sequence semantics") {
        echo("[1, 2] + [3]") shouldBe listOf("[1, 2, 3]")
        echo("(1,) * 3") shouldBe listOf("(1, 1, 1)")
        echo("'abcdef'[::-1]") shouldBe listOf("'fedcba'")
        echo("[1, 2, 3][1:]") shouldBe listOf("[2, 3]")
        echo("(1,)") shouldBe listOf("(1,)")
        echo("1, 2") shouldBe listOf("(1, 2)")
    }

    test("dict and set algebra") {
        echo("{'x': 1} | {'y': 2}") shouldBe listOf("{'x': 1, 'y': 2}")
        echo("{1, 2} & {2, 3}") shouldBe listOf("{2}")
        echo("{1, 2} ^ {2, 3}") shouldBe listOf("{1, 3}")
        echo("{1} <= {1, 2} < {1, 2, 3}") shouldBe listOf("True")
    }

    test("chained comparisons short-circuit") {
        echo("1 < 2 < 3") shouldBe listOf("True")
        echo("3 > 2 > 2") shouldBe listOf("False")
    }

    test("and/or return operands, not bools") {
        echo("0 or 'default'") shouldBe listOf("'default'")
        echo("1 and 2") shouldBe listOf("2")
        echo("None and 5") shouldBe listOf() // None is not echoed, like a REPL
    }

    test("conditional expressions") {
        echo("'big' if 5 > 3 else 'small'") shouldBe listOf("'big'")
    }

    test("type() and isinstance()") {
        echo("type(1)") shouldBe listOf("<class 'int'>")
        echo("type(None)") shouldBe listOf("<class 'NoneType'>")
        echo("isinstance(True, int)") shouldBe listOf("True")
        echo("isinstance(1, (str, int))") shouldBe listOf("True")
    }

    context("standard errors carry CPython 3.12 messages") {
        fun err(src: String): String =
            shouldThrow<BoaError> { Interpreter().execProgram(src) }.render()

        test("TypeError") {
            err("'a' + 1") shouldBe "TypeError: can only concatenate str (not \"int\") to str"
            err("1 + 'a'") shouldBe "TypeError: unsupported operand type(s) for +: 'int' and 'str'"
            err("1 < 'a'") shouldBe "TypeError: '<' not supported between instances of 'int' and 'str'"
            err("{[1]: 2}") shouldBe "TypeError: unhashable type: 'list'"
            err("1 in 2") shouldBe "TypeError: argument of type 'int' is not iterable"
            err("5()") shouldBe "TypeError: 'int' object is not callable"
            err("None[0]") shouldBe "TypeError: 'NoneType' object is not subscriptable"
            err("-'a'") shouldBe "TypeError: bad operand type for unary -: 'str'"
            err("(1,)[0] = 5") shouldBe "TypeError: 'tuple' object does not support item assignment"
        }

        test("ValueError") {
            err("int('abc')") shouldBe "ValueError: invalid literal for int() with base 10: 'abc'"
            err("float('abc')") shouldBe "ValueError: could not convert string to float: 'abc'"
            err("1 << -1") shouldBe "ValueError: negative shift count"
            err("[1][::0]") shouldBe "ValueError: slice step cannot be zero"
        }

        test("IndexError / KeyError") {
            err("[1, 2][5]") shouldBe "IndexError: list index out of range"
            err("'abc'[5]") shouldBe "IndexError: string index out of range"
            err("{'a': 1}['z']") shouldBe "KeyError: 'z'"
            err("{}[(1, 2)]") shouldBe "KeyError: (1, 2)"
        }

        test("OverflowError / ZeroDivisionError") {
            err("float(10 ** 400)") shouldBe "OverflowError: int too large to convert to float"
            err("int(float('inf'))") shouldBe "OverflowError: cannot convert float infinity to integer"
            err("1 / 0") shouldBe "ZeroDivisionError: division by zero"
            err("1.0 % 0") shouldBe "ZeroDivisionError: float modulo"
        }
    }

    test("original expression API still works") {
        Evaluator.eval("2 ** 10 // 3") shouldBe BigInteger.valueOf(341)
        Evaluator.evalToString("1 / 3") shouldBe "0.3333333333333333"
    }
})
