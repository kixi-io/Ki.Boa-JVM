package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.SyntaxError
import io.kixi.boa.expr.TraceEntry
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/**
 * CPython's tracebacks for Boa errors ([io.kixi.boa.expr.Traceback]): the
 * frames an error passed through, with their files, lines, functions and
 * source lines, as CPython 3.12 prints them (without its `^^^^` markers).
 * The expected texts are CPython's output for the same files, carets removed.
 */
class TracebackSpec : FunSpec({

    fun failure(src: String, path: String? = null, setup: (Interpreter) -> Unit = {}): BoaError {
        val boa = Interpreter()
        path?.let { boa.scriptPath = java.nio.file.Path.of(it) }
        setup(boa)
        return shouldThrow<BoaError> { boa.execProgram(src) }
    }

    test("each frame the error left, outermost first, with its line") {
        val e = failure(
            """
            def mean(xs):
                return sum(xs) / len(xs)

            def report(rows):
                for r in rows:
                    print(r, mean(r))

            report([[1, 2], []])
            """.trimIndent(), "/lab/stats.boa"
        )
        e.renderTraceback() shouldBe """
            Traceback (most recent call last):
              File "/lab/stats.boa", line 8, in <module>
                report([[1, 2], []])
              File "/lab/stats.boa", line 6, in report
                print(r, mean(r))
              File "/lab/stats.boa", line 2, in mean
                return sum(xs) / len(xs)
            ZeroDivisionError: division by zero
        """.trimIndent()
        e.frames.map { it.line } shouldBe listOf(8, 6, 2)
        e.render() shouldBe "ZeroDivisionError: division by zero"
    }

    test("a script without a file is <string>; a host can shorten file names") {
        val e = failure("x = 1\n\nif x:\n    y = undefined_name\n")
        e.renderTraceback() shouldBe """
            Traceback (most recent call last):
              File "<string>", line 4, in <module>
                y = undefined_name
            NameError: name 'undefined_name' is not defined
        """.trimIndent()
        val f = failure("1/0", "/lab/scripts/a.boa")
        f.renderTraceback { it.substringAfterLast('/') } shouldContain "File \"a.boa\", line 1, in <module>"
    }

    test("a bare raise keeps the frames; raise e again adds the line it is raised from") {
        val e = failure(
            """
            def g():
                try:
                    1/0
                except ZeroDivisionError as e:
                    raise
            def h():
                try:
                    g()
                except ZeroDivisionError as e:
                    raise e
            h()
            """.trimIndent()
        )
        e.frames shouldBe listOf(
            TraceEntry("<string>", 11, "<module>", "h()"),
            TraceEntry("<string>", 10, "h", "        raise e"),
            TraceEntry("<string>", 8, "h", "        g()"),
            TraceEntry("<string>", 3, "g", "        1/0")
        )
    }

    test("the context and the cause come first, as CPython chains them") {
        val e = failure(
            """
            def k():
                try:
                    {}['a']
                except KeyError:
                    raise ValueError("bad")
            k()
            """.trimIndent()
        )
        e.renderTraceback() shouldBe """
            Traceback (most recent call last):
              File "<string>", line 3, in k
                {}['a']
            KeyError: 'a'

            During handling of the above exception, another exception occurred:

            Traceback (most recent call last):
              File "<string>", line 6, in <module>
                k()
              File "<string>", line 5, in k
                raise ValueError("bad")
            ValueError: bad
        """.trimIndent()
        val c = failure("try:\n    int('x')\nexcept ValueError as e:\n    raise RuntimeError('parse') from e\n")
        c.renderTraceback() shouldContain "The above exception was the direct cause of the following exception:"
        failure("try:\n    int('x')\nexcept ValueError:\n    raise RuntimeError('parse') from None\n")
            .renderTraceback() shouldNotContain "ValueError"
    }

    test("runaway recursion folds the repeated frame") {
        val text = failure("def f(n):\n    return f(n + 1)\nf(0)\n").renderTraceback()
        text shouldContain "  File \"<string>\", line 2, in f\n    return f(n + 1)\n  [Previous line repeated "
        text.lines().last() shouldBe "RecursionError: maximum recursion depth exceeded"
    }

    test("methods, class bodies and module frames are named as CPython names them") {
        val e = failure(
            """
            class Plate:
                def __init__(self, wells):
                    self.wells = wells
                def mean(self):
                    return sum(self.wells) / len(self.wells)
            class Bad:
                x = 1 + "a"
            Plate([]).mean()
            """.trimIndent()
        )
        e.frames.map { it.name } shouldBe listOf("<module>", "Bad")
        val m = failure("class Plate:\n    def mean(self):\n        return 1/0\nPlate().mean()\n")
        m.frames.map { it.name } shouldBe listOf("<module>", "mean")
    }

    test("a syntax error names its file, line and column, with nothing run") {
        val e = shouldThrow<SyntaxError> {
            Interpreter().also { it.scriptPath = java.nio.file.Path.of("/lab/a.boa") }.compile("x = 1\nif x\n    y = 2\n")
        }
        e.location?.line shouldBe 2
        e.renderTraceback() shouldBe """
              File "/lab/a.boa", line 2
                if x
                    ^
            SyntaxError: expected ':'
        """.trimIndent()
    }

    test("scripts read the frames: traceback.format_exc, e.__traceback__, sys.exc_info") {
        val out = Interpreter().execProgram(
            """
            import traceback, sys
            def inner():
                raise KeyError("well")
            try:
                inner()
            except KeyError as e:
                text = traceback.format_exc()
                tb = e.__traceback__
                frames = [(f.name, f.lineno, f.line) for f in traceback.extract_tb(tb)]
                same = sys.exc_info()[2].tb_lineno == tb.tb_lineno
            text
            frames
            same
            """.trimIndent()
        )
        out shouldBe listOf(
            "'Traceback (most recent call last):\\n  File \"<string>\", line 5, in <module>\\n    inner()\\n" +
                    "  File \"<string>\", line 3, in inner\\n    raise KeyError(\"well\")\\nKeyError: \\'well\\'\\n'",
            "[('<module>', 5, 'inner()'), ('inner', 3, 'raise KeyError(\"well\")')]",
            "True"
        )
    }

    test("add_note's notes follow the exception") {
        failure("e = KeyError('A1')\ne.add_note('Check the plate map.')\nraise e\n").renderTraceback() shouldBe """
            Traceback (most recent call last):
              File "<string>", line 3, in <module>
                raise e
            KeyError: 'A1'
            Check the plate map.
        """.trimIndent()
    }

    test("with_traceback continues the frames it is given, as CPython does") {
        val e = failure(
            """
            import sys
            def check(od):
                if od > 2.0:
                    err = ValueError(f"OD {od} is out of range")
                    err.add_note("Dilute the sample and read it again.")
                    raise err
            try:
                check(3.1)
            except ValueError as e:
                tb = e.__traceback__
            raise RuntimeError("plate failed").with_traceback(tb)
            """.trimIndent()
        )
        e.renderTraceback() shouldBe """
            Traceback (most recent call last):
              File "<string>", line 11, in <module>
                raise RuntimeError("plate failed").with_traceback(tb)
              File "<string>", line 8, in <module>
                check(3.1)
              File "<string>", line 6, in check
                raise err
            RuntimeError: plate failed
        """.trimIndent()
    }

    test("an error in an imported module names the module's file") {
        val dir = java.nio.file.Files.createTempDirectory("boa-tb")
        try {
            java.nio.file.Files.writeString(dir.resolve("helpers.boa"), "def half(x):\n    return x / 0\n")
            val e = failure("import helpers\nhelpers.half(4)\n") { it.importPath.add(dir) }
            e.frames shouldBe listOf(
                TraceEntry("<string>", 2, "<module>", "helpers.half(4)"),
                TraceEntry(dir.resolve("helpers.boa").toAbsolutePath().normalize().toString(), 2, "half", "    return x / 0")
            )
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
})
