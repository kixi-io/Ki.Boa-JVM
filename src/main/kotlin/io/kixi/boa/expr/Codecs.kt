package io.kixi.boa.expr

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
import java.nio.charset.IllegalCharsetNameException
import java.nio.charset.UnsupportedCharsetException

/**
 * Text encodings for `str.encode`, `bytes.decode` and text files
 * (`docs/BoaIO-design.md`). UTF-8, ASCII and Latin-1 are Boa's own, with
 * CPython 3.12's exact errors (`'utf-8' codec can't decode byte 0xff in
 * position 0: invalid start byte`) and its maximal-subpart rule for
 * `errors='replace'`; every other encoding is a Java charset, with
 * CPython's message shape but Java's judgment of what is malformed.
 * Error handlers: `strict`, `replace` and `ignore`.
 */
internal object Codecs {

    /** CPython's canonical name for [encoding] (`utf8`, `UTF-8` → `utf-8`), or a Java charset's. */
    fun normalize(encoding: String): String {
        val e = encoding.lowercase().replace('_', '-')
        return when (e) {
            "utf-8", "utf8", "u8", "utf", "cp65001" -> "utf-8"
            "ascii", "us-ascii", "646" -> "ascii"
            "latin-1", "latin1", "iso-8859-1", "iso8859-1", "8859", "cp819", "l1", "latin" -> "latin-1"
            else -> {
                charset(e) // validates
                e
            }
        }
    }

    /** Python's spelling of a Java charset: `utf-16-le` is Java's `UTF-16LE`. */
    private fun javaName(encoding: String): String =
        Regex("utf-?(16|32)-?(le|be)").matchEntire(encoding)?.let { "UTF-${it.groupValues[1]}${it.groupValues[2].uppercase()}" }
            ?: encoding

    private fun charset(encoding: String): Charset = try {
        Charset.forName(javaName(encoding))
    } catch (e: IllegalCharsetNameException) {
        throw lookupError(encoding)
    } catch (e: UnsupportedCharsetException) {
        throw lookupError(encoding)
    }

    private fun lookupError(encoding: String) = BoaError("LookupError", "unknown encoding: $encoding")

    /** CPython looks an error handler up only when an error needs it. */
    private fun unknownHandler(errors: String): Nothing =
        throw BoaError("LookupError", "unknown error handler name '$errors'")

    // ── decoding ────────────────────────────────────────────────────────────

    fun decode(data: ByteArray, encoding: String, errors: String): String {
        val d = decoder(normalize(encoding), errors)
        return d.decode(data, 0, data.size, true)
    }

    /** An incremental decoder: [decode] carries an incomplete sequence at the end of a chunk into the next. */
    abstract class Decoder(val encoding: String, val errors: String) {
        /** Bytes consumed before the current chunk, so errors report positions in the whole input. */
        protected var consumed = 0L

        abstract fun decode(data: ByteArray, from: Int, to: Int, final: Boolean): String

        protected fun fail(input: ByteArray, start: Int, end: Int, reason: String): Nothing {
            if (errors != "strict") unknownHandler(errors)
            val pos = consumed + start
            val what = if (end - start == 1) "byte 0x%02x in position $pos".format(input[start].toInt() and 0xFF)
            else "bytes in position $pos-${consumed + end - 1}"
            throw unicodeError("UnicodeDecodeError", "'$encoding' codec can't decode $what: $reason", encoding,
                start = pos, end = consumed + end, reason = reason)
        }
    }

    fun decoder(encoding: String, errors: String): Decoder = when (encoding) {
        "utf-8" -> Utf8Decoder(errors)
        "ascii" -> SingleByteDecoder("ascii", errors, 0x80, "ordinal not in range(128)")
        "latin-1" -> SingleByteDecoder("latin-1", errors, 0x100, "")
        else -> JavaDecoder(encoding, errors)
    }

