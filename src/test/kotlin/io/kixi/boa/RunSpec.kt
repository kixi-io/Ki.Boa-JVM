package io.kixi.boa

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

/** The `boa` command: running files, `-c`, stdin, and its exit codes. */
class RunSpec : StringSpec({

    "a file runs as in Python: only what it prints is shown" {
        script("x = 6\nx * 7\nprint(x)\n") { boa(it) shouldBe Ran(0, "6\n", "") }
    }

    "blocks and functions in a file run whole" {
        script("def twice(n):\n    return n * 2\n\nfor i in range(3):\n    print(twice(i))\n") {
            boa(it) shouldBe Ran(0, "0\n2\n4\n", "")
        }
    }

    "a script sees its arguments, and its SystemExit is the exit code" {
        script("import sys\nprint(sys.argv[1:])\nsys.exit(3)\n") {
            boa(it, "a", "-b") shouldBe Ran(3, "['a', '-b']\n", "")
        }
    }

    "an uncaught error stops the script with a traceback and exit code 1" {
        script("print(1)\n1 / 0\nprint(2)\n") {
            val ran = boa(it)
            ran.code shouldBe 1
            ran.out shouldBe "1\n"
            ran.err shouldContain "line 2"
            ran.err shouldContain "ZeroDivisionError: division by zero"
        }
    }

    "-c prints the values of expressions" {
        boa("-c", "2 ** 10 // 3") shouldBe Ran(0, "341\n", "")
        boa("-c", "1 / 0").code shouldBe 1
    }

    "a program can come from stdin" {
        val original = System.`in`
        System.setIn("for i in range(2):\n    print(i)\n".byteInputStream())
        try {
            boa() shouldBe Ran(0, "0\n1\n", "")
        } finally {
            System.setIn(original)
        }
    }

    "a bad command line is exit code 2" {
        boa("no-such-file.boa") shouldBe
            Ran(2, "", "boa: can't open file 'no-such-file.boa': No such file or directory\n")
        boa("-c").code shouldBe 2
        boa("-x").code shouldBe 2
    }
})

private data class Ran(val code: Int, val out: String, val err: String)

private fun boa(vararg args: String): Ran {
    val out = ByteArrayOutputStream()
    val err = ByteArrayOutputStream()
    val (oldOut, oldErr) = System.out to System.err
    System.setOut(PrintStream(out, true, Charsets.UTF_8))
    System.setErr(PrintStream(err, true, Charsets.UTF_8))
    val code = try {
        Run.run(arrayOf(*args))
    } finally {
        System.setOut(oldOut)
        System.setErr(oldErr)
    }
    fun text(b: ByteArrayOutputStream) = b.toString(Charsets.UTF_8).replace("\r\n", "\n")
    return Ran(code, text(out), text(err))
}

private fun script(src: String, test: (String) -> Unit) {
    val file = File.createTempFile("boa-run", ".boa")
    try {
        file.writeText(src)
        test(file.path)
    } finally {
        file.delete()
    }
}
