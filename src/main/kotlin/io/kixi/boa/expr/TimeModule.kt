package io.kixi.boa.expr

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * Python's `time`, CPython 3.12 semantics on the JVM's clocks:
 *
 * - `time()`, `time_ns()`: the wall clock, seconds (float) and nanoseconds (int) since the epoch
 * - `perf_counter()`, `perf_counter_ns()`, `monotonic()`, `monotonic_ns()`:
 *   the JVM's monotonic clock (`System.nanoTime`), for timing a step
 * - `sleep(secs)`: pauses the running script; a host that interrupts the
 *   thread (a Stop button) gets `KeyboardInterrupt`
 * - `gmtime`, `localtime`, `mktime`, `asctime`, `ctime`, `strftime`,
 *   `strptime`, `struct_time`, and the local zone's `timezone`, `altzone`,
 *   `daylight` and `tzname`
 *
 * Local time is the JVM's default zone. `strftime` follows glibc's
 * directives, flags (`%-d`, `%_H`, `%^a`) and C-locale names, as CPython
 * on Linux prints them ([TimeFormat]).
 */
internal object TimeModule {

    /** `time.struct_time`: nine tuple fields, then `tm_zone` and `tm_gmtoff` as attributes only. */
    val STRUCT_TIME: StructSeqType = StructSeqType(
        "time.struct_time",
        listOf("tm_year", "tm_mon", "tm_mday", "tm_hour", "tm_min", "tm_sec", "tm_wday", "tm_yday", "tm_isdst", "tm_zone", "tm_gmtoff"),
        visible = 9,
        construct = { args, kwargs, _ ->
            val p = Args("struct_time", listOf("sequence", "dict"), 1, args, kwargs)
            val items = Py.iterator(p["sequence"]).asSequence().toList()
            if (items.size < 9) throw TypeError("time.struct_time() takes an at least 9-sequence (${items.size}-sequence given)")
            if (items.size > 11) throw TypeError("time.struct_time() takes an at most 11-sequence (${items.size}-sequence given)")
            StructSeq(STRUCT_TIME_SHAPE, items + List(11 - items.size) { null })
        }
    )

    /** The shape, for the constructor above (a forward reference to [STRUCT_TIME]). */
    private val STRUCT_TIME_SHAPE: StructSeqType get() = STRUCT_TIME

    /** A Python int. */
    private fun int(n: Long): BigInteger = BigInteger.valueOf(n)
    /** A Python int. */
    private fun int(n: Int): BigInteger = BigInteger.valueOf(n.toLong())

    /** A `struct_time` for [t] in [zone]: Python's weekday (Monday 0), the day of the year from 1. */
    fun structTime(t: LocalDateTime, isdst: Int, zone: String?, gmtoff: Long?): StructSeq = STRUCT_TIME.of(
        int(t.year), int(t.monthValue), int(t.dayOfMonth), int(t.hour), int(t.minute), int(t.second),
        int(t.dayOfWeek.value - 1), int(t.dayOfYear), int(isdst), zone, gmtoff?.let { int(it) }
    )

    /** A seconds argument as whole seconds, floored as CPython's `gmtime` and `localtime` do; None is now. */
    private fun seconds(v: Any?): Long {
        if (v == null) return Instant.now().epochSecond
        val d = when (v) {
            is Boolean, is BigInteger -> return Py.asBigInt(v)!!.let {
                if (it.bitLength() > 63) throw OverflowError("timestamp out of range for platform time_t")
                it.toLong()
            }
            is Double -> v
            is BigDecimal -> v.toDouble()
            else -> throw TypeError("'${Py.typeName(v)}' object cannot be interpreted as an integer")
        }
        if (d.isNaN()) throw ValueError("Invalid value NaN (not a number)")
        val f = Math.floor(d)
        if (!(f >= -9.223372036854776E18 && f < 9.223372036854776E18)) throw OverflowError("timestamp out of range for platform time_t")
        return f.toLong()
    }

    /** `gmtime(secs)`: UTC, `tm_zone` `'GMT'` as CPython reports it on Linux. */
    fun gmtime(secs: Long): StructSeq {
        val t = try {
            LocalDateTime.ofEpochSecond(secs, 0, ZoneOffset.UTC)
        } catch (e: java.time.DateTimeException) {
            throw OverflowError("timestamp out of range for platform time_t")
        }
        return structTime(t, 0, "GMT", 0)
    }

