package io.kixi.boa.expr

import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.IsoFields

/**
 * Python's `datetime` on `java.time`, CPython 3.12 semantics: `date`,
 * `time`, `datetime`, `timedelta` and `timezone` (UTC and fixed offsets),
 * with CPython's validation messages, reprs and `str()` forms, arithmetic
 * (through the hook in `Ops.binary`), comparison and hashing (usable as
 * dict keys), `strftime` / `strptime` ([TimeFormat]), `isoformat` /
 * `fromisoformat`, and `__format__` (`f"{when:%Y-%m-%d}"`).
 *
 * Values are Kotlin objects ([TimedeltaValue], [DateValue],
 * [DateTimeValue], [TimeValue], [TimezoneValue]); a `datetime` is a `date`
 * (`isinstance(dt, date)` is True), as in CPython.
 *
 * Documented deviations: `tzinfo` is a type to test against, not a base
 * class (Boa classes cannot inherit from built-in types), so aware values use
 * `timezone`'s fixed offsets; `abs()` and `divmod()` do not take a
 * `timedelta` (`-td if td < timedelta(0) else td`, and `td // unit`,
 * `td % unit`, work); `type(d).__name__` is the full `'datetime.date'`; and
 * `utcfromtimestamp` / `utcnow` do not print 3.12's deprecation warning.
 */
internal object DateTimeModule {

    const val MINYEAR = 1
    const val MAXYEAR = 9999

    /** The ordinal of 1970-01-01 (day 1 is 0001-01-01): `date(1970, 1, 1).toordinal()`. */
    private const val EPOCH_ORDINAL = 719163L
    private const val MAX_ORDINAL = 3652059L

    const val US_PER_SECOND = 1_000_000L
    const val US_PER_DAY = 86_400_000_000L

    /** A Python int. */
    private fun int(n: Long): BigInteger = BigInteger.valueOf(n)
    /** A Python int. */
    private fun int(n: Int): BigInteger = BigInteger.valueOf(n.toLong())

    // ── argument binding ────────────────────────────────────────────────────

    /**
     * Binds a constructor's or method's arguments as CPython's
     * `PyArg_ParseTupleAndKeywords` does, with its messages. [fname] is the
     * name the messages use (`replace`), or null for the anonymous
     * `function` of the type constructors; the first [required] [params]
     * are required; [positional] of them may be passed by position
     * (the rest are keyword-only, `fold`).
     */
    class Bound(
        fname: String?, params: List<String>, required: Int, args: List<Any?>, kwargs: Map<String, Any?>,
        positional: Int = params.size
    ) {
        private val names = params
        private val values = arrayOfNulls<Any?>(params.size)
        private val given = BooleanArray(params.size)

        init {
            val who = fname?.let { "$it()" } ?: "function"
            val total = args.size + kwargs.size
            if (total > params.size) throw TypeError(
                "$who takes at most ${params.size} argument${if (params.size == 1) "" else "s"} ($total given)"
            )
            if (args.size > positional) throw TypeError(
                "$who takes at most $positional positional argument${if (positional == 1) "" else "s"} (${args.size} given)"
            )
            for (i in params.indices) {
                if (i < args.size) { values[i] = args[i]; given[i] = true }
                else if (kwargs.containsKey(params[i])) { values[i] = kwargs[params[i]]; given[i] = true }
                else if (i < required) throw TypeError("$who missing required argument '${params[i]}' (pos ${i + 1})")
            }
            for (k in kwargs.keys) {
                val i = params.indexOf(k)
                if (i < 0) throw TypeError("'$k' is an invalid keyword argument for ${fname?.let { "$it()" } ?: "this function"}")
                if (i < args.size) throw TypeError("argument for $who given by name ('$k') and position (${i + 1})")
            }
        }

        /** The argument [name]: its value, or null when it was not given. */
        operator fun get(name: String): Any? = values[names.indexOf(name)]

        /** True when the call gave [name]. */
        fun has(name: String): Boolean = given[names.indexOf(name)]

        /** A C `int` argument ([name]) or [default] when not given. */
        fun cint(name: String, default: Int): Int = if (has(name)) cInt(get(name)) else default
    }

    /** A C `int` argument, as CPython's `i` format converts it, with its messages. */
    fun cInt(v: Any?): Int {
        val n = Py.asBigInt(v) ?: throw TypeError("'${Py.typeName(v)}' object cannot be interpreted as an integer")
        if (n > int(Int.MAX_VALUE)) throw OverflowError("signed integer is greater than maximum")
        if (n < int(Int.MIN_VALUE)) throw OverflowError("signed integer is less than minimum")
        return n.toInt()
    }

    /** A method that takes no arguments, with CPython's message: `date.today() takes no arguments (1 given)`. */
    private fun noArgs(who: String, a: List<Any?>, kw: Map<String, Any?>) {
        if (kw.isNotEmpty()) throw TypeError("$who() takes no keyword arguments")
        if (a.isNotEmpty()) throw TypeError("$who() takes no arguments (${a.size} given)")
    }

    // ── validation ──────────────────────────────────────────────────────────

    /** A date checked as CPython's `date` constructor checks it, with its messages. */
    fun checkedDate(y: Long, m: Long, d: Long): LocalDate {
        if (y < MINYEAR || y > MAXYEAR) throw ValueError("year $y is out of range")
        if (m < 1 || m > 12) throw ValueError("month must be in 1..12")
        val len = java.time.YearMonth.of(y.toInt(), m.toInt()).lengthOfMonth()
        if (d < 1 || d > len) throw ValueError("day is out of range for month")
        return LocalDate.of(y.toInt(), m.toInt(), d.toInt())
    }

    /** A time of day checked as CPython's `time` constructor checks it. */
    fun checkedTime(h: Int, m: Int, s: Int, us: Int, fold: Int): LocalTime {
        if (h < 0 || h > 23) throw ValueError("hour must be in 0..23")
        if (m < 0 || m > 59) throw ValueError("minute must be in 0..59")
        if (s < 0 || s > 59) throw ValueError("second must be in 0..59")
        if (us < 0 || us > 999999) throw ValueError("microsecond must be in 0..999999")
        if (fold != 0 && fold != 1) throw ValueError("fold must be either 0 or 1")
        return LocalTime.of(h, m, s, us * 1000)
    }

    /** A `tzinfo` argument: None or a `timezone`. */
    fun checkedTz(v: Any?): TimezoneValue? = when (v) {
        null -> null
        is TimezoneValue -> v
        else -> throw TypeError("tzinfo argument must be None or of a tzinfo subclass, not type '${Py.typeName(v)}'")
    }

    // ── ordinals and microseconds ──────────────────────────────────────────

    /** `date.toordinal()`: day 1 is 0001-01-01. */
    fun ordinal(d: LocalDate): Long = d.toEpochDay() + EPOCH_ORDINAL

    /** `date.fromordinal(n)`, with CPython's range checks. */
    fun dateFromOrdinal(n: Long): LocalDate {
        if (n < 1) throw ValueError("ordinal must be >= 1")
        if (n > MAX_ORDINAL) throw ValueError("year 10000 is out of range")
        return LocalDate.ofEpochDay(n - EPOCH_ORDINAL)
    }

    /** Microseconds since 0001-01-01T00:00, the scale datetime arithmetic works on. */
    fun micros(dt: LocalDateTime): Long =
        (ordinal(dt.toLocalDate()) * 86_400L + dt.toLocalTime().toSecondOfDay()) * US_PER_SECOND + dt.nano / 1000

    /** The datetime [us] microseconds after 0001-01-01T00:00; `OverflowError: date value out of range` outside years 1 to 9999. */
    fun fromMicros(us: BigInteger): LocalDateTime {
        val day = us.divide(int(US_PER_DAY)).let { if (us.signum() < 0 && it.multiply(int(US_PER_DAY)) != us) it.subtract(BigInteger.ONE) else it }
        if (day < int(1) || day > int(MAX_ORDINAL)) throw OverflowError("date value out of range")
        val rest = us.subtract(day.multiply(int(US_PER_DAY))).toLong()
        val date = LocalDate.ofEpochDay(day.toLong() - EPOCH_ORDINAL)
        return LocalDateTime.of(date, LocalTime.ofNanoOfDay(rest * 1000))
    }

