package io.kixi.boa.expr

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

/**
 * A float as text, the way CPython's `PyOS_double_to_string` writes it: the
 * one digit generator behind `format()`, f-strings, `str.format` and
 * printf-style `%`, so the four can never disagree.
 *
 * CPython draws its digits from David Gay's `dtoa`, correctly rounded from
 * the double's exact binary value with ties to even. [digits] gets the same
 * digits from [BigDecimal]'s exact view of the double, so `format(2.675,
 * '.2f')` is `'2.67'` (the double is 2.67499...), never the `'2.68'` a
 * rounding of the decimal repr would give. [render] is a line-for-line port
 * of `format_float_short`, which places the point, pads with zeros and
 * decides between fixed and exponent notation.
 */
internal object FloatFormat {

    /**
     * [d] formatted with [code] (`e E f F g G`, or `r` for repr's shortest
     * digits) and [precision], as `PyOS_double_to_string` does. [alt] is the
     * `#` flag, [addDot0] keeps a `.0` on integral values (the spec with no
     * type), [noNeg0] is the `z` flag and [alwaysSign] writes `+` on
     * non-negative values.
     */
    fun render(
        d: Double, code: Char, precision: Int, alt: Boolean,
        addDot0: Boolean = false, noNeg0: Boolean = false, alwaysSign: Boolean = false
    ): String {
        var upper = false
        var fc = code
        var prec = precision
        val mode: Int
        when (code) {
            'E', 'e' -> { upper = code == 'E'; fc = 'e'; mode = 2; prec++ }
            'F', 'f' -> { upper = code == 'F'; fc = 'f'; mode = 3 }
            'G', 'g' -> { upper = code == 'G'; fc = 'g'; mode = 2; if (prec == 0) prec = 1 }
            'r' -> mode = 0
            else -> throw IllegalArgumentException("bad float format code $code")
        }

        val sb = StringBuilder()
        if (d.isNaN() || d.isInfinite()) {
            // A NaN's sign is ignored, as dtoa reports it.
            if (d.isInfinite() && d < 0) sb.append('-') else if (alwaysSign) sb.append('+')
            sb.append(if (d.isNaN()) "nan" else "inf")
            return if (upper) sb.toString().uppercase() else sb.toString()
        }

        var negative = d.toRawBits() < 0
        val (digits, decpt0) = digits(Math.abs(d), mode, prec)
        var decpt = decpt0
        val digitsLen = digits.length
        if (noNeg0 && negative && (digitsLen == 0 || digits == "0")) negative = false

        var vEnd = digitsLen
        var useExp = false
        when (fc) {
            'e' -> { useExp = true; vEnd = prec }
            'f' -> vEnd = decpt + prec
            'g' -> {
                if (decpt <= -4 || decpt > (if (addDot0) prec - 1 else prec)) useExp = true
                if (alt) vEnd = prec
            }
            'r' -> if (decpt <= -4 || decpt > 16) useExp = true
        }
        var exp = 0
        if (useExp) {
            exp = decpt - 1
            decpt = 1
        }
        val vStart = if (decpt <= 0) decpt - 1 else 0
        vEnd = if (!useExp && addDot0) maxOf(vEnd, decpt + 1) else maxOf(vEnd, decpt)

        if (negative) sb.append('-') else if (alwaysSign) sb.append('+')
        if (decpt <= 0) {
            zeros(sb, decpt - vStart)
            sb.append('.')
            zeros(sb, -decpt)
        } else {
            zeros(sb, -vStart)
        }
        if (decpt in 1..digitsLen) {
            sb.append(digits, 0, decpt).append('.').append(digits, decpt, digitsLen)
        } else {
            sb.append(digits)
        }
        if (digitsLen < decpt) {
            zeros(sb, decpt - digitsLen)
            sb.append('.')
            zeros(sb, vEnd - decpt)
        } else {
            zeros(sb, vEnd - digitsLen)
        }
        if (sb.isNotEmpty() && sb[sb.length - 1] == '.' && !alt) sb.setLength(sb.length - 1)
        if (useExp) {
            sb.append(if (upper) 'E' else 'e')
            sb.append(if (exp < 0) '-' else '+')
            val e = Math.abs(exp).toString()
            if (e.length < 2) sb.append('0')
            sb.append(e)
        }
        return sb.toString()
    }

