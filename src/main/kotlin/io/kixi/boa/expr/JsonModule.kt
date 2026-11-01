package io.kixi.boa.expr

import java.math.BigInteger
import java.util.IdentityHashMap

/**
 * Python's `json` module (CPython 3.12): `dumps`, `dump`, `loads`, `load`,
 * `JSONEncoder`, `JSONDecoder` and `JSONDecodeError`, producing CPython's
 * text byte for byte (Python's float repr, `\uXXXX` escapes with
 * `ensure_ascii`, its indentation and separators) and raising its errors
 * with the same messages and positions.
 *
 * `JSONEncoder` and `JSONDecoder` are classes a script can subclass, the
 * common way to encode a type JSON lacks (`def default(self, o)`), and
 * `dumps(obj, cls=MyEncoder)` uses them as CPython does. Boa's own values
 * (`5mL`, `Dec`, KD tags) are not JSON types: they raise CPython's
 * `TypeError: Object of type Dec is not JSON serializable` unless `default`
 * turns them into something JSON has.
 */
internal object JsonModule {

    // ── classes ─────────────────────────────────────────────────────────────

    /** `json.JSONDecodeError(msg, doc, pos)`: a ValueError with `msg`, `doc`, `pos`, `lineno` and `colno`. */
    val DECODE_ERROR: BoaClass = Exceptions.moduleClass(
        BoaClass(
            "JSONDecodeError", listOf(Exceptions.VALUE_ERROR),
            linkedMapOf<String, Any?>(
                "__init__" to BoaCallable("__init__", 4, 4) { a ->
                    initDecodeError(a[0] as BoaInstance, a[1], a[2], a[3])
                    null
                }
            ),
            module = "json.decoder"
        )
    )

    /** The keyword-only parameters of `JSONEncoder.__init__`, in CPython's order. */
    private val ENCODER_PARAMS = listOf(
        "skipkeys", "ensure_ascii", "check_circular", "allow_nan", "sort_keys", "indent", "separators", "default"
    )
    private val ENCODER_DEFAULTS: Map<String, Any?> = mapOf(
        "skipkeys" to false, "ensure_ascii" to true, "check_circular" to true, "allow_nan" to true, "sort_keys" to false
    )

    /** The keyword-only parameters of `JSONDecoder.__init__`. */
    private val DECODER_PARAMS = listOf("object_hook", "parse_float", "parse_int", "parse_constant", "strict", "object_pairs_hook")

    /** `json.JSONEncoder`: options as instance attributes, `default`, `encode` and `iterencode`. */
    val ENCODER: BoaClass = Exceptions.moduleClass(
        BoaClass(
            "JSONEncoder", listOf(BoaClass.OBJECT),
            linkedMapOf<String, Any?>(
                "item_separator" to ", ",
                "key_separator" to ": ",
                "__init__" to pyFunction("__init__") { a, kw, _ ->
                    val p = PyFunctionArgs("JSONEncoder.__init__", listOf("self"), 1, a, kw, ENCODER_DEFAULTS, ENCODER_PARAMS)
                    initEncoder(p["self"] as BoaInstance, p)
                    null
                },
                "default" to pyFunction("default") { a, kw, _ ->
                    val p = PyFunctionArgs("JSONEncoder.default", listOf("self", "o"), 2, a, kw)
                    throw notSerializable(p["o"])
                },
                "encode" to pyFunction("encode") { a, kw, call ->
                    val p = PyFunctionArgs("JSONEncoder.encode", listOf("self", "o"), 2, a, kw)
                    encodeWith(p["self"] as BoaInstance, p["o"], call)
                },
                "iterencode" to pyFunction("iterencode") { a, kw, call ->
                    val p = PyFunctionArgs("JSONEncoder.iterencode", listOf("self", "o", "_one_shot"), 2, a, kw)
                    BoaIterator("list_iterator", listOf<Any?>(encodeWith(p["self"] as BoaInstance, p["o"], call)).iterator())
                }
            ),
            module = "json.encoder"
        )
    )