    /** `date.fromisocalendar` (and `%G %V %u` in `strptime`), with CPython's messages. */
    fun fromIsoCalendar(year: Int, week: Int, day: Int): LocalDate {
        if (year < MINYEAR || year > MAXYEAR) throw ValueError("Year is out of range: $year")
        if (week !in 1..52) {
            val first = LocalDate.of(year, 1, 1).dayOfWeek.value % 7   // Sunday 0, as `_ymd2ord(y, 1, 1) % 7`
            val leap = java.time.Year.isLeap(year.toLong())
            if (!(week == 53 && (first == 4 || (first == 3 && leap)))) throw ValueError("Invalid week: $week")
        }
        if (day !in 1..7) throw ValueError("Invalid day: $day (range is [1, 7])")
        val jan4 = LocalDate.of(year, 1, 4)
        val week1Monday = jan4.minusDays(jan4.dayOfWeek.value - 1L)
        val result = week1Monday.plusDays((week - 1) * 7L + (day - 1))
        if (result.year > MAXYEAR) throw ValueError("year ${result.year} is out of range")
        return result
    }

    // ── shared formatting ──────────────────────────────────────────────────

    /** `isoformat`'s time part for [timespec], CPython's `_format_time`. */
    fun formatTime(h: Int, m: Int, s: Int, us: Int, timespec: String): String = when (timespec) {
        "auto" -> if (us != 0) "%02d:%02d:%02d.%06d".format(h, m, s, us) else "%02d:%02d:%02d".format(h, m, s)
        "hours" -> "%02d".format(h)
        "minutes" -> "%02d:%02d".format(h, m)
        "seconds" -> "%02d:%02d:%02d".format(h, m, s)
        "milliseconds" -> "%02d:%02d:%02d.%03d".format(h, m, s, us / 1000)
        "microseconds" -> "%02d:%02d:%02d.%06d".format(h, m, s, us)
        else -> throw ValueError("Unknown timespec value")
    }

    /** `isoformat`'s `timespec` argument, `'auto'` when None. */
    fun timespecArg(v: Any?): String = when (v) {
        null -> "auto"
        is String -> v
        else -> throw TypeError("isoformat() argument 'timespec' must be str, not ${Py.typeName(v)}")
    }

    /** A `strftime` format argument. */
    fun formatArg(v: Any?): String =
        v as? String ?: throw TypeError("strftime() argument 1 must be str, not ${Py.typeName(v)}")

    /** `__format__`: `str(x)` for an empty spec, else `strftime(spec)`. */
    fun formatWith(spec: String, str: () -> String, strftime: (String) -> String): String =
        if (spec.isEmpty()) str() else strftime(spec)

    /** The broken-down fields of [d] at [t], for `strftime` and `timetuple`. */
    fun broken(d: LocalDate, t: LocalTime, isdst: Int = -1): TimeFormat.Broken = TimeFormat.Broken(
        d.year.toLong(), d.monthValue, d.dayOfMonth, t.hour, t.minute, t.second, t.nano / 1000,
        d.dayOfWeek.value - 1, d.dayOfYear, null, null, isdst
    )

    // ── timestamps ──────────────────────────────────────────────────────────

    /**
     * A timestamp argument as whole seconds and microseconds, rounded half
     * to even, as CPython's `_PyTime_ObjectToTimeval` does.
     */
    fun timestamp(v: Any?): Pair<Long, Int> {
        when (v) {
            is Boolean, is BigInteger -> {
                val n = Py.asBigInt(v)!!
                if (n.bitLength() > 63) throw OverflowError("timestamp out of range for platform time_t")
                return n.toLong() to 0
            }
            is Double, is BigDecimal -> {
                val d = (v as? Double) ?: (v as BigDecimal).toDouble()
                if (d.isNaN()) throw ValueError("Invalid value NaN (not a number)")
                var intpart = if (d < 0) Math.ceil(d) else Math.floor(d)
                var frac = Math.rint((d - intpart) * 1e6)
                if (frac >= 1e6) { frac -= 1e6; intpart += 1.0 } else if (frac < 0) { frac += 1e6; intpart -= 1.0 }
                if (!(intpart >= -9.223372036854776E18 && intpart < 9.223372036854776E18))
                    throw OverflowError("timestamp out of range for platform time_t")
                return intpart.toLong() to frac.toInt()
            }
            else -> throw TypeError("'${Py.typeName(v)}' object cannot be interpreted as an integer")
        }
    }

    /** The UTC date and time of a timestamp, with CPython's `year N is out of range`. */
    fun utcFromTimestamp(secs: Long, us: Int): LocalDateTime {
        val day = Math.floorDiv(secs, 86_400L)
        val year = try {
            LocalDate.ofEpochDay(day).year
        } catch (e: java.time.DateTimeException) {
            throw OverflowError("timestamp out of range for platform time_t")
        }
        if (year < MINYEAR || year > MAXYEAR) throw ValueError("year $year is out of range")
        return LocalDateTime.ofEpochSecond(secs, us * 1000, ZoneOffset.UTC)
    }

    /** The local date and time of a timestamp in the JVM's default zone. */
    fun localFromTimestamp(secs: Long, us: Int): LocalDateTime {
        val z = try {
            Instant.ofEpochSecond(secs, us * 1000L).atZone(ZoneId.systemDefault())
        } catch (e: java.time.DateTimeException) {
            throw OverflowError("timestamp out of range for platform time_t")
        }
        if (z.year < MINYEAR || z.year > MAXYEAR) throw ValueError("year ${z.year} is out of range")
        return z.toLocalDateTime()
    }

    /** The fixed-offset `timezone` the local zone has at [instant], named as `tm_zone` is (`astimezone()`). */
    fun localZone(instant: Instant): TimezoneValue {
        val z = instant.atZone(ZoneId.systemDefault())
        return TimezoneValue(TimedeltaValue.ofMicros(int(z.offset.totalSeconds * US_PER_SECOND)), TimeModule.zoneAbbreviation(z))
    }

    /** A naive [dt] read as local time: its instant, the earlier of two when the clock went back (fold 0). */
    fun localInstant(dt: LocalDateTime, fold: Int): Instant {
        val zone = ZoneId.systemDefault()
        val offsets = zone.rules.getValidOffsets(dt)
        val offset = when {
            offsets.isEmpty() -> zone.rules.getTransition(dt).offsetBefore   // in a gap: as C's mktime does
            fold == 1 && offsets.size > 1 -> offsets.last()
            else -> offsets.first()
        }
        return dt.toInstant(offset)
    }

    // ── constructors ────────────────────────────────────────────────────────

    /** `date(year, month, day)`. */
    private fun newDate(a: List<Any?>, kw: Map<String, Any?>): DateValue {
        val p = Bound(null, listOf("year", "month", "day"), 3, a, kw)
        return DateValue(checkedDate(cInt(p["year"]).toLong(), cInt(p["month"]).toLong(), cInt(p["day"]).toLong()))
    }

    private val TIME_PARAMS = listOf("hour", "minute", "second", "microsecond", "tzinfo", "fold")

    /** `time(hour, minute, second, microsecond, tzinfo, *, fold)`. */
    private fun newTime(a: List<Any?>, kw: Map<String, Any?>): TimeValue {
        val p = Bound(null, TIME_PARAMS, 0, a, kw, positional = 5)
        val fold = p.cint("fold", 0)
        val t = checkedTime(p.cint("hour", 0), p.cint("minute", 0), p.cint("second", 0), p.cint("microsecond", 0), fold)
        return TimeValue(t, checkedTz(p["tzinfo"]), fold)
    }

    private val DATETIME_PARAMS = listOf("year", "month", "day", "hour", "minute", "second", "microsecond", "tzinfo", "fold")

    /** `datetime(year, month, day, hour, minute, second, microsecond, tzinfo, *, fold)`. */
    private fun newDateTime(a: List<Any?>, kw: Map<String, Any?>): DateTimeValue {
        val p = Bound(null, DATETIME_PARAMS, 3, a, kw, positional = 8)
        val d = checkedDate(cInt(p["year"]).toLong(), cInt(p["month"]).toLong(), cInt(p["day"]).toLong())
        val fold = p.cint("fold", 0)
        val t = checkedTime(p.cint("hour", 0), p.cint("minute", 0), p.cint("second", 0), p.cint("microsecond", 0), fold)
        return DateTimeValue(LocalDateTime.of(d, t), checkedTz(p["tzinfo"]), fold)
    }

    /** `timezone(offset, name)`, with its argument checks. */
    private fun newTimezone(a: List<Any?>, kw: Map<String, Any?>): TimezoneValue {
        val p = Bound("timezone", listOf("offset", "name"), 1, a, kw)
        val off = p["offset"] as? TimedeltaValue
            ?: throw TypeError("timezone() argument 1 must be datetime.timedelta, not ${Py.typeName(p["offset"])}")
        val name = if (!p.has("name")) null else p["name"] as? String
            ?: throw TypeError("timezone() argument 2 must be str, not ${Py.typeName(p["name"])}")
        return TimezoneValue.of(off, name, p.has("name"))
    }

    // ── type objects ────────────────────────────────────────────────────────

