package io.kixi.boa

import io.kixi.boa.expr.SyntaxError
import io.kixi.boa.expr.TypeError
import io.kixi.boa.expr.ValueError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Unpacking, as in Python 3.12: tuple and starred targets in `for`
 * statements, comprehension clauses and assignments, and `*` / `**` inside
 * displays. The behaviour is cross-checked against CPython by
 * `unpacking_cases.txt` ([CPythonCrossCheckSpec]); this spec pins the
 * SyntaxError messages, which the corpus compares by kind only, and the
 * scope rules a corpus line cannot show on its own.
 */
class UnpackingSpec : FunSpec({

    fun run(src: String): List<String> = Interpreter().execProgram(src)

    fun syntax(src: String): String = shouldThrow<SyntaxError> { run(src) }.detail

    test("for unpacks each item into its targets") {
        run("for well, conc in [('A1', 0.42), ('A2', 0.11)]:\n    well, conc") shouldBe
                listOf("('A1', 0.42)", "('A2', 0.11)")
        run("for i, (k, v) in enumerate({'a': 1}.items()):\n    i, k, v") shouldBe listOf("(0, 'a', 1)")
        run("for first, *rest in ['abc']:\n    first, rest") shouldBe listOf("('a', ['b', 'c'])")
    }

    test("a starred target takes what the others leave, as a list, possibly empty") {
        run("a, *b, c = 1, 2\nb") shouldBe listOf("[]")
        run("*a, b = range(4)\na") shouldBe listOf("[0, 1, 2]")
        shouldThrow<ValueError> { run("a, *b, c = [1]") }.render() shouldBe
                "ValueError: not enough values to unpack (expected at least 2, got 1)"
        shouldThrow<TypeError> { run("a, *b = 1") }.render() shouldBe
                "TypeError: cannot unpack non-iterable int object"
    }

    test("CPython's SyntaxErrors for starred expressions in the wrong place") {
        syntax("*a = [1]") shouldBe "starred assignment target must be in a list or tuple"
        syntax("for *a in [[1]]:\n    pass") shouldBe "starred assignment target must be in a list or tuple"
        syntax("a, *b, *c = [1, 2]") shouldBe "multiple starred expressions in assignment"
        syntax("x = *[1]") shouldBe "can't use starred expression here"
        syntax("*[1]") shouldBe "can't use starred expression here"
        syntax("(*[1])") shouldBe "cannot use starred expression here"
        syntax("[*a for a in [[1]]]") shouldBe "iterable unpacking cannot be used in comprehension"
        syntax("{**a for a in [{}]}") shouldBe "dict unpacking cannot be used in dict comprehension"
    }

    test("starred items in displays and returns") {
        run("[*range(2), *'ab']") shouldBe listOf("[0, 1, 'a', 'b']")
        run("def f(xs):\n    return *xs, 0\nf([1, 2])") shouldBe listOf("(1, 2, 0)")
        run("{**{'a': 1}, 'a': 2}") shouldBe listOf("{'a': 2}")
    }

    test("names bound by unpacking are local to the function that binds them") {
        // Before tuple targets counted as bindings, `n` resolved to a global here.
        run("n = 5\ndef h():\n    x = n\n    n, m = 1, 2\n    return x\ntry:\n    h()\nexcept UnboundLocalError as e:\n    str(e)") shouldBe
                listOf("\"cannot access local variable 'n' where it is not associated with a value\"")
    }

    test("the loop's targets stay bound after the loop, like a plain name") {
        run("for a, b in [(1, 2), (3, 4)]:\n    pass\na, b") shouldBe listOf("(3, 4)")
    }
})
