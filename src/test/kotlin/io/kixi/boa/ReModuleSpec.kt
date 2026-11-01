package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs

/**
 * `re` (CHANGELOG, "re, json and csv"): what the CPython cross-check
 * (`re_cases.txt`, `re_random_cases.txt`) cannot show. That is Boa's
 * documented deviations, the limits of `java.util.regex` Boa reports
 * instead of answering wrongly, positions in text outside the BMP, and
 * compiled patterns shared between interpreters.
 */
class ReModuleSpec : FunSpec({

    fun error(src: String): String = shouldThrow<BoaError> { runBoa(src) }.render()

    context("lab data") {
        test("sample ids, with named groups") {
            runBoa(
                """
                import re
                pat = re.compile(r'(?P<protein>[A-Z]{3})-(?P<num>\d{3})')
                [(m['protein'], int(m['num'])) for m in pat.finditer('BSA-001, HSA-017; bad: BS-1')]
                """.trimIndent()
            ) shouldBe "[('BSA', 1), ('HSA', 17)]"
        }

        test("open reading frames in a sequence, lazily up to the first stop codon") {
            runBoa(
                """
                import re
                seq = 'CCATGAAATTTTAGGGATGCCCTGA'
                [(m.start(), m.group()) for m in re.finditer(r'ATG(?:[ACGT]{3})*?(?:TAA|TAG|TGA)', seq)]
                """.trimIndent()
            ) shouldBe "[(2, 'ATGAAATTTTAG'), (16, 'ATGCCCTGA')]"
        }

        test("a long sequence repeats a one-character alternation without recursing") {
            runBoa("import re\nre.fullmatch(r'(?:A|C|G|T)*', 'ACGT' * 50000).end()") shouldBe "200000"
        }
    }

    context("positions are code points, as in CPython") {
        test("spans, slices and look-behinds across emoji") {
            runBoa("import re\ns = 'x😀y😀z'\nre.search('y', s).span(), re.search(r'(?<=😀)z', s).span(), re.split('😀', s)") shouldBe
                "((2, 3), (4, 5), ['x', 'y', 'z'])"
        }

        test("word boundaries see letters outside the BMP") {
            runBoa("import re\nre.findall(r'\\b\\w+\\b', '𝐀𝐁 c 𠀀x')") shouldBe "['𝐀𝐁', 'c', '𠀀x']"
        }
    }

    context("documented deviations") {
        test("flags are plain ints, not RegexFlag members") {
            runBoa("import re\nre.I, re.I | re.M, re.NOFLAG, re.compile('a', re.I | re.M)") shouldBe
                "(2, 10, 0, re.compile('a', re.IGNORECASE|re.MULTILINE))"
        }

        test("the types print without their module, and groupindex is a plain dict") {
            runBoa("import re\nre.Pattern, re.Match, re.compile('(?P<x>a)').groupindex") shouldBe
                "(<class 'Pattern'>, <class 'Match'>, {'x': 1})"
            runBoa("import re\np = re.compile('(?P<x>a)')\np.groupindex['y'] = 2\np.groupindex") shouldBe "{'x': 1}"
        }

        test("re.error is shared by every interpreter, so it is immutable") {
            error("import re\nre.error.note = 1") shouldBe "TypeError: cannot set 'note' attribute of immutable type 'error'"
        }

        test("a subclass of re.error reaches its __init__ through super()") {
            runBoa(
                """
                import re
                class PatternError(re.error):
                    def __init__(self, msg):
                        super().__init__(msg, 'ab\ncd', 4)

                e = PatternError('bad well id')
                str(e), e.lineno, e.colno, isinstance(e, re.error)
                """.trimIndent()
            ) shouldBe "('bad well id at position 4 (line 2, column 2)', 2, 2, True)"
        }
    }

    context("what java.util.regex cannot do is reported, not answered wrongly") {
        test("a backreference inside a look-behind") {
            error("import re\nre.compile(r'(a)(?<=\\1)b')") shouldBe
                "NotImplementedError: this pattern needs a construct java.util.regex lacks: " +
                "Look-behind group does not have an obvious maximum length"
        }

        test("a repeat count past the JVM's int range") {
            error("import re\nre.compile('a{3000000000}')") shouldBe "NotImplementedError: a repeat count above 2147483647 is not supported"
        }

        test("a match that would exhaust Java's stack is a RecursionError") {
            error("import re\nre.match(r'(?:ab|cd)*', 'ab' * 200000)") shouldBe
                "RecursionError: maximum recursion depth exceeded while matching a regular expression (java.util.regex)"
        }
    }

    context("one compiled pattern for every interpreter") {
        test("re.compile returns the cached pattern, as CPython's cache does") {
            val a = Interpreter()
            val b = Interpreter()
            a.execProgram("import re\np = re.compile(r'P\\d+_[A-H]\\d{2}', re.I)")
            b.execProgram("import re\np = re.compile(r'P\\d+_[A-H]\\d{2}', re.I)")
            a["p"] shouldBeSameInstanceAs b["p"]
            b.execProgram("q = p.search('run p07_c04').group()")
            b["q"] shouldBe "p07_c04"
        }
    }

    context("Boa's own statements") {
        test("re inside functions, generators and comprehensions") {
            runBoa(
                """
                import re
                def wells(text):
                    for m in re.finditer(r'([A-H])(\d{1,2})', text):
                        yield m[1] + m[2].zfill(2)

                list(wells('A1 b2 H12')), {k: len(v) for k, v in re.findall(r'(\w+)=(\w*)', 'a=1 b= c=333')}
                """.trimIndent()
            ) shouldBe "(['A01', 'H12'], {'a': 1, 'b': 0, 'c': 3})"
        }
    }
})