    val TIMEDELTA: NativeType = NativeType(
        "datetime.timedelta", "timedelta", { it is TimedeltaValue },
        { a, kw, _ -> TimedeltaValue.construct(a, kw) },
        { name ->
            when (name) {
                "min" -> TimedeltaValue.MIN
                "max" -> TimedeltaValue.MAX
                "resolution" -> TimedeltaValue(0, 0, 1)
                else -> PyObject.NO_ATTR
            }
        }
    )

    val DATE: NativeType = NativeType(
        "datetime.date", "date", { it is DateValue },
        { a, kw, _ -> newDate(a, kw) },
        { name -> dateClassAttribute(name, datetime = false) }
    )

    val DATETIME: NativeType = NativeType(
        "datetime.datetime", "datetime", { it is DateTimeValue },
        { a, kw, _ -> newDateTime(a, kw) },
        { name -> dateTimeClassAttribute(name) }
    )

    val TIME: NativeType = NativeType(
        "datetime.time", "time", { it is TimeValue },
        { a, kw, _ -> newTime(a, kw) },
        { name ->
            when (name) {
                "min" -> TimeValue(LocalTime.MIDNIGHT, null, 0)
                "max" -> TimeValue(LocalTime.of(23, 59, 59, 999_999_000), null, 0)
                "resolution" -> TimedeltaValue(0, 0, 1)
                "fromisoformat" -> BoaCallable("fromisoformat", 1, 1) { a -> IsoFormat.time(a[0]) }
                else -> PyObject.NO_ATTR
            }
        }
    )

    val TIMEZONE: NativeType = NativeType(
        "datetime.timezone", "timezone", { it is TimezoneValue },
        { a, kw, _ -> newTimezone(a, kw) },
        { name ->
            when (name) {
                "utc" -> TimezoneValue.UTC
                "min" -> TimezoneValue(TimedeltaValue.ofMicros(int(-(US_PER_DAY - 60 * US_PER_SECOND))), null)
                "max" -> TimezoneValue(TimedeltaValue.ofMicros(int(US_PER_DAY - 60 * US_PER_SECOND)), null)
                else -> PyObject.NO_ATTR
            }
        }
    )

    /** `datetime.tzinfo`: the type aware values' zones are; Boa's zones are all `timezone`s. */
    val TZINFO: NativeType = NativeType(
        "datetime.tzinfo", "tzinfo", { it is TimezoneValue },
        { _, _, _ -> throw TypeError("cannot create 'datetime.tzinfo' instances: use datetime.timezone") }
    )

    private val ISO_CALENDAR = StructSeqType("datetime.IsoCalendarDate", listOf("year", "week", "weekday"))

    /** `d.isocalendar()`: `IsoCalendarDate(year=2026, week=44, weekday=7)`. */
    fun isoCalendar(d: LocalDate): StructSeq = ISO_CALENDAR.of(
        int(d.get(IsoFields.WEEK_BASED_YEAR)), int(d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)), int(d.dayOfWeek.value)
    )

    /** The class methods and attributes of `date` (and those `datetime` inherits, making datetimes when [datetime]). */
    private fun dateClassAttribute(name: String, datetime: Boolean): Any? {
        /** A date, or a datetime at midnight for `datetime`. */
        fun make(d: LocalDate): Any = if (datetime) DateTimeValue(d.atStartOfDay(), null, 0) else DateValue(d)
        val who = if (datetime) "datetime" else "date"
        return when (name) {
            "min" -> if (datetime) DateTimeValue(LocalDateTime.of(1, 1, 1, 0, 0), null, 0) else DateValue(LocalDate.of(1, 1, 1))
            "max" -> if (datetime) DateTimeValue(LocalDateTime.of(9999, 12, 31, 23, 59, 59, 999_999_000), null, 0)
                     else DateValue(LocalDate.of(9999, 12, 31))
            "resolution" -> if (datetime) TimedeltaValue(0, 0, 1) else TimedeltaValue(1, 0, 0)
            "today" -> BoaCallable("today", 0, -1, emptySet()) { a, kw, _ ->
                noArgs("$who.today", a, kw)
                val now = LocalDateTime.now()
                if (datetime) DateTimeValue(now.withNano(now.nano / 1000 * 1000), null, 0) else DateValue(now.toLocalDate())
            }
            "fromtimestamp" -> BoaCallable("fromtimestamp", 0, -1, setOf("timestamp", "tz")) { a, kw, _ ->
                if (datetime) {
                    val p = Bound("fromtimestamp", listOf("timestamp", "tz"), 1, a, kw)
                    val (s, us) = timestamp(p["timestamp"])
                    val tz = checkedTz(p["tz"])
                    if (tz == null) DateTimeValue(localFromTimestamp(s, us), null, 0)
                    else DateTimeValue(utcFromTimestamp(s, us), tz, 0).fromUtc()
                } else {
                    if (kw.isNotEmpty() || a.size != 1) throw TypeError("fromtimestamp() takes exactly one argument (${a.size + kw.size} given)")
                    val (s, us) = timestamp(a[0])
                    DateValue(localFromTimestamp(s, us).toLocalDate())
                }
            }
            "fromordinal" -> BoaCallable("fromordinal", 1, 1) { a -> make(dateFromOrdinal(cInt(a[0]).toLong())) }
            "fromisoformat" -> BoaCallable("fromisoformat", 1, 1) { a -> if (datetime) IsoFormat.dateTime(a[0]) else IsoFormat.date(a[0]) }
            "fromisocalendar" -> BoaCallable("fromisocalendar", 0, -1, setOf("year", "week", "day")) { a, kw, _ ->
                val p = Bound("fromisocalendar", listOf("year", "week", "day"), 3, a, kw)
                make(fromIsoCalendar(cInt(p["year"]), cInt(p["week"]), cInt(p["day"])))
            }
            else -> PyObject.NO_ATTR
        }
    }

    /** The class methods of `datetime` (`now`, `strptime`, `combine`, ...), then those it inherits from `date`. */
    private fun dateTimeClassAttribute(name: String): Any? = when (name) {
        "now" -> BoaCallable("now", 0, -1, setOf("tz")) { a, kw, _ ->
            val p = Bound("now", listOf("tz"), 0, a, kw)
            val tz = checkedTz(p["tz"])
            val now = Instant.now()
            val us = now.nano / 1000
            if (tz == null) DateTimeValue(localFromTimestamp(now.epochSecond, us), null, 0)
            else DateTimeValue(utcFromTimestamp(now.epochSecond, us), tz, 0).fromUtc()
        }
        "utcnow" -> BoaCallable("utcnow", 0, -1, emptySet()) { a, kw, _ ->
            noArgs("datetime.utcnow", a, kw)
            val now = Instant.now()
            DateTimeValue(utcFromTimestamp(now.epochSecond, now.nano / 1000), null, 0)
        }
        "utcfromtimestamp" -> BoaCallable("utcfromtimestamp", 1, 1) { a ->
            val (s, us) = timestamp(a[0])
            DateTimeValue(utcFromTimestamp(s, us), null, 0)
        }
        "combine" -> BoaCallable("combine", 0, -1, setOf("date", "time", "tzinfo")) { a, kw, _ ->
            val p = Bound("combine", listOf("date", "time", "tzinfo"), 2, a, kw)
            val d = p["date"] as? DateValue
                ?: throw TypeError("combine() argument 1 must be datetime.date, not ${Py.typeName(p["date"])}")
            val t = p["time"] as? TimeValue
                ?: throw TypeError("combine() argument 2 must be datetime.time, not ${Py.typeName(p["time"])}")
            val tz = if (p.has("tzinfo")) checkedTz(p["tzinfo"]) else t.tz
            DateTimeValue(LocalDateTime.of(d.date, t.time), tz, t.fold)
        }
        "strptime" -> BoaCallable("strptime", 2, 2) { a ->
            val s = a[0] as? String ?: throw TypeError("strptime() argument 1 must be str, not ${Py.typeName(a[0])}")
            val f = a[1] as? String ?: throw TypeError("strptime() argument 2 must be str, not ${Py.typeName(a[1])}")
            val r = TimeFormat.strptime(s, f)
            val tz = r.gmtoff?.let { off ->
                val delta = TimedeltaValue.ofMicros(int(off * US_PER_SECOND + r.gmtoffFraction))
                TimezoneValue.of(delta, r.zone?.takeIf { it.isNotEmpty() }, r.zone != null && r.zone.isNotEmpty())
            }
            DateTimeValue(
                LocalDateTime.of(checkedDate(r.year.toLong(), r.month.toLong(), r.day.toLong()),
                    checkedTime(r.hour, r.minute, r.second, r.fraction, 0)), tz, 0
            )
        }
        else -> dateClassAttribute(name, datetime = true)
    }

    /** The module's namespace. */
    fun attributes(): Map<String, Any?> = linkedMapOf(
        "MINYEAR" to int(MINYEAR), "MAXYEAR" to int(MAXYEAR),
        "date" to DATE, "time" to TIME, "datetime" to DATETIME,
        "timedelta" to TIMEDELTA, "timezone" to TIMEZONE, "tzinfo" to TZINFO,
        "UTC" to TimezoneValue.UTC,
    )

    // ── arithmetic (the hook in Ops.binary) ────────────────────────────────

    /** True when [l] or [r] is one of this module's values, so `Ops.binary` asks [binary] first. */
    fun applies(l: Any?, r: Any?): Boolean = l is TemporalValue || r is TemporalValue

    /**
     * `l op r` for this module's values, or [PyObject.NO_ATTR] when the
     * pairing is not supported (the caller then raises CPython's
     * `unsupported operand type(s)` message).
     */
    fun binary(op: TokenType, l: Any?, r: Any?): Any? = when (op) {
        TokenType.PLUS -> when {
            l is TimedeltaValue && r is TimedeltaValue -> TimedeltaValue.ofMicros(l.totalMicros().add(r.totalMicros()))
            l is DateTimeValue && r is TimedeltaValue -> l.plus(r.totalMicros())
            l is TimedeltaValue && r is DateTimeValue -> r.plus(l.totalMicros())
            l is DateValue && l !is DateTimeValue && r is TimedeltaValue -> l.plusDays(r.days)
            l is TimedeltaValue && r is DateValue && r !is DateTimeValue -> r.plusDays(l.days)
            else -> PyObject.NO_ATTR
        }
        TokenType.MINUS -> when {
            l is TimedeltaValue && r is TimedeltaValue -> TimedeltaValue.ofMicros(l.totalMicros().subtract(r.totalMicros()))
            l is DateTimeValue && r is TimedeltaValue -> l.plus(r.totalMicros().negate())
            l is DateTimeValue && r is DateTimeValue -> l.minus(r)
            l is DateValue && l !is DateTimeValue && r is TimedeltaValue -> l.plusDays(-r.days)
            l is DateValue && l !is DateTimeValue && r is DateValue && r !is DateTimeValue ->
                TimedeltaValue(ordinal(l.date) - ordinal(r.date), 0, 0)
            else -> PyObject.NO_ATTR
        }
        TokenType.STAR -> when {
            l is TimedeltaValue && (r is BigInteger || r is Boolean) -> l.times(Py.asBigInt(r)!!)
            r is TimedeltaValue && (l is BigInteger || l is Boolean) -> r.times(Py.asBigInt(l)!!)
            l is TimedeltaValue && r is Double -> l.timesRatio(r, divide = false)
            r is TimedeltaValue && l is Double -> r.timesRatio(l, divide = false)
            else -> PyObject.NO_ATTR
        }
        TokenType.SLASH -> when {
            l is TimedeltaValue && r is TimedeltaValue -> {
                if (r.totalMicros().signum() == 0) throw ZeroDivisionError("division by zero")
                Num.trueDiv(l.totalMicros(), r.totalMicros())
            }
            l is TimedeltaValue && (r is BigInteger || r is Boolean) ->
                TimedeltaValue.ofMicros(TimedeltaValue.divideNearest(l.totalMicros(), Py.asBigInt(r)!!))
            l is TimedeltaValue && r is Double -> l.timesRatio(r, divide = true)
            else -> PyObject.NO_ATTR
        }
        TokenType.DSLASH -> when {
            l is TimedeltaValue && r is TimedeltaValue -> TimedeltaValue.floorDiv(l.totalMicros(), r.totalMicros())
            l is TimedeltaValue && (r is BigInteger || r is Boolean) ->
                TimedeltaValue.ofMicros(TimedeltaValue.floorDiv(l.totalMicros(), Py.asBigInt(r)!!))
            else -> PyObject.NO_ATTR
        }
        TokenType.PERCENT -> when {
            l is TimedeltaValue && r is TimedeltaValue -> {
                val d = r.totalMicros()
                if (d.signum() == 0) throw ZeroDivisionError("integer modulo by zero")
                val m = l.totalMicros().mod(d.abs()).let { if (d.signum() < 0 && it.signum() != 0) it.add(d) else it }
                TimedeltaValue.ofMicros(m)
            }
            else -> PyObject.NO_ATTR
        }
        else -> PyObject.NO_ATTR
    }

    /** `-td` and `+td` (the hook in `Ops.unary`); null for anything else. */
    fun unary(op: TokenType, v: Any?): Any? = when {
        v !is TimedeltaValue -> null
        op == TokenType.MINUS -> TimedeltaValue.ofMicros(v.totalMicros().negate())
        op == TokenType.PLUS -> v
        else -> null
    }
}