    /** Appends [n] zeros (none when [n] is not positive). */
    private fun zeros(sb: StringBuilder, n: Int) {
        for (k in 0 until n) sb.append('0')
    }

    /**
     * dtoa's digits for a finite, non-negative [d]: the significant digits
     * with trailing zeros removed, and the decimal point's position
     * (`value = 0.DIGITS × 10^decpt`). Mode 0 is the shortest repr (Java's
     * `Double.toString`, which `Num.repr` also relies on), mode 2 gives
     * [n] significant digits, mode 3 gives [n] digits after the point; a
     * mode 3 result that rounds to zero has no digits at all, as in dtoa.
     */
    private fun digits(d: Double, mode: Int, n: Int): Pair<String, Int> {
        if (d == 0.0) return "0" to 1
        val bd = when (mode) {
            0 -> BigDecimal(d.toString())
            2 -> BigDecimal(d).round(MathContext(maxOf(n, 1), RoundingMode.HALF_EVEN))
            else -> {
                val r = BigDecimal(d).setScale(n, RoundingMode.HALF_EVEN)
                if (r.signum() == 0) return "" to -n
                r
            }
        }.stripTrailingZeros()
        val ds = bd.unscaledValue().toString()
        return ds to ds.length - bd.scale()
    }
}

/**
 * `str.format`, `str.format_map` and printf-style `%` for `str` and `bytes`,
 * ported from CPython 3.12 (`Objects/stringlib/unicode_format.h` and
 * `PyUnicode_Format` / `_PyBytes_FormatEx`): the same parse, the same order
 * of checks and so the same error for a given mistake.
 *
 * A replacement field's value is rendered by `Builtins.formatValue`, the
 * engine behind `format()` and f-strings, so `'{:>8.3f}'.format(x)`,
 * `f'{x:>8.3f}'` and `format(x, '>8.3f')` are one code path, and a class's
 * `__format__` is honored by all three.
 *
 * Ki values follow `format()`: a quantity's `%s` is its `str()`, and a `Dec`
 * under `%f` is formatted from its exact decimal value as `format(dec,
 * '.6f')` does, where CPython would first convert a `decimal.Decimal` to a
 * float.
 */
internal object StrFormat {

    // ── str.format and str.format_map ────────────────────────────────────

    /** CPython's automatic and manual field numbering may not be mixed in one call. */
    private class AutoNumber {
        /** 0 until a numeric field is seen, then [AUTO] or [MANUAL]. */
        var state = 0
        var next = 0
    }

    private const val AUTO = 1
    private const val MANUAL = 2

    /** `template.format(*args, **kwargs)`. */
    fun format(template: String, args: List<Any?>, kwargs: Map<String, Any?>): String =
        build(template, 0, template.length, args, { key ->
            if (!kwargs.containsKey(key)) throw KeyError(key)
            kwargs[key]
        }, 2, AutoNumber())

    /** `template.format_map(mapping)`: names are looked up with `mapping[name]`; positions are an error. */
    fun formatMap(template: String, mapping: Any?): String =
        build(template, 0, template.length, null, { key -> Ops.getItem(mapping, key) }, 2, AutoNumber())

