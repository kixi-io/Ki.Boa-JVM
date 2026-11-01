package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.BoaRaise
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith

/**
 * `sys` (`expr/SysModule.kt`): what the CPython cross-check
 * (`sys_time_cases.txt`) cannot cover, because the oracle runs inside
 * CPython or redirects its output: the host's `argv`, where `sys.stdout`
 * and `sys.stderr` write, what Boa says about itself, and how `SystemExit`
 * reaches the host.
 */
class SysModuleSpec : FunSpec({

    /** Runs [src] in a fresh interpreter, collecting echoes and `print` output in order. */
    fun run(src: String, setup: (Interpreter) -> Unit = {}): String {
        val interp = Interpreter()
        val out = StringBuilder()
        interp.printOut = { out.append(it) }
        setup(interp)
        for (chunk in Input.fileChunks(src.split("\n"))) interp.exec(chunk) { out.append(it).append('\n') }
        return out.toString().trimEnd('\n')
    }

    context("argv") {
        test("is empty unless the host sets it") {
            run("import sys\nsys.argv") shouldBe "[]"
        }

        test("is the host's list, copied into a list the script may change") {
            val host = listOf("plate.boa", "--plate", "P1")
            run("import sys\nsys.argv\nsys.argv.append('x')\nsys.argv[1:]") { it.argv = host } shouldBe
                "['plate.boa', '--plate', 'P1']\n['--plate', 'P1', 'x']"
            host shouldBe listOf("plate.boa", "--plate", "P1")
        }

        test("belongs to one interpreter") {
            val a = Interpreter().apply { argv = listOf("a.boa") }
            val b = Interpreter()
            a.exec("import sys")
            b.exec("import sys")
            a.evalExpr("sys.argv") shouldBe mutableListOf<Any?>("a.boa")
            b.evalExpr("sys.argv") shouldBe mutableListOf<Any?>()
        }
    }

    context("stdout and stderr") {
        test("write where print writes, in order, and return the characters written") {
            run("import sys\nprint('a', end='')\nn = sys.stdout.write('é😀')\n_ = sys.stderr.write('!')\nprint(n)") shouldBe "aé😀!2"
        }

        test("print(file=sys.stderr) reaches the host's sink") {
            run("import sys\nprint('plate reader offline', file=sys.stderr)") shouldBe "plate reader offline"
        }

        test("follow the host's redirection made after the import") {
            val interp = Interpreter()
            val first = StringBuilder()
            val second = StringBuilder()
            interp.printOut = { first.append(it) }
            interp.exec("import sys\nsys.stdout.write('one')")
            interp.printOut = { second.append(it) }
            interp.exec("sys.stdout.write('two')")
            first.toString() shouldBe "one"
            second.toString() shouldBe "two"
        }

        test("are text streams with CPython's messages") {
            run("import sys\nsys.stdout\nsys.stderr.name, sys.stdout.encoding, sys.stdout.writable()") shouldBe
                "<_io.TextIOWrapper name='<stdout>' mode='w' encoding='utf-8'>\n('<stderr>', 'utf-8', True)"
            shouldThrow<BoaError> { run("import sys\nsys.stdout.write(5)") }.render() shouldBe
                "TypeError: write() argument must be str, not int"
        }
    }

    context("what Boa reports") {
        test("CPython 3.12 compatibility, and its own name and version") {
            run("import sys\nsys.version_info[:2], sys.implementation.name") shouldBe "((3, 12), 'boa')"
            run("import sys\nsys.version") shouldBe "'3.12.3 (Boa ${Boa.VERSION})'"
            run("import sys\nsys.implementation.version is sys.version_info, sys.implementation.cache_tag") shouldBe "(True, None)"
            run("import sys\nsys.implementation").shouldStartWith("namespace(name='boa', cache_tag=None, version=sys.version_info(")
        }

        test("the platform as CPython names it") {
            val os = System.getProperty("os.name").lowercase()
            val expected = when {
                os.startsWith("windows") -> "win32"
                os.startsWith("mac") -> "darwin"
                else -> "linux"
            }
            run("import sys\nsys.platform") shouldBe "'$expected'"
        }

        test("getrecursionlimit is the limit the interpreter enforces") {
            run("import sys\nsys.getrecursionlimit()") shouldBe "1000"
            run("import sys\ndef depth(n):\n    return depth(n + 1)\ntry:\n    depth(0)\nexcept RecursionError as e:\n    str(e)") shouldBe
                "'maximum recursion depth exceeded'"
        }

        test("sys.modules and sys.path are not provided") {
            shouldThrow<BoaError> { run("import sys\nsys.modules") }.render() shouldBe
                "AttributeError: module 'sys' has no attribute 'modules'"
            shouldThrow<BoaError> { run("import sys\nsys.path") }.render() shouldBe
                "AttributeError: module 'sys' has no attribute 'path'"
        }
    }

    context("exit") {
        test("raises SystemExit to the host, with its code") {
            val e = shouldThrow<BoaRaise> { run("import sys\nsys.exit(3)") }
            e.render() shouldBe "SystemExit: 3"
            e.instance.dict["code"] shouldBe java.math.BigInteger.valueOf(3)
            shouldThrow<BoaRaise> { run("import sys\nsys.exit()") }.render() shouldBe "SystemExit"
        }

        test("is not caught by `except Exception`, as in CPython") {
            shouldThrow<BoaRaise> {
                run("import sys\ntry:\n    sys.exit(1)\nexcept Exception:\n    print('swallowed')")
            }.render() shouldBe "SystemExit: 1"
        }
    }
})