    /** `localtime(secs)`: the JVM's default zone, with its abbreviation and offset. */
    fun localtime(secs: Long): StructSeq {
        val zone = ZoneId.systemDefault()
        val instant = Instant.ofEpochSecond(secs)
        val z = try {
            instant.atZone(zone)
        } catch (e: java.time.DateTimeException) {
            throw OverflowError("timestamp out of range for platform time_t")
        }
        val dst = if (zone.rules.isDaylightSavings(instant)) 1 else 0
        return structTime(z.toLocalDateTime(), dst, zoneAbbreviation(z), z.offset.totalSeconds.toLong())
    }

    /** The zone's short name at that moment (`JST`, `CET`, `PDT`), as `tm_zone` and `%Z` show it. */
    fun zoneAbbreviation(z: java.time.ZonedDateTime): String = SHORT_ZONE.format(z)

    private val SHORT_ZONE: DateTimeFormatter = DateTimeFormatter.ofPattern("zzz", Locale.US)

    /**
     * The nine fields of a `struct_time` or 9-tuple, validated as CPython's
     * `gettmarg` and `checktm` do (`month out of range`); a 0 day or month
     * means the first. [fname] names the function in a type error.
     */
    fun broken(v: Any?, fname: String): TimeFormat.Broken {
        val items: List<Any?>
        var zone: String? = null
        var gmtoff: Long? = null
        when (v) {
            is StructSeq -> {
                if (v.shape !== STRUCT_TIME) throw TypeError("Tuple or struct_time argument required")
                items = v.items
                zone = v.values[9] as? String
                gmtoff = (v.values[10] as? BigInteger)?.toLong()
            }
            is BoaTuple -> {
                if (v.items.size != 9) throw TypeError("$fname(): illegal time tuple argument")
                items = v.items
            }
            else -> throw TypeError("Tuple or struct_time argument required")
        }
        val n = items.map { x ->
            val i = Py.asBigInt(x) ?: throw TypeError("'${Py.typeName(x)}' object cannot be interpreted as an integer")
            if (i.bitLength() > 31) throw OverflowError("Python int too large to convert to C int")
            i.toInt()
        }
        var mon = n[1]
        if (mon == 0) mon = 1
        else if (mon < 1 || mon > 12) throw ValueError("month out of range")
        var mday = n[2]
        if (mday == 0) mday = 1
        else if (mday < 0 || mday > 31) throw ValueError("day of month out of range")
        if (n[3] < 0 || n[3] > 23) throw ValueError("hour out of range")
        if (n[4] < 0 || n[4] > 59) throw ValueError("minute out of range")
        if (n[5] < 0 || n[5] > 61) throw ValueError("seconds out of range")
        val wday = Math.floorMod(n[6], 7)
        var yday = n[7]
        if (yday == 0) yday = 1
        else if (yday < 1 || yday > 366) throw ValueError("day of year out of range")
        return TimeFormat.Broken(n[0].toLong(), mon, mday, n[3], n[4], n[5], 0, wday, yday, zone, gmtoff, n[8])
    }

    /** `asctime`'s fixed form: `Sun Nov  1 09:30:00 2026`. */
    fun asctime(b: TimeFormat.Broken): String =
        "%s %s%3d %02d:%02d:%02d %d".format(
            TimeFormat.DAYS[b.wday].substring(0, 3), TimeFormat.MONTHS[b.month - 1].substring(0, 3),
            b.day, b.hour, b.minute, b.second, b.year
        )

    /** `mktime(t)`: [b] as local time, normalized as C's `mktime` does (the 32nd of a month is the next month's 1st). */
    private fun mktime(b: TimeFormat.Broken): Double {
        val t = try {
            LocalDateTime.of(b.year.toInt(), 1, 1, 0, 0).plusMonths(b.month - 1L).plusDays(b.day - 1L)
                .plusHours(b.hour.toLong()).plusMinutes(b.minute.toLong()).plusSeconds(b.second.toLong())
        } catch (e: java.time.DateTimeException) {
            throw OverflowError("mktime argument out of range")
        }
        return t.atZone(ZoneId.systemDefault()).toEpochSecond().toDouble()
    }

    /** The wall clock now. */
    private fun now(): Instant = Instant.now()

    /** Nanoseconds since the epoch, as `time_ns()` reports them. */
    private fun nanos(i: Instant): BigInteger =
        BigInteger.valueOf(i.epochSecond).multiply(BigInteger.valueOf(1_000_000_000)).add(BigInteger.valueOf(i.nano.toLong()))