    /**
     * Renders `s[start, end)`, CPython's `build_string`: literal text with
     * `{{` and `}}` as braces, and each replacement field rendered as soon as
     * it is parsed, so the first problem in reading order is the one raised.
     * [depth] limits nested specs (`'{:{}}'` nests once, as CPython allows).
     */
    private fun build(
        s: String, start: Int, end: Int, args: List<Any?>?, lookup: (String) -> Any?,
        depth: Int, auto: AutoNumber
    ): String {
        if (depth <= 0) throw ValueError("Max string recursion exceeded")
        val out = StringBuilder()
        var pos = start
        while (pos < end) {
            // Literal text up to the first brace.
            val litStart = pos
            var c = '\u0000'
            var markup = false
            while (pos < end) {
                c = s[pos++]
                if (c == '{' || c == '}') { markup = true; break }
            }
            val atEnd = pos >= end
            if (markup && c == '}' && (atEnd || s[pos] != '}'))
                throw ValueError("Single '}' encountered in format string")
            if (markup && c == '{' && atEnd)
                throw ValueError("Single '{' encountered in format string")
            var litEnd = pos
            if (markup) {
                if (s[pos] == c) { pos++; markup = false } else litEnd--
            }
            out.append(s, litStart, litEnd)
            if (!markup) continue

            // The field: name, then an optional !conversion and :spec.
            val nameStart = pos
            var stop = '\u0000'
            while (pos < end) {
                stop = s[pos++]
                if (stop == '{') throw ValueError("unexpected '{' in field name")
                if (stop == '[') {
                    while (pos < end && s[pos] != ']') pos++
                    continue
                }
                if (stop == '}' || stop == ':' || stop == '!') break
            }
            val nameEnd = pos - 1
            var conversion = -1
            var specStart = pos
            var specEnd = pos
            var nested = false
            if (stop == '!' || stop == ':') {
                var specFollows = true
                if (stop == '!') {
                    if (pos >= end) throw ValueError("end of string while looking for conversion specifier")
                    conversion = s.codePointAt(pos)
                    pos += Character.charCount(conversion)
                    if (pos < end) {
                        val after = s[pos++]
                        if (after == '}') specFollows = false
                        else if (after != ':') throw ValueError("expected ':' after conversion specifier")
                    }
                }
                if (specFollows) {
                    specStart = pos
                    var count = 1
                    var closed = false
                    while (pos < end) {
                        val sc = s[pos++]
                        if (sc == '{') { nested = true; count++ }
                        else if (sc == '}') {
                            count--
                            if (count == 0) { closed = true; break }
                        }
                    }
                    if (!closed) throw ValueError("unmatched '{' in format spec")
                    specEnd = pos - 1
                }
            } else if (stop != '}') {
                throw ValueError("expected '}' before end of string")
            }

            var value = fieldValue(s, nameStart, nameEnd, args, lookup, auto)
            if (conversion >= 0) value = convert(value, conversion)
            val spec = if (nested) build(s, specStart, specEnd, args, lookup, depth - 1, auto)
            else s.substring(specStart, specEnd)
            out.append(Builtins.formatValue(value, spec))
        }
        return out.toString()
    }

    /** `!r`, `!s` and `!a`; anything else is CPython's ValueError. */
    private fun convert(v: Any?, conversion: Int): String = when (conversion) {
        'r'.code -> Py.repr(v)
        's'.code -> Py.str(v)
        'a'.code -> Py.ascii(v)
        else -> throw ValueError(
            if (conversion in 33..126) "Unknown conversion specifier ${conversion.toChar()}"
            else "Unknown conversion specifier \\x${Integer.toHexString(conversion)}"
        )
    }

