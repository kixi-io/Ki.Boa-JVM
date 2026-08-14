package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.IndexError
import io.kixi.boa.expr.TypeError
import io.kixi.boa.expr.ValueError
import io.kotest.assertions.fail
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The astral corpus cross-check suite — pins Boa's code-point string
 * semantics (`BoaStrings-design.md`, review issue #2) plus the operand type
 * guards from review issue #1.
 *
 * Every expected value below was probed against CPython 3.12.3 and is
 * byte-exact, with two pinned documented deviations noted inline. The corpus
 * leans on `😀` (U+1F600, a surrogate pair in UTF-16), `𐐨`/`𐐀` (Deseret, an
 * astral cased letter), `𝟘` (U+1D7D8, an astral digit), and `\uffff` (a BMP
 * char that Java's char order sorts *above* surrogate pairs) — exactly the
 * characters where char-based logic and CPython disagree.
 *
 * Written as transcripts: each `exec` is a REPL line, each expectation the
 * echo CPython would print.
 */
class AstralCorpusSpec : FunSpec({

    fun Interpreter.err(src: String): String =
        try {
            exec(src)
            fail("expected a BoaError from: $src")
        } catch (e: BoaError) {
            e.render()
        }

    context("operand type guards for / // % ** (issue #1)") {
        val boa = Interpreter()
        test("non-numbers raise CPython's unsupported-operand TypeError") {
            boa.err("'a' / 2") shouldBe
                    "TypeError: unsupported operand type(s) for /: 'str' and 'int'"
            boa.err("None / 2") shouldBe
                    "TypeError: unsupported operand type(s) for /: 'NoneType' and 'int'"
            boa.err("{} / 1") shouldBe
                    "TypeError: unsupported operand type(s) for /: 'dict' and 'int'"
            boa.err("True / 'x'") shouldBe
                    "TypeError: unsupported operand type(s) for /: 'bool' and 'str'"
            boa.err("'a' // 2") shouldBe
                    "TypeError: unsupported operand type(s) for //: 'str' and 'int'"
            boa.err("[1] % 2") shouldBe
                    "TypeError: unsupported operand type(s) for %: 'list' and 'int'"
            boa.err("'a' ** 2") shouldBe
                    "TypeError: unsupported operand type(s) for ** or pow(): 'str' and 'int'"
            boa.err("None ** 2") shouldBe
                    "TypeError: unsupported operand type(s) for ** or pow(): 'NoneType' and 'int'"
        }
        test("str %% is a pinned documented deviation until %-formatting lands") {
            // CPython formats ("not all arguments converted during string
            // formatting"); Boa has no str.__mod__ yet and reports the
            // honest unsupported-operand error. See Ops.checkedNumeric.
            boa.err("'ab' % 1") shouldBe
                    "TypeError: unsupported operand type(s) for %: 'str' and 'int'"
        }
    }

    context("indexing and length are code-point exact") {
        val boa = Interpreter()
        boa.exec("t = 'a\uD83D\uDE00b\uD83D\uDE00c'") // a😀b😀c
        test("len counts code points") {
            boa.exec("len(t)") shouldBe listOf("5")
        }
        test("positive and negative indices land on code points") {
            boa.exec("t[1]") shouldBe listOf("'\uD83D\uDE00'")
            boa.exec("t[2]") shouldBe listOf("'b'")
            boa.exec("t[-2]") shouldBe listOf("'\uD83D\uDE00'")
        }
        test("the index domain agrees with len") {
            shouldThrow<IndexError> { boa.exec("t[5]") }
                .render() shouldBe "IndexError: string index out of range"
        }
    }

    context("slicing is code-point exact") {
        val boa = Interpreter()
        boa.exec("t = 'a\uD83D\uDE00b\uD83D\uDE00c'")
        test("reversal keeps surrogate pairs intact") {
            boa.exec("t[::-1]") shouldBe listOf("'c\uD83D\uDE00b\uD83D\uDE00a'")
        }
        test("bounds and steps count code points") {
            boa.exec("t[1:4]") shouldBe listOf("'\uD83D\uDE00b\uD83D\uDE00'")
            boa.exec("t[::2]") shouldBe listOf("'abc'")
        }
    }

    context("membership is boundary-safe") {
        val boa = Interpreter()
        boa.exec("t = 'a\uD83D\uDE00b\uD83D\uDE00c'")
        test("whole code points are found") {
            boa.exec("'\uD83D\uDE00' in t") shouldBe listOf("True")
            boa.exec("'b' in t") shouldBe listOf("True")
            boa.exec("'' in t") shouldBe listOf("True")
        }
        test("a lone surrogate is not found inside a pair") {
            boa.exec("chr(0xDC00) in '\uD83D\uDE00'") shouldBe listOf("False")
        }
    }

    context("iteration walks code points") {
        val boa = Interpreter()
        boa.exec("t = 'a\uD83D\uDE00b'")
        test("for/list/tuple see whole characters") {
            boa.exec("list(t)") shouldBe listOf("['a', '\uD83D\uDE00', 'b']")
            boa.exec("tuple(t)") shouldBe listOf("('a', '\uD83D\uDE00', 'b')")
        }
        test("reversed yields code points in reverse") {
            boa.exec("list(reversed(t))") shouldBe listOf("['b', '\uD83D\uDE00', 'a']")
        }
    }

    context("ordering is code-point order, not UTF-16 char order") {
        val boa = Interpreter()
        test("U+FFFF sorts below an astral character") {
            // Java's char compareTo says the opposite: 0xFFFF > 0xD83D.
            boa.exec("'\uFFFF' < '\uD83D\uDE00'") shouldBe listOf("True")
        }
        test("sorted, min and max follow") {
            boa.exec("sorted(['\uD83D\uDE00', 'z'])") shouldBe listOf("['z', '\uD83D\uDE00']")
            boa.exec("min('z\uD83D\uDE00')") shouldBe listOf("'z'")
            boa.exec("max('z\uD83D\uDE00')") shouldBe listOf("'\uD83D\uDE00'")
        }
    }

    context("ord and chr") {
        val boa = Interpreter()
        test("round-trip through the full code-point range") {
            boa.exec("ord('a')") shouldBe listOf("97")
            boa.exec("ord('\uD83D\uDE00')") shouldBe listOf("128512")
            boa.exec("chr(97)") shouldBe listOf("'a'")
            boa.exec("chr(0x1F600)") shouldBe listOf("'\uD83D\uDE00'")
            boa.exec("chr(True)") shouldBe listOf("'\\x01'")
            boa.exec("ord(chr(0x10FFFF))") shouldBe listOf("1114111")
        }
        test("ord errors match CPython byte for byte") {
            boa.err("ord('ab')") shouldBe
                    "TypeError: ord() expected a character, but string of length 2 found"
            boa.err("ord('')") shouldBe
                    "TypeError: ord() expected a character, but string of length 0 found"
            boa.err("ord(5)") shouldBe
                    "TypeError: ord() expected string of length 1, but int found"
            boa.err("ord('a', 'b')") shouldBe
                    "TypeError: ord() takes exactly one argument (2 given)"
        }
        test("chr errors match CPython byte for byte") {
            boa.err("chr(0x110000)") shouldBe "ValueError: chr() arg not in range(0x110000)"
            boa.err("chr(-1)") shouldBe "ValueError: chr() arg not in range(0x110000)"
            boa.err("chr(1.0)") shouldBe
                    "TypeError: 'float' object cannot be interpreted as an integer"
        }
    }

    context("search methods report code-point offsets") {
        val boa = Interpreter()
        boa.exec("t = 'a\uD83D\uDE00b\uD83D\uDE00c'")
        test("find and index") {
            boa.exec("t.find('b')") shouldBe listOf("2")
            boa.exec("t.find('\uD83D\uDE00', 2)") shouldBe listOf("3")
            boa.exec("t.index('\uD83D\uDE00')") shouldBe listOf("1")
            shouldThrow<ValueError> { boa.exec("t.index('z')") }
                .render() shouldBe "ValueError: substring not found"
        }
        test("count, including code-point bounds") {
            boa.exec("t.count('\uD83D\uDE00')") shouldBe listOf("2")
            boa.exec("t.count('\uD83D\uDE00', 1, 4)") shouldBe listOf("2")
        }
        test("a positive start past the string means no match, even for ''") {
            boa.exec("'abc'.find('', 4)") shouldBe listOf("-1")
            boa.exec("'abc'.count('', 4)") shouldBe listOf("0")
            boa.exec("'abc'.startswith('', 4)") shouldBe listOf("False")
            boa.exec("'abc'.find('', 3)") shouldBe listOf("3")
        }
    }

    context("affix tests are code-point exact") {
        val boa = Interpreter()
        boa.exec("t = 'a\uD83D\uDE00b\uD83D\uDE00c'")
        test("startswith and endswith, including tuple candidates") {
            boa.exec("t.startswith('a\uD83D\uDE00')") shouldBe listOf("True")
            boa.exec("t.startswith(('x', 'a\uD83D\uDE00'))") shouldBe listOf("True")
            boa.exec("t.endswith(('\uD83D\uDE00c',))") shouldBe listOf("True")
            boa.exec("'abc'.startswith('b', 1, 3)") shouldBe listOf("True")
        }
        test("a lone high surrogate is not a prefix of a pair") {
            boa.exec("'\uD83D\uDE00'.startswith(chr(0xD83D))") shouldBe listOf("False")
        }
    }

    context("casing titlecases per code point") {
        val boa = Interpreter()
        test("capitalize uses titlecase (CPython 3.8+)") {
            // ǆ (U+01C6) titlecases to ǅ (U+01C5), not Ǆ.
            boa.exec("'\u01C6on'.capitalize()") shouldBe listOf("'\u01C5on'")
        }
        test("astral cased letters case correctly") {
            // Deseret 𐐨 (small) capitalizes to 𐐀 (capital).
            boa.exec("'\uD801\uDC28bc'.capitalize()") shouldBe listOf("'\uD801\uDC00bc'")
            boa.exec("'\uD83D\uDE00'.capitalize()") shouldBe listOf("'\uD83D\uDE00'")
        }
        test("title walks code points with the letter rule") {
            boa.exec("'\u01C6on \u01C6on'.title()") shouldBe listOf("'\u01C5on \u01C5on'")
            boa.exec("'a1a'.title()") shouldBe listOf("'A1A'")
        }
    }

    context("predicates see astral characters") {
        val boa = Interpreter()
        test("astral digits and letters") {
            boa.exec("'\uD835\uDFD8'.isdigit()") shouldBe listOf("True")  // 𝟘
            boa.exec("'\uD801\uDC28'.isalpha()") shouldBe listOf("True")  // 𐐨
            boa.exec("'\uD83D\uDE00'.isalpha()") shouldBe listOf("False")
        }
    }

    context("strip strips code points") {
        val boa = Interpreter()
        test("default whitespace strip is unaffected") {
            boa.exec("'  a\uD83D\uDE00  '.strip()") shouldBe listOf("'a\uD83D\uDE00'")
        }
        test("an astral strip set removes whole characters") {
            boa.exec("'\uD83D\uDE00x\uD83D\uDE00'.strip('\uD83D\uDE00')") shouldBe listOf("'x'")
            boa.exec("'xxa\uD83D\uDE00xx'.strip('x')") shouldBe listOf("'a\uD83D\uDE00'")
        }
        test("a shared surrogate half is never sheared") {
            // 😁 (U+1F601) shares its high surrogate with 😀 (U+1F600).
            boa.exec("'\uD83D\uDE01'.strip('\uD83D\uDE00')") shouldBe listOf("'\uD83D\uDE01'")
        }
    }

    context("split and replace operate on code points") {
        val boa = Interpreter()
        boa.exec("t = 'a\uD83D\uDE00b\uD83D\uDE00c'")
        test("split on an astral separator") {
            boa.exec("t.split('\uD83D\uDE00')") shouldBe listOf("['a', 'b', 'c']")
            boa.exec("t.split('\uD83D\uDE00', 1)") shouldBe listOf("['a', 'b\uD83D\uDE00c']")
            boa.exec("'a b  c'.split()") shouldBe listOf("['a', 'b', 'c']")
        }
        test("replace, including the empty pattern between code points") {
            boa.exec("'abc'.replace('b', '\uD83D\uDE00')") shouldBe listOf("'a\uD83D\uDE00c'")
            boa.exec("'a\uD83D\uDE00b'.replace('', '-')") shouldBe listOf("'-a-\uD83D\uDE00-b-'")
            boa.exec("'ab'.replace('', '-', 2)") shouldBe listOf("'-a-b'")
        }
    }

    context("zfill measures width in code points") {
        val boa = Interpreter()
        test("padding and the sign rule") {
            boa.exec("'\uD83D\uDE00'.zfill(3)") shouldBe listOf("'00\uD83D\uDE00'")
            boa.exec("'-7'.zfill(4)") shouldBe listOf("'-007'")
        }
    }

    context("pinned deviation: arity wording") {
        val boa = Interpreter()
        test("one-argument builtins spell the count out, matching CPython") {
            boa.err("len('a', 'b')") shouldBe
                    "TypeError: len() takes exactly one argument (2 given)"
        }
    }

    context("repr escapes lone surrogates") {
        val boa = Interpreter()
        test("chr-minted lone surrogates render escaped, pairs render raw") {
            boa.exec("chr(0xDC00)") shouldBe listOf("'\\udc00'")
            boa.exec("chr(0xD800)") shouldBe listOf("'\\ud800'")
            boa.exec("chr(0xD83D) + 'x'") shouldBe listOf("'\\ud83dx'")
            boa.exec("'\uD83D\uDE00'") shouldBe listOf("'\uD83D\uDE00'")
        }
    }
})