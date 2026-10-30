package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.NameError
import io.kixi.boa.expr.SyntaxError
import io.kixi.boa.expr.TypeError
import io.kixi.types.TypeBags
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf

/**
 * Phase D (`docs/BoaTypeBags-design.md`): Ki type bags in Boa, against the
 * sample bags in `SampleBag.kt` (`tb`: Seq, Shape, Pairish; `tbx`: a member
 * on Seq; `lazykite`: discovered from its manifest, activated on reference).
 * Real bags (Ki.Bio, Ki.Sci) are exercised end to end in LabNexus, which has
 * them on its classpath.
 */
class TypeBagsSpec : FunSpec({

    SampleBags.ensure()

    fun boa(src: String) = runBoa(src)
    fun err(src: String) = shouldThrow<BoaError> { runBoa(src) }.render()

    context("literals") {
        test("read by the bag wherever an operand can be, and print as themselves") {
            boa(".seq(\"ACGT\")") shouldBe ".seq(\"ACGT\")"
            boa(".sq(ACGT)") shouldBe ".seq(\"ACGT\")"
            boa("s = .seq(\"AC\")\n[s, .seq(\"G\")]") shouldBe "[.seq(\"AC\"), .seq(\"G\")]"
            boa("def f():\n    return .shape(circle)\nf()") shouldBe ".shape(circle)"
            // repr is the literal, which reads back; str the value's own text, as in KS.
            boa("repr(.seq(\"A\")), str(.seq(\"A\")), f'{.seq(\"T\")}'") shouldBe "('.seq(\"A\")', 'Seq(A)', 'Seq(T)')"
            boa("x = 1 if .seq(\"A\") else 2\nx") shouldBe "1"
        }

        test("after an operand, the same text is attribute access, as in Python") {
            boa("class A:\n    def seq(self, x):\n        return x * 2\na = A()\na.seq(\"A\"), a .seq(\"B\"), (a).seq(1)") shouldBe
                "('AA', 'BB', 2)"
            boa("s = .seq(\"ACGT\")\ns.reverse()") shouldBe ".seq(\"TGCA\")"
            boa("'ab' .upper(), .5") shouldBe "('AB', 0.5)"
        }

        test("not read under `# boa: python`, where CPython rejects them too") {
            shouldThrow<SyntaxError> { runBoa("# boa: python\nx = .seq(\"A\")") }
        }

        test("a literal no bag reads, a reserved KD literal, text the bag refuses") {
            err(".nosuch(1)") shouldStartWith "NameError: no type bag reads .nosuch(…) (available: "
            err(".id(1)") shouldBe "NameError: .id(…) is a KD literal Boa doesn't read"
            err(".seq(\"AXG\")") shouldBe "ValueError: Not a Seq: AXG"
            // Single quotes: the bare form is offered when the bag reads it (as KS writes a sequence).
            err(".seq('ACG')") shouldBe
                "ValueError: a type bag literal is KD, so its text is bare or in double quotes: .seq(ACG) or .seq(\"ACG\")"
            err(".seq('AC GT')") shouldBe "ValueError: a type bag literal is KD, so its text takes double quotes: .seq(\"AC GT\")"
            err(".shape('oval')") shouldBe "ValueError: a type bag literal is KD, so its text takes double quotes: .shape(\"oval\")"
            boa("try:\n    .seq(\"AXG\")\nexcept ValueError as e:\n    str(e)") shouldBe "'Not a Seq: AXG'"
            shouldThrow<SyntaxError> { Interpreter().exec("x = .seq(\"A\"") }.detail shouldBe
                "the .seq literal must close on its line (missing ')')"
        }
    }

    context("members") {
        test("properties and methods, with Boa values coming back") {
            boa(".seq(\"ACGT\").length, .seq(\"GGCA\").gc, .seq(\"\").gc") shouldBe "(4, 0.75, None)"
            boa("type(.seq(\"ACGT\").length)") shouldBe "<class 'int'>"
            boa(".seq(\"ACGT\").slice(1, 3), .seq(\"AACG\").trim(1)") shouldBe "(.seq(\"CG\"), .seq(\"AC\"))"
            boa(".seq(\"ACGT\").isPalindrome, .seq(\"AAA\").isPalindrome") shouldBe "(True, False)"
            boa("m = .seq(\"ACGT\").slice\nm(0, 1)") shouldBe ".seq(\"A\")"
        }

        test("CPython's errors for a missing member and a bad call") {
            err(".seq(\"A\").nothing") shouldBe "AttributeError: 'Seq' object has no attribute 'nothing'"
            err(".seq(\"A\").slice(1)") shouldBe "TypeError: slice() takes exactly 2 arguments (1 given)"
            err(".seq(\"A\").reverse(1)") shouldBe "TypeError: reverse() takes no arguments (1 given)"
            err(".seq(\"A\").slice(a=1)") shouldBe "TypeError: slice() takes no keyword arguments"
            err(".seq(\"A\").slice(0, 5)") shouldStartWith "IndexError: "
            err(".seq(\"A\").gc = 1") shouldBe "AttributeError: 'Seq' object attribute 'gc' is read-only"
            err(".seq(\"A\").zz = 1") shouldBe "AttributeError: 'Seq' object has no attribute 'zz'"
        }
    }

    context("the value protocol") {
        test("len, truth and `in` through the type's length and contains") {
            boa("len(.seq(\"ACG\")), bool(.seq(\"\")), bool(.seq(\"A\")), bool(.shape(circle))") shouldBe
                "(3, False, True, True)"
            boa("'CG' in .seq(\"ACGT\"), .seq(\"GA\") in .seq(\"ACGT\"), 5 in .seq(\"A\")") shouldBe "(True, False, False)"
            err("len(.shape(circle))") shouldBe "TypeError: object of type 'Shape' has no len()"
            err("1 in .shape(circle)") shouldBe "TypeError: argument of type 'Shape' is not iterable"
        }

        test("equality and hashing are the Kotlin class's") {
            boa(".seq(\"AC\") == .seq(\"AC\"), .seq(\"AC\") != .seq(\"AG\"), .seq(\"A\") == 'A'") shouldBe "(True, True, False)"
            boa("{.seq(\"AC\"): 1}[.seq(\"AC\")], len({.seq(\"A\"), .seq(\"A\"), .seq(\"C\")})") shouldBe "(1, 2)"
        }

        test("an ordered type orders by its sort keys; others refuse, as Python does") {
            boa(".seq(\"A\") < .seq(\"C\"), sorted([.seq(\"G\"), .seq(\"A\"), .seq(\"CA\")])") shouldBe
                "(True, [.seq(\"A\"), .seq(\"CA\"), .seq(\"G\")])"
            err(".shape(circle) < .shape(square)") shouldBe
                "TypeError: '<' not supported between instances of 'Shape' and 'Shape'"
            err(".seq(\"A\") < 1") shouldBe "TypeError: '<' not supported between instances of 'Seq' and 'int'"
        }

        test("type() is the bag type") {
            boa("type(.seq(\"A\")), type(.seq(\"A\")).__name__") shouldBe "(<class 'Seq'>, 'Seq')"
        }
    }

    context("import ki.<bag>") {
        test("functions, constants and types, as a module or by name") {
            boa("import ki.tb\nki.tb.revcomp(.seq(\"AAC\")), ki.tb.answer") shouldBe "(.seq(\"GTT\"), 42)"
            boa("import ki.tb as tb\ntb") shouldBe "<module 'ki.tb' (built-in)>"
            boa("from ki import tb\ntb.concat(.seq(\"A\"), .seq(\"C\"), .seq(\"G\"))") shouldBe ".seq(\"ACG\")"
            boa("from ki.tb import Seq, Shape, revcomp as rc, answer\nrc(.seq(\"A\")), answer, Seq") shouldBe
                "(.seq(\"T\"), 42, <class 'Seq'>)"
            boa("from ki.tb import *\nrevcomp(.seq(\"C\")), answer") shouldBe "(.seq(\"G\"), 42)"
            boa("import ki\nki") shouldBe "<module 'ki' (built-in)>"
        }

        test("types check, construct from text and nest") {
            boa("from ki.tb import Seq, Shape, Pairish\nisinstance(.seq(\"A\"), Seq), isinstance(.seq(\"A\"), Shape)") shouldBe
                "(True, False)"
            boa("from ki.tb import Seq\ntype(.seq(\"A\")) is Seq, Seq(\"ACG\"), Seq(.seq(\"T\"))") shouldBe
                "(True, .seq(\"ACG\"), .seq(\"T\"))"
            boa("from ki.tb import Seq, Shape\nissubclass(Seq, Seq), issubclass(Seq, Shape), issubclass(Seq, object)") shouldBe
                "(True, False, True)"
            err("from ki.tb import Seq\nSeq(5)") shouldBe "TypeError: Seq() argument must be str, not 'int'"
            err("from ki.tb import Seq\nSeq('XYZ')") shouldBe "ValueError: Not a Seq: XYZ"
            err("from ki.tb import Pairish\nPairish('x')") shouldBe "TypeError: Pairish has no literal to read text with"
            boa("from ki.tb import Seq\ndef f(s: Seq) -> int:\n    return s.length\nf(.seq(\"AC\"))") shouldBe "2"
        }

        test("CPython's import errors and the bag function's arity") {
            err("import ki.nosuch") shouldBe "ModuleNotFoundError: No module named 'ki.nosuch'"
            err("import ki.tb.revcomp") shouldBe
                "ModuleNotFoundError: No module named 'ki.tb.revcomp'; 'ki.tb' is not a package"
            err("from ki.tb import nothing") shouldBe
                "ImportError: cannot import name 'nothing' from 'ki.tb' (unknown location)"
            err("from ki.tb import concat\nconcat(.seq(\"A\"))") shouldBe "TypeError: concat() takes at least 2 arguments (1 given)"
            err("from ki.tb import revcomp\nrevcomp(1, 2)") shouldBe "TypeError: revcomp() takes exactly one argument (2 given)"
            err("from ki.tb import revcomp\nrevcomp(5)") shouldBe "TypeError: bad argument type for revcomp()"
        }

        test("a discovered bag is created when a script first refers to it, and not before") {
            TypeBags.isActive("lazykite") shouldBe false
            boa("'nothing yet'")
            LazyKiteBag.created shouldBe 0
            boa("import ki.lazykite\nki.lazykite.windy") shouldBe "7"
            TypeBags.isActive("lazykite") shouldBe true
            LazyKiteBag.created shouldBe 1
            boa(".kite(3).n") shouldBe "3"
        }
    }

    context("the Kotlin seam") {
        test("bag values pass between host and script unchanged") {
            val boa = Interpreter()
            boa["p"] = PairImpl(1, 2)
            boa.execProgram("s = .seq(\"ACGT\")\nn = p.sum\nkind = type(p).__name__")
            boa.getKotlin("s").shouldBeInstanceOf<Seq>()
            boa.getKotlin("n") shouldBe 3L
            boa["kind"] shouldBe "Pairish"
            boa.evalExpr("repr(p)") shouldBe "PairImpl(a=1, b=2)"
        }

        test("a program compiled before the bag is used reads the literal when it runs") {
            val program = BoaProgram.compile("g = .seq(\"GGCA\").gc")
            val boa = Interpreter()
            boa.execProgram(program)
            boa["g"] shouldBe 0.75
            shouldThrow<NameError> { Interpreter().execProgram(BoaProgram.compile(".nosuch(1)")) }
            shouldThrow<TypeError> { Interpreter().execProgram("from ki.tb import Seq\nSeq(1)") }
        }
    }
})
