package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * `time` (`expr/TimeModule.kt`): what the CPython cross-check
 * (`sys_time_cases.txt`) cannot pin, because it depends on the clock or the
 * machine's zone: the clocks against the JVM's, local time against
 * `java.time` in the JVM's default zone, and `sleep` against a host that
 * stops the script.
 */
class TimeModuleSpec : FunSpec({

    fun eval(interp: Interpreter, src: String): Any? = interp.evalExpr(src)

    fun interp(): Interpreter = Interpreter().also { it.exec("import time") }

    context("the clocks") {
        test("time() and time_ns() read the wall clock") {
            val boa = interp()
            val before = System.currentTimeMillis() / 1000.0
            val t = eval(boa, "time.time()") as Double
            val after = System.currentTimeMillis() / 1000.0
            (t - before) shouldBeLessThan 1.0
            (after - t) shouldBeLessThan 1.0
            val ns = (eval(boa, "time.time_ns()") as java.math.BigInteger).toLong()
            Math.abs(ns / 1e9 - t) shouldBeLessThan 1.0
        }

        test("perf_counter and monotonic measure a step") {
            val boa = interp()
            boa.exec("a = time.perf_counter()\ntime.sleep(0.05)\nb = time.perf_counter()\nc = time.monotonic_ns()")
            val elapsed = eval(boa, "b - a") as Double
            (0.04 - elapsed) shouldBeLessThan 0.0
            elapsed shouldBeLessThan 5.0
        }
    }

    context("local time") {
        test("localtime() is the JVM's default zone, with its name and offset") {
            val secs = 1_793_520_000L
            val z = Instant.ofEpochSecond(secs).atZone(ZoneId.systemDefault())
            val boa = interp()
            boa.exec("t = time.localtime($secs)")
            eval(boa, "(t.tm_year, t.tm_mon, t.tm_mday, t.tm_hour, t.tm_min)") shouldBe
                runBoaTuple(z.year, z.monthValue, z.dayOfMonth, z.hour, z.minute)
            eval(boa, "t.tm_gmtoff") shouldBe java.math.BigInteger.valueOf(z.offset.totalSeconds.toLong())
            eval(boa, "t.tm_zone") shouldBe DateTimeFormatter.ofPattern("zzz", Locale.US).format(z)
            eval(boa, "time.mktime(t)") shouldBe secs.toDouble()
        }

        test("strftime without a time formats the local time now, ctime and asctime agree") {
            val boa = interp()
            val now = ZonedDateTime.now()
            val year = eval(boa, "time.strftime('%Y')") as String
            (year == now.year.toString() || year == (now.year + 1).toString()) shouldBe true
            eval(boa, "time.ctime(0) == time.asctime(time.localtime(0))") shouldBe true
        }

        test("timezone, altzone, daylight and tzname describe the default zone") {
            val boa = interp()
            val zone = ZoneId.systemDefault()
            val std = zone.rules.getStandardOffset(Instant.now())
            eval(boa, "time.timezone") shouldBe java.math.BigInteger.valueOf(-std.totalSeconds.toLong())
            eval(boa, "len(time.tzname), time.daylight in (0, 1)") shouldBe runBoaTuple(2, true)
        }
    }

    context("sleep") {
        test("a host that interrupts the script's thread stops it with KeyboardInterrupt") {
            var error: BoaError? = null
            val worker = Thread {
                error = try {
                    Interpreter().execProgram("import time\ntime.sleep(30)")
                    null
                } catch (e: BoaError) {
                    e
                }
            }
            worker.start()
            Thread.sleep(200)
            worker.interrupt()
            worker.join(5_000)
            error?.render() shouldBe "KeyboardInterrupt"
        }

        test("a script can catch the interrupt and clean up") {
            val out = ArrayList<String>()
            val worker = Thread {
                val boa = Interpreter()
                boa.printOut = { out.add(it) }
                boa.execProgram("import time\ntry:\n    time.sleep(30)\nexcept KeyboardInterrupt:\n    print('stopped')\n")
            }
            worker.start()
            Thread.sleep(200)
            worker.interrupt()
            worker.join(5_000)
            out shouldBe listOf("stopped\n")
        }
    }

    context("errors") {
        test("CPython's messages") {
            val boa = interp()
            shouldThrow<BoaError> { eval(boa, "time.localtime('x')") }.render() shouldBe
                "TypeError: 'str' object cannot be interpreted as an integer"
            shouldThrow<BoaError> { eval(boa, "time.gmtime(1e20)") }.render() shouldBe
                "OverflowError: timestamp out of range for platform time_t"
            shouldThrow<BoaError> { eval(boa, "time.mktime(5)") }.render() shouldBe
                "TypeError: Tuple or struct_time argument required"
        }
    }
})

/** A Boa tuple of Kotlin values, as `evalExpr` returns one (ints as BigInteger). */
private fun runBoaTuple(vararg items: Any?): io.kixi.boa.expr.BoaTuple = io.kixi.boa.expr.BoaTuple(
    items.map { if (it is Int) java.math.BigInteger.valueOf(it.toLong()) else it }
)
