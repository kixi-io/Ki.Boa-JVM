package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * `datetime` (`expr/DateTimeModule.kt`): what the CPython cross-check
 * (`datetime_cases.txt`) cannot pin, because it depends on the clock or the
 * machine's zone (the oracle and the test may run in different zones), and
 * the deviations Boa documents.
 */
class DateTimeModuleSpec : FunSpec({

    fun interp(): Interpreter = Interpreter().also { it.exec("from datetime import date, time, datetime, timedelta, timezone") }

    fun eval(boa: Interpreter, src: String): Any? = boa.evalExpr(src)

    fun str(boa: Interpreter, src: String): String = io.kixi.boa.expr.Py.str(eval(boa, src))

    /** A local date and time as Python's `str(datetime)` writes it. */
    fun py(t: LocalDateTime): String = t.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))

    context("the clock and the local zone") {
        test("today() and now() read the JVM's clock in its default zone") {
            val boa = interp()
            val before = LocalDate.now()
            val today = str(boa, "date.today()")
            (today == before.toString() || today == LocalDate.now().toString()) shouldBe true
            val now = LocalDateTime.parse(str(boa, "datetime.now().isoformat()"))
            Math.abs(java.time.Duration.between(now, LocalDateTime.now()).seconds) shouldBe 0L
        }

        test("fromtimestamp() without a zone is local time, and timestamp() reads a naive value as local time") {
            val boa = interp()
            val secs = 1_793_520_000L
            val local = Instant.ofEpochSecond(secs).atZone(ZoneId.systemDefault()).toLocalDateTime()
            str(boa, "datetime.fromtimestamp($secs)") shouldBe py(local)
            eval(boa, "datetime.fromtimestamp($secs).timestamp()") shouldBe secs.toDouble()
            eval(boa, "datetime.fromtimestamp($secs.25).timestamp()") shouldBe secs + 0.25
            str(boa, "date.fromtimestamp($secs)") shouldBe local.toLocalDate().toString()
        }

        test("astimezone() without a zone gives the local zone as a named fixed offset") {
            val boa = interp()
            val instant = Instant.ofEpochSecond(1_793_520_000L)
            val z = instant.atZone(ZoneId.systemDefault())
            boa.exec("t = datetime(2026, 11, 1, 8, 0, tzinfo=timezone.utc).astimezone()")
            eval(boa, "t.utcoffset().total_seconds()") shouldBe z.offset.totalSeconds.toDouble()
            str(boa, "t.tzname()") shouldBe DateTimeFormatter.ofPattern("zzz", Locale.US).format(z)
            eval(boa, "t == datetime(2026, 11, 1, 8, 0, tzinfo=timezone.utc)") shouldBe true
            str(boa, "t.replace(tzinfo=None)") shouldBe py(z.toLocalDateTime())
        }

        test("strftime('%s') counts seconds as local time, as glibc does") {
            val boa = interp()
            val expected = LocalDateTime.of(2026, 11, 1, 9, 30).atZone(ZoneId.systemDefault()).toEpochSecond()
            str(boa, "datetime(2026, 11, 1, 9, 30).strftime('%s')") shouldBe expected.toString()
        }
    }

    context("in Boa's own syntax") {
        test("f-strings with a format spec, and `say` with a duration") {
            runBoa("from datetime import datetime\nt = datetime(2026, 11, 1, 9, 30)\nf\"plate read {t:%d %b %Y at %H:%M}\"") shouldBe
                "'plate read 01 Nov 2026 at 09:30'"
            runBoa("from datetime import timedelta\nincubation = timedelta(minutes=90)\nsay incubation") shouldBe "1:30:00"
        }

        test("datetimes as dict keys and set members") {
            runBoa(
                "from datetime import datetime, timedelta, timezone\n" +
                    "a = datetime(2026, 11, 1, 18, tzinfo=timezone(timedelta(hours=9)))\n" +
                    "b = datetime(2026, 11, 1, 9, tzinfo=timezone.utc)\n" +
                    "len({a, b}), {a: 'reading'}[b]"
            ) shouldBe "(1, 'reading')"
        }
    }

    context("documented deviations") {
        test("tzinfo is a type to test against, not a base class") {
            shouldThrow<BoaError> { runBoa("from datetime import tzinfo\nclass Lab(tzinfo):\n    pass") }.render() shouldBe
                "TypeError: inheriting from builtin type 'datetime.tzinfo' is not supported"
            shouldThrow<BoaError> { runBoa("from datetime import tzinfo\ntzinfo()") }.render() shouldBe
                "TypeError: cannot create 'datetime.tzinfo' instances: use datetime.timezone"
        }

        test("a type's __name__ is its full name, its __qualname__ the short one") {
            runBoa("from datetime import date\ndate.__name__, date.__qualname__") shouldBe "('datetime.date', 'date')"
        }

        test("abs() of a timedelta is not supported; negation and comparison are") {
            shouldThrow<BoaError> { runBoa("from datetime import timedelta\nabs(timedelta(-1))") }.render() shouldBe
                "TypeError: bad operand type for abs(): 'datetime.timedelta'"
            runBoa("from datetime import timedelta\nd = timedelta(-1)\n-d if d < timedelta(0) else d") shouldBe
                "datetime.timedelta(days=1)"
        }
    }
})
