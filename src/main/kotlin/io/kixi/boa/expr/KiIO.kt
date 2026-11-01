package io.kixi.boa.expr

import java.math.BigInteger

/**
 * `ki.io` (`docs/BoaIO-design.md`): KS's `IO` in Python's spelling, the
 * whole-file calls Kotlin and Swift make one line (`File.readText()`,
 * `String(contentsOf:)`). Text is UTF-8 unless an encoding is given and is
 * read and written exactly, with no newline translation; the content comes
 * first and the target second, as in KS (and `json.dump(obj, fp)`).
 *
 * - `read(source, encoding='utf-8')`, `read_bytes(source)`
 * - `write(text, target, encoding='utf-8')`, `append(...)`, `write_bytes(data, target)`
 * - `lines(source, encoding='utf-8')`: the lines without their endings,
 *   lazily, closing the file when the last is read (Kotlin's `useLines`)
 *
 * A source or target is a str path or a `pathlib.Path`.
 */
internal object KiIO {

    private fun text(name: String, v: Any?, what: String): String =
        v as? String ?: throw TypeError("$name() $what must be str, not '${Py.typeName(v)}'")

    private fun open(target: Any?, mode: String, encoding: String?): BoaFile =
        Open.open(BoaPath.of(target), mode, encoding, null, if ('b' in mode) null else "", newlineGiven = 'b' !in mode)

    private fun call(f: BoaFile, method: String, vararg args: Any?): Any? =
        (f.attr(method) as BoaBoundMethod)(args.toList(), emptyMap(), NO_CALL)

    private fun <T> using(f: BoaFile, block: (BoaFile) -> T): T = try { block(f) } finally { f.close() }

    fun attributes(): Map<String, Any?> = linkedMapOf(
        "read" to BoaCallable("read", 0, -1, setOf("source", "encoding")) { a, kw, _ ->
            val p = Args("read", listOf("source", "encoding"), 1, a, kw)
            using(open(p["source"], "r", p.str("encoding"))) { call(it, "read") }
        },
        "read_bytes" to BoaCallable("read_bytes", 0, -1, setOf("source")) { a, kw, _ ->
            val p = Args("read_bytes", listOf("source"), 1, a, kw)
            using(open(p["source"], "rb", null)) { call(it, "read") }
        },
        "write" to BoaCallable("write", 0, -1, setOf("text", "target", "encoding")) { a, kw, _ ->
            val p = Args("write", listOf("text", "target", "encoding"), 2, a, kw)
            val t = text("write", p["text"], "text")
            using(open(p["target"], "w", p.str("encoding"))) { call(it, "write", t) }
            null
        },
        "append" to BoaCallable("append", 0, -1, setOf("text", "target", "encoding")) { a, kw, _ ->
            val p = Args("append", listOf("text", "target", "encoding"), 2, a, kw)
            val t = text("append", p["text"], "text")
            using(open(p["target"], "a", p.str("encoding"))) { call(it, "write", t) }
            null
        },
        "write_bytes" to BoaCallable("write_bytes", 0, -1, setOf("data", "target")) { a, kw, _ ->
            val p = Args("write_bytes", listOf("data", "target"), 2, a, kw)
            val data = p["data"] as? BoaBytes
                ?: throw TypeError("write_bytes() data must be bytes, not '${Py.typeName(p["data"])}'")
            using(open(p["target"], "wb", null)) { call(it, "write", data) }
            null
        },
        "read_kd" to BoaCallable("read_kd", 0, -1, setOf("source")) { a, kw, _ ->
            val p = Args("read_kd", listOf("source"), 1, a, kw)
            val text = using(open(p["source"], "r", "utf-8")) { call(it, "read") } as String
            BoaTag.of(BoaTag.parse { io.kixi.kd.KD.read(text) })
        },
        "write_kd" to BoaCallable("write_kd", 0, -1, setOf("tag", "target")) { a, kw, _ ->
            val p = Args("write_kd", listOf("tag", "target"), 2, a, kw)
            val tag = p["tag"] as? BoaTag
                ?: throw TypeError("write_kd() tag must be Tag, not '${Py.typeName(p["tag"])}'")
            using(open(p["target"], "w", "utf-8")) { call(it, "write", tag.call.toString() + "\n") }
            null
        },
        "lines" to BoaCallable("lines", 0, -1, setOf("source", "encoding")) { a, kw, _ ->
            val p = Args("lines", listOf("source", "encoding"), 1, a, kw)
            val f = open(p["source"], "r", p.str("encoding"))
            BoaIterator("lines", object : Iterator<Any?> {
                private var next: String? = null
                private fun advance() {
                    if (next != null || f.closed) return
                    val line = f.pyNext()
                    if (line === PyIterator.EXHAUSTED) { f.close(); return }
                    next = (line as String).removeSuffix("\n").removeSuffix("\r")
                }
                override fun hasNext(): Boolean { advance(); return next != null }
                override fun next(): Any? { advance(); return (next ?: throw NoSuchElementException()).also { next = null } }
            })
        },
    )
}
