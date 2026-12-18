package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe

/**
 * Stopping a running script: a host interrupts the script's thread, and the
 * script gets `KeyboardInterrupt`, as a Python program does on Ctrl-C. It
 * arrives at the next statement, so a loop that never sleeps is stopped too,
 * and it arrives once, so the script's own cleanup runs to its end.
 */
class InterruptSpec : FunSpec({

    /** Runs [src] on a thread, interrupts it a moment after it prints `started`, and gives what it printed and how it ended. */
    fun interrupted(src: String): Pair<List<String>, String?> {
        val out = java.util.Collections.synchronizedList(ArrayList<String>())
        var error: String? = null
        val worker = Thread {
            val boa = Interpreter()
            boa.printOut = { out.add(it.trimEnd('\n')) }
            error = try {
                boa.execProgram(src)
                null
            } catch (e: BoaError) {
                e.render()
            }
        }
        worker.start()
        val until = System.currentTimeMillis() + 5_000
        while ("started" !in out && System.currentTimeMillis() < until) Thread.sleep(5)
        Thread.sleep(60)                         // well past the line that printed it, into the loop or the sleep
        worker.interrupt()
        worker.join(5_000)
        worker.isAlive shouldBe false
        return out.toList() to error
    }

    test("a loop that never sleeps is stopped with KeyboardInterrupt") {
        val (_, error) = interrupted("print('started')\nn = 0\nwhile True:\n    n += 1\n")
        error shouldBe "KeyboardInterrupt"
    }

    test("a recursion that never loops is stopped too") {
        val (_, error) = interrupted(
            "print('started')\ndef spin(n):\n    if n > 0:\n        spin(n - 1)\n    return 0\nfor i in range(10 ** 9):\n    spin(50)\n")
        error shouldBe "KeyboardInterrupt"
    }

    test("the interrupt arrives once: cleanup may loop and sleep") {
        val (out, error) = interrupted(
            """
            |import time
            |print('started')
            |try:
            |    while True:
            |        pass
            |except KeyboardInterrupt:
            |    for i in range(3):
            |        time.sleep(0.01)
            |    print('cleaned up')
            |print('ended')
            """.trimMargin())
        error shouldBe null
        out shouldBe listOf("started", "cleaned up", "ended")
    }

    test("an interrupted sleep leaves later sleeps alone") {
        val (out, error) = interrupted(
            """
            |import time
            |print('started')
            |try:
            |    time.sleep(30)
            |except KeyboardInterrupt:
            |    time.sleep(0.01)
            |    print('slept again')
            """.trimMargin())
        error shouldBe null
        out shouldContain "slept again"
    }

    test("except Exception does not swallow it, and finally runs") {
        val (out, error) = interrupted(
            """
            |print('started')
            |try:
            |    try:
            |        while True:
            |            pass
            |    except Exception:
            |        print('swallowed')
            |finally:
            |    print('finally')
            """.trimMargin())
        error shouldBe "KeyboardInterrupt"
        out shouldBe listOf("started", "finally")
    }

    test("a script nobody interrupts is not disturbed") {
        runBoa("n = 0\nfor i in range(1000):\n    n += i\nsay n") shouldBe "499500"
    }
})