/** A value of the `datetime` module: what `Ops.binary` hands to [DateTimeModule.binary]. */
internal interface TemporalValue : PyObject

/**
 * `datetime.timedelta`: a duration normalized as CPython keeps it, whole
 * [days] (|days| <= 999999999), [seconds] (0 to 86399) and [micros] (0 to
 * 999999), so `-1 microsecond` is `days=-1, seconds=86399, microseconds=999999`.
 */
internal class TimedeltaValue(val days: Long, val seconds: Int, val micros: Int) : TemporalValue {

    /** The whole duration in microseconds. */
    fun totalMicros(): BigInteger = BigInteger.valueOf(days).multiply(BigInteger.valueOf(DateTimeModule.US_PER_DAY))
        .add(BigInteger.valueOf(seconds * DateTimeModule.US_PER_SECOND + micros))

    override val pyType: BoaType get() = DateTimeModule.TIMEDELTA

    /** `datetime.timedelta(days=1, seconds=3600)`, the nonzero fields only. */
    override fun pyRepr(): String {
        val parts = ArrayList<String>()
        if (days != 0L) parts.add("days=$days")
        if (seconds != 0) parts.add("seconds=$seconds")
        if (micros != 0) parts.add("microseconds=$micros")
        return "datetime.timedelta(" + (if (parts.isEmpty()) "0" else parts.joinToString(", ")) + ")"
    }

    /** `1 day, 1:00:00`, `-1 day, 23:59:59.999995`, `0:00:00`. */
    override fun pyStr(): String {
        val hh = seconds / 3600
        val mm = seconds / 60 % 60
        val ss = seconds % 60
        val head = if (days != 0L) "$days day${if (Math.abs(days) != 1L) "s" else ""}, " else ""
        return head + "%d:%02d:%02d".format(hh, mm, ss) + (if (micros != 0) ".%06d".format(micros) else "")
    }

    override fun pyEq(other: Any?): Boolean =
        other is TimedeltaValue && other.days == days && other.seconds == seconds && other.micros == micros

    override fun pyHash(): Int = Py.hash(BoaTuple(listOf(days.toBigInteger(), seconds.toBigInteger(), micros.toBigInteger())))

    override fun pyCompare(other: Any?): Int? =
        if (other is TimedeltaValue) totalMicros().compareTo(other.totalMicros()) else null

    override fun pyBool(): Boolean = days != 0L || seconds != 0 || micros != 0

    override fun pyFormat(spec: String): String = Dunders.objectFormat(this, spec)

    override fun attr(name: String): Any? = when (name) {
        "days" -> BigInteger.valueOf(days)
        "seconds" -> BigInteger.valueOf(seconds.toLong())
        "microseconds" -> BigInteger.valueOf(micros.toLong())
        "total_seconds" -> method(name) { a, kw ->
            if (kw.isNotEmpty() || a.isNotEmpty()) throw TypeError("timedelta.total_seconds() takes no arguments (${a.size} given)")
            Num.trueDiv(totalMicros(), BigInteger.valueOf(DateTimeModule.US_PER_SECOND))
        }
        "min" -> MIN
        "max" -> MAX
        "resolution" -> TimedeltaValue(0, 0, 1)
        else -> PyObject.NO_ATTR
    }

    /** `td * n`. */
    fun times(n: BigInteger): TimedeltaValue = ofMicros(totalMicros().multiply(n))

    /**
     * `td * f` and `td / f`, CPython's `multiply_truedivide_timedelta_float`:
     * the float's exact ratio, the result rounded half to even.
     */
    fun timesRatio(f: Double, divide: Boolean): TimedeltaValue {
        if (f.isNaN()) throw ValueError("cannot convert NaN to integer ratio")
        if (f.isInfinite()) throw OverflowError("cannot convert Infinity to integer ratio")
        val (num, den) = ratio(f)
        val us = totalMicros()
        return if (divide) ofMicros(divideNearest(us.multiply(den), num))
        else ofMicros(divideNearest(us.multiply(num), den))
    }

