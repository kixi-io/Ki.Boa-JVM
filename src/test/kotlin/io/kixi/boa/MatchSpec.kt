package io.kixi.boa

import io.kixi.boa.expr.SyntaxError
import io.kixi.boa.expr.TypeError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Python's `match` statement where Boa adds to it or where CPython cannot be
 * the oracle: quantity literals as patterns (KI_SYNTAX), annotation
 * enforcement on the names a pattern binds, `say` and `when` beside it, the
 * file chunker, and a Kotlin host reading the bindings. Everything Python
 * itself defines is pinned against CPython 3.12 by `match_cases.txt` in
 * [CPythonCrossCheckSpec].
 */
class MatchSpec : FunSpec({

    test("a quantity literal is a literal pattern, matched with ==") {
        runBoa("""
            def volume(v):
                match v:
                    case 0mL:
                        return 'empty'
                    case 5cm:
                        return 'five centimetres'
                    case -2°C:
                        return 'below freezing'
                    case Quantity() as q if q > 1.L:
                        return 'more than a litre'
                    case _:
                        return 'other'
            say [volume(v) for v in (0mL, 0.L, 50mm, -2°C, 2.L, 3)]
        """.trimIndent()) shouldBe "['empty', 'empty', 'five centimetres', 'below freezing', 'more than a litre', 'other']"
    }

    test("python mode refuses a quantity literal pattern, as CPython would") {
        val e = shouldThrow<SyntaxError> {
            runBoa("""
                # boa: python
                match 5:
                    case 5cm:
                        pass
            """.trimIndent())
        }
        e.detail shouldBe "invalid syntax"
    }

    test("match and case stay names in python mode") {
        runBoa("""
            # boa: python
            match = [1, 2]
            case = match[0]
            match x := case:
                case 1:
                    print_value = (match, case, x)
            print_value
        """.trimIndent()) shouldBe "([1, 2], 1, 1)"
    }

    test("a name a pattern binds keeps its annotation, in full Boa") {
        val e = shouldThrow<TypeError> {
            runBoa("""
                n: int = 0
                match 'text':
                    case str() as n:
                        pass
            """.trimIndent())
        }
        e.detail shouldBe "can't assign value of type 'str' to variable 'n: int'"
    }

    test("python mode does not enforce the annotation, as CPython does not") {
        runBoa("""
            # boa: python
            n: int = 0
            match 'text':
                case str() as n:
                    pass
            n
        """.trimIndent()) shouldBe "'text'"
    }

    test("say and when inside cases") {
        runBoa("""
            for reading in [(1, 'ok'), (2, 'bubble'), 'blank']:
                match reading:
                    case (n, status):
                        when status:
                            'ok': say n
                            else: say "flagged " + status
                    case _:
                        say "skip"
        """.trimIndent()) shouldBe "1\nflagged bubble\nskip"
    }

    test("a file's match statement is one chunk, comments at column 0 included") {
        val src = """
            match 2:
                case 1:
                    say "one"
            # a comment between cases
                case 2:
                    say "two"
            say "after"
        """.trimIndent()
        Input.fileChunks(src.split("\n")).size shouldBe 2
        runBoa(src) shouldBe "two\nafter"
    }

    test("a Kotlin host reads the names a case bound") {
        val boa = Interpreter()
        boa.exec("""
            match {'well': 'B7', 'od': 0.42}:
                case {'well': well, **rest}:
                    pass
        """.trimIndent())
        boa.getKotlin("well") shouldBe "B7"
        boa.getKotlin("rest") shouldBe mapOf("od" to 0.42)
    }
})