    private class SingleByteDecoder(encoding: String, errors: String, val limit: Int, val reason: String) :
        Decoder(encoding, errors) {
        override fun decode(data: ByteArray, from: Int, to: Int, final: Boolean): String {
            val sb = StringBuilder(to - from)
            for (i in from until to) {
                val b = data[i].toInt() and 0xFF
                if (b < limit) sb.append(b.toChar())
                else when (errors) {
                    "replace" -> sb.append('�')
                    "ignore" -> {}
                    else -> fail(data, i, i + 1, reason)
                }
            }
            consumed += to - from
            return sb.toString()
        }
    }

    /**
     * UTF-8 as CPython decodes it: the same three reasons (`invalid start
     * byte`, `invalid continuation byte`, `unexpected end of data`), the
     * same error ranges, and one U+FFFD per maximal subpart under `replace`.
     */
    private class Utf8Decoder(errors: String) : Decoder("utf-8", errors) {
        private var carry = ByteArray(0)

        override fun decode(data: ByteArray, from: Int, to: Int, final: Boolean): String {
            val input: ByteArray
            val start: Int
            val end: Int
            if (carry.isEmpty()) {
                input = data; start = from; end = to
            } else {
                // [consumed] already stands at the carried bytes' offset.
                input = carry + data.copyOfRange(from, to); start = 0; end = input.size
            }
            carry = ByteArray(0)
            val sb = StringBuilder(end - start)
            var i = start
            fun cont(k: Int) = (input[k].toInt() and 0xC0) == 0x80
            fun bad(s: Int, e: Int, reason: String) {
                when (errors) {
                    "replace" -> sb.append('�')
                    "ignore" -> {}
                    else -> fail(input, s, e, reason)
                }
            }
            while (i < end) {
                val b = input[i].toInt() and 0xFF
                if (b < 0x80) { sb.append(b.toChar()); i++; continue }
                val need = when {
                    b < 0xC2 -> 0
                    b < 0xE0 -> 1
                    b < 0xF0 -> 2
                    b < 0xF5 -> 3
                    else -> 0
                }
                if (need == 0) { bad(i, i + 1, "invalid start byte"); i++; continue }
                // The second byte's range depends on the first (no overlongs, surrogates or > U+10FFFF).
                val lo = when (b) { 0xE0 -> 0xA0; 0xF0 -> 0x90; else -> 0x80 }
                val hi = when (b) { 0xED -> 0x9F; 0xF4 -> 0x8F; else -> 0xBF }
                var k = 1
                var broken = false
                while (k <= need) {
                    if (i + k >= end) {
                        if (!final) { carry = input.copyOfRange(i, end); consumed += (i - start); return sb.toString() }
                        bad(i, end, "unexpected end of data"); i = end; broken = true; break
                    }
                    val c = input[i + k].toInt() and 0xFF
                    val ok = if (k == 1) c in lo..hi else cont(i + k)
                    if (!ok) { bad(i, i + k, "invalid continuation byte"); i += k; broken = true; break }
                    k++
                }
                if (broken) continue
                val cp = when (need) {
                    1 -> ((b and 0x1F) shl 6) or (input[i + 1].toInt() and 0x3F)
                    2 -> ((b and 0x0F) shl 12) or ((input[i + 1].toInt() and 0x3F) shl 6) or (input[i + 2].toInt() and 0x3F)
                    else -> ((b and 0x07) shl 18) or ((input[i + 1].toInt() and 0x3F) shl 12) or
                            ((input[i + 2].toInt() and 0x3F) shl 6) or (input[i + 3].toInt() and 0x3F)
                }
                sb.appendCodePoint(cp)
                i += need + 1
            }
            consumed += (end - start)
            return sb.toString()
        }
    }

    /** Any other encoding, through Java's decoder. */
    private class JavaDecoder(encoding: String, errors: String) : Decoder(encoding, errors) {
        private val d: CharsetDecoder = charset(encoding).newDecoder().apply {
            val action = when (errors) {
                "replace" -> CodingErrorAction.REPLACE
                "ignore" -> CodingErrorAction.IGNORE
                else -> CodingErrorAction.REPORT
            }
            onMalformedInput(action)
            onUnmappableCharacter(action)
        }
        private var carry = ByteArray(0)