    companion object {
        val MIN = TimedeltaValue(-999_999_999, 0, 0)
        val MAX = TimedeltaValue(999_999_999, 86_399, 999_999)

        private val US_PER_SECOND = BigInteger.valueOf(DateTimeModule.US_PER_SECOND)
        private val SECONDS_PER_DAY = BigInteger.valueOf(86_400)
        private val MAX_DAYS = BigInteger.valueOf(999_999_999)

        /** A float's exact `as_integer_ratio()`. */
        fun ratio(f: Double): Pair<BigInteger, BigInteger> {
            val bd = BigDecimal(f)
            if (bd.scale() <= 0) return bd.toBigIntegerExact() to BigInteger.ONE
            val num = bd.unscaledValue()
            val den = BigInteger.TEN.pow(bd.scale())
            val g = num.gcd(den)
            return num.divide(g) to den.divide(g)
        }

        /** Python's `divmod` on ints: the quotient floored, the remainder with the divisor's sign. */
        private fun floorDivMod(a: BigInteger, b: BigInteger): Pair<BigInteger, BigInteger> {
            val qr = a.divideAndRemainder(b)
            return if (qr[1].signum() != 0 && qr[1].signum() != b.signum()) qr[0].subtract(BigInteger.ONE) to qr[1].add(b)
            else qr[0] to qr[1]
        }

        /** `a // b` on ints, with `td // 0`'s message. */
        fun floorDiv(a: BigInteger, b: BigInteger): BigInteger {
            if (b.signum() == 0) throw ZeroDivisionError("integer division or modulo by zero")
            return floorDivMod(a, b).first
        }

        /** `a / b` rounded half to even, CPython's `_PyLong_DivmodNear`. */
        fun divideNearest(a: BigInteger, b: BigInteger): BigInteger {
            if (b.signum() == 0) throw ZeroDivisionError("integer division or modulo by zero")
            val (q, r) = floorDivMod(a, b)
            val twice = r.shiftLeft(1)
            val cmp = if (b.signum() > 0) twice.compareTo(b) else b.compareTo(twice)
            return if (cmp > 0 || (cmp == 0 && q.testBit(0))) q.add(BigInteger.ONE) else q
        }

        /** A timedelta of [us] microseconds, CPython's `microseconds_to_delta` with its range errors. */
        fun ofMicros(us: BigInteger): TimedeltaValue {
            val (sec, micro) = floorDivMod(us, US_PER_SECOND)
            val (day, s) = floorDivMod(sec, SECONDS_PER_DAY)
            if (day.bitLength() > 31) throw OverflowError("Python int too large to convert to C int")
            if (day.abs() > MAX_DAYS) throw OverflowError("days=$day; must have magnitude <= 999999999")
            return TimedeltaValue(day.toLong(), s.toInt(), micro.toInt())
        }

        private val FACTORS = listOf(
            "microseconds" to 1L, "milliseconds" to 1_000L, "seconds" to 1_000_000L, "minutes" to 60_000_000L,
            "hours" to 3_600_000_000L, "days" to 86_400_000_000L, "weeks" to 604_800_000_000L
        )

        /** C's `round()`: half away from zero. */
        private fun cRound(x: Double): Double {
            val t = if (x < 0) Math.ceil(x) else Math.floor(x)
            return if (Math.abs(x - t) >= 0.5) t + Math.copySign(1.0, x) else t
        }

        /** A float's integer part as an int, with CPython's errors for NaN and infinity. */
        private fun wholeOf(d: Double): BigInteger {
            if (d.isNaN()) throw ValueError("cannot convert float NaN to integer")
            if (d.isInfinite()) throw OverflowError("cannot convert float infinity to integer")
            return BigDecimal(d).toBigInteger()
        }

        /**
         * `timedelta(days, seconds, microseconds, milliseconds, minutes, hours, weeks)`,
         * CPython's `delta_new`: ints are exact; each float's integer part is
         * exact and its fraction is carried as leftover microseconds, rounded
         * half to even once at the end.
         */
        fun construct(a: List<Any?>, kw: Map<String, Any?>): TimedeltaValue {
            val p = DateTimeModule.Bound(
                "__new__", listOf("days", "seconds", "microseconds", "milliseconds", "minutes", "hours", "weeks"), 0, a, kw
            )
            var x = BigInteger.ZERO
            var leftover = 0.0
            for ((tag, factor) in FACTORS) {
                if (!p.has(tag)) continue
                val f = BigInteger.valueOf(factor)
                when (val num = p[tag]) {
                    is Boolean, is BigInteger -> x = x.add(Py.asBigInt(num)!!.multiply(f))
                    is Double -> {
                        val intpart = if (num < 0) Math.ceil(num) else Math.floor(num)
                        val frac = if (num.isInfinite()) 0.0 else num - intpart
                        x = x.add(wholeOf(intpart).multiply(f))
                        if (frac != 0.0) {
                            val d = factor.toDouble() * frac
                            val ip = if (d < 0) Math.ceil(d) else Math.floor(d)
                            x = x.add(wholeOf(ip))
                            leftover += d - ip
                        }
                    }
                    else -> throw TypeError("unsupported type for timedelta $tag component: ${Py.typeName(num)}")
                }
            }
            if (leftover != 0.0) {
                var whole = cRound(leftover)
                if (Math.abs(whole - leftover) == 0.5) {
                    val odd = if (x.testBit(0)) 1.0 else 0.0
                    whole = 2.0 * cRound((leftover + odd) * 0.5) - odd
                }
                x = x.add(BigInteger.valueOf(whole.toLong()))
            }
            return ofMicros(x)
        }
    }
}

/**
 * `datetime.timezone`: a fixed [offset] from UTC (strictly between -24 and
 * +24 hours) and an optional [name]. Equal zones have equal offsets,
 * whatever their names.
 */
internal class TimezoneValue(val offset: TimedeltaValue, val name: String?) : TemporalValue {

    val offsetMicros: Long = offset.totalMicros().toLong()

    override val pyType: BoaType get() = DateTimeModule.TIMEZONE

    override fun pyRepr(): String = when {
        this === UTC -> "datetime.timezone.utc"
        name == null -> "datetime.timezone(${offset.pyRepr()})"
        else -> "datetime.timezone(${offset.pyRepr()}, ${Py.repr(name)})"
    }

    override fun pyStr(): String = tzname()

    /** `tzname(dt)`: the name, else `UTC` or `UTC+09:00`. */
    fun tzname(): String = name ?: if (offsetMicros == 0L) "UTC" else "UTC" + TimeFormat.formatOffset(offsetMicros, ":")

    override fun pyEq(other: Any?): Boolean = other is TimezoneValue && other.offsetMicros == offsetMicros

    override fun pyHash(): Int = offset.pyHash()

    override fun pyFormat(spec: String): String = Dunders.objectFormat(this, spec)

    /** The `dt` argument of `utcoffset`, `tzname` and `dst`: a datetime or None. */
    private fun dtArg(fname: String, a: List<Any?>, kw: Map<String, Any?>) {
        if (kw.isNotEmpty()) throw TypeError("$fname() takes no keyword arguments")
        if (a.size != 1) throw TypeError("$fname() takes exactly one argument (${a.size} given)")
        if (a[0] != null && a[0] !is DateTimeValue) throw TypeError(
            "$fname(dt) argument must be a datetime instance or None, not ${Py.typeName(a[0])}"
        )
    }

    override fun attr(name: String): Any? = when (name) {
        "utcoffset" -> method(name) { a, kw -> dtArg(name, a, kw); offset }
        "tzname" -> method(name) { a, kw -> dtArg(name, a, kw); tzname() }
        "dst" -> method(name) { a, kw -> dtArg(name, a, kw); null }
        "fromutc" -> method(name) { a, kw ->
            if (kw.isNotEmpty() || a.size != 1) throw TypeError("fromutc() takes exactly one argument (${a.size} given)")
            val dt = a[0] as? DateTimeValue
                ?: throw TypeError("fromutc: argument must be a datetime")
            if (dt.tz !== this && dt.tz?.pyEq(this) != true) throw ValueError("fromutc: dt.tzinfo is not self")
            dt.fromUtc()
        }
        "utc" -> UTC
        else -> PyObject.NO_ATTR
    }

    companion object {
        val UTC = TimezoneValue(TimedeltaValue(0, 0, 0), null)

        private val LIMIT = BigInteger.valueOf(DateTimeModule.US_PER_DAY)

        /** `timezone(offset, name)`, with CPython's range check; the unnamed zero offset is `timezone.utc`. */
        fun of(offset: TimedeltaValue, name: String?, named: Boolean): TimezoneValue {
            val us = offset.totalMicros()
            if (us.abs() >= LIMIT) throw ValueError(
                "offset must be a timedelta strictly between -timedelta(hours=24) and timedelta(hours=24), not ${offset.pyRepr()}."
            )
            if (!named && us.signum() == 0) return UTC
            return TimezoneValue(offset, name)
        }
    }
}