    /** `sleep(secs)`: CPython's checks; an interrupted thread raises `KeyboardInterrupt`. */
    private fun sleep(v: Any?) {
        val secs = when (v) {
            is Boolean, is BigInteger -> Py.asBigInt(v)!!.toDouble()
            is Double -> v
            is BigDecimal -> v.toDouble()
            else -> throw TypeError("'${Py.typeName(v)}' object cannot be interpreted as an integer")
        }
        if (secs.isNaN()) throw ValueError("Invalid value NaN (not a number)")
        if (secs < 0) throw ValueError("sleep length must be non-negative")
        if (secs > 9.2e9) throw OverflowError("timestamp too large to convert to C _PyTime_t")
        val total = BigDecimal(secs).multiply(BigDecimal(1_000_000_000)).setScale(0, RoundingMode.CEILING).toLong()
        try {
            Thread.sleep(total / 1_000_000, (total % 1_000_000).toInt())
        } catch (e: InterruptedException) {
            // Delivered once, as Ctrl-C is: the thread's flag stays cleared, so a
            // script that catches the interrupt can sleep and loop while it cleans up.
            throw BoaRaise(Exceptions.create(Exceptions.KEYBOARD_INTERRUPT, emptyList()))
        }
    }

    /** The local zone this year: its standard time and its daylight time (the same moment when it has none). */
    private fun localSeasons(): Pair<java.time.ZonedDateTime, java.time.ZonedDateTime> {
        val zone = ZoneId.systemDefault()
        val year = LocalDate.now(zone).year
        val jan = LocalDateTime.of(year, 1, 1, 0, 0).atZone(zone)
        val jul = LocalDateTime.of(year, 7, 1, 0, 0).atZone(zone)
        return if (zone.rules.isDaylightSavings(jan.toInstant())) jul to jan else jan to jul
    }

    /** `time.tzname`: the local zone's standard and daylight names. */
    fun localZoneNames(): Pair<String, String> =
        localSeasons().let { (std, dst) -> zoneAbbreviation(std) to zoneAbbreviation(dst) }

    /** The local zone's standard and daylight offsets and names, as `time.timezone` and friends report them. */
    private fun localZoneInfo(): Map<String, Any?> {
        val (std, dst) = localSeasons()
        return linkedMapOf(
            "timezone" to int(-std.offset.totalSeconds.toLong()),
            "altzone" to int(-dst.offset.totalSeconds.toLong()),
            "daylight" to int(if (std.offset != dst.offset) 1 else 0),
            "tzname" to BoaTuple(listOf(zoneAbbreviation(std), zoneAbbreviation(dst))),
        )
    }

    /** The module's namespace. */
    fun attributes(): Map<String, Any?> = linkedMapOf<String, Any?>(
        "struct_time" to STRUCT_TIME.type,
        "time" to BoaCallable("time", 0, 0) { now().let { it.epochSecond + it.nano / 1e9 } },
        "time_ns" to BoaCallable("time_ns", 0, 0) { nanos(now()) },
        "perf_counter" to BoaCallable("perf_counter", 0, 0) { System.nanoTime() / 1e9 },
        "perf_counter_ns" to BoaCallable("perf_counter_ns", 0, 0) { int(System.nanoTime()) },
        "monotonic" to BoaCallable("monotonic", 0, 0) { System.nanoTime() / 1e9 },
        "monotonic_ns" to BoaCallable("monotonic_ns", 0, 0) { int(System.nanoTime()) },
        "sleep" to BoaCallable("sleep", 1, 1) { a -> sleep(a[0]); null },
        "gmtime" to BoaCallable("gmtime", 0, 1) { a -> gmtime(seconds(a.firstOrNull())) },
        "localtime" to BoaCallable("localtime", 0, 1) { a -> localtime(seconds(a.firstOrNull())) },
        "mktime" to BoaCallable("mktime", 1, 1) { a -> mktime(broken(a[0], "mktime")) },
        "asctime" to BoaCallable("asctime", 0, 1) { a ->
            asctime(broken(if (a.isEmpty() || a[0] == null) localtime(seconds(null)) else a[0], "asctime"))
        },
        "ctime" to BoaCallable("ctime", 0, 1) { a -> asctime(broken(localtime(seconds(a.firstOrNull())), "ctime")) },
        "strftime" to BoaCallable("strftime", 1, 2) { a ->
            val fmt = a[0] as? String ?: throw TypeError("strftime() argument 1 must be str, not ${Py.typeName(a[0])}")
            val b = broken(if (a.size < 2) localtime(seconds(null)) else a[1], "strftime")
            TimeFormat.strftime(fmt, b, null)
        },
        "strptime" to BoaCallable("strptime", 1, 2) { a ->
            val s = a[0] as? String ?: throw TypeError("strptime() argument 0 must be str, not ${Py.typeName(a[0])}")
            val fmt = if (a.size < 2) "%a %b %d %H:%M:%S %Y" else (a[1] as? String
                ?: throw TypeError("strptime() argument 1 must be str, not ${Py.typeName(a[1])}"))
            val r = TimeFormat.strptime(s, fmt)
            STRUCT_TIME.of(
                int(r.year), int(r.month), int(r.day), int(r.hour), int(r.minute), int(r.second),
                int(r.weekday), int(r.julian), int(r.isdst), r.zone, r.gmtoff?.let { int(it) }
            )
        },
    ).apply { putAll(localZoneInfo()) }
}