    /** `json.JSONDecoder`: the hooks as instance attributes, `decode` and `raw_decode`. */
    val DECODER: BoaClass = Exceptions.moduleClass(
        BoaClass(
            "JSONDecoder", listOf(BoaClass.OBJECT),
            linkedMapOf<String, Any?>(
                "__init__" to pyFunction("__init__") { a, kw, _ ->
                    val p = PyFunctionArgs("JSONDecoder.__init__", listOf("self"), 1, a, kw, mapOf("strict" to true), DECODER_PARAMS)
                    val self = p["self"] as BoaInstance
                    for (name in DECODER_PARAMS) self.dict[name] = p[name]
                    null
                },
                "decode" to pyFunction("decode") { a, kw, call ->
                    val p = PyFunctionArgs("JSONDecoder.decode", listOf("self", "s"), 2, a, kw)
                    decodeWith(p["self"] as BoaInstance, p["s"], call)
                },
                "raw_decode" to pyFunction("raw_decode") { a, kw, call ->
                    val p = PyFunctionArgs("JSONDecoder.raw_decode", listOf("self", "s", "idx"), 2, a, kw, mapOf("idx" to BigInteger.ZERO))
                    val s = p["s"] as? String ?: throw TypeError("first argument must be a string, not ${Py.typeName(p["s"])}")
                    val idx = Py.asBigInt(p["idx"])?.toInt() ?: throw TypeError("'${Py.typeName(p["idx"])}' object cannot be interpreted as an integer")
                    val d = decoderFor(p["self"] as BoaInstance, s, call)
                    val start = Str.charOffset(s, idx.coerceIn(0, Str.len(s)))
                    val (value, end) = d.rawDecode(start)
                    BoaTuple(listOf(value, BigInteger.valueOf(Str.cpOffset(s, end).toLong())))
                }
            ),
            module = "json.decoder"
        )
    )

    /** CPython's `JSONDecodeError.__init__`: `msg: line L column C (char P)`. */
    private fun initDecodeError(e: BoaInstance, msg: Any?, doc: Any?, pos: Any?) {
        val d = doc as? String ?: throw TypeError("must be str, not ${Py.typeName(doc)}")
        val p = Py.asBigInt(pos)?.toInt() ?: throw TypeError("'${Py.typeName(pos)}' object cannot be interpreted as an integer")
        val before = Str.sub(d, 0, p.coerceIn(0, Str.len(d)))
        val lineno = before.count { it == '\n' } + 1
        val colno = p - (before.lastIndexOf('\n').let { if (it < 0) -1 else Str.cpOffset(before, it) })
        e.dict["args"] = BoaTuple(listOf("${Py.str(msg)}: line $lineno column $colno (char $p)"))
        e.dict["msg"] = msg
        e.dict["doc"] = doc
        e.dict["pos"] = pos
        e.dict["lineno"] = BigInteger.valueOf(lineno.toLong())
        e.dict["colno"] = BigInteger.valueOf(colno.toLong())
    }

    /** A decode error at char offset [charPos] of [doc], as the `JSONDecodeError` a script catches. */
    private fun decodeError(msg: String, doc: String, charPos: Int): BoaRaise {
        val e = Exceptions.create(DECODE_ERROR, emptyList())
        initDecodeError(e, msg, doc, BigInteger.valueOf(Str.cpOffset(doc, charPos).toLong()))
        return BoaRaise(e)
    }

    /** CPython's TypeError for a value JSON has no form for. */
    private fun notSerializable(o: Any?): TypeError = TypeError("Object of type ${Py.typeName(o)} is not JSON serializable")

    // ── encoding ────────────────────────────────────────────────────────────

    /** CPython's `JSONEncoder.__init__`: the options as attributes; `default` only when given. */
    private fun initEncoder(self: BoaInstance, p: PyFunctionArgs) {
        for (name in listOf("skipkeys", "ensure_ascii", "check_circular", "allow_nan", "sort_keys", "indent")) self.dict[name] = p[name]
        val separators = p["separators"]
        if (separators != null) {
            val items = Py.iterator(separators).asSequence().toList()
            if (items.size < 2) throw ValueError("not enough values to unpack (expected 2, got ${items.size})")
            if (items.size > 2) throw ValueError("too many values to unpack (expected 2)")
            self.dict["item_separator"] = items[0]
            self.dict["key_separator"] = items[1]
        } else if (p["indent"] != null) self.dict["item_separator"] = ","
        if (p["default"] != null) self.dict["default"] = p["default"]
    }