/** `datetime.date`: a day of the proleptic Gregorian calendar, years 1 to 9999. */
internal open class DateValue(val date: LocalDate) : TemporalValue {

    override val pyType: BoaType get() = DateTimeModule.DATE

    override fun pyRepr(): String = "datetime.date(${date.year}, ${date.monthValue}, ${date.dayOfMonth})"

    override fun pyStr(): String = isoDate()

    /** `isoformat()` of the date part: `2026-11-01`. */
    fun isoDate(): String = "%04d-%02d-%02d".format(date.year, date.monthValue, date.dayOfMonth)

    override fun pyEq(other: Any?): Boolean = other is DateValue && other !is DateTimeValue && other.date == date

    override fun pyHash(): Int = date.hashCode()

    override fun pyCompare(other: Any?): Int? = when (other) {
        is DateTimeValue -> throw TypeError("can't compare datetime.datetime to datetime.date")
        is DateValue -> date.compareTo(other.date).coerceIn(-1, 1)
        else -> null
    }

    override fun pyFormat(spec: String): String = DateTimeModule.formatWith(spec, ::pyStr) { strftime(it) }

    /** `strftime(fmt)` with this value's fields; a date has no time and no zone. */
    open fun strftime(fmt: String): String =
        TimeFormat.strftime(fmt, DateTimeModule.broken(date, LocalTime.MIDNIGHT), TimeFormat.PythonFields(null, null))

    /** `date + timedelta`: whole days only, as CPython adds them. */
    fun plusDays(days: Long): DateValue {
        val n = DateTimeModule.ordinal(date) + days
        if (n < 1 || n > 3_652_059) throw OverflowError("date value out of range")
        return DateValue(LocalDate.ofEpochDay(date.toEpochDay() + days))
    }

    /** The struct `timetuple()` returns. */
    open fun timetuple(): StructSeq = TimeModule.structTime(date.atStartOfDay(), -1, null, null)

    /** `replace(year, month, day)` for a date. */
    protected open fun replace(a: List<Any?>, kw: Map<String, Any?>): Any? {
        val p = DateTimeModule.Bound("replace", listOf("year", "month", "day"), 0, a, kw)
        return DateValue(
            DateTimeModule.checkedDate(
                p.cint("year", date.year).toLong(), p.cint("month", date.monthValue).toLong(), p.cint("day", date.dayOfMonth).toLong()
            )
        )
    }

    /** `isoformat()`, which takes no arguments for a date. */
    protected open fun isoformat(a: List<Any?>, kw: Map<String, Any?>): String {
        if (kw.isNotEmpty()) throw TypeError("isoformat() takes no keyword arguments")
        if (a.isNotEmpty()) throw TypeError("isoformat() takes no arguments (${a.size} given)")
        return isoDate()
    }

    /** `ctime()`: `Sun Nov  1 00:00:00 2026`. */
    protected open fun ctime(): String {
        val t = (this as? DateTimeValue)?.dt?.toLocalTime() ?: LocalTime.MIDNIGHT
        return TimeModule.asctime(DateTimeModule.broken(date, t))
    }

    /** Refuses arguments to a method that takes none, with CPython's message. */
    private fun noArgs(name: String, a: List<Any?>, kw: Map<String, Any?>) {
        if (kw.isNotEmpty()) throw TypeError("$name() takes no keyword arguments")
        if (a.isNotEmpty()) throw TypeError("${pyType.name.substringAfter('.')}.$name() takes no arguments (${a.size} given)")
    }

    override fun attr(name: String): Any? = when (name) {
        "year" -> BigInteger.valueOf(date.year.toLong())
        "month" -> BigInteger.valueOf(date.monthValue.toLong())
        "day" -> BigInteger.valueOf(date.dayOfMonth.toLong())
        "toordinal" -> method(name) { a, kw -> noArgs(name, a, kw); BigInteger.valueOf(DateTimeModule.ordinal(date)) }
        "weekday" -> method(name) { a, kw -> noArgs(name, a, kw); BigInteger.valueOf(date.dayOfWeek.value - 1L) }
        "isoweekday" -> method(name) { a, kw -> noArgs(name, a, kw); BigInteger.valueOf(date.dayOfWeek.value.toLong()) }
        "isocalendar" -> method(name) { a, kw -> noArgs(name, a, kw); DateTimeModule.isoCalendar(date) }
        "isoformat" -> method(name) { a, kw -> isoformat(a, kw) }
        "strftime" -> method(name) { a, kw ->
            val p = DateTimeModule.Bound("strftime", listOf("format"), 1, a, kw)
            strftime(DateTimeModule.formatArg(p["format"]))
        }
        "__format__" -> method(name) { a, _ ->
            if (a.size != 1) throw TypeError("__format__() takes exactly one argument (${a.size} given)")
            pyFormat(a[0] as? String ?: throw TypeError("__format__() argument 1 must be str, not ${Py.typeName(a[0])}"))
        }
        "ctime" -> method(name) { a, kw -> noArgs(name, a, kw); ctime() }
        "timetuple" -> method(name) { a, kw -> noArgs(name, a, kw); timetuple() }
        "replace" -> method(name) { a, kw -> replace(a, kw) }
        "min", "max", "resolution", "today", "fromtimestamp", "fromordinal", "fromisoformat", "fromisocalendar" ->
            (pyType as NativeType).attr(name)
        else -> PyObject.NO_ATTR
    }
}

/**
 * `datetime.datetime`: a [date][DateValue] with a time of day to the
 * microsecond, naive ([tz] null) or aware of a fixed-offset `timezone`.
 */
internal class DateTimeValue(val dt: LocalDateTime, val tz: TimezoneValue?, val fold: Int) : DateValue(dt.toLocalDate()) {

    override val pyType: BoaType get() = DateTimeModule.DATETIME

    private val micro: Int get() = dt.nano / 1000

    override fun pyRepr(): String {
        val head = "datetime.datetime(${dt.year}, ${dt.monthValue}, ${dt.dayOfMonth}, ${dt.hour}, ${dt.minute}"
        val body = when {
            micro != 0 -> "$head, ${dt.second}, $micro"
            dt.second != 0 -> "$head, ${dt.second}"
            else -> head
        }
        return body + (if (fold != 0) ", fold=$fold" else "") + (tz?.let { ", tzinfo=${it.pyRepr()}" } ?: "") + ")"
    }

    override fun pyStr(): String = iso(" ", "auto")

    /** `isoformat(sep, timespec)`. */
    fun iso(sep: String, timespec: String): String =
        isoDate() + sep + DateTimeModule.formatTime(dt.hour, dt.minute, dt.second, micro, timespec) +
                (tz?.let { TimeFormat.formatOffset(it.offsetMicros, ":") } ?: "")

    /** Microseconds since 0001-01-01, in UTC for an aware value. */
    private fun utcMicros(): Long = DateTimeModule.micros(dt) - (tz?.offsetMicros ?: 0L)

    override fun pyEq(other: Any?): Boolean {
        if (other !is DateTimeValue) return false
        if ((tz == null) != (other.tz == null)) return false
        return utcMicros() == other.utcMicros()
    }

    override fun pyHash(): Int = java.lang.Long.hashCode(utcMicros())

    override fun pyCompare(other: Any?): Int? = when (other) {
        is DateTimeValue -> {
            if ((tz == null) != (other.tz == null)) throw TypeError("can't compare offset-naive and offset-aware datetimes")
            utcMicros().compareTo(other.utcMicros())
        }
        is DateValue -> throw TypeError("can't compare datetime.datetime to datetime.date")
        else -> null
    }

    override fun strftime(fmt: String): String =
        TimeFormat.strftime(fmt, DateTimeModule.broken(date, dt.toLocalTime()), TimeFormat.PythonFields(tz?.offsetMicros, tz?.tzname()))

    /** `self + timedelta`. */
    fun plus(us: BigInteger): DateTimeValue =
        DateTimeValue(DateTimeModule.fromMicros(BigInteger.valueOf(DateTimeModule.micros(dt)).add(us)), tz, 0)

    /** `self - other`, both naive or both aware. */
    fun minus(other: DateTimeValue): TimedeltaValue {
        if ((tz == null) != (other.tz == null)) throw TypeError("can't subtract offset-naive and offset-aware datetimes")
        return TimedeltaValue.ofMicros(BigInteger.valueOf(utcMicros()).subtract(BigInteger.valueOf(other.utcMicros())))
    }

