package io.kixi.boa.expr

import java.math.BigInteger

/**
 * Python's `bytes`: an immutable sequence of bytes (`docs/BoaIO-design.md`).
 * Literals `b'...'` and `rb'...'`, CPython's repr, indexing to ints,
 * slicing, `+`, `*`, `in`, ordering, hashing, and the methods binary data
 * work needs: `decode`, `hex`, `fromhex`, `find`, `count`, `split`,
 * `strip`, `join`, `replace`, `startswith`, `endswith`, `upper`, `lower`.
 * The array is never modified after construction.
 */
internal class BoaBytes(val data: ByteArray) : PyObject {

    override val pyType: BoaType get() = Builtins.BYTES

    val size: Int get() = data.size

    operator fun get(i: Int): Int = data[i].toInt() and 0xFF

    override fun pyRepr(): String {
        var quote = '\''
        if (data.any { it == '\''.code.toByte() } && data.none { it == '"'.code.toByte() }) quote = '"'
        val sb = StringBuilder("b").append(quote)
        for (b in data) {
            val c = b.toInt() and 0xFF
            when {
                c == quote.code || c == '\\'.code -> sb.append('\\').append(c.toChar())
                c == '\t'.code -> sb.append("\\t")
                c == '\n'.code -> sb.append("\\n")
                c == '\r'.code -> sb.append("\\r")
                c < 0x20 || c >= 0x7F -> sb.append("\\x%02x".format(c))
                else -> sb.append(c.toChar())
            }
        }
        return sb.append(quote).toString()
    }

    override fun pyEq(other: Any?): Boolean = other is BoaBytes && other.data.contentEquals(data)

    override fun pyHash(): Int = data.contentHashCode()

    override fun pyCompare(other: Any?): Int? {
        if (other !is BoaBytes) return null
        val c = java.util.Arrays.compareUnsigned(data, other.data)
        return if (c < 0) -1 else if (c > 0) 1 else 0
    }

    override fun pyLen(): BigInteger = BigInteger.valueOf(size.toLong())

    override fun pyIter(): Iterator<Any?> = BoaIterator("bytes_iterator", data.map { BigInteger.valueOf((it.toInt() and 0xFF).toLong()) }.iterator())

    override fun pyContains(item: Any?): Boolean = when {
        item is BoaBytes -> indexOf(item.data, 0, size) >= 0
        Py.asBigInt(item) != null -> data.contains(byteOf(Py.asBigInt(item)!!).toByte())
        else -> throw TypeError("a bytes-like object is required, not '${Py.typeName(item)}'")
    }

    fun indexOf(sub: ByteArray, from: Int, to: Int): Int {
        if (sub.isEmpty()) return if (from <= to) from else -1
        var i = from
        while (i + sub.size <= to) {
            var k = 0
            while (k < sub.size && data[i + k] == sub[k]) k++
            if (k == sub.size) return i
            i++
        }
        return -1
    }

