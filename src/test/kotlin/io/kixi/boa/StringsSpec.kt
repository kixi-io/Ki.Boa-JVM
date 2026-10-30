package io.kixi.boa

import io.kixi.boa.expr.SyntaxError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * String literals as Python 3.12 reads them: triple quotes, every prefix,
 * adjacent literals joined, the escapes, and f-strings whose fields are
 * code (PEP 701). What CPython prints is pinned by the cross-check suite
 * (`strings_cases.txt`), which compares only an error's kind; this spec
 * pins the messages, which are CPython 3.12.3's, and the chunking that lets
 * a string span lines in a file and at the REPL.
 */
class StringsSpec : FunSpec({

    fun err(src: String): String = shouldThrow<SyntaxError> { runBoa(src) }.detail

    context("triple-quoted strings in files") {

        test("a string spanning lines is one chunk, whatever its lines look like") {
            val src = "s = \"\"\"\n# not a comment\ndef not_a_def():\nelse:\n\"\"\"\ns"
            Input.locatedChunks(src.split("\n")).map { it.startLine } shouldBe listOf(1, 6)
            runBoa(src) shouldBe "'\\n# not a comment\\ndef not_a_def():\\nelse:\\n'"
        }

        test("inside a block, the string's lines keep no indentation rules") {
            runBoa("def f():\n    s = '''a\nb'''\n    return s\n\nf()") shouldBe "'a\\nb'"
        }

        test("a docstring opens a module, a function and a class") {
            runBoa("\"\"\"Module doc.\n\nMore.\n\"\"\"\ndef f():\n    \"\"\"Doc.\"\"\"\n    return 2\n\nf()") shouldBe
                "'Module doc.\\n\\nMore.\\n'\n2"
        }

        test("an f-string field may span lines, in triple quotes and in single") {
            runBoa("x = 2\nf\"\"\"{\n    x  # the value\n}\"\"\"") shouldBe "'2'"
            runBoa("f\"{1 +\n2}\"") shouldBe "'3'"
        }
    }

    context("the REPL waits for a string or a field to close") {

        fun complete(vararg lines: String): List<Boolean> {
            val buffer = Input.Buffer()
            return lines.map { buffer.push(it) }
        }

        test("triple quotes, a blank line inside included") {
            complete("s = \"\"\"a", "", "b\"\"\"") shouldBe listOf(false, false, true)
        }

        test("an open field or format spec waits; text that runs off its line does not") {
            complete("f\"{1 +", "2}\"") shouldBe listOf(false, true)
            complete("f'{x:", "}'") shouldBe listOf(false, true)
            complete("f\"{x\"") shouldBe listOf(true)          // the quote opens a string that never closes
            complete("x = (\"abc") shouldBe listOf(true)       // an error at once, even in brackets
            complete("s = 'a\\", "b'") shouldBe listOf(false, true)
        }
    }

    context("CPython 3.12's messages") {

        test("unterminated literals") {
            err("'abc") shouldBe "unterminated string literal"
            err("\"\"\"abc") shouldBe "unterminated triple-quoted string literal"
            err("f\"abc") shouldBe "unterminated f-string literal"
            err("f'''{1}") shouldBe "unterminated triple-quoted f-string literal"
        }

        test("escapes") {
            err("'\\N{BOGUS NAME}'") shouldBe
                "(unicode error) 'unicodeescape' codec can't decode bytes in position 0-13: unknown Unicode character name"
            err("'\\N'") shouldBe "(unicode error) 'unicodeescape' codec can't decode bytes in position 0-1: malformed \\N character escape"
            err("'\\x4'") shouldBe "(unicode error) 'unicodeescape' codec can't decode bytes in position 0-2: truncated \\xXX escape"
            err("'\\u12'") shouldBe "(unicode error) 'unicodeescape' codec can't decode bytes in position 0-3: truncated \\uXXXX escape"
            err("'\\U00110000'") shouldBe "(unicode error) 'unicodeescape' codec can't decode bytes in position 0-9: illegal Unicode character"
            err("b'\\x4'") shouldBe "(value error) invalid \\x escape at position 0"
        }

        test("joining bytes and str") {
            err("b'a' 'b'") shouldBe "cannot mix bytes and nonbytes literals"
            err("'a' b'b'") shouldBe "cannot mix bytes and nonbytes literals"
        }

        test("f-string fields") {
            err("f\"{}\"") shouldBe "f-string: valid expression required before '}'"
            err("f\"{!r}\"") shouldBe "f-string: valid expression required before '!'"
            err("f\"{:x}\"") shouldBe "f-string: valid expression required before ':'"
            err("f\"{=}\"") shouldBe "f-string: valid expression required before '='"
            err("x = 1\nf\"{x!}\"") shouldBe "f-string: missing conversion character"
            err("x = 1\nf\"{x!z}\"") shouldBe "f-string: invalid conversion character 'z': expected 's', 'r', or 'a'"
            err("x = 1\nf\"{x! r}\"") shouldBe "f-string: conversion type must come right after the exclamanation mark"
            err("x = 1\nf\"{x!r=}\"") shouldBe "f-string: expecting ':' or '}'"
            err("x = 1\nf\"{x=y}\"") shouldBe "f-string: expecting '!', or ':', or '}'"
            err("f\"}\"") shouldBe "f-string: single '}' is not allowed"
            err("x = 1\nf\"{x:{x:{x:{x}}}}\"") shouldBe "f-string: expressions nested too deeply"
            err("f\"{lambda x: 1}\"") shouldBe "f-string: lambda expressions are not allowed without parentheses"
            err("x = 1\nf\"{x)}\"") shouldBe "f-string: unmatched ')'"
            err("x = 1\nf\"{x\"") shouldBe "f-string: expecting '}'"
            err("x = 1\nf\"{x:abc\"") shouldBe "f-string: expecting '}', or format specs"
            err("x = 1\nf\"{x:>\n5}\"") shouldBe "f-string: expecting '}', or format specs"
        }

        test("149 nested f-strings, and not 150") {
            fun nested(k: Int) = (1..k).fold("1") { s, _ -> "f\"{$s}\"" }
            runBoa(nested(149)) shouldBe "'1'"
            err(nested(150)) shouldBe "too many nested f-strings"
        }
    }

    context("f-strings call no names") {

        test("rebinding str, repr or format changes nothing, as in CPython") {
            runBoa("str = None\nrepr = None\nformat = None\nx = 'a'\nf\"{x} {x!r} {3.14159:.2f} {x=}\"") shouldBe
                "\"a 'a' 3.14 x='a'\""
        }
    }

    context("half-typed text") {

        test("the lexer raises only SyntaxError, and the line scanner never throws") {
            val alphabet = "f\"'{}[]()#\\\n x=1 rb u\"\"\" ''' !r :>  .dna( \\N{ \\x4 lambda"
            val r = kotlin.random.Random(5)
            repeat(5000) {
                val s = buildString { repeat(r.nextInt(0, 40)) { append(alphabet[r.nextInt(alphabet.length)]) } }
                try {
                    io.kixi.boa.expr.Lexer(s).tokenize()
                } catch (e: io.kixi.boa.expr.BoaError) {
                    // a SyntaxError (or IndentationError) is the expected outcome for most of these
                    (e is SyntaxError) shouldBe true
                }
                val scanner = Input.Scanner()
                for (line in s.split("\n")) Input.LineInfo(line, scanner)
            }
        }
    }

    context("ascii()") {

        test("the repr with non-ASCII escaped") {
            runBoa("ascii('é😀'), ascii(['é']), ascii(1.5), ascii(None)") shouldBe
                "(\"'\\\\xe9\\\\U0001f600'\", \"['\\\\xe9']\", '1.5', 'None')"
        }
    }
})