    /** This UTC time in its own zone: what `timezone.fromutc` returns. */
    fun fromUtc(): DateTimeValue = plus(BigInteger.valueOf(tz?.offsetMicros ?: 0L))

    override fun timetuple(): StructSeq = TimeModule.structTime(dt, -1, null, null)

    override fun replace(a: List<Any?>, kw: Map<String, Any?>): Any? {
        val p = DateTimeModule.Bound(
            "replace", listOf("year", "month", "day", "hour", "minute", "second", "microsecond", "tzinfo", "fold"), 0, a, kw,
            positional = 8
        )
        val d = DateTimeModule.checkedDate(
            p.cint("year", dt.year).toLong(), p.cint("month", dt.monthValue).toLong(), p.cint("day", dt.dayOfMonth).toLong()
        )
        val f = p.cint("fold", fold)
        val t = DateTimeModule.checkedTime(p.cint("hour", dt.hour), p.cint("minute", dt.minute), p.cint("second", dt.second),
            p.cint("microsecond", micro), f)
        val zone = if (p.has("tzinfo")) DateTimeModule.checkedTz(p["tzinfo"]) else tz
        return DateTimeValue(LocalDateTime.of(d, t), zone, f)
    }

    override fun isoformat(a: List<Any?>, kw: Map<String, Any?>): String {
        val p = DateTimeModule.Bound("isoformat", listOf("sep", "timespec"), 0, a, kw)
        val sep = if (!p.has("sep")) "T" else (p["sep"] as? String)?.takeIf { Str.len(it) == 1 }
            ?: throw TypeError("isoformat() argument 1 must be a unicode character, not ${Py.typeName(p["sep"])}")
        return iso(sep, DateTimeModule.timespecArg(p["timespec"]))
    }

    /** The POSIX timestamp: an aware value's instant, a naive one read as local time. */
    private fun timestamp(): Double {
        if (tz != null) {
            val us = BigInteger.valueOf(utcMicros() - 719_163L * DateTimeModule.US_PER_DAY)
            return Num.trueDiv(us, BigInteger.valueOf(DateTimeModule.US_PER_SECOND)) as Double
        }
        val instant = DateTimeModule.localInstant(dt.withNano(0), fold)
        return instant.epochSecond + micro / 1e6
    }

    /** `astimezone(tz)`: the same instant in [target], or in the local zone when it is None. */
    private fun astimezone(target: TimezoneValue?): DateTimeValue {
        val utc: LocalDateTime = if (tz != null) DateTimeModule.fromMicros(BigInteger.valueOf(utcMicros()))
        else LocalDateTime.ofInstant(DateTimeModule.localInstant(dt, fold), ZoneOffset.UTC)
        val zone = target ?: DateTimeModule.localZone(utc.toInstant(ZoneOffset.UTC))
        return DateTimeValue(utc, zone, 0).fromUtc()
    }

    /** Refuses arguments to a method that takes none, with CPython's message. */
    private fun noArgs(name: String, a: List<Any?>, kw: Map<String, Any?>) {
        if (kw.isNotEmpty()) throw TypeError("$name() takes no keyword arguments")
        if (a.isNotEmpty()) throw TypeError("datetime.$name() takes no arguments (${a.size} given)")
    }

    override fun attr(name: String): Any? = when (name) {
        "hour" -> BigInteger.valueOf(dt.hour.toLong())
        "minute" -> BigInteger.valueOf(dt.minute.toLong())
        "second" -> BigInteger.valueOf(dt.second.toLong())
        "microsecond" -> BigInteger.valueOf(micro.toLong())
        "tzinfo" -> tz
        "fold" -> BigInteger.valueOf(fold.toLong())
        "date" -> method(name) { a, kw -> noArgs(name, a, kw); DateValue(date) }
        "time" -> method(name) { a, kw -> noArgs(name, a, kw); TimeValue(dt.toLocalTime(), null, fold) }
        "timetz" -> method(name) { a, kw -> noArgs(name, a, kw); TimeValue(dt.toLocalTime(), tz, fold) }
        "utcoffset" -> method(name) { a, kw -> noArgs(name, a, kw); tz?.offset }
        "tzname" -> method(name) { a, kw -> noArgs(name, a, kw); tz?.tzname() }
        "dst" -> method(name) { a, kw -> noArgs(name, a, kw); null }
        "timestamp" -> method(name) { a, kw -> noArgs(name, a, kw); timestamp() }
        "utctimetuple" -> method(name) { a, kw ->
            noArgs(name, a, kw)
            val utc = if (tz == null) dt else DateTimeModule.fromMicros(BigInteger.valueOf(utcMicros()))
            TimeModule.structTime(utc, 0, null, null)
        }
        "astimezone" -> method(name) { a, kw ->
            val p = DateTimeModule.Bound("astimezone", listOf("tz"), 0, a, kw)
            astimezone(DateTimeModule.checkedTz(p["tz"]))
        }
        "now", "utcnow", "utcfromtimestamp", "combine", "strptime" -> DateTimeModule.DATETIME.attr(name)
        else -> super.attr(name)
    }
}

/** `datetime.time`: a time of day to the microsecond, naive or with a fixed-offset zone. */
internal class TimeValue(val time: LocalTime, val tz: TimezoneValue?, val fold: Int) : TemporalValue {

    override val pyType: BoaType get() = DateTimeModule.TIME

    private val micro: Int get() = time.nano / 1000

    override fun pyRepr(): String {
        val head = "datetime.time(${time.hour}, ${time.minute}"
        val body = when {
            micro != 0 -> "$head, ${time.second}, $micro"
            time.second != 0 -> "$head, ${time.second}"
            else -> head
        }
        return body + (if (fold != 0) ", fold=$fold" else "") + (tz?.let { ", tzinfo=${it.pyRepr()}" } ?: "") + ")"
    }

    override fun pyStr(): String = iso("auto")

    /** `isoformat(timespec)`: the time, then the offset of an aware value. */
    fun iso(timespec: String): String =
        DateTimeModule.formatTime(time.hour, time.minute, time.second, micro, timespec) +
                (tz?.let { TimeFormat.formatOffset(it.offsetMicros, ":") } ?: "")

    /** Microseconds since midnight, in UTC for an aware value (negative when the offset is ahead). */
    private fun utcMicros(): Long = time.toNanoOfDay() / 1000 - (tz?.offsetMicros ?: 0L)

    override fun pyEq(other: Any?): Boolean {
        if (other !is TimeValue) return false
        if ((tz == null) != (other.tz == null)) return false
        return utcMicros() == other.utcMicros()
    }

    override fun pyHash(): Int = java.lang.Long.hashCode(utcMicros())

    override fun pyCompare(other: Any?): Int? {
        if (other !is TimeValue) return null
        if ((tz == null) != (other.tz == null)) throw TypeError("can't compare offset-naive and offset-aware times")
        return utcMicros().compareTo(other.utcMicros())
    }

    override fun pyFormat(spec: String): String = DateTimeModule.formatWith(spec, ::pyStr) { strftime(it) }

    /** `strftime(fmt)`: the date fields are 1900-01-01's, as CPython passes them. */
    fun strftime(fmt: String): String = TimeFormat.strftime(
        fmt, DateTimeModule.broken(LocalDate.of(1900, 1, 1), time), TimeFormat.PythonFields(tz?.offsetMicros, tz?.tzname())
    )

    /** Refuses arguments to a method that takes none, with CPython's message. */
    private fun noArgs(name: String, a: List<Any?>, kw: Map<String, Any?>) {
        if (kw.isNotEmpty()) throw TypeError("$name() takes no keyword arguments")
        if (a.isNotEmpty()) throw TypeError("time.$name() takes no arguments (${a.size} given)")
    }

