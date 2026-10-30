package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path

/**
 * Phase E (`docs/BoaIO-design.md`): what the CPython cross-check
 * (`io_cases.txt`, `bytes_cases.txt`) cannot cover. That is `ki.io`, the
 * host's file access switch and working directory, the limits Boa states,
 * and text decoding across the reader's buffer boundaries.
 */
class IOSpec : FunSpec({

    fun boaIn(dir: Path, src: String): String {
        val interp = Interpreter()
        interp.workingDirectory = dir
        val out = ArrayList<String>()
        for (chunk in Input.fileChunks(src.split("\n"))) interp.exec(chunk) { out.add(it) }
        return out.joinToString("\n")
    }

    fun tmp(): Path = Files.createTempDirectory("boa-io-")

    context("ki.io") {
        test("whole-file reads and writes, text exactly as written, content first and target second") {
            val d = tmp()
            boaIn(d, """
                from ki.io import read, read_bytes, write, append, write_bytes
                write('one\r\ntwo\n', 'k.txt')
                append('three', 'k.txt')
                read('k.txt'), read_bytes('k.txt')
            """.trimIndent()) shouldBe "('one\\r\\ntwo\\nthree', b'one\\r\\ntwo\\nthree')"
            boaIn(d, "import ki.io\nki.io.write('é', 'l.txt', encoding='latin-1')\nki.io.read_bytes('l.txt'), ki.io.read('l.txt', encoding='latin-1')") shouldBe
                "(b'\\xe9', 'é')"
            boaIn(d, "from ki.io import write_bytes, read_bytes\nfrom pathlib import Path\nwrite_bytes(b'\\x01\\x02', Path('k.bin'))\nread_bytes(Path('k.bin'))") shouldBe
                "b'\\x01\\x02'"
        }

        test("lines() yields lines without their endings, lazily") {
            val d = tmp()
            Files.writeString(d.resolve("k.txt"), "a\r\nb\rc\nd")
            boaIn(d, "from ki.io import lines\nlist(lines('k.txt'))") shouldBe "['a', 'b', 'c', 'd']"
            boaIn(d, "from ki.io import lines\nit = lines('k.txt')\nnext(it), next(it)") shouldBe "('a', 'b')"
        }

        test("CPython-style errors") {
            val d = tmp()
            shouldThrow<BoaError> { boaIn(d, "import ki.io\nki.io.read('nope.txt')") }.render() shouldBe
                "FileNotFoundError: [Errno 2] No such file or directory: 'nope.txt'"
            shouldThrow<BoaError> { boaIn(d, "import ki.io\nki.io.write(5, 'x.txt')") }.render() shouldBe
                "TypeError: write() text must be str, not 'int'"
            shouldThrow<BoaError> { boaIn(d, "import ki.io\nki.io.write('x')") }.render() shouldBe
                "TypeError: write() missing required argument 'target' (pos 2)"
        }
    }

    context("the host's switches") {
        test("with file access off, every file operation is refused and memory still works") {
            val d = tmp()
            Files.writeString(d.resolve("a.txt"), "secret")
            val boa = Interpreter()
            boa.workingDirectory = d
            boa.fileAccess = false
            val refused = "PermissionError: file access is off in this interpreter"
            for (src in listOf(
                "open('a.txt')", "open('b.txt', 'w')", "from pathlib import Path\nPath('a.txt').exists()",
                "from pathlib import Path\nPath('a.txt').read_text()", "import os\nos.listdir()", "import os\nos.getcwd()",
                "import os.path\nos.path.exists('a.txt')", "import ki.io\nki.io.read('a.txt')", "from pathlib import Path\nPath.cwd()"
            )) {
                shouldThrow<BoaError> { boa.execProgram(src) }.render() shouldBe refused
            }
            boa.execProgram("import io\nfrom pathlib import Path\ns = io.StringIO()\ns.write('ok')\nv = s.getvalue()\np = str(Path('a') / 'b.txt')")
            boa["v"] shouldBe "ok"
            boa["p"] shouldBe "a" + java.io.File.separator + "b.txt"
            Files.exists(d.resolve("b.txt")) shouldBe false
        }

        test("PermissionError is catchable, so a script can fall back") {
            val boa = Interpreter()
            boa.fileAccess = false
            boa.execProgram("try:\n    open('x')\n    ok = True\nexcept PermissionError:\n    ok = False")
            boa["ok"] shouldBe false
        }

        test("each interpreter has its own working directory, os.chdir included") {
            val a = tmp()
            val b = tmp()
            Files.createDirectory(a.resolve("sub"))
            Files.writeString(a.resolve("sub/x.txt"), "from a")
            val ia = Interpreter().also { it.workingDirectory = a }
            val ib = Interpreter().also { it.workingDirectory = b }
            ia.execProgram("import os\nos.chdir('sub')\nt = open('x.txt').read()")
            ia["t"] shouldBe "from a"
            ia.workingDirectory shouldBe a.resolve("sub").toAbsolutePath()
            ib.execProgram("import os\nhere = os.listdir()")
            ib.getKotlin("here") shouldBe emptyList<Any?>()
        }
    }

    context("text files") {
        test("decoding and newline translation hold across the reader's buffer boundaries") {
            val d = tmp()
            // 80,002-byte lines: two-byte characters and \r\n pairs straddle 64 KiB chunks.
            val line = "é".repeat(40000)
            Files.write(d.resolve("big.txt"), ("$line\r\n").repeat(5).toByteArray(Charsets.UTF_8))
            boaIn(d, "lines = open('big.txt').readlines()\nok = True\nfor l in lines:\n    ok = ok and l == 'é' * 40000 + '\\n'\nlen(lines), ok") shouldBe "(5, True)"
            boaIn(d, "n = 0\nfor l in open('big.txt', newline=''):\n    n += l.endswith('\\r\\n')\nn") shouldBe "5"
        }

        test("a BOM-writing encoding writes its mark once") {
            val d = tmp()
            boaIn(d, "with open('u.txt', 'w', encoding='utf-16') as f:\n    f.write('a')\n    f.write('b')\nopen('u.txt', 'rb').read(), open('u.txt', encoding='utf-16').read()") shouldBe
                "1\n1\n(b'\\xff\\xfea\\x00b\\x00', 'ab')"
        }

        test("the stated limits say so") {
            val d = tmp()
            Files.writeString(d.resolve("a.txt"), "x")
            shouldThrow<BoaError> { boaIn(d, "open('a.txt', 'r+')") }.kind shouldBe "NotImplementedError"
            shouldThrow<BoaError> { boaIn(d, "f = open('a.txt')\nf.tell()") }.kind shouldBe "NotImplementedError"
            shouldThrow<BoaError> { boaIn(d, "f = open('a.txt')\nf.seek(1)") }.kind shouldBe "NotImplementedError"
            boaIn(d, "f = open('a.txt')\nf.read(), f.seek(0), f.read()") shouldBe "('x', 0, 'x')"
        }

        test("a file left open is flushed when it is collected") {
            val d = tmp()
            // In a function of its own, so no frame of this test still holds the interpreter.
            fun writeAndForget() {
                Interpreter().also { it.workingDirectory = d }.execProgram("f = open('late.txt', 'w')\nf.write('kept')")
            }
            writeAndForget()
            var tries = 0
            while (Files.size(d.resolve("late.txt")) == 0L && tries++ < 50) {
                System.gc()
                Thread.sleep(20)
            }
            Files.readString(d.resolve("late.txt")) shouldBe "kept"
        }
    }
})