    override fun attr(name: String): Any? = when (name) {
        "decode" -> method(name) { a, kw ->
            val p = Args("decode", listOf("encoding", "errors"), 0, a, kw, mapOf("encoding" to "utf-8", "errors" to "strict"))
            Codecs.decode(data, p.str("encoding") ?: "utf-8", p.str("errors") ?: "strict")
        }
        "hex" -> method(name) { a, kw ->
            Args("hex", emptyList(), 0, a, kw)
            data.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }
        "find", "index", "count" -> method(name) { a, kw ->
            val p = Args(name, listOf("sub", "start", "end"), 1, a, kw)
            val sub = subOf(p["sub"])
            val (from, to) = range(p["start"], p["end"])
            when (name) {
                "count" -> {
                    if (sub.isEmpty()) return@method BigInteger.valueOf((to - from + 1).coerceAtLeast(0).toLong())
                    var n = 0L; var i = indexOf(sub, from, to)
                    while (i >= 0) { n++; i = indexOf(sub, i + sub.size, to) }
                    BigInteger.valueOf(n)
                }
                else -> {
                    val i = indexOf(sub, from, to)
                    if (i < 0 && name == "index") throw ValueError("subsection not found")
                    BigInteger.valueOf(i.toLong())
                }
            }
        }
        "startswith", "endswith" -> method(name) { a, kw ->
            val p = Args(name, listOf("prefix", "start", "end"), 1, a, kw)
            val (from, to) = range(p["start"], p["end"])
            val options = when (val x = p["prefix"]) {
                is BoaTuple -> x.items
                is BoaBytes -> listOf(x)
                else -> throw TypeError("$name first arg must be bytes or a tuple of bytes, not ${Py.typeName(x)}")
            }
            options.any { o ->
                val s = (o as? BoaBytes)?.data
                    ?: throw TypeError("a bytes-like object is required, not '${Py.typeName(o)}'")
                if (to - from < s.size) false
                else {
                    val at = if (name == "startswith") from else to - s.size
                    (s.indices).all { data[at + it] == s[it] }
                }
            }
        }
        "split" -> method(name) { a, kw ->
            val p = Args("split", listOf("sep", "maxsplit"), 0, a, kw)
            split(p["sep"], p.int("maxsplit")?.toInt() ?: -1)
        }
        "strip", "lstrip", "rstrip" -> method(name) { a, kw ->
            val p = Args(name, listOf("bytes"), 0, a, kw)
            val chars = p["bytes"]?.let { subOf(it) } ?: " \t\n\r\u000B\u000C".toByteArray()
            var s = 0; var e = size
            if (name != "rstrip") while (s < e && chars.contains(data[s])) s++
            if (name != "lstrip") while (e > s && chars.contains(data[e - 1])) e--
            BoaBytes(data.copyOfRange(s, e))
        }
        "join" -> method(name) { a, kw ->
            val p = Args("join", listOf("iterable_of_bytes"), 1, a, kw)
            val out = java.io.ByteArrayOutputStream()
            var i = 0
            for (item in Py.iterator(p["iterable_of_bytes"])) {
                val b = item as? BoaBytes ?: throw TypeError(
                    "sequence item $i: expected a bytes-like object, ${Py.typeName(item)} found"
                )
                if (i > 0) out.write(data)
                out.write(b.data)
                i++
            }
            BoaBytes(out.toByteArray())
        }
        "replace" -> method(name) { a, kw ->
            val p = Args("replace", listOf("old", "new", "count"), 2, a, kw)
            val old = subOf(p["old"])
            val new = subOf(p["new"])
            var left = p.int("count")?.toLong() ?: -1L
            val out = java.io.ByteArrayOutputStream()
            var i = 0
            while (left != 0L) {
                val j = if (old.isEmpty()) (if (i <= size) i else -1) else indexOf(old, i, size)
                if (j < 0) break
                out.write(data, i, j - i); out.write(new)
                if (old.isEmpty()) { if (j < size) out.write(data[j].toInt()); i = j + 1 } else i = j + old.size
                left--
            }
            if (i < size) out.write(data, i, size - i)
            BoaBytes(out.toByteArray())
        }
        "upper", "lower" -> method(name) { a, kw ->
            Args(name, emptyList(), 0, a, kw)
            BoaBytes(ByteArray(size) {
                val c = data[it].toInt() and 0xFF
                (if (name == "upper" && c in 'a'.code..'z'.code) c - 32
                else if (name == "lower" && c in 'A'.code..'Z'.code) c + 32 else c).toByte()
            })
        }
        else -> PyObject.NO_ATTR
    }

    private fun subOf(v: Any?): ByteArray = when {
        v is BoaBytes -> v.data
        Py.asBigInt(v) != null -> byteArrayOf(byteOf(Py.asBigInt(v)!!).toByte())
        else -> throw TypeError("argument should be integer or bytes-like object, not '${Py.typeName(v)}'")
    }

    /** CPython's `[start:end]` clamping for `find` and friends. */
    private fun range(start: Any?, end: Any?): Pair<Int, Int> {
        fun clamp(v: Any?, default: Int): Int {
            val i = v?.let { Py.asBigInt(it) ?: throw TypeError("slice indices must be integers or None or have an __index__ method") }
                ?: return default
            val n = if (i.signum() < 0) i.add(BigInteger.valueOf(size.toLong())) else i
            return n.max(BigInteger.ZERO).min(BigInteger.valueOf(size.toLong())).toInt()
        }
        return clamp(start, 0) to clamp(end, size)
    }