    /** The options an encoding runs with. */
    private class EncodeOptions(
        val skipkeys: Boolean,
        val ensureAscii: Boolean,
        val checkCircular: Boolean,
        val allowNan: Boolean,
        val sortKeys: Boolean,
        val indent: String?,
        val itemSeparator: String,
        val keySeparator: String
    )

    /** `indent` as text: None stays None, an int is that many spaces (none when negative), a str is itself. */
    private fun indentText(indent: Any?): String? = when (indent) {
        null -> null
        is String -> indent
        is Boolean, is BigInteger -> " ".repeat(Py.asBigInt(indent)!!.toInt().coerceAtLeast(0))
        else -> throw TypeError("can't multiply sequence by non-int of type '${Py.typeName(indent)}'")
    }

    /** A separator, with the C encoder's TypeError for a non-str. */
    private fun separator(v: Any?, position: Int): String =
        v as? String ?: throw TypeError("make_encoder() argument $position must be str, not ${Py.typeName(v)}")

    /** `encoder.encode(o)`: the options read from the encoder's attributes, `default` called as its method. */
    private fun encodeWith(self: BoaInstance, o: Any?, call: BoaCall): String {
        /** An attribute of the encoder. */
        fun attr(name: String) = Methods.getAttr(self, name)
        val opts = EncodeOptions(
            Py.truthy(attr("skipkeys")), Py.truthy(attr("ensure_ascii")), Py.truthy(attr("check_circular")),
            Py.truthy(attr("allow_nan")), Py.truthy(attr("sort_keys")), indentText(attr("indent")),
            separator(attr("item_separator"), 5), separator(attr("key_separator"), 4)
        )
        val default = attr("default")
        return Encoder(opts, { call(default, listOf(it)) }, call).run(o)
    }

    /**
     * CPython's `_make_iterencode`, writing into one buffer: `null`, `true`,
     * ints, floats by Python's repr (`NaN`, `Infinity` unless `allow_nan` is
     * off), strings escaped, lists and tuples as arrays, dicts as objects
     * with str, int, float, bool or None keys; anything else through
     * [default], whose result is encoded in its place.
     */
    private class Encoder(val o: EncodeOptions, val default: (Any?) -> Any?, val call: BoaCall) {
        private val sb = StringBuilder()
        private val markers: IdentityHashMap<Any, Boolean>? = if (o.checkCircular) IdentityHashMap() else null

        /** The JSON text for [value]. */
        fun run(value: Any?): String {
            try {
                encode(value, 0)
            } catch (e: StackOverflowError) {
                throw RecursionError("maximum recursion depth exceeded while encoding a JSON object")
            }
            return sb.toString()
        }

        /** Records that [v] is being encoded, refusing a value that contains itself. */
        private fun mark(v: Any) {
            val m = markers ?: return
            if (m.containsKey(v)) throw ValueError("Circular reference detected")
            m[v] = true
        }

        /** Records that [v] is done. */
        private fun unmark(v: Any) { markers?.remove(v) }

        /** Writes [v] at nesting [level]. */
        fun encode(v: Any?, level: Int) {
            when (v) {
                is String -> sb.append(string(v, o.ensureAscii))
                null -> sb.append("null")
                true -> sb.append("true")
                false -> sb.append("false")
                is BigInteger -> sb.append(v.toString())
                is Double -> sb.append(float(v, o.allowNan))
                is BoaTuple -> list(v, v.items, level)
                is List<*> -> list(v, v, level)
                is BoaDict -> dict(v, level)
                // A namedtuple is a tuple: an array.
                is BoaInstance if v.payload is BoaTuple -> list(v, (v.payload as BoaTuple).items, level)
                // An int, str or float subclass (an IntEnum or StrEnum member) is written as its value.
                is BoaInstance if v.payload != null -> encode(v.payload, level)
                else -> {
                    mark(v)
                    encode(default(v), level)
                    unmark(v)
                }
            }
        }