    /**
     * The object a field name designates, CPython's `get_field_object`: an
     * index or a name first (an empty name takes the next automatic index),
     * then any `.attr` and `[key]` steps in order. A `[key]` made of digits
     * is an int index, any other key a str.
     */
    private fun fieldValue(
        s: String, start: Int, end: Int, args: List<Any?>?, lookup: (String) -> Any?, auto: AutoNumber
    ): Any? {
        var i = start
        while (i < end && s[i] != '.' && s[i] != '[') i++
        val first = s.substring(start, i)
        var index = integer(first)
        val empty = first.isEmpty()
        if (empty || index >= 0) {
            if (auto.state == 0) auto.state = if (empty) AUTO else MANUAL
            if (auto.state == MANUAL && empty) throw ValueError(
                "cannot switch from manual field specification to automatic field numbering"
            )
            if (auto.state == AUTO && !empty) throw ValueError(
                "cannot switch from automatic field numbering to manual field specification"
            )
            if (empty) index = (auto.next++).toLong()
        }

        var obj: Any? = if (index < 0) lookup(first) else {
            if (args == null) throw ValueError("Format string contains positional fields")
            if (index >= args.size) throw IndexError(
                "Replacement index $index out of range for positional args tuple"
            )
            args[index.toInt()]
        }

        while (i < end) {
            val c = s[i++]
            val name: String
            val isAttr: Boolean
            when (c) {
                '.' -> {
                    isAttr = true
                    val nameStart = i
                    while (i < end && s[i] != '.' && s[i] != '[') i++
                    name = s.substring(nameStart, i)
                }
                '[' -> {
                    isAttr = false
                    val nameStart = i
                    while (i < end && s[i] != ']') i++
                    if (i >= end) throw ValueError("Missing ']' in format string")
                    name = s.substring(nameStart, i)
                    i++
                }
                else -> throw ValueError("Only '.' or '[' may follow ']' in format field specifier")
            }
            val key = if (isAttr) -1L else integer(name)
            if (name.isEmpty()) throw ValueError("Empty attribute in format string")
            obj = when {
                isAttr -> Methods.getAttr(obj, name)
                key >= 0 -> Ops.getItem(obj, BigInteger.valueOf(key))
                else -> Ops.getItem(obj, name)
            }
        }
        return obj
    }

    /**
     * A field name or key read as a non-negative integer (any Unicode
     * decimal digits, as CPython reads them), or -1 when it is empty or has
     * another character.
     */
    private fun integer(s: String): Long {
        if (s.isEmpty()) return -1
        var acc = 0L
        var k = 0
        while (k < s.length) {
            val cp = s.codePointAt(k)
            if (!Str.isDecimal(cp)) return -1
            val d = Character.digit(cp, 10)
            if (acc > (Long.MAX_VALUE - d) / 10) throw ValueError("Too many decimal digits in format string")
            acc = acc * 10 + d
            k += Character.charCount(cp)
        }
        return acc
    }

    // ── printf-style formatting: str % values and bytes % values ─────────

    /** `template % values` for a str [template]. */
    fun printf(template: String, values: Any?): String =
        Printf(template, tupleOf(values), bytes = false).run()

    /** `template % values` for a bytes [template] (PEP 461). */
    fun printf(template: BoaBytes, values: Any?): BoaBytes {
        val text = String(template.data, Charsets.ISO_8859_1)
        return BoaBytes(Printf(text, tupleOf(values), bytes = true).run().toByteArray(Charsets.ISO_8859_1))
    }

    /** A namedtuple supplies its items as a tuple does (`'%s, %s' % point`). */
    private fun tupleOf(values: Any?): Any? =
        if (values is BoaInstance && values.payload is BoaTuple) values.payload else values

    /**
     * True for what CPython's `PyMapping_Check` accepts as the right operand
     * of `%`, so a `%(name)s` key may be looked up in it and leftover values
     * are not an error: anything subscriptable except a tuple and, for str,
     * a str (for bytes, a str or bytes).
     */
    private fun isMapping(v: Any?, bytes: Boolean): Boolean = when (v) {
        is BoaTuple -> false
        is String -> false
        is BoaBytes -> !bytes
        is BoaDict, is List<*>, is BoaRange -> true
        else -> false
    }

    /**
     * One `%` formatting run. The template is walked in its units (code
     * points for str, bytes for bytes, the latter carried as Latin-1 chars
     * so both are code points here), with CPython's remaining-count
     * bookkeeping so that a template cut short gives its exact errors.
     */
    private class Printf(template: String, values: Any?, val bytes: Boolean) {
        private val fmt = Str.cpArray(template)
        private var pos = 0
        private var cnt = 0
        private val out = StringBuilder()

        private var args: Any? = values
        private var argLen: Int
        private var argIdx: Int
        private val dict: Any? = if (isMapping(values, bytes)) values else null

        init {
            if (values is BoaTuple) { argLen = values.items.size; argIdx = 0 } else { argLen = -1; argIdx = -2 }
        }

        /** The unit at [i], or 0 past the end, where CPython reads the string's terminator. */
        private fun at(i: Int): Int = if (i < fmt.size) fmt[i] else 0