    private fun split(sep: Any?, maxsplit: Int): MutableList<Any?> {
        val out = ArrayList<Any?>()
        if (sep == null) {
            // Runs of ASCII whitespace separate, and none is empty.
            fun ws(i: Int) = (data[i].toInt() and 0xFF).let { it == 32 || it in 9..13 }
            var i = 0; var n = 0
            while (true) {
                while (i < size && ws(i)) i++
                if (i >= size) break
                if (maxsplit >= 0 && n == maxsplit) {
                    var e = size
                    while (e > i && ws(e - 1)) e--
                    out.add(BoaBytes(data.copyOfRange(i, e))); break
                }
                val s = i
                while (i < size && !ws(i)) i++
                out.add(BoaBytes(data.copyOfRange(s, i))); n++
            }
            return out
        }
        val s = (sep as? BoaBytes)?.data ?: throw TypeError("a bytes-like object is required, not '${Py.typeName(sep)}'")
        if (s.isEmpty()) throw ValueError("empty separator")
        var i = 0; var n = 0
        while (maxsplit < 0 || n < maxsplit) {
            val j = indexOf(s, i, size)
            if (j < 0) break
            out.add(BoaBytes(data.copyOfRange(i, j))); i = j + s.size; n++
        }
        out.add(BoaBytes(data.copyOfRange(i, size)))
        return out
    }

    companion object {
        val EMPTY = BoaBytes(ByteArray(0))

        /** An int as a byte, with CPython's ValueError. */
        fun byteOf(v: BigInteger): Int {
            if (v.signum() < 0 || v > BigInteger.valueOf(255)) throw ValueError("byte must be in range(0, 256)")
            return v.toInt()
        }

        /** `bytes(...)`: empty, n zeros, a str with its encoding, bytes, or an iterable of ints. */
        fun construct(args: List<Any?>, kwargs: Map<String, Any?>): BoaBytes {
            val p = Args("bytes", listOf("source", "encoding", "errors"), 0, args, kwargs)
            val src = p["source"]
            val encoding = p.str("encoding")
            if (!p.has("source")) {
                if (encoding != null || p.has("errors")) throw TypeError("encoding without a string argument")
                return EMPTY
            }
            if (src is String) {
                if (encoding == null) throw TypeError("string argument without an encoding")
                return BoaBytes(Codecs.encode(src, encoding, p.str("errors") ?: "strict"))
            }
            if (encoding != null) throw TypeError("encoding without a string argument")
            if (p.has("errors")) throw TypeError("errors without a string argument")
            return when {
                src is BoaBytes -> src
                src is Boolean || src is BigInteger -> {
                    val n = Py.asBigInt(src)!!
                    if (n.signum() < 0) throw ValueError("negative count")
                    if (n.bitLength() > 31) throw OverflowError("cannot fit 'int' into an index-sized integer")
                    BoaBytes(ByteArray(n.toInt()))
                }
                else -> {
                    val out = java.io.ByteArrayOutputStream()
                    val it = try { Py.iterator(src) } catch (e: TypeError) {
                        throw TypeError("cannot convert '${Py.typeName(src)}' object to bytes")
                    }
                    for (x in it) {
                        val n = Py.asBigInt(x) ?: throw TypeError("'${Py.typeName(x)}' object cannot be interpreted as an integer")
                        if (n.signum() < 0 || n > BigInteger.valueOf(255)) throw ValueError("bytes must be in range(0, 256)")
                        out.write(n.toInt())
                    }
                    BoaBytes(out.toByteArray())
                }
            }
        }

        /** `bytes.fromhex(s)`: pairs of hex digits, whitespace between pairs. */
        val FROMHEX = BoaCallable("fromhex", 1, 1) { args ->
            val s = args[0] as? String
                ?: throw TypeError("fromhex() argument must be str, not ${Py.typeName(args[0])}")
            val out = java.io.ByteArrayOutputStream()
            var i = 0
            while (i < s.length) {
                if (s[i].isWhitespace()) { i++; continue }
                val hi = Character.digit(s[i], 16)
                val lo = if (i + 1 < s.length) Character.digit(s[i + 1], 16) else -1
                if (hi < 0) throw ValueError("non-hexadecimal number found in fromhex() arg at position $i")
                if (lo < 0) throw ValueError("non-hexadecimal number found in fromhex() arg at position ${i + 1}")
                out.write(hi * 16 + lo)
                i += 2
            }
            BoaBytes(out.toByteArray())
        }
    }
}
