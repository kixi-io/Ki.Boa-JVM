package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.BoaIterator
import io.kixi.boa.expr.StopIteration
import io.kixi.boa.expr.SyntaxError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith

/**
 * Higher-order builtins — CPython 3.12 semantics.
 *
 * `map`, `filter`, `zip` (with `strict=`), `enumerate`, and `reversed` are
 * lazy [BoaIterator]s; `iter` (including the callable/sentinel form) and
 * `next` complete the protocol; `sorted`, `any`, `all` join `min`/`max`/`sum`,
 * which — along with `print`, `round`, `dict`, `str`, and `int` — now accept
 * their CPython keyword arguments. Builtins call back into user code through
 * the Evaluator's call hook, so `sorted(key=lambda ...)` and friends work.
 * Cross-validation against live CPython lives in the two suites replayed
 * at the bottom (see `harness/oracle.py` / `harness/gen_hof_random.py`).
 */
class HofBuiltinsSpec : FunSpec({

    fun runAll(vararg lines: String): List<String> {
        val interp = Interpreter()
        val out = ArrayList<String>()
        for (line in lines) interp.exec(line) { out.add(it) }
        return out
    }

    fun run1(vararg lines: String): String = runAll(*lines).last()

    fun err(vararg lines: String): String =
        shouldThrow<BoaError> { runAll(*lines) }.render()

    // ── sorted ───────────────────────────────────────────────────────────────

    test("sorted: basics, key=, reverse=, and stability") {
        run1("sorted([3, 1, 2])") shouldBe "[1, 2, 3]"
        run1("sorted('cba')") shouldBe "['a', 'b', 'c']"
        run1("sorted(['bb', 'a', 'ccc'], key=len)") shouldBe "['a', 'bb', 'ccc']"
        run1("sorted([1, 3, 2], reverse=True)") shouldBe "[3, 2, 1]"
        // Equal keys keep their original order — with and without reverse.
        run1("sorted([(1, 'b'), (0, 'z'), (1, 'a')], key=lambda p: p[0])") shouldBe
                "[(0, 'z'), (1, 'b'), (1, 'a')]"
        run1("sorted([(1, 'b'), (0, 'z'), (1, 'a')], key=lambda p: p[0], reverse=True)") shouldBe
                "[(1, 'b'), (1, 'a'), (0, 'z')]"
        // The source is untouched; the result is a real list.
        runAll("xs = (3, 1)", "sorted(xs)", "xs", "type(sorted(xs))") shouldBe
                listOf("[1, 3]", "(3, 1)", "<class 'list'>")
    }

    test("sorted: CPython's error shapes, including the sort() keyword quirk") {
        err("sorted()") shouldBe "TypeError: sorted expected 1 argument, got 0"
        err("sorted([1], None)") shouldBe "TypeError: sorted expected 1 argument, got 2"
        err("sorted([1], foo=1)") shouldBe
                "TypeError: 'foo' is an invalid keyword argument for sort()"
        err("sorted([1, 'a'])") shouldBe
                "TypeError: '<' not supported between instances of 'str' and 'int'"
        err("sorted([1, 2], key=5)") shouldBe "TypeError: 'int' object is not callable"
    }

    // ── min / max / sum ──────────────────────────────────────────────────────

    test("min/max: key= and default=") {
        run1("max(['a', 'bbb', 'cc'], key=len)") shouldBe "'bbb'"
        run1("min([3, -4, 2], key=abs)") shouldBe "2"
        run1("max([], default=7)") shouldBe "7"
        run1("max(1, 5, 3, key=lambda x: -x)") shouldBe "1"
        err("max([])") shouldBe "ValueError: max() iterable argument is empty"
        err("max()") shouldBe "TypeError: max expected at least 1 argument, got 0"
        err("max(1, 2, default=0)") shouldBe
                "TypeError: Cannot specify a default for max() with multiple positional arguments"
        err("min([1], reverse=True)") shouldBe
                "TypeError: 'reverse' is an invalid keyword argument for min()"
    }

    test("sum: start= keyword and string rejection") {
        run1("sum([1, 2], start=10)") shouldBe "13"
        run1("sum([1, 2], 10)") shouldBe "13"
        err("sum([1], 'a')") shouldBe
                "TypeError: sum() can't sum strings [use ''.join(seq) instead]"
        err("sum([1], 2, 3)") shouldBe "TypeError: sum() takes at most 2 arguments (3 given)"
        err("sum([1], foo=1)") shouldBe "TypeError: 'foo' is an invalid keyword argument for sum()"
    }

    // ── laziness ─────────────────────────────────────────────────────────────

    test("map is lazy; any/all short-circuit") {
        runAll(
            "n = 0",
            "def side(x):\n    global n\n    n = n + 1\n    return x\n",
            "m = map(side, [1, 2, 3])",
            "n",             // nothing ran at construction
            "next(m)",
            "n",             // exactly one call per element pulled
            "any(map(side, [1, 0, 0]))",
            "n"              // short-circuits on the first truthy element
        ) shouldBe listOf("0", "1", "1", "True", "2")
    }

    test("iterators are single-pass and membership consumes them") {
        runAll("m = map(str, [1, 2])", "list(m)", "list(m)") shouldBe
                listOf("['1', '2']", "[]")
        runAll("it = iter([1, 2, 3])", "2 in it", "list(it)") shouldBe
                listOf("True", "[3]")
    }

    test("reversed(range) is lazy over huge ranges") {
        runAll(
            "it = reversed(range(10 ** 12))",
            "next(it)", "next(it)"
        ) shouldBe listOf("999999999999", "999999999998")
    }

    // ── zip strict= ──────────────────────────────────────────────────────────

    test("zip: strict= raises CPython's three message shapes") {
        run1("list(zip([1, 2], 'ab', strict=True))") shouldBe "[(1, 'a'), (2, 'b')]"
        err("list(zip([1, 2, 3], 'ab', strict=True))") shouldBe
                "ValueError: zip() argument 2 is shorter than argument 1"
        err("list(zip([1], 'ab', strict=True))") shouldBe
                "ValueError: zip() argument 2 is longer than argument 1"
        err("list(zip([1], [1], [1, 2], strict=True))") shouldBe
                "ValueError: zip() argument 3 is longer than arguments 1-2"
        err("zip([1], foo=1)") shouldBe "TypeError: 'foo' is an invalid keyword argument for zip()"
    }

    // ── enumerate quirks ─────────────────────────────────────────────────────

    test("enumerate: start=, and CPython's invalid-keyword quirks") {
        run1("list(enumerate('ab', start=5))") shouldBe "[(5, 'a'), (6, 'b')]"
        run1("list(enumerate(iterable='ab'))") shouldBe "[(0, 'a'), (1, 'b')]"
        err("enumerate()") shouldBe "TypeError: enumerate() missing required argument 'iterable'"
        // A keyword that duplicates a positional — or is present while
        // `iterable` is missing — is reported as *invalid* by CPython 3.12.
        err("enumerate('ab', iterable='cd')") shouldBe
                "TypeError: 'iterable' is an invalid keyword argument for enumerate()"
        err("enumerate(start=3)") shouldBe
                "TypeError: 'start' is an invalid keyword argument for enumerate()"
        err("enumerate('ab', 'x')") shouldBe
                "TypeError: 'str' object cannot be interpreted as an integer"
    }

    // ── iter / next ──────────────────────────────────────────────────────────

    test("iter: per-source iterator type names; an iterator is its own iterator") {
        runAll(
            "type(iter([]))", "type(iter(()))", "type(iter('ab'))", "type(iter('é'))",
            "type(iter({1}))", "type(iter({'a': 1}))", "type(iter(range(1)))",
            "m = map(str, [])", "iter(m) is m"
        ) shouldBe listOf(
            "<class 'list_iterator'>", "<class 'tuple_iterator'>",
            "<class 'str_ascii_iterator'>", "<class 'str_iterator'>",
            "<class 'set_iterator'>", "<class 'dict_keyiterator'>",
            "<class 'range_iterator'>", "True"
        )
    }

    test("iter: callable/sentinel form calls until the sentinel, then stays done") {
        runAll(
            "n = 0",
            "def tick():\n    global n\n    n = n + 1\n    return n\n",
            "it = iter(tick, 4)",
            "list(it)", "list(it)", "n"
        ) shouldBe listOf("[1, 2, 3]", "[]", "4")
        err("iter(5, 6)") shouldBe "TypeError: iter(object, sentinel): object must be callable"
    }

    test("next: default argument and a bare StopIteration") {
        runAll("it = iter([7])", "next(it)", "next(it, 'd')") shouldBe listOf("7", "'d'")
        err("next([1])") shouldBe "TypeError: 'list' object is not an iterator"
        shouldThrow<StopIteration> { Interpreter().exec("next(iter([]))") }
            .render() shouldBe "StopIteration"
    }

    // ── iterator values ──────────────────────────────────────────────────────

    test("iterator values: type identity, isinstance, repr, truthiness, len") {
        run1("type(map(str, []))") shouldBe "<class 'map'>"
        run1("type(reversed([1]))") shouldBe "<class 'list_reverseiterator'>"
        run1("type(iter([])) == type(iter([]))") shouldBe "True"
        run1("isinstance(map(str, []), map)") shouldBe "True"
        run1("isinstance(reversed([1]), reversed)") shouldBe "False"  // list_reverseiterator
        run1("bool(map(str, []))") shouldBe "True"
        run1("repr(map(str, []))") shouldStartWith "'<map object at 0x"
        err("len(map(str, []))") shouldBe "TypeError: object of type 'map' has no len()"
        err("reversed({1})") shouldBe "TypeError: 'set' object is not reversible"
        err("reversed(iter([]))") shouldBe "TypeError: 'list_iterator' object is not reversible"
    }

    // ── keyword arguments on print / round / dict / str / int ────────────────

    test("print: sep= and end=") {
        val out = java.io.ByteArrayOutputStream()
        val original = System.out
        System.setOut(java.io.PrintStream(out, true, Charsets.UTF_8))
        try {
            Interpreter().execProgram("print(1, 2, 3, sep='-')\nprint('a', end='')\nprint('b')")
        } finally {
            System.setOut(original)
        }
        out.toString(Charsets.UTF_8) shouldBe "1-2-3\nab\n"
        err("print(1, 2, sep=5)") shouldBe "TypeError: sep must be None or a string, not int"
        err("print(1, end=5)") shouldBe "TypeError: end must be None or a string, not int"
        err("print(1, foo=2)") shouldBe "TypeError: 'foo' is an invalid keyword argument for print()"
    }

    test("round: number= and ndigits=") {
        run1("round(2.567, ndigits=1)") shouldBe "2.6"
        run1("round(number=2.5)") shouldBe "2"
        err("round()") shouldBe "TypeError: round() missing required argument 'number' (pos 1)"
        err("round(2.5, number=1)") shouldBe
                "TypeError: argument for round() given by name ('number') and position (1)"
        err("round(1, 2, 3)") shouldBe "TypeError: round() takes at most 2 arguments (3 given)"
    }

    test("dict: keyword entries and pairs-iterables (dict(zip(...)))") {
        run1("dict(a=1, b=2)") shouldBe "{'a': 1, 'b': 2}"
        run1("dict({'a': 0, 'c': 3}, a=2)") shouldBe "{'a': 2, 'c': 3}"
        run1("dict([('a', 1), ('b', 2)])") shouldBe "{'a': 1, 'b': 2}"
        run1("dict(zip('ab', [1, 2]))") shouldBe "{'a': 1, 'b': 2}"
        err("dict({}, {})") shouldBe "TypeError: dict expected at most 1 argument, got 2"
        err("dict([1])") shouldBe
                "TypeError: cannot convert dictionary update sequence element #0 to a sequence"
        err("dict([(1, 2, 3)])") shouldBe
                "ValueError: dictionary update sequence element #0 has length 3; 2 is required"
        // The pre-dispatch kwargs merge still names the callee (lambda milestone).
        err("dict(**{'a': 1}, **{'a': 2})") shouldBe
                "TypeError: dict() got multiple values for keyword argument 'a'"
        // Positional-only constructors still reject keywords generically.
        err("set(a=1)") shouldBe "TypeError: set() takes no keyword arguments"
        err("list(x=[1])") shouldBe "TypeError: list() takes no keyword arguments"
    }

    test("str: object= keyword") {
        run1("str(object='hi')") shouldBe "'hi'"
        err("str(foo=1)") shouldBe "TypeError: 'foo' is an invalid keyword argument for str()"
        err("str('a', encoding='ascii')") shouldBe "TypeError: decoding str is not supported"
        err("str('a', object='b')") shouldBe
                "TypeError: argument for str() given by name ('object') and position (1)"
    }

    test("int: explicit base, positionally and by keyword") {
        run1("int('ff', 16)") shouldBe "255"
        run1("int('101', base=2)") shouldBe "5"
        run1("int('0b101', 0)") shouldBe "5"
        run1("int('42', 0)") shouldBe "42"
        run1("int('-ff', 16)") shouldBe "-255"
        run1("int('0x_ff', 16)") shouldBe "255"
        run1("int('z', 36)") shouldBe "35"
        err("int('010', 0)") shouldBe "ValueError: invalid literal for int() with base 0: '010'"
        err("int('5', 1)") shouldBe "ValueError: int() base must be >= 2 and <= 36, or 0"
        err("int('2', 2)") shouldBe "ValueError: invalid literal for int() with base 2: '2'"
        err("int(5, 2)") shouldBe "TypeError: int() can't convert non-string with explicit base"
        err("int(base=10)") shouldBe "TypeError: int() missing string argument"
        err("int('5', 10, 1)") shouldBe "TypeError: int() takes at most 2 arguments (3 given)"
    }

    // ── Boa interplay ────────────────────────────────────────────────────────

    test("HOF builtins compose with Boa range literals under KI_SYNTAX") {
        run1("list(map(lambda x: x * 2, 1..3))") shouldBe "[2, 4, 6]"
        run1("sorted(4..<1)") shouldBe "[]"
        run1("max(1..5, key=lambda x: -x)") shouldBe "1"
    }

    // ── CPython cross-check suites ───────────────────────────────────────────

    fun load(name: String): String =
        javaClass.getResourceAsStream("/crosscheck/$name")!!.bufferedReader().readText()

    /** REPL-format replay — same semantics as CPythonCrossCheckSpec's. The
     * comparisons trim trailing newlines on both sides so the tests are
     * indifferent to final-newline mangling by editors and file transfers. */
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
                    captureStdout(sb) { interp.exec(buffer.take()) { echo -> println(echo) } }
                } catch (e: SyntaxError) {
                    sb.append("${e.kind}: <syntax>\n")
                } catch (e: BoaError) {
                    sb.append(e.render()).append("\n")
                }
            }
        }
        return sb.toString()
    }

    test("HOF cross-check suite matches CPython 3.12") {
        boaReplOutput(load("hof_cases.txt")).trimEnd('\n') shouldBe
                load("hof_expected.txt").trimEnd('\n')
    }

    test("randomized HOF cross-check suite matches CPython 3.12") {
        boaReplOutput(load("hof_random_cases.txt")).trimEnd('\n') shouldBe
                load("hof_random_expected.txt").trimEnd('\n')
    }
})

/** Runs [block] with stdout redirected into [sink] (so `print(...)` is captured). */
private fun <T> captureStdout(sink: StringBuilder, block: () -> T): T {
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