        override fun decode(data: ByteArray, from: Int, to: Int, final: Boolean): String {
            val input = carry + data.copyOfRange(from, to)
            val inBuf = ByteBuffer.wrap(input)
            val out = CharBuffer.allocate(input.size * 2 + 16)
            val r = d.decode(inBuf, out, final)
            if (r.isError) {
                val at = inBuf.position()
                fail(input, at, at + r.length(), "invalid data")
            }
            if (final) d.flush(out)
            carry = input.copyOfRange(inBuf.position(), input.size)
            consumed += inBuf.position()
            out.flip()
            return out.toString()
        }
    }

    // ── encoding ────────────────────────────────────────────────────────────

    fun encode(text: String, encoding: String, errors: String): ByteArray {
        val enc = normalize(encoding)
        val out = ByteArrayOutputStream(text.length + 8)
        var pos = 0 // code point index, for messages
        var i = 0
        fun bad(cp: Int, reason: String) {
            when (errors) {
                "replace" -> out.write('?'.code)
                "ignore" -> {}
                "strict" -> {
                    // Always escaped, as CPython's message writes it: '\xe9', '\u20ac'.
                    val ch = "'" + when {
                        cp < 0x100 -> "\\x%02x".format(cp)
                        cp < 0x10000 -> "\\u%04x".format(cp)
                        else -> "\\U%08x".format(cp)
                    } + "'"
                    throw unicodeError("UnicodeEncodeError", "'$enc' codec can't encode character $ch in position $pos: $reason",
                        enc, start = pos.toLong(), end = pos + 1L, reason = reason)
                }
                else -> unknownHandler(errors)
            }
        }
        when (enc) {
            "utf-8" -> while (i < text.length) {
                val cp = text.codePointAt(i)
                if (cp in 0xD800..0xDFFF) bad(cp, "surrogates not allowed")
                else out.write(String(Character.toChars(cp)).toByteArray(Charsets.UTF_8))
                i += Character.charCount(cp); pos++
            }
            "ascii", "latin-1" -> {
                val limit = if (enc == "ascii") 0x80 else 0x100
                while (i < text.length) {
                    val cp = text.codePointAt(i)
                    if (cp < limit) out.write(cp) else bad(cp, "ordinal not in range($limit)")
                    i += Character.charCount(cp); pos++
                }
            }
            else -> {
                // CPython's utf-16 and utf-32 write a little-endian BOM once,
                // then little-endian units; Java's would write big-endian.
                val (cs, bom) = when (enc) {
                    "utf-16" -> Charsets.UTF_16LE to byteArrayOf(0xFF.toByte(), 0xFE.toByte())
                    "utf-32" -> Charset.forName("UTF-32LE") to byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0, 0)
                    else -> charset(enc) to ByteArray(0)
                }
                out.write(bom)
                val e = cs.newEncoder()
                while (i < text.length) {
                    val cp = text.codePointAt(i)
                    val s = String(Character.toChars(cp))
                    if (e.canEncode(s)) {
                        val b = e.encode(CharBuffer.wrap(s))
                        out.write(ByteArray(b.remaining()).also { b.get(it) })
                    } else bad(cp, "character maps to <undefined>")
                    i += Character.charCount(cp); pos++
                }
            }
        }
        return out.toByteArray()
    }

    /**
     * A `UnicodeDecodeError` / `UnicodeEncodeError` with CPython's message as
     * its one argument (CPython's `args` are five fields; Boa keeps them as
     * attributes: `encoding`, `start`, `end`, `reason`).
     */
    private fun unicodeError(kind: String, message: String, encoding: String, start: Long, end: Long, reason: String): BoaRaise {
        val cls = if (kind == "UnicodeDecodeError") Exceptions.UNICODE_DECODE_ERROR else Exceptions.UNICODE_ENCODE_ERROR
        val inst = Exceptions.create(cls, listOf(message))
        inst.dict["encoding"] = encoding
        inst.dict["start"] = java.math.BigInteger.valueOf(start)
        inst.dict["end"] = java.math.BigInteger.valueOf(end)
        inst.dict["reason"] = reason
        return BoaRaise(inst)
    }
}
