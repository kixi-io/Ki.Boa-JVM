package io.kixi.boa

import io.kixi.boa.expr.BoaGenerator
import io.kixi.boa.expr.SyntaxError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf

/**
 * Generators: `yield`, `yield from`, the generator protocol and generator
 * expressions. Behaviour is cross-checked against CPython by
 * `generators_cases.txt` ([CPythonCrossCheckSpec]); this spec pins the
 * SyntaxError messages (the corpus compares SyntaxErrors by kind only),
 * Boa's one documented limit on where `yield` may stand, and what a host
 * sees.
 */
class GeneratorsSpec : FunSpec({

    fun run(src: String): List<String> = Interpreter().execProgram(src)

    fun syntax(src: String): String = shouldThrow<SyntaxError> { run(src) }.detail

    test("a function with yield anywhere in its body is a generator; one in a nested def is not") {
        run("def f():\n    if False:\n        yield\ntype(f()).__name__") shouldBe listOf("'generator'")
        run("def f():\n    def g():\n        yield 1\n    return 5\nf()") shouldBe listOf("5")
        run("class Plate:\n    def wells(self):\n        yield 'A1'\nlist(Plate().wells())") shouldBe listOf("['A1']")
    }

    test("CPython's SyntaxErrors") {
        syntax("yield 1") shouldBe "'yield' outside function"
        syntax("class C:\n    yield 1") shouldBe "'yield' outside function"
        syntax("sum(x for x in [1], 2)") shouldBe "Generator expression must be parenthesized"
        syntax("sum(1, x for x in [1])") shouldBe "Generator expression must be parenthesized"
        syntax("sorted(x for x in [1], key=len)") shouldBe "Generator expression must be parenthesized"
        syntax("(*a for a in [[1]])") shouldBe "iterable unpacking cannot be used in comprehension"
    }

    test("yield stands as a statement or an assignment's whole value; elsewhere a clear SyntaxError") {
        run("def g():\n    got = yield 1\n    yield got\nx = g()\nnext(x), x.send('s')") shouldBe listOf("(1, 's')")
        run("def g():\n    got = (yield 1)\n    yield got\nx = g()\nnext(x), x.send('t')") shouldBe listOf("(1, 't')")
        run("def g():\n    a, b = yield\n    yield a + b\nx = g()\nnext(x)\nx.send((2, 3))") shouldBe listOf("5")
        for (src in listOf(
            "def g():\n    print((yield 1))",
            "def g():\n    x = (yield 1) + 1",
            "def g():\n    return (yield)",
            "def g():\n    x += yield 1",
            "def g():\n    f(yield)",
        )) syntax(src) shouldStartWith "Boa takes 'yield' as a statement or as the whole value of an assignment"
        syntax("def g():\n    x = when 1:\n        1:\n            yield 2\n        else: 3") shouldStartWith
                "Boa can't pause at a 'yield' inside a when expression"
    }

    test("a generator expression is lazy: nothing runs until a value is asked for") {
        run("calls = []\ng = (calls.append(x) for x in range(3))\ncalls") shouldBe listOf("[]")
        run("calls = []\ng = (calls.append(x) for x in range(3))\nnext(g)\ncalls") shouldBe listOf("[0]")
        // The outermost iterable is evaluated where the expression is written.
        run("def src():\n    print('src')\n    return [1]\ng = (x for x in src())\n'made'") shouldBe listOf("'made'")
    }

    test("a long generator expression runs without growing the stack") {
        run("sum(x for x in range(200000))") shouldBe listOf("19999900000")
        run("def nat():\n    n = 0\n    while True:\n        yield n\n        n += 1\nnext(x for x in nat() if x > 100000)") shouldBe
                listOf("100001")
    }

    test("recursive generators and yield from keep CPython's results") {
        run(
            """
            def walk(tree):
                for node in tree:
                    if isinstance(node, list):
                        yield from walk(node)
                    else:
                        yield node
            list(walk([1, [2, [3, 4]], 5]))
            """.trimIndent()
        ) shouldBe listOf("[1, 2, 3, 4, 5]")
    }

    test("a host can iterate a generator after the script that made it has finished") {
        val interp = Interpreter()
        interp.execProgram("def squares(n):\n    for i in range(n):\n        yield i * i\ng = squares(4)")
        val g = interp["g"]
        g.shouldBeInstanceOf<BoaGenerator>()
        g.asSequence().map { Interop.toKotlin(it) }.toList() shouldBe listOf(0L, 1L, 4L, 9L)
    }

    test("gi_running, __name__ and __qualname__") {
        run("def g():\n    yield me.gi_running\nme = g()\nnext(me), me.gi_running") shouldBe listOf("(True, False)")
        run("class C:\n    def g(self):\n        yield\nx = C().g()\nx.__name__, x.__qualname__") shouldBe
                listOf("('g', 'C.g')")
    }
})