/**
 * `strftime` and `strptime` for `time` and `datetime`: glibc's `strftime`
 * in the C locale (what CPython on Linux prints), and CPython's
 * `_strptime` regular expressions.
 */
internal object TimeFormat {

    val DAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
    val MONTHS = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December"
    )

    /**
     * A broken-down time, as C's `struct tm` holds it: [wday] counts from
     * Monday 0 (Python's numbering), [yday] from 1. [zone] and [gmtoff] are
     * a `struct_time`'s `tm_zone` and `tm_gmtoff`, when known.
     */
    class Broken(
        val year: Long, val month: Int, val day: Int,
        val hour: Int, val minute: Int, val second: Int, val micro: Int,
        val wday: Int, val yday: Int,
        val zone: String? = null, val gmtoff: Long? = null, val isdst: Int = -1
    )

    /**
     * What `datetime`'s `strftime` fills in itself before the C library
     * sees the format, as CPython's `wrap_strftime` does: `%z`, `%:z`, `%Z`
     * from the value's UTC offset ([offsetMicros], null when naive) and
     * zone name, and `%f` from its microseconds.
     */
    class PythonFields(val offsetMicros: Long?, val zoneName: String?)

    /** True for a leap year of the proleptic Gregorian calendar. */
    private fun isLeap(y: Long): Boolean = (y % 4 == 0L && y % 100 != 0L) || y % 400 == 0L

    /** glibc's `iso_week_days`: days since the start of the ISO year's first week ([yday] from 0, [wday] Sunday 0). */
    private fun isoWeekDays(yday: Int, wday: Int): Int {
        val bigEnoughMultipleOf7 = (366 / 7 + 2) * 7
        return yday - (yday - wday + 4 + bigEnoughMultipleOf7) % 7 + 4 - 1
    }

    /** The ISO year and week of [b], as glibc computes them for `%G`, `%g` and `%V`. */
    private fun isoYearWeek(b: Broken): Pair<Long, Int> {
        val yday0 = b.yday - 1
        val wdaySun = (b.wday + 1) % 7
        var year = b.year
        var days = isoWeekDays(yday0, wdaySun)
        if (days < 0) {
            year--
            days = isoWeekDays(yday0 + (365 + if (isLeap(year)) 1 else 0), wdaySun)
        } else {
            val d = isoWeekDays(yday0 - (365 + if (isLeap(year)) 1 else 0), wdaySun)
            if (d >= 0) { year++; days = d }
        }
        return year to days / 7 + 1
    }

    /** `%z` for `datetime`: `+HHMM`, with seconds and microseconds only when present; [sep] between the parts. */
    fun formatOffset(micros: Long, sep: String): String {
        val sign = if (micros < 0) '-' else '+'
        var rest = Math.abs(micros)
        val hours = rest / 3_600_000_000L; rest %= 3_600_000_000L
        val minutes = rest / 60_000_000L; rest %= 60_000_000L
        val seconds = rest / 1_000_000L
        val us = rest % 1_000_000L
        val head = "%c%02d%s%02d".format(sign, hours, sep, minutes)
        return when {
            us != 0L -> head + "%s%02d.%06d".format(sep, seconds, us)
            seconds != 0L -> head + "%s%02d".format(sep, seconds)
            else -> head
        }
    }

    /**
     * Formats [b] by [fmt]. With [py] (a `datetime` value), `%f`, `%z`,
     * `%:z` and `%Z` come from it as CPython substitutes them; without it
     * (`time.strftime`) `%z` and `%Z` come from the struct's zone fields and
     * `%f` is not a directive.
     */
    fun strftime(fmt: String, b: Broken, py: PythonFields?): String {
        val out = StringBuilder()
        var i = 0
        while (i < fmt.length) {
            val c = fmt[i]
            if (c != '%') { out.append(c); i++; continue }
            if (i + 1 >= fmt.length) { out.append('%'); i++; continue }
            if (py != null) {
                // CPython's own substitutions, recognized only right after the '%'.
                when {
                    fmt[i + 1] == 'f' -> { out.append("%06d".format(b.micro)); i += 2; continue }
                    fmt[i + 1] == 'z' -> { out.append(py.offsetMicros?.let { formatOffset(it, "") } ?: ""); i += 2; continue }
                    fmt[i + 1] == 'Z' -> { out.append(py.zoneName ?: ""); i += 2; continue }
                    fmt[i + 1] == ':' && i + 2 < fmt.length && fmt[i + 2] == 'z' -> {
                        out.append(py.offsetMicros?.let { formatOffset(it, ":") } ?: ""); i += 3; continue
                    }
                }
            }
            i = directive(fmt, i, b, py, out)
        }
        return out.toString()
    }

    /** One glibc conversion starting at the '%' at [start]; returns the index after it. */
    private fun directive(fmt: String, start: Int, b: Broken, py: PythonFields?, out: StringBuilder): Int {
        var i = start + 1
        var pad: Char? = null
        var upper = false
        var swap = false
        while (i < fmt.length && fmt[i] in "_-0^#") {
            when (fmt[i]) {
                '_', '-', '0' -> pad = fmt[i]
                '^' -> upper = true
                '#' -> swap = true
            }
            i++
        }
        var width = -1
        while (i < fmt.length && fmt[i].isDigit()) {
            width = (if (width < 0) 0 else width) * 10 + (fmt[i] - '0'); i++
        }
        while (i < fmt.length && (fmt[i] == 'E' || fmt[i] == 'O')) i++
        if (i >= fmt.length) { out.append(fmt, start, fmt.length); return fmt.length }
        val conv = fmt[i]
        val next = i + 1

        /** A number padded to [digits] (or the width given), as glibc pads it for the flags given. */
        fun number(digits: Int, value: Long, spacePad: Boolean = false) {
            val s = Math.abs(value).toString()
            val minWidth = if (width >= 0) width else digits
            val p = pad ?: if (spacePad) '_' else '0'
            val body = when (p) {
                '-' -> s
                '_' -> s.padStart(minWidth - if (value < 0) 1 else 0, ' ')
                else -> s.padStart(minWidth - if (value < 0) 1 else 0, '0')
            }
            out.append(if (value < 0) "-$body" else body)
        }

        /** A name, with the `^` and `#` flags' case changes and the width given. */
        fun text(s: String, swapLower: Boolean = false) {
            var t = s
            if (upper || (swap && !swapLower)) t = t.uppercase()
            else if (swap) t = t.lowercase()
            if (width > t.length) t = t.padStart(width, if (pad == '0') '0' else ' ')
            out.append(t)
        }

        /** A composite directive (`%c`, `%F`) through its expansion. */
        fun nested(f: String) = text(strftime(f, b, null))

        val hour12 = if (b.hour % 12 == 0) 12 else b.hour % 12
        val wdaySun = (b.wday + 1) % 7
        when (conv) {
            'a' -> text(DAYS[b.wday].substring(0, 3))
            'A' -> text(DAYS[b.wday])
            'b', 'h' -> text(MONTHS[b.month - 1].substring(0, 3))
            'B' -> text(MONTHS[b.month - 1])
            'c' -> nested("%a %b %e %H:%M:%S %Y")
            'C' -> number(1, Math.floorDiv(b.year, 100L))
            'd' -> number(2, b.day.toLong())
            'D' -> nested("%m/%d/%y")
            'e' -> number(2, b.day.toLong(), spacePad = true)
            'F' -> nested("%Y-%m-%d")
            'g' -> number(2, Math.floorMod(isoYearWeek(b).first, 100L))
            'G' -> number(1, isoYearWeek(b).first)
            'H' -> number(2, b.hour.toLong())
            'I' -> number(2, hour12.toLong())
            'j' -> number(3, b.yday.toLong())
            'k' -> number(2, b.hour.toLong(), spacePad = true)
            'l' -> number(2, hour12.toLong(), spacePad = true)
            'm' -> number(2, b.month.toLong())
            'M' -> number(2, b.minute.toLong())
            'n' -> out.append('\n')
            'p' -> text(if (b.hour < 12) "AM" else "PM", swapLower = true)
            'P' -> text(if (b.hour < 12) "am" else "pm")
            'r' -> nested("%I:%M:%S %p")
            'R' -> nested("%H:%M")
            's' -> number(1, localEpochSeconds(b))
            'S' -> number(2, b.second.toLong())
            't' -> out.append('\t')
            'T' -> nested("%H:%M:%S")
            'u' -> number(1, (b.wday + 1).toLong())
            'U' -> number(2, ((b.yday - 1 - wdaySun + 7) / 7).toLong())
            'V' -> number(2, isoYearWeek(b).second.toLong())
            'w' -> number(1, wdaySun.toLong())
            'W' -> number(2, ((b.yday - 1 - (wdaySun - 1 + 7) % 7 + 7) / 7).toLong())
            'x' -> nested("%m/%d/%y")
            'X' -> nested("%H:%M:%S")
            'y' -> number(2, Math.floorMod(b.year, 100L))
            'Y' -> number(1, b.year)
            'z' -> {
                // glibc: the struct's offset as +hhmm, nothing when tm_isdst is negative
                // (a datetime's own %z is handled before this).
                val off = if (py != null) py.offsetMicros?.div(1_000_000) else if (b.isdst < 0) null else (b.gmtoff ?: 0L)
                if (off != null) {
                    val m = Math.abs(off) / 60
                    out.append(if (off < 0) '-' else '+').append("%02d%02d".format(m / 60, m % 60))
                }
            }
            'Z' -> {
                // glibc: the struct's zone, else the local zone's name for tm_isdst.
                val zone = if (py != null) py.zoneName
                else b.zone?.takeIf { it.isNotEmpty() }
                    ?: if (b.isdst >= 0) TimeModule.localZoneNames().let { if (b.isdst == 0) it.first else it.second } else null
                text(zone ?: "", swapLower = true)
            }
            '%' -> out.append('%')
            else -> out.append(fmt, start, next)
        }
        return next
    }

    /** `%s`: [b] read as local time, in seconds since the epoch (C's `mktime`). */
    private fun localEpochSeconds(b: Broken): Long = try {
        LocalDateTime.of(b.year.toInt(), b.month, b.day, b.hour, b.minute, minOf(b.second, 59))
            .atZone(ZoneId.systemDefault()).toEpochSecond()
    } catch (e: java.time.DateTimeException) {
        0L
    }

    // ── strptime ────────────────────────────────────────────────────────────

    /** What `_strptime` returns: the fields, the fraction's microseconds, and the zone when the text named one. */
    class Parsed(
        val year: Int, val month: Int, val day: Int, val hour: Int, val minute: Int, val second: Int,
        val weekday: Int, val julian: Int, val isdst: Int, val zone: String?, val gmtoff: Long?,
        val fraction: Int, val gmtoffFraction: Int
    )

    /** A named group matching any of [names], longest first, as `TimeRE.__seqToRE` builds it. */
    private fun alternatives(names: List<String>, group: String): String =
        "(?<$group>" + names.sortedByDescending { it.length }.joinToString("|") { java.util.regex.Pattern.quote(it) } + ")"

    /** The local zone's names `%Z` accepts, beside UTC and GMT (CPython's `LocaleTime.timezone`). */
    private fun zoneNames(): Pair<Set<String>, Set<String>> {
        val (std, dst) = TimeModule.localZoneNames()
        return setOf("utc", "gmt", std.lowercase()) to setOf(dst.lowercase())
    }

    /** The regular expression for one directive, CPython's `TimeRE`; null for a bad directive. */
    private fun directiveRegex(d: Char): String? = when (d) {
        'd' -> "(?<d>3[0-1]|[1-2]\\d|0[1-9]|[1-9]| [1-9])"
        'f' -> "(?<f>[0-9]{1,6})"
        'H' -> "(?<H>2[0-3]|[0-1]\\d|\\d)"
        'I' -> "(?<I>1[0-2]|0[1-9]|[1-9])"
        'G' -> "(?<G>\\d\\d\\d\\d)"
        'j' -> "(?<j>36[0-6]|3[0-5]\\d|[1-2]\\d\\d|0[1-9]\\d|00[1-9]|[1-9]\\d|0[1-9]|[1-9])"
        'm' -> "(?<m>1[0-2]|0[1-9]|[1-9])"
        'M' -> "(?<M>[0-5]\\d|\\d)"
        'S' -> "(?<S>6[0-1]|[0-5]\\d|\\d)"
        'U' -> "(?<U>5[0-3]|[0-4]\\d|\\d)"
        'W' -> "(?<W>5[0-3]|[0-4]\\d|\\d)"
        'w' -> "(?<w>[0-6])"
        'u' -> "(?<u>[1-7])"
        'V' -> "(?<V>5[0-3]|0[1-9]|[1-4]\\d|\\d)"
        'y' -> "(?<y>\\d\\d)"
        'Y' -> "(?<Y>\\d\\d\\d\\d)"
        'z' -> "(?<z>[+-]\\d\\d:?[0-5]\\d(:?[0-5]\\d(\\.\\d{1,6})?)?|(?-i:Z))"
        'A' -> alternatives(DAYS.map { it.lowercase() }, "A")
        'a' -> alternatives(DAYS.map { it.substring(0, 3).lowercase() }, "a")
        'B' -> alternatives(MONTHS.map { it.lowercase() }, "B")
        'b' -> alternatives(MONTHS.map { it.substring(0, 3).lowercase() }, "b")
        'p' -> alternatives(listOf("am", "pm"), "p")
        'Z' -> zoneNames().let { (s, t) -> alternatives((s + t).toList(), "Z") }
        '%' -> "%"
        else -> null
    }

    private val REGEX_CHARS = Regex("([\\\\.^$*+?(){}\\[\\]|])")
    private val WHITESPACE = Regex("\\s+")

    /** CPython's `TimeRE.pattern`: regex syntax escaped, whitespace as `\s+`, directives expanded. */
    private fun pattern(format: String, original: String, directives: MutableList<Char>): String {
        var f = REGEX_CHARS.replace(format) { "\\" + it.value }
        f = WHITESPACE.replace(f) { "\\s+" }
        val out = StringBuilder()
        while ('%' in f) {
            val at = f.indexOf('%') + 1
            out.append(f, 0, at - 1)
            if (at >= f.length) throw ValueError("stray % in format '$original'")
            val d = f[at]
            val re = when (d) {
                'c' -> pattern("%a %b %d %H:%M:%S %Y", original, directives)
                'x' -> pattern("%m/%d/%y", original, directives)
                'X' -> pattern("%H:%M:%S", original, directives)
                else -> directiveRegex(d)?.also { directives.add(d) }
                    ?: throw ValueError("'${if (d == '\\') '%' else d}' is a bad directive in format '$original'")
            }
            out.append(re)
            f = f.substring(at + 1)
        }
        return out.append(f).toString()
    }

    /** CPython's `_calc_julian_from_U_or_W`. */
    private fun julianFromWeek(year: Int, week: Int, weekday: Int, mondayFirst: Boolean): Int {
        var first = LocalDate.of(year, 1, 1).dayOfWeek.value - 1
        var day = weekday
        if (!mondayFirst) { first = (first + 1) % 7; day = (day + 1) % 7 }
        val week0 = (7 - first) % 7
        return if (week == 0) 1 + day - first else 1 + week0 + 7 * (week - 1) + day
    }

    /** CPython's `_strptime`, with its messages. Dates are validated as `datetime.date` validates them. */
    fun strptime(data: String, format: String): Parsed {
        val directives = ArrayList<Char>()
        val regex = try {
            Regex(pattern(format, format, directives), RegexOption.IGNORE_CASE)
        } catch (e: java.util.regex.PatternSyntaxException) {
            throw BoaError("error", "redefinition of group name in format ${Py.repr(format)}")
        }
        val m = regex.matchAt(data, 0) ?: throw ValueError("time data ${Py.repr(data)} does not match format ${Py.repr(format)}")
        if (m.range.last + 1 != data.length) throw ValueError("unconverted data remains: ${data.substring(m.range.last + 1)}")

        var isoYear: Int? = null
        var year: Int? = null
        var month = 1
        var day = 1
        var hour = 0
        var minute = 0
        var second = 0
        var fraction = 0
        var tz = -1
        var gmtoff: Long? = null
        var gmtoffFraction = 0
        var isoWeek: Int? = null
        var weekOfYear: Int? = null
        var weekStartsMonday = false
        var weekday: Int? = null
        var julian: Int? = null
        /** The text the directive [name] matched. */
        fun g(name: String): String = m.groups[name]!!.value
        val ampm = if ('p' in directives) g("p").lowercase() else ""
        for (d in directives) when (d) {
            'y' -> { val y = g("y").toInt(); year = if (y <= 68) y + 2000 else y + 1900 }
            'Y' -> year = g("Y").toInt()
            'G' -> isoYear = g("G").toInt()
            'm' -> month = g("m").toInt()
            'B' -> month = MONTHS.indexOfFirst { it.equals(g("B"), true) } + 1
            'b' -> month = MONTHS.indexOfFirst { it.substring(0, 3).equals(g("b"), true) } + 1
            'd' -> day = g("d").trim().toInt()
            'H' -> hour = g("H").toInt()
            'I' -> {
                hour = g("I").toInt()
                if (ampm == "" || ampm == "am") { if (hour == 12) hour = 0 }
                else if (ampm == "pm" && hour != 12) hour += 12
            }
            'M' -> minute = g("M").toInt()
            'S' -> second = g("S").toInt()
            'f' -> fraction = g("f").padEnd(6, '0').toInt()
            'A' -> weekday = DAYS.indexOfFirst { it.equals(g("A"), true) }
            'a' -> weekday = DAYS.indexOfFirst { it.substring(0, 3).equals(g("a"), true) }
            'w' -> weekday = g("w").toInt().let { if (it == 0) 6 else it - 1 }
            'u' -> weekday = g("u").toInt() - 1
            'j' -> julian = g("j").toInt()
            'U', 'W' -> { weekOfYear = g(d.toString()).toInt(); weekStartsMonday = d == 'W' }
            'V' -> isoWeek = g("V").toInt()
            'z' -> {
                val raw = g("z")
                if (raw == "Z") gmtoff = 0
                else {
                    var z = raw
                    if (z[3] == ':') {
                        z = z.substring(0, 3) + z.substring(4)
                        if (z.length > 5) {
                            if (z[5] != ':') throw ValueError("Inconsistent use of : in $raw")
                            z = z.substring(0, 5) + z.substring(6)
                        }
                    }
                    val hours = z.substring(1, 3).toInt()
                    val minutes = z.substring(3, 5).toInt()
                    val seconds = if (z.length >= 7) z.substring(5, 7).toInt() else 0
                    var off = hours * 3600L + minutes * 60L + seconds
                    val rest = if (z.length > 8) z.substring(8) else ""
                    var frac = if (rest.isEmpty()) 0 else rest.padEnd(6, '0').toInt()
                    if (z.startsWith("-")) { off = -off; frac = -frac }
                    gmtoff = off
                    gmtoffFraction = frac
                }
            }
            'Z' -> {
                val found = g("Z").lowercase()
                val (std, dst) = zoneNames()
                tz = if (found in std) 0 else if (found in dst) 1 else tz
            }
        }

        if (isoYear != null) {
            if (julian != null) throw ValueError(
                "Day of the year directive '%j' is not compatible with ISO year directive '%G'. Use '%Y' instead."
            )
            if (isoWeek == null || weekday == null) throw ValueError(
                "ISO year directive '%G' must be used with the ISO week directive '%V' and a weekday directive ('%A', '%a', '%w', or '%u')."
            )
        } else if (isoWeek != null) {
            if (year == null || weekday == null) throw ValueError(
                "ISO week directive '%V' must be used with the ISO year directive '%G' and a weekday directive ('%A', '%a', '%w', or '%u')."
            )
            throw ValueError("ISO week directive '%V' is incompatible with the year directive '%Y'. Use the ISO year '%G' instead.")
        }

        var leapYearFix = false
        var y = year ?: if (month == 2 && day == 29) { leapYearFix = true; 1904 } else 1900

        if (julian == null && weekday != null) {
            if (weekOfYear != null) julian = julianFromWeek(y, weekOfYear!!, weekday!!, weekStartsMonday)
            else if (isoYear != null && isoWeek != null) {
                val r = DateTimeModule.fromIsoCalendar(isoYear!!, isoWeek!!, weekday!! + 1)
                y = r.year; month = r.monthValue; day = r.dayOfMonth
            }
            val j = julian
            if (j != null && j <= 0) {
                y -= 1
                julian = j + if (isLeap(y.toLong())) 366 else 365
            }
        }
        val date: LocalDate
        if (julian == null) {
            date = DateTimeModule.checkedDate(y.toLong(), month.toLong(), day.toLong())
            julian = date.dayOfYear
        } else {
            date = DateTimeModule.dateFromOrdinal(DateTimeModule.ordinal(DateTimeModule.checkedDate(y.toLong(), 1, 1)) + julian!! - 1)
            y = date.year; month = date.monthValue; day = date.dayOfMonth
        }
        val wd = weekday ?: (date.dayOfWeek.value - 1)
        val zoneName = if ('Z' in directives) g("Z") else null
        if (leapYearFix) y = 1900
        return Parsed(y, month, day, hour, minute, second, wd, julian!!, tz, zoneName, gmtoff, fraction, gmtoffFraction)
    }
}
