package io.kixi.boa

import io.kixi.boa.expr.SyntaxError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Decorators, `del` and assignment expressions: the SyntaxError messages
 * the CPython corpora compare by kind only (`decorators_cases.txt`,
 * `delete_cases.txt`, `walrus_cases.txt` in [CPythonCrossCheckSpec]), and
 * how a file's decorator lines stay with the definition below them.
 */
class StatementsSpec : FunSpec({

    fun run(src: String): List<String> = Interpreter().execProgram(src)

    fun syntax(src: String): String = shouldThrow<SyntaxError> { run(src) }.detail

    test("a decorator is any expression, and only a def or class may follow it") {
        run("@(lambda f: 7)\ndef f():\n    pass\nf") shouldBe listOf("7")
        syntax("@staticmethod\nx = 1") shouldBe "invalid syntax"
    }

    test("decorator lines in a file stay with their definition, comments and blank lines between included") {
        val src = "def twice(f):\n    return lambda: 2 * f()\n\n@twice\n# a comment\n\n@twice\ndef four():\n    return 1\n\nfour()"
        run(src) shouldBe listOf("4")
        Input.fileChunks(src.split("\n")).size shouldBe 3
    }

    test("CPython's SyntaxErrors for del") {
        syntax("del f()") shouldBe "cannot delete function call"
        syntax("del 1") shouldBe "cannot delete literal"
        syntax("del *a") shouldBe "cannot delete starred"
    }

    test("CPython's SyntaxErrors for assignment expressions") {
        syntax("(a[0] := 1)") shouldBe "cannot use assignment expressions with subscript"
        syntax("(a.b := 1)") shouldBe "cannot use assignment expressions with attribute"
        syntax("(f() := 1)") shouldBe "cannot use assignment expressions with function call"
        syntax("x := 1") shouldBe "invalid syntax"
        syntax("[x for x in [1] if (x := 2)]") shouldBe
                "assignment expression cannot rebind comprehension iteration variable 'x'"
        syntax("class C:\n    [(y := 1) for _ in [1]]") shouldBe
                "assignment expression within a comprehension cannot be used in a class body"
    }

    test("an f-string's ':=' is still a format spec unless parenthesized") {
        run("x = 5\nf'{x:=10}|{(y := 3)}|{y}'") shouldBe listOf("'         5|3|3'")
    }
})
