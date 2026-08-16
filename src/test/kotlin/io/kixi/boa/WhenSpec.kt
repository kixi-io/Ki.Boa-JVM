package io.kixi.boa

import io.kixi.boa.expr.SyntaxError
import io.kixi.boa.expr.TypeError
import io.kixi.boa.expr.ValueError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * The `when` structures — Boa's Kotlin-inspired statement and expression —
 * covering all matcher kinds (EQ, in, not in, is, is not, matches),
 * subject and subjectless forms, nesting, and capability gating.
 */
class WhenSpec : FunSpec({

    context("Statement form") {

        test("EQ matcher with else") {
            runBoa("""
                when 2:
                    1: say "one"
                    2: say "two"
                    else: say "other"
            """.trimIndent()) shouldBe "two"
        }

        test("first matching branch wins, later branches skipped") {
            runBoa("""
                when 1:
                    1: say "first"
                    1: say "second"
            """.trimIndent()) shouldBe "first"
        }

        test("comma-separated matchers") {
            runBoa("""
                for code in [301, 302, 404]:
                    when code:
                        301, 302: say "redirect"
                        else: say "other"
            """.trimIndent()) shouldBe "redirect\nredirect\nother"
        }

        test("no else and no match does nothing") {
            runBoa("""
                when 9:
                    1: say "one"
                say "after"
            """.trimIndent()) shouldBe "after"
        }

        test("in matcher with tuple, range() and range literal") {
            runBoa("""
                for n in [5, 15, 25, 99]:
                    when n:
                        in (25, 26): say "tuple"
                        in range(0, 10): say "range()"
                        in 10..20: say "literal"
                        else: say "none"
            """.trimIndent()) shouldBe "range()\nliteral\ntuple\nnone"
        }

        test("not in matcher") {
            runBoa("""
                when 7:
                    not in 1..5: say "outside"
                    else: say "inside"
            """.trimIndent()) shouldBe "outside"
        }

        test("is matcher: isinstance for types") {
            runBoa("""
                for v in [42, 3.14, "boa", [1]]:
                    when v:
                        is int: say "int"
                        is float: say "float"
                        is str: say "str"
                        else: say "other"
            """.trimIndent()) shouldBe "int\nfloat\nstr\nother"
        }

        test("is matcher: identity for None") {
            runBoa("""
                when None:
                    is None: say "nothing"
                    else: say "something"
            """.trimIndent()) shouldBe "nothing"
        }

        test("is not matcher") {
            runBoa("""
                when "x":
                    is not None: say "present"
            """.trimIndent()) shouldBe "present"
        }

        test("subjectless form: matchers are conditions, first truthy wins") {
            runBoa("""
                x = 7
                y = 12
                when:
                    x > 10: say "x big"
                    y > 10: say "y big"
                    else: say "small"
            """.trimIndent()) shouldBe "y big"
        }

        test("nested when") {
            runBoa("""
                when "a":
                    is str:
                        when 2:
                            2: say "str-two"
            """.trimIndent()) shouldBe "str-two"
        }
    }

    context("Expression form") {

        test("assigns the matched branch value") {
            runBoa("""
                score = 87
                grade = when score:
                    in 90..100: "A"
                    in 80..89: "B"
                    in 70..79: "C"
                    else: "F"
                grade
            """.trimIndent()) shouldBe "'B'"
        }

        test("else branch value when nothing matches") {
            runBoa("""
                g = when 30:
                    in 90..100: "A"
                    else: "F"
                g
            """.trimIndent()) shouldBe "'F'"
        }

        test("multi-statement branch runs its side effects") {
            runBoa("""
                total = 0
                label = when 0:
                    0:
                        total += 10
                        "fizz"
                    else: "buzz"
                say label
                say total
            """.trimIndent()) shouldBe "fizz\n10"
        }

        test("expression form inside a loop body") {
            runBoa("""
                for n in 1..4:
                    label = when n % 2:
                        0: "even"
                        else: "odd"
                    say label
            """.trimIndent()) shouldBe "odd\neven\nodd\neven"
        }

        test("expression form requires an else branch") {
            shouldThrow<SyntaxError> {
                runBoa("""
                    x = when 1:
                        1: "one"
                """.trimIndent())
            }
        }
    }

    context("matches matcher (regex)") {

        test("full match, not search") {
            runBoa("""
                when "abc":
                    matches "b": say "partial"
                    matches ".*b.*": say "full"
            """.trimIndent()) shouldBe "full"
        }

        test("raw string patterns") {
            runBoa("""
                when "42":
                    matches r"\d+": say "number"
                    else: say "not a number"
            """.trimIndent()) shouldBe "number"
        }

        test("file-extension routing") {
            runBoa("""
                for f in ["42.boa", "notes.kd", "app.ks", "readme.md"]:
                    when f:
                        matches r"\d+\.boa": say "numbered script"
                        matches r".*\.(kd|ks)": say "ki file"
                        else: say "other"
            """.trimIndent()) shouldBe "numbered script\nki file\nki file\nother"
        }

        test("comma-combinable with other matchers") {
            runBoa("""
                for v in ["boa1", "exact", "zzz"]:
                    when v:
                        matches r"boa\d", "exact": say "hit"
                        else: say "miss"
            """.trimIndent()) shouldBe "hit\nhit\nmiss"
        }

        test("works in the expression form") {
            runBoa("""
                kind = when "v1.2.3":
                    matches r"v\d+\.\d+\.\d+": "semver"
                    else: "other"
                kind
            """.trimIndent()) shouldBe "'semver'"
        }

        test("non-str subject falls through to later branches, not a TypeError") {
            // The design decision (see WhenMatchesSpec and BoaRules-design.md):
            // a subject the matcher can't apply to is a dispatch miss, not an
            // error — which is what makes heterogeneous when dispatch work.
            runBoa("""
                when 404:
                    matches "4.*": say "pattern"
                    is int: say "number"
                    else: say "other"
            """.trimIndent()) shouldBe "number"
        }

        test("non-str pattern raises TypeError") {
            shouldThrow<TypeError> {
                runBoa("""
                    when "x":
                        matches 42: say "no"
                """.trimIndent())
            }
        }

        test("invalid pattern raises ValueError") {
            shouldThrow<ValueError> {
                runBoa("""
                    when "x":
                        matches "(": say "no"
                """.trimIndent())
            }
        }

        test("matches requires a subject") {
            val e = shouldThrow<SyntaxError> {
                runBoa("""
                    when:
                        matches "x": say "no"
                """.trimIndent())
            }
            e.detail shouldContain "matches"
        }

        test("a variable literally named 'matches' still works as an EQ matcher") {
            runBoa("""
                matches = 5
                when 5:
                    matches: say "eq hit"
            """.trimIndent()) shouldBe "eq hit"
        }
    }

    context("Soft keyword & capability gating") {

        test("when remains a legal identifier") {
            runBoa("""
                when = 5
                when + 1
            """.trimIndent()) shouldBe "6"
        }

        test("python mode rejects when with CPython's error") {
            val e = shouldThrow<SyntaxError> {
                runBoa("""
                    # boa: python
                    when 1:
                        1: x = 1
                    """.trimIndent())
            }
            e.detail shouldBe "invalid syntax"
        }

        test("when has no inline one-liner form, unlike if") {
            // Probe-confirmed decision (Aug 2026): a when block contains
            // branches, not statements, so `when x: matcher: suite` is the
            // colon-after-colon shape Python itself rejects for inline
            // compounds (see FlowControlSpec's nested-inline pin). The
            // buffer accepts the line immediately — `when` can't join
            // Input's startsCompound without breaking `when = 5`, since
            // that test is first-token-based and `when` is a soft keyword —
            // and the parser rejects it. Header form (`when x:` then
            // indented branches) is the only form.
            val e = shouldThrow<SyntaxError> {
                runBoa("""when 1: 1: say "one"""")
            }
            e.detail shouldBe "invalid syntax"
        }
    }
})