        /** The word in `not all arguments converted during string formatting`. */
        private val what get() = if (bytes) "bytes" else "string"

        /** Formats the whole template: literal runs copied, each `%` conversion rendered. */
        fun run(): String {
            while (pos < fmt.size) {
                if (fmt[pos] != '%'.code) {
                    val s = pos
                    while (pos < fmt.size && fmt[pos] != '%'.code) pos++
                    for (k in s until pos) out.appendCodePoint(fmt[k])
                    continue
                }
                pos++
                cnt = fmt.size - pos
                arg()
            }
            if (argIdx < argLen && dict == null)
                throw TypeError("not all arguments converted during $what formatting")
            return out.toString()
        }

        /** The next value, CPython's `getnextarg`. */
        private fun next(): Any? {
            if (argIdx < argLen) {
                val i = argIdx++
                return if (argLen < 0) args else (args as BoaTuple).items[i]
            }
            throw TypeError("not enough arguments for format string")
        }

        /** One conversion, from just after its `%`. */
        private fun arg() {
            if (at(pos) == '%'.code) {
                pos++
                out.append('%')
                return
            }
            var ljust = false
            var plus = false
            var blank = false
            var alt = false
            var zero = false
            var width = -1L
            var prec = -1
            var c = 0

            if (at(pos) == '('.code) {
                if (dict == null) throw TypeError("format requires a mapping")
                pos++
                cnt--
                val keyStart = pos
                var depth = 1
                while (depth > 0 && --cnt >= 0) {
                    val k = at(pos)
                    if (k == ')'.code) depth-- else if (k == '('.code) depth++
                    pos++
                }
                if (cnt < 0 || depth > 0) throw ValueError("incomplete format key")
                val keyText = StringBuilder()
                for (k in keyStart until pos - 1) keyText.appendCodePoint(fmt[k])
                val key: Any = if (bytes) BoaBytes(keyText.toString().toByteArray(Charsets.ISO_8859_1))
                else keyText.toString()
                args = Ops.getItem(dict, key)
                argLen = -1
                argIdx = -2
                c = ')'.code
            }

            while (--cnt >= 0) {
                c = at(pos++)
                when (c) {
                    '-'.code -> ljust = true
                    '+'.code -> plus = true
                    ' '.code -> blank = true
                    '#'.code -> alt = true
                    '0'.code -> zero = true
                    else -> break
                }
            }

            if (c == '*'.code) {
                val v = next()
                val n = Py.asBigInt(v) ?: throw TypeError("* wants int")
                if (n.bitLength() > 63) throw OverflowError("Python int too large to convert to C ssize_t")
                width = n.toLong()
                if (width < 0) { ljust = true; width = -width }
                if (--cnt >= 0) c = at(pos++)
            } else if (c in '0'.code..'9'.code) {
                width = (c - '0'.code).toLong()
                while (--cnt >= 0) {
                    c = at(pos++)
                    if (c !in '0'.code..'9'.code) break
                    if (width > (Long.MAX_VALUE - (c - '0'.code)) / 10) throw ValueError("width too big")
                    width = width * 10 + (c - '0'.code)
                }
            }

            if (c == '.'.code) {
                prec = 0
                if (--cnt >= 0) c = at(pos++)
                if (c == '*'.code) {
                    val v = next()
                    val n = Py.asBigInt(v) ?: throw TypeError("* wants int")
                    if (n.bitLength() > 31) throw OverflowError("Python int too large to convert to C int")
                    prec = maxOf(n.toInt(), 0)
                    if (--cnt >= 0) c = at(pos++)
                } else if (c in '0'.code..'9'.code) {
                    prec = c - '0'.code
                    while (--cnt >= 0) {
                        c = at(pos++)
                        if (c !in '0'.code..'9'.code) break
                        if (prec > (Int.MAX_VALUE - (c - '0'.code)) / 10) throw ValueError("precision too big")
                        prec = prec * 10 + (c - '0'.code)
                    }
                }
            }

            if (cnt >= 0 && (c == 'h'.code || c == 'l'.code || c == 'L'.code)) {
                if (--cnt >= 0) c = at(pos++)
            }
            if (cnt < 0) throw ValueError("incomplete format")
            if (width > Int.MAX_VALUE) throw BoaRaise(Exceptions.create(Exceptions.MEMORY_ERROR, emptyList()))

            val v = next()
            var numeric = false
            val text: String = when (c) {
                's'.code, 'b'.code -> when {
                    bytes -> {
                        // bytes takes bytes-like values only; %s is an alias of %b.
                        val b = v as? BoaBytes ?: throw TypeError(
                            "%b requires a bytes-like object, or an object that implements __bytes__, not '${Py.typeName(v)}'"
                        )
                        String(b.data, Charsets.ISO_8859_1)
                    }
                    c == 'b'.code -> unsupported(c)
                    else -> Py.str(v)
                }
                'r'.code, 'a'.code ->
                    if (bytes || c == 'a'.code) Py.ascii(v) else Py.repr(v)
                'i'.code, 'd'.code, 'u'.code, 'o'.code, 'x'.code, 'X'.code -> {
                    numeric = true
                    integerText(v, c.toChar(), alt, prec)
                }
                'e'.code, 'E'.code, 'f'.code, 'F'.code, 'g'.code, 'G'.code -> {
                    numeric = true
                    floatText(v, c.toChar(), alt, prec)
                }
                'c'.code -> if (bytes) byteChar(v) else Str.chr(unicodeChar(v))
                else -> unsupported(c)
            }
            output(text, c, numeric, ljust, plus, blank, alt, zero, width.toInt(), prec)

            if (dict != null && argIdx < argLen)
                throw TypeError("not all arguments converted during $what formatting")
        }

