package io.kixi.boa

import io.kixi.boa.expr.NameError
import io.kixi.boa.expr.SyntaxError
import io.kixi.boa.expr.TypeError
import io.kixi.boa.expr.UnboundLocalError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * List, set and dict comprehensions — CPython 3.12 semantics via the parser's
 * desugar to an immediately-invoked hidden function (`<listcomp>` /
 * `<setcomp>` / `<dictcomp>`), the model CPython itself compiles to. No new
 * runtime machinery exists for comprehensions, which is the point: every pin
 * here exercises scoping, closures and call semantics the function specs
 * already verify, composed by the parser.

 * One documented Boa refinement appears below: set display order is insertion
 * order (deterministic), where CPython's is hash-dependent. Expected *reprs*
 * of set results follow Boa's rule; expected *contents* match CPython.
 */
class ComprehensionsSpec : FunSpec({

    fun run(src: String): List<String> = Interpreter().execProgram(src)

    // ── the three kinds ─────────────────────────────────────────────────────

    test("list comprehension maps an expression over an iterable") {
        run("[x * 2 for x in [1, 2, 3]]") shouldBe listOf("[2, 4, 6]")
        run("[c + '!' for c in 'ab']") shouldBe listOf("['a!', 'b!']")
        run("type([x for x in []])") shouldBe listOf("<class 'list'>")
    }

    test("set comprehension deduplicates, in insertion order (Boa refinement)") {
        run("{c for c in 'mississippi'}") shouldBe listOf("{'m', 'i', 's', 'p'}")
        run("{n % 3 for n in range(9)}") shouldBe listOf("{0, 1, 2}")
        run("{c for c in []}") shouldBe listOf("set()")
    }

    test("dict comprehension builds pairs; a repeated key keeps its first slot, last value") {
        run("{k: k ** 2 for k in range(4)}") shouldBe listOf("{0: 0, 1: 1, 2: 4, 3: 9}")
        run("{k % 2: k for k in range(4)}") shouldBe listOf("{0: 2, 1: 3}")
    }

    // ── clause chains ───────────────────────────────────────────────────────

    test("if clauses filter; several stack") {
        run("[x for x in range(10) if x % 3 == 0]") shouldBe listOf("[0, 3, 6, 9]")
        run("[x for x in range(20) if x % 2 == 0 if x % 3 == 0]") shouldBe
                listOf("[0, 6, 12, 18]")
    }

    test("nested for clauses iterate rightmost-fastest, like nested loops") {
        run("[(i, j) for i in range(2) for j in range(2)]") shouldBe
                listOf("[(0, 0), (0, 1), (1, 0), (1, 1)]")
    }

    test("a later clause sees earlier targets") {
        run("[i * 10 + j for i in range(3) for j in range(i)]") shouldBe
                listOf("[10, 20, 21]")
        run("[j for i in range(2) for j in [i, i * 10]]") shouldBe
                listOf("[0, 0, 1, 10]")
    }

    test("the element may be a conditional expression") {
        run("[x if x > 1 else -x for x in [0, 1, 2, 3]]") shouldBe
                listOf("[0, -1, 2, 3]")
    }

    test("comprehensions nest") {
        run("[[j for j in range(i)] for i in range(3)]") shouldBe
                listOf("[[], [0], [0, 1]]")
    }

    // ── scope: the hidden function at work ──────────────────────────────────

    test("the iteration variable does not leak, unlike a for statement's") {
        run("x = 99\nq = [x for x in range(3)]\nx") shouldBe listOf("99")
        shouldThrow<NameError> { run("q = [y for y in range(3)]\ny") }
            .render() shouldBe "NameError: name 'y' is not defined"
    }

    test("the outermost iterable is evaluated eagerly in the enclosing scope") {
        // CPython's `.0` argument: the outer `x` is read before the
        // comprehension scope exists, so the target can shadow it.
        run("x = [1, 2]\n[x for x in x]") shouldBe listOf("[1, 2]")
    }

    test("enclosing names resolve through the closure chain") {
        run("n = 3\n[x * n for x in range(3)]") shouldBe listOf("[0, 3, 6]")
        run(
            """
            def squares(k):
                return [x ** 2 for x in range(k)]
            squares(4)
            """.trimIndent()
        ) shouldBe listOf("[0, 1, 4, 9]")
    }

    test("a comprehension-local name read before its clause binds it is unbound") {
        shouldThrow<UnboundLocalError> {
            run("[x for x in range(3) if y > 0 for y in range(2)]")
        }
    }

    // ── evaluation order ────────────────────────────────────────────────────

    test("dict comprehensions evaluate key first, then value (MAP_ADD order)") {
        run(
            """
            log = []
            def k(n):
                log.append('k')
                return n
            def v(n):
                log.append('v')
                return n
            d = {k(i): v(i) for i in range(2)}
            log
            """.trimIndent()
        ) shouldBe listOf("['k', 'v', 'k', 'v']")
    }

    // ── composition ─────────────────────────────────────────────────────────

    test("comprehensions are ordinary expressions: arguments, f-strings, sorting") {
        run("sum([x * x for x in range(4)])") shouldBe listOf("14")
        run("sorted({c for c in 'cab'})") shouldBe listOf("['a', 'b', 'c']")
        run("f\"{[x for x in range(3)]}\"") shouldBe listOf("'[0, 1, 2]'")
    }

    test("Boa range literals serve as iterables under KI_SYNTAX") {
        run("[n * n for n in 1..4]") shouldBe listOf("[1, 4, 9, 16]")
    }

    test("comprehensions are plain Python: available under the python-subset pragma") {
        run("# boa: python\n[x + 1 for x in range(3)]") shouldBe listOf("[1, 2, 3]")
    }

    // ── errors and deferrals ────────────────────────────────────────────────

    test("a clause's target unpacks, as the for statement's does, and does not leak") {
        run("[a * b for a, b in [(1, 2), (3, 4)]]") shouldBe listOf("[2, 12]")
        run("{k: v for k, v in [('a', 1)]}") shouldBe listOf("{'a': 1}")
        run("[b for *a, b in [[1, 2, 3]]]") shouldBe listOf("[3]")
        shouldThrow<NameError> { run("[1 for a, b in [(1, 2)]]\na") }
    }

    test("a non-iterable source raises CPython's TypeError") {
        shouldThrow<TypeError> { run("[x for x in 5]") }
            .render() shouldBe "TypeError: 'int' object is not iterable"
    }
})