        /** Writes a list or tuple as an array. */
        private fun list(owner: Any, items: List<Any?>, levelIn: Int) {
            if (items.isEmpty()) { sb.append("[]"); return }
            mark(owner)
            sb.append('[')
            var level = levelIn
            val separator: String
            var newlineIndent: String? = null
            if (o.indent != null) {
                level++
                newlineIndent = "\n" + o.indent.repeat(level)
                separator = o.itemSeparator + newlineIndent
                sb.append(newlineIndent)
            } else separator = o.itemSeparator
            for ((i, item) in items.withIndex()) {
                if (i > 0) sb.append(separator)
                encode(item, level)
            }
            if (newlineIndent != null) sb.append('\n').append(o.indent!!.repeat(level - 1))
            sb.append(']')
            unmark(owner)
        }

        /** Writes a dict as an object, converting or skipping keys as CPython does. */
        private fun dict(d: BoaDict, levelIn: Int) {
            if (d.size == 0) { sb.append("{}"); return }
            mark(d)
            sb.append('{')
            var level = levelIn
            val separator: String
            var newlineIndent: String? = null
            if (o.indent != null) {
                level++
                newlineIndent = "\n" + o.indent.repeat(level)
                separator = o.itemSeparator + newlineIndent
                sb.append(newlineIndent)
            } else separator = o.itemSeparator
            val entries: List<Pair<Any?, Any?>> = if (o.sortKeys) {
                val pairs = d.entries().map { BoaTuple(listOf(it.first, it.second)) }
                @Suppress("UNCHECKED_CAST")
                val sorted = (Builtins.python["sorted"] as BoaCallable)(listOf(pairs), emptyMap(), call) as List<BoaTuple>
                sorted.map { it.items[0] to it.items[1] }
            } else d.entries()
            var first = true
            for ((key0, value) in entries) {
                val key = BuiltinBases.unwrap(key0)
                val k = when (key) {
                    is String -> key
                    is Double -> float(key, o.allowNan)
                    true -> "true"
                    false -> "false"
                    null -> "null"
                    is BigInteger -> key.toString()
                    else -> if (o.skipkeys) continue
                    else throw TypeError("keys must be str, int, float, bool or None, not ${Py.typeName(key)}")
                }
                if (first) first = false else sb.append(separator)
                sb.append(string(k, o.ensureAscii)).append(o.keySeparator)
                encode(value, level)
            }
            if (newlineIndent != null) sb.append('\n').append(o.indent!!.repeat(level - 1))
            sb.append('}')
            unmark(d)
        }
    }

    /** A float as JSON: Python's repr, or `NaN`, `Infinity`, `-Infinity` (CPython's ValueError when [allowNan] is off). */
    private fun float(d: Double, allowNan: Boolean): String {
        val text = when {
            d.isNaN() -> "NaN"
            d == Double.POSITIVE_INFINITY -> "Infinity"
            d == Double.NEGATIVE_INFINITY -> "-Infinity"
            else -> return Num.repr(d)
        }
        if (!allowNan) throw ValueError("Out of range float values are not JSON compliant: " + Py.repr(d))
        return text
    }

