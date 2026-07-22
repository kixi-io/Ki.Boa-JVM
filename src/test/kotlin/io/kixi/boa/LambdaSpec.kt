package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.BoaFunction
import io.kixi.boa.expr.NameError
import io.kixi.boa.expr.SyntaxError
import io.kixi.boa.expr.TypeError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith

/**
 * `lambda` — CPython 3.12 semantics, no Boa extensions.
 *
 * A lambda desugars in the parser to a `FunctionDef` named `<lambda>` whose
 * body is a single `return`, so binding, closures, and error messages are the
 * `def` machinery verbatim. Cross-validation against live CPython lives in the
 * two cross-check suites replayed at the bottom (see `harness/oracle.py` /
 * `harness/gen_lambda_random.py` for regeneration).
 */
class LambdaSpec : FunSpec({

    fun runAll(vararg lines: String): List<String> {
        val interp = Interpreter()
        val out = ArrayList<String>()
        for (line in lines) interp.exec(line) { out.add(it) }
        return out
    }

    fun run1(vararg lines: String): String = runAll(*lines).last()

    // ── basics ──────────────────────────────────────────────────────────────

    test("call, immediate invocation, zero params") {
        run1("f = lambda x: x * 2", "f(21)") shouldBe "42"
        run1("(lambda: 5)()") shouldBe "5"
        run1("(lambda a, b: a + b)(2, 3)") shouldBe "5"
    }

    test("the value is an ordinary function") {
        run1("type(lambda: 0)") shouldBe "<class 'function'>"
        run1("isinstance(lambda: 0, int)") shouldBe "False"
        run1("bool(lambda: 0)") shouldBe "True"
        val f = Interpreter().evalExpr("lambda x: x")
        (f as BoaFunction).name shouldBe "<lambda>"
    }

    test("repr uses the <lambda> name") {
        run1("repr(lambda: 0)") shouldStartWith "'<function <lambda> at 0x"
    }

    // ── parameter machinery (shared with def) ──────────────────────────────

    test("defaults, keyword calls") {
        runAll(
            "f = lambda x, y=10: x + y",
            "f(1)", "f(1, 2)", "f(1, y=5)", "f(y=1, x=2)"
        ) shouldBe listOf("11", "3", "6", "3")
    }

    test("*args, **kwargs, keyword-only") {
        run1("f = lambda *a: a", "f(1, 2, 3)") shouldBe "(1, 2, 3)"
        run1("f = lambda **k: k", "f(a=1, b=2)") shouldBe "{'a': 1, 'b': 2}"
        run1("f = lambda a, *r, **k: (a, r, k)", "f(1, 2, x=9)") shouldBe
                "(1, (2,), {'x': 9})"
        run1("f = lambda a, *, b=100: a + b", "f(1, b=2)") shouldBe "3"
    }

    test("call-site unpacking") {
        run1("f = lambda a, b, c: a * 100 + b * 10 + c", "f(*[1, 2], 3)") shouldBe "123"
        run1("f = lambda a, b, c: a * 100 + b * 10 + c", "f(**{'a': 1, 'b': 2, 'c': 3})") shouldBe "123"
    }

    test("defaults are evaluated when the lambda expression evaluates") {
        // Same MAKE_FUNCTION timing as CPython: n is read at lambda-creation
        // time, not at call time.
        runAll(
            "n = 5", "f = lambda x=n: x", "n = 10",
            "f()", "g = lambda x=n: x", "g()"
        ) shouldBe listOf("5", "10")
        // ...which is what makes the default-capture loop idiom work:
        run1(
            "gs = []",
            "for i in range(3):\n    gs = gs + [lambda i=i: i]\n",
            "(gs[0](), gs[1](), gs[2]())"
        ) shouldBe "(0, 1, 2)"
        // Unknown names in a default fail at creation, like CPython.
        shouldThrow<NameError> { Interpreter().exec("f = lambda a, b=zz: b") }
            .render() shouldBe "NameError: name 'zz' is not defined"
    }

    // ── closures & scope ────────────────────────────────────────────────────

    test("closures capture the defining frame, read at call time") {
        run1(
            "def make(n):\n    return lambda x: x * n\n",
            "make(3)(7)"
        ) shouldBe "21"
        run1(
            "def late():\n    c = 10\n    get = lambda: c\n    c = 20\n    return get()\n",
            "late()"
        ) shouldBe "20"
    }

    test("currying and self-reference through a global name") {
        run1("add = lambda a: lambda b: a + b", "add(2)(3)") shouldBe "5"
        run1(
            "fact = lambda n: 1 if n < 2 else n * fact(n - 1)",
            "fact(10)"
        ) shouldBe "3628800"
    }

    // ── grammar placement (CPython's `test` level) ──────────────────────────

    test("conditional binds inside the body; testlist comma builds a tuple") {
        run1("(lambda x: x if x >= 0 else -x)(-3)") shouldBe "3"
        run1("t = lambda: 1, 2", "type(t)") shouldBe "<class 'tuple'>"
        run1("t = lambda: 1, 2", "(t[0](), t[1])") shouldBe "(1, 2)"
        run1("(lambda: 0 == 1)()") shouldBe "False"   // body is a full ternary/comparison
        run1("(lambda x: -x ** 2)(3)") shouldBe "-9"  // ** precedence inside the body
    }

    test("lambda is legal in return, arguments, defaults, and containers") {
        run1(
            "def pick(flag):\n    if flag:\n        return lambda: 'yes'\n    return lambda: 'no'\n",
            "(pick(True)(), pick(False)())"
        ) shouldBe "('yes', 'no')"
        run1("def f(g=lambda: 7):\n    return g()\n", "f()") shouldBe "7"
        run1("ops = {'sq': lambda x: x * x}", "ops['sq'](6)") shouldBe "36"
    }

    test("positions where CPython rejects lambda are rejected") {
        shouldThrow<SyntaxError> { Interpreter().exec("not lambda: 1") }
        shouldThrow<SyntaxError> { Interpreter().exec("1 + lambda: 1") }
        shouldThrow<SyntaxError> { Interpreter().exec("x = 1 if lambda: 1 else 2") }
    }

    test("parameter syntax errors match def's") {
        shouldThrow<SyntaxError> { Interpreter().exec("lambda *: 0") }
            .detail shouldBe "named arguments must follow bare *"
        shouldThrow<SyntaxError> { Interpreter().exec("lambda x, x: x") }
            .detail shouldBe "duplicate argument 'x' in function definition"
        shouldThrow<SyntaxError> { Interpreter().exec("lambda x=1, y: 0") }
            .detail shouldBe "parameter without a default follows parameter with a default"
        // Annotations are def-only: the first ':' terminates the params.
        shouldThrow<SyntaxError> { Interpreter().exec("f = lambda x: int: x") }
    }

    // ── binding errors carry the <lambda> name ──────────────────────────────

    test("arity and keyword errors are CPython 3.12 byte-exact") {
        fun err(vararg lines: String): String =
            shouldThrow<TypeError> { runAll(*lines) }.render()
        err("f = lambda x: x", "f(1, 2)") shouldBe
                "TypeError: <lambda>() takes 1 positional argument but 2 were given"
        err("f = lambda: 0", "f(1)") shouldBe
                "TypeError: <lambda>() takes 0 positional arguments but 1 was given"
        err("f = lambda x: x", "f(y=1)") shouldBe
                "TypeError: <lambda>() got an unexpected keyword argument 'y'"
        err("f = lambda a, b: a", "f(1)") shouldBe
                "TypeError: <lambda>() missing 1 required positional argument: 'b'"
        err("f = lambda *, a, b: a", "f()") shouldBe
                "TypeError: <lambda>() missing 2 required keyword-only arguments: 'a' and 'b'"
        err("f = lambda a: a", "f(1, a=2)") shouldBe
                "TypeError: <lambda>() got multiple values for argument 'a'"
    }

    // ── kwargs-merge errors now name the callee ─────────────────────────────
    // CPython 3.12 additionally prefixes user functions with the defining
    // module (__main__.f(), __main__.<lambda>()) — a documented deviation
    // until Boa has modules, which is why these stay out of the cross-check suites.

    test("** duplicate names the callee") {
        fun err(vararg lines: String): String =
            shouldThrow<TypeError> { runAll(*lines) }.render()
        err("def f(**kw): pass\n", "f(**{'a': 1}, **{'a': 2})") shouldBe
                "TypeError: f() got multiple values for keyword argument 'a'"
        err("def f(**kw): pass\n", "f(a=1, **{'a': 2})") shouldBe
                "TypeError: f() got multiple values for keyword argument 'a'"
        err("def f(**kw): pass\n", "f(**{'a': 1}, a=2)") shouldBe
                "TypeError: f() got multiple values for keyword argument 'a'"
        err("g = lambda **kw: 0", "g(**{'a': 1}, **{'a': 2})") shouldBe
                "TypeError: <lambda>() got multiple values for keyword argument 'a'"
        err("dict(**{'a': 1}, **{'a': 2})") shouldBe
                "TypeError: dict() got multiple values for keyword argument 'a'"
    }

    // ── Boa interplay ───────────────────────────────────────────────────────

    test("lambda bodies compose with Boa range literals under KI_SYNTAX") {
        run1("f = lambda n: 3 in 1..n", "f(5)") shouldBe "True"
        run1("f = lambda n: 3 in 1..n", "f(2)") shouldBe "False"
    }

    // ── CPython cross-check cross-check suites ───────────────────────────────────────

    fun load(name: String): String =
        javaClass.getResourceAsStream("/crosscheck/$name")!!.bufferedReader().readText()

    /** REPL-format replay — same semantics as CPythonCrossCheckSpec's. */
    fun boaReplOutput(casesText: String): String {
        val sb = StringBuilder()
        val cases = casesText.split("#===").map { it.trim('\n') }.filter { it.isNotBlank() }
        for ((i, case) in cases.withIndex()) {
            sb.append("=== case $i ===\n")
            val interp = Interpreter()
            val buffer = Input.Buffer()
            for (line in case.split("\n") + listOf("")) { // trailing blank flushes a block
                if (buffer.isEmpty && line.isBlank()) continue
                if (!buffer.push(line)) continue
                try {
                    capturingStdout(sb) { interp.exec(buffer.take()) { echo -> println(echo) } }
                } catch (e: SyntaxError) {
                    sb.append("${e.kind}: <syntax>\n")
                } catch (e: BoaError) {
                    sb.append(e.render()).append("\n")
                }
            }
        }
        return sb.toString()
    }

    test("lambda suites matches CPython 3.12") {
        boaReplOutput(load("lambda_cases.txt")) shouldBe load("lambda_expected.txt")
    }

    test("randomized lambda suites matches CPython 3.12") {
        boaReplOutput(load("lambda_random_cases.txt")) shouldBe load("lambda_random_expected.txt")
    }
})

/** Runs [block] with stdout redirected into [sink] (so `print(...)` is captured). */
private fun <T> capturingStdout(sink: StringBuilder, block: () -> T): T {
    val original = System.out
    val buffer = java.io.ByteArrayOutputStream()
    System.setOut(java.io.PrintStream(buffer, true, Charsets.UTF_8))
    try {
        return block()
    } finally {
        System.setOut(original)
        sink.append(buffer.toString(Charsets.UTF_8))
    }
}