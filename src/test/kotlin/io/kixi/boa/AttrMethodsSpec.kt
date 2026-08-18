package io.kixi.boa

import io.kixi.boa.expr.BoaBoundMethod
import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.SyntaxError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith

/**
 * Attribute access & builtin methods — CPython 3.12 semantics.
 *
 * `target.name` resolves to a *bound method* ([BoaBoundMethod]) invoked by the
 * ordinary call machinery, so keyword arguments and higher-order callbacks
 * (`xs.sort(key=lambda ...)`) come for free. Covered here: the list, dict,
 * set, tuple, and range method tables, live dict views (`keys`/`values`/`items`),
 * `range`'s data attributes, in-place augmented assignment on the mutable
 * containers (set `|=`/`&=`/`-=`/`^=`, dict `|=`), bound methods as
 * first-class values, and every
 * AttributeError shape — including the read-only/no-attribute split on
 * assignment. Error messages are byte-exact, inconsistencies included
 * (`list.append() takes exactly one argument (2 given)` vs `insert expected
 * 2 arguments, got 3` vs `sort() takes no positional arguments`).
 *
 * CPython 3.12 appends "Did you mean: ...?" typo suggestions in *traceback
 * display* only — they are absent from `str(e)`, so Boa's plain messages
 * match byte-for-byte.
 *
 * Deferred until classes (raising the right errors meanwhile): attribute
 * assignment, type-level attributes (`str.upper` unbound), and set-operator
 * syntax on dict views (`d.keys() & s`). Cross-validation against live
 * CPython lives in the two suites replayed at the bottom (see
 * `harness/oracle.py` / `harness/gen_attr_random.py` for regeneration).
 */
