package io.kixi.boa

import io.kixi.boa.expr.BoaCallable
import io.kixi.boa.expr.BoaContextManager
import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.BoaClass
import io.kixi.boa.expr.Py
import io.kixi.boa.expr.Exceptions
import io.kixi.boa.expr.Modules
import io.kixi.boa.expr.SyntaxError
import io.kixi.boa.expr.TypeError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.math.BigInteger

/**
 * Phase C (`docs/BoaFoundations-design.md`): what the CPython cross-check
 * (`foundations_cases.txt`) cannot cover. That is Boa's own syntax inside
 * the new statements, the host-facing APIs (modules and native context
 * managers), and messages CPython raises before its REPL would show them.
 * Every message with a CPython counterpart here was pinned against 3.12.3.
 */
class FoundationsSpec : FunSpec({

    val box = """
        class Box:
            def __init__(self, v):
                self.v = v
            def __enter__(self):
                return self
            def __exit__(self, t, v, tb):
                return False
    """.trimIndent()

    context("`as` in with and except headers") {
        test("binds a name in the header, and converts inside the header's brackets") {
            runBoa("$box\nwith Box(3cm as mm) as b:\n    b.v") shouldBe "30mm"
            runBoa("$box\nwith Box((2m as cm)) as b:\n    b.v") shouldBe "200cm"
            runBoa("$box\nwith Box([1m as cm][0]) as b:\n    b.v") shouldBe "100cm"
        }

        test("converts as usual in the bodies") {
            runBoa("try:\n    x = 1m as cm\nexcept ValueError as e:\n    pass\nx") shouldBe "100cm"
            runBoa("try:\n    1cm + 1g\nexcept TypeError as e:\n    (5mm as cm, str(e))") shouldBe
                "(0.5cm, 'incompatible units for +: cm (Length) and g (Mass)')"
        }

        test("the statements work under `# boa: python`") {
            runBoa(
                "# boa: python\n$box\nwith Box(2) as b:\n    b.v\n" +
                    "try:\n    1 / 0\nexcept ZeroDivisionError as e:\n    str(e)"
            ) shouldBe "2\n'division by zero'"
        }
    }

    context("exceptions reaching the host") {
        test("an uncaught user exception surfaces as a BoaError named for its class") {
            val e = shouldThrow<BoaError> {
                Interpreter().execProgram("class AssayError(ValueError):\n    pass\nraise AssayError('well B7')")
            }
            e.kind shouldBe "AssayError"
            e.render() shouldBe "AssayError: well B7"
            shouldThrow<BoaError> { Interpreter().execProgram("raise ValueError") }.render() shouldBe "ValueError"
        }

        test("the exception object is the one the script raised") {
            val boa = Interpreter()
            boa.execProgram("e = KeyError('k')")
            val raised = shouldThrow<BoaError> { boa.execProgram("raise e") }
            Exceptions.instanceFor(raised) shouldBeSameInstanceAs boa["e"]
        }

        test("interpreter errors are created as exception objects only when caught") {
            val e = shouldThrow<BoaError> { Interpreter().execProgram("1 / 0") }
            e.render() shouldBe "ZeroDivisionError: division by zero"
            val inst = Exceptions.instanceFor(e)
            inst.cls shouldBeSameInstanceAs Exceptions.ZERO_DIVISION_ERROR
            Exceptions.instanceFor(e) shouldBeSameInstanceAs inst
        }
    }

    context("exception classes") {
        test("BaseException.__init__ is reachable as a bound method and through the class") {
            runBoa("e = ValueError('x')\ne.__init__('y')\ne.args") shouldBe "('y',)"
            runBoa(
                "class E(Exception):\n    def __init__(self, m):\n        Exception.__init__(self, m + '!')\nstr(E('hi'))"
            ) shouldBe "'hi!'"
        }

        test("the built-in classes are shared, so scripts can't change them") {
            shouldThrow<TypeError> { runBoa("ValueError.x = 1") }.detail shouldBe
                "cannot set 'x' attribute of immutable type 'ValueError'"
            shouldThrow<TypeError> { runBoa("delattr(ValueError, 'args')") }.detail shouldBe
                "cannot set 'args' attribute of immutable type 'ValueError'"
            shouldThrow<TypeError> { runBoa("delattr(object, 'x')") }.detail shouldBe
                "cannot set 'x' attribute of immutable type 'object'"
        }

        test("an exception class is printable and usable as a key") {
            runBoa("d = {ValueError: 'v'}\nd[ValueError], str(KeyError), f'{ValueError(3)}'") shouldBe
                "('v', \"<class 'KeyError'>\", '3')"
        }
    }

    context("syntax") {
        fun syntax(src: String) = shouldThrow<SyntaxError> { Interpreter().exec(src) }.detail

        test("CPython's messages") {
            syntax("try:\n    pass\nexcept A, B:\n    pass") shouldBe "multiple exception types must be parenthesized"
            syntax("try:\n    pass\nexcept:\n    pass\nexcept A:\n    pass") shouldBe "default 'except:' must be last"
            syntax("try:\n    pass\nelse:\n    pass") shouldBe "expected 'except' or 'finally' block"
            syntax("try:\n    pass") shouldBe "expected 'except' or 'finally' block"
        }

        test("a relative import in a script has no package to be relative to, in Python mode") {
            // With Ki syntax a script counts from its own folder instead (CratesSpec).
            shouldThrow<BoaError> { runBoa("# boa: python\nfrom . import x") }.render() shouldBe
                "ImportError: attempted relative import with no known parent package"
        }
    }

    context("host modules") {
        var built = 0
        Modules.register("testhost.tools") {
            built++
            mapOf(
                "double" to BoaCallable("double", 1, 1) { args -> (args[0] as BigInteger) * BigInteger.TWO },
                "VERSION" to "1.0",
                "_private" to 0
            )
        }

        test("a registered module imports by its dotted name, its parent as a package") {
            runBoa("import testhost.tools\ntesthost.tools.double(4)") shouldBe "8"
            runBoa("from testhost.tools import double as d, VERSION\nd(5), VERSION") shouldBe "(10, '1.0')"
            runBoa("from testhost import tools\ntools.VERSION") shouldBe "'1.0'"
            runBoa("import testhost.tools as t\nt") shouldBe "<module 'testhost.tools' (built-in)>"
            runBoa("from testhost.tools import *\nVERSION, double(1)") shouldBe "('1.0', 2)"
        }

        test("`import *` skips names starting with an underscore") {
            shouldThrow<BoaError> { runBoa("from testhost.tools import *\n_private") }.render() shouldBe
                "NameError: name '_private' is not defined"
        }

        test("each interpreter builds its own module once, so module state never leaks") {
            val a = Interpreter()
            val b = Interpreter()
            val before = built
            a.execProgram("import testhost.tools\nimport testhost.tools\ntesthost.tools.VERSION = '2.0'")
            built shouldBe before + 1
            b.execProgram("from testhost.tools import VERSION")
            b["VERSION"] shouldBe "1.0"
            a.evalExpr("testhost.tools.VERSION") shouldBe "2.0"
        }
    }

    context("native context managers") {
        class Recorder(val suppress: Boolean) : BoaContextManager {
            val log = ArrayList<String>()
            override fun enter(): Any? {
                log.add("enter")
                return "resource"
            }

            override fun exit(type: Any?, value: Any?, traceback: Any?): Any? {
                log.add(
                    if (type == null) "exit clean"
                    else "exit ${(type as BoaClass).name}: ${Py.str(value)}"
                )
                return suppress
            }
        }

        test("enter's value binds to the target, and exit runs after the body") {
            val rec = Recorder(suppress = false)
            val boa = Interpreter()
            boa["cm"] = rec
            boa.execProgram("with cm as r:\n    got = r")
            boa["got"] shouldBe "resource"
            rec.log shouldBe listOf("enter", "exit clean")
        }

        test("exit sees the exception and may suppress it") {
            val loud = Recorder(suppress = false)
            val boa = Interpreter()
            boa["cm"] = loud
            shouldThrow<BoaError> { boa.execProgram("with cm:\n    int('x')") }.kind shouldBe "ValueError"
            loud.log shouldBe listOf("enter", "exit ValueError: invalid literal for int() with base 10: 'x'")

            val quiet = Recorder(suppress = true)
            boa["cm"] = quiet
            boa.execProgram("with cm:\n    1 / 0\nafter = True")
            boa["after"] shouldBe true
        }
    }
})