    override fun attr(name: String): Any? = when (name) {
        "hour" -> BigInteger.valueOf(time.hour.toLong())
        "minute" -> BigInteger.valueOf(time.minute.toLong())
        "second" -> BigInteger.valueOf(time.second.toLong())
        "microsecond" -> BigInteger.valueOf(micro.toLong())
        "tzinfo" -> tz
        "fold" -> BigInteger.valueOf(fold.toLong())
        "isoformat" -> method(name) { a, kw ->
            val p = DateTimeModule.Bound("isoformat", listOf("timespec"), 0, a, kw)
            iso(DateTimeModule.timespecArg(p["timespec"]))
        }
        "strftime" -> method(name) { a, kw ->
            val p = DateTimeModule.Bound("strftime", listOf("format"), 1, a, kw)
            strftime(DateTimeModule.formatArg(p["format"]))
        }
        "__format__" -> method(name) { a, _ ->
            if (a.size != 1) throw TypeError("__format__() takes exactly one argument (${a.size} given)")
            pyFormat(a[0] as? String ?: throw TypeError("__format__() argument 1 must be str, not ${Py.typeName(a[0])}"))
        }
        "replace" -> method(name) { a, kw ->
            val p = DateTimeModule.Bound("replace", listOf("hour", "minute", "second", "microsecond", "tzinfo", "fold"), 0, a, kw,
                positional = 5)
            val f = p.cint("fold", fold)
            val t = DateTimeModule.checkedTime(p.cint("hour", time.hour), p.cint("minute", time.minute),
                p.cint("second", time.second), p.cint("microsecond", micro), f)
            TimeValue(t, if (p.has("tzinfo")) DateTimeModule.checkedTz(p["tzinfo"]) else tz, f)
        }
        "utcoffset" -> method(name) { a, kw -> noArgs(name, a, kw); tz?.offset }
        "tzname" -> method(name) { a, kw -> noArgs(name, a, kw); tz?.tzname() }
        "dst" -> method(name) { a, kw -> noArgs(name, a, kw); null }
        "min", "max", "resolution", "fromisoformat" -> DateTimeModule.TIME.attr(name)
        else -> PyObject.NO_ATTR
    }
}

/**
 * `fromisoformat` for `date`, `time` and `datetime`: CPython 3.12's parser
 * (the extended ISO 8601 forms: `2026-11-01`, `20261101`, `2026-W44-7`,
 * `09:30`, `0930`, fractions with `.` or `,`, `Z` and `±HH[:MM[:SS[.ffffff]]]`
 * offsets) with its messages. A malformed string is
 * `Invalid isoformat string: '...'`; a well-formed one with an impossible
 * field gets the constructor's message (`month must be in 1..12`).
 */
internal object IsoFormat {

    /** A malformed ISO string, reported as `Invalid isoformat string` by the caller. */
    private class Bad : RuntimeException()

    /** True for an ASCII digit, the only digits ISO 8601 allows. */
    private fun digit(c: Char): Boolean = c in '0'..'9'

    /** The [len] digits of [s] at [from], or [Bad]. */
    private fun num(s: String, from: Int, len: Int): Int {
        if (from + len > s.length) throw Bad()
        var n = 0
        for (i in from until from + len) {
            if (!digit(s[i])) throw Bad()
            n = n * 10 + (s[i] - '0')
        }
        return n
    }

    /** The argument, which must be a str. */
    private fun strArg(v: Any?): String = v as? String ?: throw TypeError("fromisoformat: argument must be str")

    /** CPython's error for a malformed string. */
    private fun invalid(s: String): Nothing = throw ValueError("Invalid isoformat string: ${Py.repr(s)}")

    /** The year, month and day of a 7, 8 or 10 character date, or [Bad]. */
    private fun parseDate(s: String): IntArray {
        val year = num(s, 0, 4)
        val hasSep = s.length > 4 && s[4] == '-'
        var pos = 4 + if (hasSep) 1 else 0
        if (pos < s.length && s[pos] == 'W') {
            pos++
            val week = num(s, pos, 2)
            pos += 2
            var day = 1
            if (s.length > pos) {
                if ((s[pos] == '-') != hasSep) throw Bad()
                pos += if (hasSep) 1 else 0
                day = num(s, pos, 1)
                pos++
            }
            if (pos != s.length) throw Bad()
            val d = try { DateTimeModule.fromIsoCalendar(year, week, day) } catch (e: BoaError) { throw Bad() }
            return intArrayOf(d.year, d.monthValue, d.dayOfMonth)
        }
        val month = num(s, pos, 2)
        pos += 2
        if ((pos < s.length && s[pos] == '-') != hasSep) throw Bad()
        pos += if (hasSep) 1 else 0
        val day = num(s, pos, 2)
        if (pos + 2 != s.length) throw Bad()
        return intArrayOf(year, month, day)
    }

    /** CPython's `_parse_hh_mm_ss_ff`: `HH[:?MM[:?SS[{.,}fff[fff]]]]`. */
    private fun parseHms(s: String): IntArray {
        val comps = IntArray(4)
        var pos = 0
        var hasSep = false
        for (comp in 0 until 3) {
            if (s.length - pos < 2) throw Bad()
            comps[comp] = num(s, pos, 2)
            pos += 2
            val next = if (pos < s.length) s[pos] else null
            if (comp == 0) hasSep = next == ':'
            if (next == null || comp >= 2) break
            if (hasSep && next != ':') throw Bad()
            pos += if (hasSep) 1 else 0
        }
        if (pos < s.length) {
            if (s[pos] != '.' && s[pos] != ',') throw Bad()
            pos++
            val remainder = s.length - pos
            if (remainder == 0) throw Bad()
            val take = minOf(remainder, 6)
            var us = num(s, pos, take)
            for (k in take until 6) us *= 10
            comps[3] = us
            for (i in pos + take until s.length) if (!digit(s[i])) throw Bad()
        }
        return comps
    }

    /** CPython's `_parse_isoformat_time`: the four fields and the zone. */
    private fun parseTime(s: String): Pair<IntArray, TimezoneValue?> {
        if (s.length < 2) throw Bad()
        val tzPos = listOf(s.indexOf('-'), s.indexOf('+'), s.indexOf('Z')).firstOrNull { it >= 0 }?.plus(1) ?: 0
        val timeStr = if (tzPos > 0) s.substring(0, tzPos - 1) else s
        val comps = parseHms(timeStr)
        var tz: TimezoneValue? = null
        if (tzPos == s.length && s.last() == 'Z') tz = TimezoneValue.UTC
        else if (tzPos > 0) {
            val tzStr = s.substring(tzPos)
            if (tzStr.length in listOf(0, 1, 3)) throw Bad()
            val z = parseHms(tzStr)
            tz = if (z.all { it == 0 }) TimezoneValue.UTC
            else {
                val sign = if (s[tzPos - 1] == '-') -1L else 1L
                val us = ((z[0] * 3600L + z[1] * 60L + z[2]) * DateTimeModule.US_PER_SECOND + z[3]) * sign
                try {
                    TimezoneValue.of(TimedeltaValue.ofMicros(BigInteger.valueOf(us)), null, false)
                } catch (e: BoaError) {
                    throw Bad()
                }
            }
        }
        return comps to tz
    }

    /** CPython's `_find_isoformat_datetime_separator`. */
    private fun separator(s: String): Int {
        if (s.length == 7) return 7
        if (s[4] == '-') {
            if (s[5] == 'W') {
                if (s.length < 8) throw Bad()
                if (s.length > 8 && s[8] == '-') {
                    if (s.length == 9) throw Bad()
                    if (s.length > 10 && digit(s[10])) return 8
                    return 10
                }
                return 8
            }
            return 10
        }
        if (s[4] == 'W') {
            var idx = 7
            while (idx < s.length && digit(s[idx])) idx++
            if (idx < 9) return idx
            return if (idx % 2 == 0) 7 else 8
        }
        return 8
    }

    /** `date.fromisoformat(s)`. */
    fun date(v: Any?): DateValue {
        val s = strArg(v)
        if (s.length !in listOf(7, 8, 10)) invalid(s)
        val f = try { parseDate(s) } catch (e: Bad) { invalid(s) }
        return DateValue(DateTimeModule.checkedDate(f[0].toLong(), f[1].toLong(), f[2].toLong()))
    }

    /** `time.fromisoformat(s)`, a leading `T` allowed. */
    fun time(v: Any?): TimeValue {
        val s = strArg(v).removePrefix("T")
        val (t, tz) = try { parseTime(s) } catch (e: Bad) { invalid(s) }
        return TimeValue(DateTimeModule.checkedTime(t[0], t[1], t[2], t[3], 0), tz, 0)
    }

    /** `datetime.fromisoformat(s)`. */
    fun dateTime(v: Any?): DateTimeValue {
        val s = strArg(v)
        if (s.length < 7) invalid(s)
        val (d, t, tz) = try {
            val at = separator(s)
            val dpart = parseDate(s.substring(0, minOf(at, s.length)))
            val tstr = if (at + 1 <= s.length) s.substring(minOf(at + 1, s.length)) else ""
            if (at < s.length && tstr.isEmpty()) throw Bad()
            if (tstr.isEmpty()) Triple(dpart, intArrayOf(0, 0, 0, 0), null)
            else parseTime(tstr).let { Triple(dpart, it.first, it.second) }
        } catch (e: Bad) {
            invalid(s)
        } catch (e: StringIndexOutOfBoundsException) {
            invalid(s)
        }
        val date = DateTimeModule.checkedDate(d[0].toLong(), d[1].toLong(), d[2].toLong())
        return DateTimeValue(LocalDateTime.of(date, DateTimeModule.checkedTime(t[0], t[1], t[2], t[3], 0)), tz, 0)
    }
}