class AttrMethodsSpec : FunSpec({

    fun runAll(vararg lines: String): List<String> {
        val interp = Interpreter()
        val out = ArrayList<String>()
        for (line in lines) interp.exec(line) { out.add(it) }
        return out
    }

    fun run1(vararg lines: String): String = runAll(*lines).last()

    fun err(vararg lines: String): String =
        shouldThrow<BoaError> { runAll(*lines) }.render()

    // ── list methods ────────────────────────────────────────────────────────

    test("append/extend/insert mutate in place and return None") {
        runAll("x = [1]", "x.append(2)", "x") shouldBe listOf("[1, 2]")
        run1("x = [1]", "x.extend((2, 3))", "x.extend('ab')", "x") shouldBe
                "[1, 2, 3, 'a', 'b']"
        // insert clamps out-of-range indices, like CPython.
        run1("x = [1, 3]", "x.insert(1, 2)", "x.insert(99, 4)", "x.insert(-99, 0)", "x") shouldBe
                "[0, 1, 2, 3, 4]"
    }

    test("pop/remove/index/count") {
        runAll("x = [1, 2, 3]", "x.pop()", "x.pop(0)", "x") shouldBe
                listOf("3", "1", "[2]")
        run1("x = [1, 2, 1]", "x.remove(1)", "x") shouldBe "[2, 1]"
        runAll("x = [1, 2, 3, 2]", "x.index(2)", "x.index(2, 2)", "x.count(2)") shouldBe
                listOf("1", "3", "2")
        // bool is an int here too.
        run1("[0, 1].index(True)") shouldBe "1"
    }

    test("sort: in place, key=, reverse=, stability shared with sorted") {
        runAll("x = [3, 1, 2]", "x.sort()", "x") shouldBe listOf("[1, 2, 3]")
        run1("x = ['bb', 'a', 'ccc']", "x.sort(key=len)", "x") shouldBe "['a', 'bb', 'ccc']"
        run1("x = [3, 1, 2]", "x.sort(key=lambda v: -v)", "x") shouldBe "[3, 2, 1]"
        run1(
            "p = [(1, 'b'), (0, 'z'), (1, 'a')]",
            "p.sort(key=lambda q: q[0], reverse=True)", "p"
        ) shouldBe "[(1, 'b'), (1, 'a'), (0, 'z')]"
    }

    test("reverse/clear/copy; copy is shallow") {
        run1("x = [1, 2]", "x.reverse()", "x") shouldBe "[2, 1]"
        run1("x = [1]", "x.clear()", "x") shouldBe "[]"
        runAll(
            "x = [1, [2]]", "c = x.copy()", "c.append(3)",
            "x", "c", "x[1] is c[1]"
        ) shouldBe listOf("[1, [2]]", "[1, [2], 3]", "True")
    }

    test("list errors carry CPython's mixed message shapes") {
        err("[].append()") shouldBe
                "TypeError: list.append() takes exactly one argument (0 given)"
        err("[].append(1, y=2)") shouldBe
                "TypeError: list.append() takes no keyword arguments"
        err("[].insert(1)") shouldBe "TypeError: insert expected 2 arguments, got 1"
        err("[].pop()") shouldBe "IndexError: pop from empty list"
        err("[1].pop(5)") shouldBe "IndexError: pop index out of range"
        err("[1].pop('a')") shouldBe
                "TypeError: 'str' object cannot be interpreted as an integer"
        err("[].remove(1)") shouldBe "ValueError: list.remove(x): x not in list"
        err("[1].index(9)") shouldBe "ValueError: 9 is not in list"
        err("[1].index(1, 'a')") shouldBe
                "TypeError: slice indices must be integers or have an __index__ method"
        err("[3, 1].sort(1)") shouldBe "TypeError: sort() takes no positional arguments"
        err("[3, 1].sort(badkw=1)") shouldBe
                "TypeError: 'badkw' is an invalid keyword argument for sort()"
        err("[1, 'a'].sort()") shouldBe
                "TypeError: '<' not supported between instances of 'str' and 'int'"
        err("[].reverse(1)") shouldBe "TypeError: list.reverse() takes no arguments (1 given)"
        err("[].extend(1)") shouldBe "TypeError: 'int' object is not iterable"
    }

    // ── dict methods & views ────────────────────────────────────────────────

    test("get/pop/popitem/setdefault/update/clear/copy") {
        runAll("d = {'a': 1}", "d.get('a')", "d.get('z', 9)") shouldBe listOf("1", "9")
        runAll("d = {'a': 1}", "d.pop('a')", "d", "d.pop('a', 9)") shouldBe
                listOf("1", "{}", "9")
        // popitem is LIFO.
        runAll("d = {'a': 1, 'b': 2}", "d.popitem()", "d") shouldBe
                listOf("('b', 2)", "{'a': 1}")
        runAll("d = {'a': 1}", "d.setdefault('a', 5)", "d.setdefault('b', 5)", "d") shouldBe
                listOf("1", "5", "{'a': 1, 'b': 5}")
        run1(
            "d = {'a': 1}", "d.update([('b', 2)])", "d.update(c=3)",
            "d.update({'d': 4}, e=5)", "d"
        ) shouldBe "{'a': 1, 'b': 2, 'c': 3, 'd': 4, 'e': 5}"
        runAll("d = {'a': 1}", "c = d.copy()", "c['b'] = 2", "d", "c") shouldBe
                listOf("{'a': 1}", "{'a': 1, 'b': 2}")
        run1("d = {'a': 1}", "d.clear()", "d") shouldBe "{}"
    }

    test("views are live, iterable, sized, and membership-testable") {
        // Live: the view reflects insertions made after its creation.
        runAll(
            "d = {'a': 1}", "k = d.keys()", "d['b'] = 2",
            "list(k)", "len(k)"
        ) shouldBe listOf("['a', 'b']", "2")
        runAll(
            "d = {'a': 1, 'b': 2}",
            "d.keys()", "d.values()", "d.items()",
            "'a' in d.keys()", "1 in d.values()", "('a', 1) in d.items()"
        ) shouldBe listOf(
            "dict_keys(['a', 'b'])", "dict_values([1, 2])",
            "dict_items([('a', 1), ('b', 2)])", "True", "True", "True"
        )
    }

    test("view equality: keys/items are set-like; values views never equal") {
        runAll(
            "d = {'a': 1, 'b': 2}",
            "d.keys() == {'a', 'b'}", "d.keys() == ['a', 'b']",
            "d.items() == {('a', 1), ('b', 2)}", "d.values() == d.values()"
        ) shouldBe listOf("True", "False", "True", "False")
        err("hash({}.keys())") shouldBe "TypeError: unhashable type: 'dict_keys'"
    }

    test("views compose with the HOF builtins") {
        runAll(
            "d = {'b': 2, 'a': 1}",
            "sorted(d.items())", "sum(d.values())", "list(zip(d.keys(), d.values()))",
            "list(reversed(d.keys()))", "min(d.keys())"
        ) shouldBe listOf(
            "[('a', 1), ('b', 2)]", "3", "[('b', 2), ('a', 1)]",
            "['a', 'b']", "'a'"
        )
    }

    test("dict errors") {
        err("{}.get()") shouldBe "TypeError: get expected at least 1 argument, got 0"
        err("{}.get(1, 2, 3)") shouldBe "TypeError: get expected at most 2 arguments, got 3"
        err("{'a': 1}.get('a', default=3)") shouldBe
                "TypeError: dict.get() takes no keyword arguments"
        err("{}.pop('a')") shouldBe "KeyError: 'a'"
        err("{}.popitem()") shouldBe "KeyError: 'popitem(): dictionary is empty'"
        err("{}.keys(1)") shouldBe "TypeError: dict.keys() takes no arguments (1 given)"
        err("{}.update(1)") shouldBe "TypeError: 'int' object is not iterable"
        err("{}.update({'x': 1}, {'y': 2})") shouldBe
                "TypeError: update expected at most 1 argument, got 2"
        err("{}.update([(1, 2, 3)])") shouldBe
                "ValueError: dictionary update sequence element #0 has length 3; 2 is required"
    }

    // ── set methods ─────────────────────────────────────────────────────────

    test("add/remove/discard/pop/clear/copy/update") {
        run1("s = {1}", "s.add(2)", "sorted(s)") shouldBe "[1, 2]"
        run1("s = {1, 2}", "s.remove(1)", "sorted(s)") shouldBe "[2]"
        run1("s = {1}", "s.discard(9)", "s.discard(1)", "sorted(s)") shouldBe "[]"
        runAll("s = {7}", "s.pop()", "s") shouldBe listOf("7", "set()")
        run1("s = {1}", "s.update({2}, [3])", "sorted(s)") shouldBe "[1, 2, 3]"
        runAll("s = {1}", "c = s.copy()", "c.add(2)", "sorted(s)", "sorted(c)") shouldBe
                listOf("[1]", "[1, 2]")
    }

    test("union/intersection/difference and subset tests take any iterables") {
        runAll(
            "s = {1, 2}",
            "sorted(s.union({3}, [4]))", "sorted(s.intersection({2, 3}))",
            "sorted(s.difference({2}))", "sorted(s.symmetric_difference({2, 3}))",
            "s.issubset([1, 2, 3])", "{1, 2}.issuperset({1})"
        ) shouldBe listOf("[1, 2, 3, 4]", "[2]", "[1]", "[1, 3]", "True", "True")
    }

    test("set errors") {
        err("{1}.remove(9)") shouldBe "KeyError: 9"
        err("{1}.add()") shouldBe "TypeError: set.add() takes exactly one argument (0 given)"
        err("{1}.add([1])") shouldBe "TypeError: unhashable type: 'list'"
        err("set().pop()") shouldBe "KeyError: 'pop from an empty set'"
        err("{1}.pop(1)") shouldBe "TypeError: set.pop() takes no arguments (1 given)"
        err("{1}.union(1)") shouldBe "TypeError: 'int' object is not iterable"
        err("{1}.union(x=1)") shouldBe "TypeError: set.union() takes no keyword arguments"
        err("{1}.issubset()") shouldBe
                "TypeError: set.issubset() takes exactly one argument (0 given)"
    }

    // ── tuple methods ───────────────────────────────────────────────────────

    test("tuple index/count") {
        runAll("t = (1, 2, 2)", "t.count(2)", "t.index(2)", "t.index(2, 2)") shouldBe
                listOf("2", "1", "2")
        err("(1,).index(9)") shouldBe "ValueError: tuple.index(x): x not in tuple"
        err("().count()") shouldBe
                "TypeError: tuple.count() takes exactly one argument (0 given)"
    }

    // ── range data attributes ───────────────────────────────────────────────

    test("range start/stop/step, including on range literals") {
        runAll("r = range(1, 10, 2)", "r.start", "r.stop", "r.step") shouldBe
                listOf("1", "10", "2")
        runAll("r = 2..5", "r.start", "r.stop") shouldBe listOf("2", "6")
        // getset descriptors use CPython's bare message.
        err("r = range(3)", "r.start = 5") shouldBe "AttributeError: readonly attribute"
    }

    test("range index/count: ==-semantics, METH_O arity, oracle-pinned messages") {
        runAll(
            "r = range(0, 10, 2)",
            "r.index(6)", "r.count(6)", "r.count(7)", "r.count('a')",
            "range(10).index(2.0)", "range(5).count(True)"
        ) shouldBe listOf("3", "1", "0", "0", "2", "1")
        err("range(10).index(20)") shouldBe "ValueError: 20 is not in range"
        // Non-int misses fall to CPython's generic sequence scan, whose
        // message doesn't name the value — oracle-pinned (3.12.3).
        err("range(10).index(20.5)") shouldBe
                "ValueError: sequence.index(x): x not in sequence"
        err("range(10).index('a')") shouldBe
                "ValueError: sequence.index(x): x not in sequence"
        // Qualified METH_O arity — no start/stop parameters, unlike list.index.
        err("range(5).count(1, 2)") shouldBe
                "TypeError: range.count() takes exactly one argument (2 given)"
        err("range(5).index()") shouldBe
                "TypeError: range.index() takes exactly one argument (0 given)"
        // With a method table, assignment gets the read-only/no-attribute split.
        err("range(5).index = 1") shouldBe
                "AttributeError: 'range' object attribute 'index' is read-only"
    }

    // ── in-place augmented assignment (set and dict) ────────────────────────

    test("set |= &= -= ^= mutate in place — visible through aliases") {
        runAll("a = {1, 2}", "b = a", "a |= {3}", "b", "a is b") shouldBe
                listOf("{1, 2, 3}", "True")
        run1("a = {1, 2, 3}", "b = a", "a &= {2, 3, 4}", "b") shouldBe "{2, 3}"
        run1("a = {1, 2, 3}", "b = a", "a -= {2}", "b") shouldBe "{1, 3}"
        run1("a = {1, 2}", "b = a", "a ^= {2, 3}", "b") shouldBe "{1, 3}"
        // Aliased operands: both ^= snapshots precede either mutation.
        run1("s = {1, 2}", "s ^= s", "s") shouldBe "set()"
        run1("s = {1, 2}", "s -= s", "s") shouldBe "set()"
        run1("s = {1, 2}", "s |= s", "sorted(s)") shouldBe "[1, 2]"
    }

    test("set in-place operators require a set — the methods take any iterable") {
        err("s = {1}", "s |= [1, 2]") shouldBe
                "TypeError: unsupported operand type(s) for |=: 'set' and 'list'"
        err("s = {1}", "s -= 'ab'") shouldBe
                "TypeError: unsupported operand type(s) for -=: 'set' and 'str'"
        err("s = {1}", "s &= 5") shouldBe
                "TypeError: unsupported operand type(s) for &=: 'set' and 'int'"
        err("s = {1}", "s ^= [1]") shouldBe
                "TypeError: unsupported operand type(s) for ^=: 'set' and 'list'"
        // ...while the named methods accept iterables — CPython's asymmetry.
        run1("s = {1}", "s.update([2, 3])", "sorted(s)") shouldBe "[1, 2, 3]"
    }

    test("dict |= accepts what update accepts (PEP 584), mutating in place") {
        runAll("d = {'a': 1}", "e = d", "d |= {'b': 2}", "e") shouldBe
                listOf("{'a': 1, 'b': 2}")
        run1("d = {}", "d |= [('a', 1), ('b', 2)]", "d") shouldBe "{'a': 1, 'b': 2}"
        run1("d = {}", "x = {'k': 9}", "d |= x.items()", "d") shouldBe "{'k': 9}"
        // Right side wins on collision; the key keeps its first slot.
        run1("d = {'a': 1, 'b': 2}", "d |= {'a': 9}", "d") shouldBe "{'a': 9, 'b': 2}"
        // update's own errors propagate — __ior__ has no operator fallback.
        err("d = {}", "d |= 5") shouldBe "TypeError: 'int' object is not iterable"
        err("d = {}", "d |= [1]") shouldBe
                "TypeError: cannot convert dictionary update sequence element #0 to a sequence"
    }

    test("immutables fall through to the binary op and rebind; lists stay in place") {
        runAll("t = (1,)", "u = t", "t += (2,)", "t", "u") shouldBe
                listOf("(1, 2)", "(1,)")
        runAll("x = [1]", "y = x", "x += [2]", "y") shouldBe listOf("[1, 2]")
    }

    // ── bound methods as values ─────────────────────────────────────────────

    test("a bound method is a first-class value with CPython's identity rules") {
        run1("x = []", "f = x.append", "f(1)", "f(2)", "x") shouldBe "[1, 2]"
        runAll(
            "x = []",
            "x.append == x.append",   // same method, identical receiver
            "[].append == [].append", // different receivers
            "x.append is x.append",   // fresh object per access
            "x.append == x.pop"
        ) shouldBe listOf("True", "False", "False", "False")
        run1("type([].append)") shouldBe "<class 'builtin_function_or_method'>"
        run1("repr([].append)") shouldStartWith "'<built-in method append of list object at 0x"
        val m = Interpreter().evalExpr("[].append")
        (m as BoaBoundMethod).name shouldBe "append"
    }

    test("bound methods flow through HOF builtins and kwargs-merge errors") {
        run1("x = [3, 1]", "s = x.sort", "s()", "x") shouldBe "[1, 3]"
        run1("d = {'a': 1}", "g = d.get", "g('z', 42)") shouldBe "42"
        // The callee is qualified in call-site kwargs-merge errors.
        err("d = {}", "d.update(**{'a': 1}, **{'a': 2})") shouldBe
                "TypeError: dict.update() got multiple values for keyword argument 'a'"
    }

    // ── AttributeError surface ──────────────────────────────────────────────

    test("misses raise CPython's message for every receiver type") {
        err("[].foo") shouldBe "AttributeError: 'list' object has no attribute 'foo'"
        err("{}.get2") shouldBe "AttributeError: 'dict' object has no attribute 'get2'"
        err("().appendx") shouldBe "AttributeError: 'tuple' object has no attribute 'appendx'"
        err("set().addd") shouldBe "AttributeError: 'set' object has no attribute 'addd'"
        err("None.foo") shouldBe "AttributeError: 'NoneType' object has no attribute 'foo'"
        err("True.foo") shouldBe "AttributeError: 'bool' object has no attribute 'foo'"
        err("(1.5).foo") shouldBe "AttributeError: 'float' object has no attribute 'foo'"
        err("x = 5", "x.foo") shouldBe "AttributeError: 'int' object has no attribute 'foo'"
    }

    test("assignment: known attributes are read-only, unknown don't exist") {
        err("x = [1]", "x.append = 5") shouldBe
                "AttributeError: 'list' object attribute 'append' is read-only"
        err("x = [1]", "x.y = 5") shouldBe
                "AttributeError: 'list' object has no attribute 'y'"
        // Augmented assignment fails on the read, like CPython.
        err("x = [1]", "x.y += 1") shouldBe
                "AttributeError: 'list' object has no attribute 'y'"
    }

    test("dotted syntax edges match CPython's rejections") {
        // `1.foo` lexes a float then a name — a SyntaxError, as in CPython.
        shouldThrow<SyntaxError> { Interpreter().exec("1.foo") }
        shouldThrow<SyntaxError> { Interpreter().exec("x.") }
        shouldThrow<SyntaxError> { Interpreter().exec(".") }
        // ...while a space or parens make int attribute access parse (and miss).
        err("(1).foo") shouldBe "AttributeError: 'int' object has no attribute 'foo'"
    }

    // ── Boa interplay ───────────────────────────────────────────────────────

    test("methods compose with say, when, and range literals under KI_SYNTAX") {
        runBoa(
            """
            xs = [3, 1]
            xs.sort()
            say xs
            kind = when xs.count(1):
                1: "has one"
                else: "no ones"
            say kind
            """.trimIndent()
        ) shouldBe "[1, 3]\nhas one"
    }

    // ── CPython cross-check suites ──────────────────────────────────────────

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

    test("attr/methods cross-check suite matches CPython 3.12") {
        boaReplOutput(load("attr_cases.txt")).trimEnd('\n') shouldBe
                load("attr_expected.txt").trimEnd('\n')
    }

    test("randomized attr/methods cross-check suite matches CPython 3.12") {
        boaReplOutput(load("attr_random_cases.txt")).trimEnd('\n') shouldBe
                load("attr_random_expected.txt").trimEnd('\n')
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