    /** A str as a JSON string: CPython's escapes; with [ascii], `\uXXXX` for everything past `~` (surrogate pairs outside the BMP). */
    fun string(s: String, ascii: Boolean): String {
        val sb = StringBuilder(s.length + 2).append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000c' -> sb.append("\\f")
                else -> if (c.code < 0x20 || (ascii && c.code > 0x7e)) sb.append("\\u%04x".format(c.code)) else sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    // ── decoding ────────────────────────────────────────────────────────────

    /** A failed value at a char offset: CPython's scanner raises StopIteration there, which becomes `Expecting value`. */
    private class NoValue(val at: Int) : RuntimeException(null, null, false, false)

    /**
     * CPython's C scanner (`_json.c`) over [s], positions in UTF-16 chars
     * (converted to code points in errors): the same order of checks, the
     * same messages, the same positions. Hooks are called through [call].
     */
    private class Decoder(
        val s: String,
        val objectHook: Any?,
        val objectPairsHook: Any?,
        val parseFloat: Any?,
        val parseInt: Any?,
        val parseConstant: Any?,
        val strict: Boolean,
        val call: BoaCall
    ) {
        private val end = s.length - 1

        /** The index after the JSON whitespace at [i]. */
        private fun ws(i: Int): Int {
            var k = i
            while (k <= end && (s[k] == ' ' || s[k] == '\t' || s[k] == '\n' || s[k] == '\r')) k++
            return k
        }

        /** `JSONDecoder.decode`: one value, whitespace around it, nothing else. */
        fun decode(): Any? {
            val (value, after) = rawDecode(ws(0))
            val e = ws(after)
            if (e != s.length) throw decodeError("Extra data", s, e)
            return value
        }

        /** `JSONDecoder.raw_decode`: the value starting at [idx] and the index after it. */
        fun rawDecode(idx: Int): Pair<Any?, Int> = try {
            scan(idx)
        } catch (e: NoValue) {
            throw decodeError("Expecting value", s, e.at)
        } catch (e: StackOverflowError) {
            throw RecursionError("maximum recursion depth exceeded while decoding a JSON document")
        }

        /** CPython's `scan_once`: the value at [idx] and the index after it. */
        fun scan(idx: Int): Pair<Any?, Int> {
            if (idx > end) throw NoValue(idx)
            when (s[idx]) {
                '"' -> return string(idx + 1)
                '{' -> return obj(idx + 1)
                '[' -> return array(idx + 1)
                'n' -> if (s.startsWith("null", idx)) return null to idx + 4
                't' -> if (s.startsWith("true", idx)) return true to idx + 4
                'f' -> if (s.startsWith("false", idx)) return false to idx + 5
                'N' -> if (s.startsWith("NaN", idx)) return constant("NaN") to idx + 3
                'I' -> if (s.startsWith("Infinity", idx)) return constant("Infinity") to idx + 8
                '-' -> if (s.startsWith("-Infinity", idx)) return constant("-Infinity") to idx + 9
            }
            return number(idx)
        }

        /** `NaN`, `Infinity` or `-Infinity`, through `parse_constant` when given. */
        private fun constant(name: String): Any? = if (parseConstant != null) call(parseConstant, listOf(name)) else when (name) {
            "NaN" -> Double.NaN
            "Infinity" -> Double.POSITIVE_INFINITY
            else -> Double.NEGATIVE_INFINITY
        }

        /** True when [i] holds an ASCII digit. */
        private fun digit(i: Int) = i <= end && s[i] in '0'..'9'

        /** CPython's `_match_number_unicode`: an int or float, through `parse_int` / `parse_float` when given. */
        private fun number(start: Int): Pair<Any?, Int> {
            var idx = start
            if (s[idx] == '-') {
                idx++
                if (idx > end) throw NoValue(start)
            }
            when {
                s[idx] in '1'..'9' -> { idx++; while (digit(idx)) idx++ }
                s[idx] == '0' -> idx++
                else -> throw NoValue(start)
            }
            var isFloat = false
            if (idx < end && s[idx] == '.' && s[idx + 1] in '0'..'9') {
                isFloat = true
                idx += 2
                while (digit(idx)) idx++
            }
            if (idx < end && (s[idx] == 'e' || s[idx] == 'E')) {
                val eStart = idx
                idx++
                if (idx < end && (s[idx] == '-' || s[idx] == '+')) idx++
                while (digit(idx)) idx++
                if (s[idx - 1] in '0'..'9') isFloat = true else idx = eStart
            }
            val text = s.substring(start, idx)
            val value = when {
                isFloat && parseFloat != null -> call(parseFloat, listOf(text))
                !isFloat && parseInt != null -> call(parseInt, listOf(text))
                isFloat -> text.toDouble()
                else -> BigInteger(text)
            }
            return value to idx
        }

        /** `scanstring_unicode`: [startIdx] is just after the opening quote. */
        fun string(startIdx: Int): Pair<String, Int> {
            val begin = startIdx - 1
            val sb = StringBuilder()
            var e = startIdx
            while (true) {
                var next = e
                var c = 0.toChar()
                while (next <= end) {
                    c = s[next]
                    if (c == '"' || c == '\\') break
                    if (c.code <= 0x1f && strict) throw decodeError("Invalid control character at", s, next)
                    next++
                }
                if (next > end) throw decodeError("Unterminated string starting at", s, begin)
                sb.append(s, e, next)
                next++
                if (c == '"') { e = next; break }
                if (next > end) throw decodeError("Unterminated string starting at", s, begin)
                c = s[next]
                if (c != 'u') {
                    e = next + 1
                    sb.append(
                        when (c) {
                            '"' -> '"'; '\\' -> '\\'; '/' -> '/'
                            'b' -> '\b'; 'f' -> '\u000c'; 'n' -> '\n'; 'r' -> '\r'; 't' -> '\t'
                            else -> throw decodeError("Invalid \\escape", s, e - 2)
                        }
                    )
                } else {
                    next++
                    e = next + 4
                    if (e >= s.length) throw decodeError("Invalid \\uXXXX escape", s, next - 1)
                    var cp = hex4(next, e)
                    next = e
                    // A high surrogate followed by an escaped low surrogate is one character.
                    if (cp in 0xD800..0xDBFF && e + 6 < s.length && s[next] == '\\' && s[next + 1] == 'u') {
                        val e2 = e + 6
                        val low = hex4(next + 2, e2)
                        if (low in 0xDC00..0xDFFF) {
                            cp = 0x10000 + ((cp - 0xD800) shl 10) + (low - 0xDC00)
                            e = e2
                        }
                    }
                    sb.appendCodePoint(cp)
                }
            }
            return sb.toString() to e
        }

        /** Four hex digits ending at [e] (exclusive), CPython's error at the escape otherwise. */
        private fun hex4(from: Int, e: Int): Int {
            var v = 0
            for (k in from until e) {
                val d = Character.digit(s[k], 16)
                if (d < 0 || s[k].code > 0x7f) throw decodeError("Invalid \\uXXXX escape", s, e - 5)
                v = (v shl 4) or d
            }
            return v
        }

        /** An object after its `{`, through `object_pairs_hook` or `object_hook` when given. */
        private fun obj(startIdx: Int): Pair<Any?, Int> {
            val pairs = ArrayList<Pair<String, Any?>>()
            var idx = ws(startIdx)
            if (idx > end || s[idx] != '}') {
                while (true) {
                    if (idx > end || s[idx] != '"') throw decodeError("Expecting property name enclosed in double quotes", s, idx)
                    val (key, afterKey) = string(idx + 1)
                    idx = ws(afterKey)
                    if (idx > end || s[idx] != ':') throw decodeError("Expecting ':' delimiter", s, idx)
                    idx = ws(idx + 1)
                    val (value, afterValue) = scan(idx)
                    pairs.add(key to value)
                    idx = ws(afterValue)
                    if (idx <= end && s[idx] == '}') break
                    if (idx > end || s[idx] != ',') throw decodeError("Expecting ',' delimiter", s, idx)
                    idx = ws(idx + 1)
                }
            }
            val next = idx + 1
            if (objectPairsHook != null) {
                return call(objectPairsHook, listOf(pairs.map { BoaTuple(listOf(it.first, it.second)) }.toMutableList())) to next
            }
            val d = BoaDict()
            for ((k, v) in pairs) d.setItem(k, v)
            return (if (objectHook != null) call(objectHook, listOf(d)) else d) to next
        }

        /** An array after its `[`. */
        private fun array(startIdx: Int): Pair<Any?, Int> {
            val out = ArrayList<Any?>()
            var idx = ws(startIdx)
            if (idx > end || s[idx] != ']') {
                while (true) {
                    val (value, after) = scan(idx)
                    out.add(value)
                    idx = ws(after)
                    if (idx <= end && s[idx] == ']') break
                    if (idx > end || s[idx] != ',') throw decodeError("Expecting ',' delimiter", s, idx)
                    idx = ws(idx + 1)
                }
            }
            return out to idx + 1
        }
    }

    /** A decoder over [s] with the hooks of decoder instance [self]. */
    private fun decoderFor(self: BoaInstance, s: String, call: BoaCall): Decoder {
        /** An attribute of the decoder. */
        fun attr(name: String): Any? = Methods.getAttr(self, name)
        return Decoder(s, attr("object_hook"), attr("object_pairs_hook"), attr("parse_float"), attr("parse_int"),
            attr("parse_constant"), Py.truthy(attr("strict")), call)
    }

    /** `decoder.decode(s)`. */
    private fun decodeWith(self: BoaInstance, s: Any?, call: BoaCall): Any? {
        val text = s as? String ?: throw TypeError("expected string or bytes-like object, got '${Py.typeName(s)}'")
        return decoderFor(self, text, call).decode()
    }

    /** CPython's `json.detect_encoding`: the encoding JSON bytes are in, from a BOM or the pattern of zero bytes. */
    private fun bytesText(b: ByteArray): String {
        /** True when the bytes start with [prefix]. */
        fun starts(vararg prefix: Int) = b.size >= prefix.size && prefix.indices.all { (b[it].toInt() and 0xFF) == prefix[it] }
        val encoding = when {
            starts(0, 0, 0xFE, 0xFF) || starts(0xFF, 0xFE, 0, 0) -> "utf-32"
            starts(0xFE, 0xFF) || starts(0xFF, 0xFE) -> "utf-16"
            starts(0xEF, 0xBB, 0xBF) -> return Codecs.decode(b.copyOfRange(3, b.size), "utf-8", "strict")
            b.size >= 4 && b[0].toInt() == 0 -> if (b[1].toInt() != 0) "utf-16-be" else "utf-32-be"
            b.size >= 4 && b[1].toInt() == 0 -> if (b[2].toInt() != 0 || b[3].toInt() != 0) "utf-16-le" else "utf-32-le"
            b.size == 2 && b[0].toInt() == 0 -> "utf-16-be"
            b.size == 2 && b[1].toInt() == 0 -> "utf-16-le"
            else -> "utf-8"
        }
        return Codecs.decode(b, encoding, "strict")
    }

    // ── the module ──────────────────────────────────────────────────────────

    private val DUMPS_PARAMS = listOf(
        "skipkeys", "ensure_ascii", "check_circular", "allow_nan", "cls", "indent", "separators", "default", "sort_keys"
    )
    private val DUMPS_DEFAULTS: Map<String, Any?> =
        mapOf("skipkeys" to false, "ensure_ascii" to true, "check_circular" to true, "allow_nan" to true, "sort_keys" to false)
    private val LOADS_PARAMS = listOf("cls", "object_hook", "parse_float", "parse_int", "parse_constant", "object_pairs_hook")

    /**
     * An instance of [cls] (a JSONEncoder or JSONDecoder, or a script's
     * subclass) made with keyword arguments [kw], as `cls(**kw)` makes it.
     * The built-in `__init__` takes the keywords directly. A subclass's own
     * `__init__` is called without keywords, which is all Boa's call hook
     * can pass: CPython passes every option, so this is the same call only
     * when [kw] holds nothing but defaults (an `__init__(self, **kw)` that
     * passes them on to `super().__init__`); other options are refused
     * rather than dropped. Any other callable [cls] is called the same way.
     */
    private fun instantiate(cls: Any?, base: BoaClass, kw: Map<String, Any?>, defaults: Map<String, Any?>, call: BoaCall): Any? {
        val chosen = kw.filter { (k, v) -> !(defaults.containsKey(k) && Py.eq(defaults[k], v)) }
        if (cls !is BoaClass || !cls.isSubclassOf(base)) {
            // Any other callable that makes an encoder (or decoder), called as the hook can call it.
            if (chosen.isNotEmpty()) throw BoaUnsupported("options (${chosen.keys.joinToString(", ")}) for a cls that is not a ${base.name} subclass")
            return call(cls, emptyList())
        }
        val instance = BoaInstance(cls)
        val init = cls.lookupOwner("__init__")!!
        if (init === base) (base.dict["__init__"] as BoaCallable)(listOf(instance), chosen, call)
        else {
            if (chosen.isNotEmpty()) throw BoaUnsupported(
                "options (${chosen.keys.joinToString(", ")}) for cls=${cls.name}, whose own __init__ cannot receive them; set them in its __init__"
            )
            call(Methods.getAttr(instance, "__init__"), emptyList())
        }
        return instance
    }

    /** `dumps(obj, *, ...)` and `dump(obj, fp, *, ...)`: the JSON text for [obj]. */
    private fun dumps(fname: String, positional: List<String>, a: List<Any?>, kw: Map<String, Any?>, call: BoaCall): Pair<String, PyFunctionArgs> {
        val p = PyFunctionArgs(fname, positional, positional.size, a, kw, DUMPS_DEFAULTS, DUMPS_PARAMS, varKeywords = true)
        val options = LinkedHashMap<String, Any?>()
        for (name in DUMPS_PARAMS) if (name != "cls") options[name] = p[name]
        options.putAll(p.extra)
        val cls = p["cls"]
        val encoder = if (cls == null) {
            // JSONEncoder itself: its options, without making an instance.
            val e = PyFunctionArgs("JSONEncoder.__init__", emptyList(), 0, emptyList(), options, ENCODER_DEFAULTS, ENCODER_PARAMS)
            val separators = e["separators"]
            var item = if (e["indent"] != null) "," else ", "
            var key = ": "
            if (separators != null) {
                val items = Py.iterator(separators).asSequence().toList()
                if (items.size < 2) throw ValueError("not enough values to unpack (expected 2, got ${items.size})")
                if (items.size > 2) throw ValueError("too many values to unpack (expected 2)")
                item = separator(items[0], 5)
                key = separator(items[1], 4)
            }
            val opts = EncodeOptions(
                Py.truthy(e["skipkeys"]), Py.truthy(e["ensure_ascii"]), Py.truthy(e["check_circular"]),
                Py.truthy(e["allow_nan"]), Py.truthy(e["sort_keys"]), indentText(e["indent"]), item, key
            )
            val default = e["default"]
            val obj = p["obj"]
            return Encoder(opts, { if (default != null) call(default, listOf(it)) else throw notSerializable(it) }, call).run(obj) to p
        } else instantiate(cls, ENCODER, options, ENCODER_DEFAULTS + mapOf("indent" to null, "separators" to null, "default" to null), call)
        val text = call(Methods.getAttr(encoder, "encode"), listOf(p["obj"]))
        return (text as? String ?: throw TypeError("encode() returned ${Py.typeName(text)}, not str")) to p
    }

    /** `loads(s, *, ...)`: the value [s] holds. */
    private fun loads(s: Any?, p: PyFunctionArgs, call: BoaCall): Any? {
        val text = when (s) {
            is String -> {
                if (s.startsWith("﻿")) throw decodeError("Unexpected UTF-8 BOM (decode using utf-8-sig)", s, 0)
                s
            }
            is BoaBytes -> bytesText(s.data)
            else -> throw TypeError("the JSON object must be str, bytes or bytearray, not ${Py.typeName(s)}")
        }
        val options = LinkedHashMap<String, Any?>()
        for (name in LOADS_PARAMS) if (name != "cls" && p[name] != null) options[name] = p[name]
        options.putAll(p.extra)
        val cls = p["cls"]
        if (cls == null) {
            val d = PyFunctionArgs("JSONDecoder.__init__", emptyList(), 0, emptyList(), options, mapOf("strict" to true), DECODER_PARAMS)
            return Decoder(text, d["object_hook"], d["object_pairs_hook"], d["parse_float"], d["parse_int"],
                d["parse_constant"], Py.truthy(d["strict"]), call).decode()
        }
        val decoder = instantiate(cls, DECODER, options, mapOf("strict" to true), call)
        return call(Methods.getAttr(decoder, "decode"), listOf(text))
    }

    /** The module's namespace, what `import json` binds. */
    fun attributes(): Map<String, Any?> = linkedMapOf(
        "dumps" to pyFunction("dumps") { a, kw, call -> dumps("dumps", listOf("obj"), a, kw, call).first },
        "dump" to pyFunction("dump") { a, kw, call ->
            val (text, p) = dumps("dump", listOf("obj", "fp"), a, kw, call)
            call(Methods.getAttr(p["fp"], "write"), listOf(text))
            null
        },
        "loads" to pyFunction("loads") { a, kw, call ->
            val p = PyFunctionArgs("loads", listOf("s"), 1, a, kw, keywordOnly = LOADS_PARAMS, varKeywords = true)
            loads(p["s"], p, call)
        },
        "load" to pyFunction("load") { a, kw, call ->
            val p = PyFunctionArgs("load", listOf("fp"), 1, a, kw, keywordOnly = LOADS_PARAMS, varKeywords = true)
            loads(call(Methods.getAttr(p["fp"], "read"), emptyList()), p, call)
        },
        "JSONEncoder" to ENCODER,
        "JSONDecoder" to DECODER,
        "JSONDecodeError" to DECODE_ERROR,
    )
}