        /**
         * CPython's error for an unknown conversion character [c]. str shows a
         * non-printable one as `?`; bytes shows it raw, and one above 127 hits
         * CPython's `%c` limit (an OverflowError) while building the message.
         */
        private fun unsupported(c: Int): Nothing {
            if (bytes && c >= 128) throw OverflowError("character argument not in range(0x110000)")
            val shown = if (bytes) c.toChar() else if (c in 31..126) c.toChar() else '?'
            throw ValueError(
                "unsupported format character '$shown' (0x${Integer.toHexString(c)}) at index ${pos - 1}"
            )
        }

        /** `%d %i %u %o %x %X`: CPython's `mainformatlong` and `_PyUnicode_FormatLong`. */
        private fun integerText(v0: Any?, type: Char, alt: Boolean, prec: Int): String {
            // An int or float subclass (an IntEnum member) formats as its value.
            val v = BuiltinBases.unwrap(v0)
            val needsIndex = type == 'o' || type == 'x' || type == 'X'
            fun wrongType(): Nothing = throw TypeError(
                if (needsIndex) "%$type format: an integer is required, not ${Py.typeName(v0)}"
                else "%$type format: a real number is required, not ${Py.typeName(v0)}"
            )
            val n: BigInteger = when (v) {
                is Boolean, is BigInteger -> Py.asBigInt(v)!!
                is Double -> {
                    if (needsIndex) wrongType()
                    if (v.isNaN()) throw ValueError("cannot convert float NaN to integer")
                    if (v.isInfinite()) throw OverflowError("cannot convert float infinity to integer")
                    BigDecimal(v).toBigInteger()
                }
                is BigDecimal -> if (needsIndex) wrongType() else v.toBigInteger()
                else -> wrongType()
            }
            val radix = when (type) { 'o' -> 8; 'x', 'X' -> 16; else -> 10 }
            var digits = n.abs().toString(radix)
            if (prec > digits.length) digits = "0".repeat(prec - digits.length) + digits
            val prefix = if (alt && radix != 10) (if (radix == 8) "0o" else "0x") else ""
            val s = (if (n.signum() < 0) "-" else "") + prefix + digits
            return if (type == 'X') s.uppercase() else s
        }

        /**
         * `%e %f %g` and their capitals: CPython's `formatfloat`. A `Dec` is
         * formatted as `format()` formats it (see the class comment).
         */
        private fun floatText(v0: Any?, type: Char, alt: Boolean, prec: Int): String {
            val v = BuiltinBases.unwrap(v0)
            val p = if (prec < 0) 6 else prec
            val d: Double = when (v) {
                is Double -> v
                is Boolean, is BigInteger -> Num.toDouble(Py.asBigInt(v)!!)
                is BigDecimal -> return Builtins.formatValue(v, (if (alt) "#" else "") + ".$p$type")
                else -> throw TypeError(
                    if (bytes) "float argument required, not ${Py.typeName(v)}"
                    else "must be real number, not ${Py.typeName(v)}"
                )
            }
            return FloatFormat.render(d, type, p, alt)
        }

        /** `%c` in a str: a one-character str or a code point. */
        private fun unicodeChar(v: Any?): Int {
            if (v is String) {
                if (Str.len(v) == 1) return v.codePointAt(0)
                throw TypeError("%c requires int or char")
            }
            val n = Py.asBigInt(v) ?: throw TypeError("%c requires int or char")
            if (n.signum() < 0 || n > BigInteger.valueOf(0x10FFFF))
                throw OverflowError("%c arg not in range(0x110000)")
            return n.toInt()
        }

        /** `%c` in bytes: a single byte or an int in range(256). */
        private fun byteChar(v: Any?): String {
            if (v is BoaBytes) {
                if (v.size == 1) return (v[0]).toChar().toString()
                throw TypeError("%c requires an integer in range(256) or a single byte")
            }
            val n = Py.asBigInt(v) ?: throw TypeError("%c requires an integer in range(256) or a single byte")
            if (n.signum() < 0 || n > BigInteger.valueOf(255)) throw OverflowError("%c arg not in range(256)")
            return n.toInt().toChar().toString()
        }

        /**
         * Writes [text] with the conversion's width, precision and flags,
         * CPython's `unicode_format_arg_output`: precision truncates
         * `%s %r %a`, a numeric value's sign and `0x`/`0o` prefix stay ahead
         * of zero padding, and `-` pads on the right with spaces. Lengths
         * count code points (bytes for bytes).
         */
        private fun output(
            text: String, ch: Int, numeric: Boolean, ljust: Boolean, plus: Boolean, blank: Boolean,
            alt: Boolean, zero: Boolean, width0: Int, prec: Int
        ) {
            var width = width0
            var signed = numeric
            val fill = if (signed && zero) '0' else ' '
            val units = Str.cpArray(text)
            var len = units.size
            if ((width == -1 || width <= len) && (prec == -1 || prec >= len) && !plus && !blank) {
                out.append(text)
                return
            }
            if (ch == 's'.code || ch == 'r'.code || ch == 'a'.code || ch == 'b'.code) {
                if (prec >= 0 && len > prec) len = prec
            }
            var idx = 0
            var signChar = 0
            if (signed) {
                val first = if (units.isEmpty()) 0 else units[0]
                if (first == '-'.code || first == '+'.code) {
                    signChar = first
                    len--
                    idx++
                } else if (plus) signChar = '+'.code
                else if (blank) signChar = ' '.code
                else signed = false
            }
            if (width < len) width = len
            if (signed) {
                if (fill != ' ') out.appendCodePoint(signChar)
                if (width > len) width--
            }
            val prefixed = alt && (ch == 'x'.code || ch == 'X'.code || ch == 'o'.code)
            if (prefixed) {
                if (fill != ' ') {
                    out.appendCodePoint(units[idx]).appendCodePoint(units[idx + 1])
                    idx += 2
                }
                width -= 2
                if (width < 0) width = 0
                len -= 2
            }
            if (width > len && !ljust) {
                for (k in 0 until width - len) out.append(fill)
                width = len
            }
            if (fill == ' ') {
                if (signed) out.appendCodePoint(signChar)
                if (prefixed) {
                    out.appendCodePoint(units[idx]).appendCodePoint(units[idx + 1])
                    idx += 2
                }
            }
            for (k in idx until idx + len) out.appendCodePoint(units[k])
            if (width > len) for (k in 0 until width - len) out.append(' ')
        }
    }
}
