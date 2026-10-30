package io.kixi.boa.expr

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption

/**
 * What an interpreter's file operations run against: its working directory
 * (where relative paths resolve, `os.getcwd()`, `Path.cwd()`) and whether
 * the host allows file access at all. RevGrid turns access off for
 * formulas, because a grid evaluates when it is opened.
 */
class IOContext(
    var cwd: Path = Paths.get("").toAbsolutePath(),
    var fileAccess: Boolean = true
)

/** The running interpreter's [IOContext], set by `Interpreter` around execution. */
object BoaIO {
    private val current = ThreadLocal<IOContext>()
    private val fallback = IOContext()

    fun context(): IOContext = current.get() ?: fallback

    /** Runs [block] with [ctx] as the context, restoring the previous one after. */
    fun <T> using(ctx: IOContext, block: () -> T): T {
        val prev = current.get()
        current.set(ctx)
        try {
            return block()
        } finally {
            if (prev == null) current.remove() else current.set(prev)
        }
    }

    /** Raises the host's refusal unless file access is on. */
    internal fun checkAccess() {
        if (!context().fileAccess) throw BoaRaise(
            Exceptions.create(Exceptions.PERMISSION_ERROR, listOf("file access is off in this interpreter"))
        )
    }

    /** [raw] resolved against the working directory, after the access check. */
    internal fun resolve(raw: String): Path {
        checkAccess()
        return context().cwd.resolve(raw)
    }

    /** A Java I/O failure as CPython's OSError for [name]: `[Errno 2] No such file or directory: 'x'`. */
    internal fun error(e: IOException, name: String): BoaError = when (e) {
        is NoSuchFileException -> Exceptions.osError(2, "No such file or directory", name)
        is FileAlreadyExistsException -> Exceptions.osError(17, "File exists", name)
        is AccessDeniedException -> Exceptions.osError(13, "Permission denied", name)
        is NotDirectoryException -> Exceptions.osError(20, "Not a directory", name)
        is DirectoryNotEmptyException -> Exceptions.osError(notEmptyErrno, "Directory not empty", name)
        is FileSystemException ->
            if (e.reason?.contains("directory", ignoreCase = true) == true) Exceptions.osError(21, "Is a directory", name)
            else Exceptions.osError(5, e.reason ?: "Input/output error", name)
        else -> Exceptions.osError(5, e.message ?: "Input/output error", name)
    }

    /** ENOTEMPTY: 66 on macOS, 39 on Linux (Windows reports its own codes; Boa uses 39). */
    private val notEmptyErrno = if (System.getProperty("os.name").lowercase().contains("mac")) 66 else 39

    /** `os.fspath`: a str path or a `pathlib.Path` as a str. */
    internal fun fspath(v: Any?, fname: String = "open"): String = when (v) {
        is String -> v
        is BoaPath -> v.str
        else -> throw TypeError("expected str, bytes or os.PathLike object, not ${Py.typeName(v)}")
    }

    internal val LINE_SEP: String = System.lineSeparator()
}

/** `ValueError: I/O operation on closed file.` (files); StringIO's has no period. */
private fun closedFile(): Nothing = throw ValueError("I/O operation on closed file.")

private fun unsupported(what: String): Nothing = throw BoaError("UnsupportedOperation", what)

private fun intArg(v: Any?, default: Long = -1): Long = when (v) {
    null -> default
    else -> (Py.asBigInt(v) ?: throw TypeError("argument should be integer or None, not '${Py.typeName(v)}'")).toLong()
}

// ── open() ──────────────────────────────────────────────────────────────

internal object Open {

    val OPEN = BoaCallable(
        "open", 0, -1,
        setOf("file", "mode", "buffering", "encoding", "errors", "newline", "closefd", "opener")
    ) { args, kwargs, _ ->
        val p = Args("open", listOf("file", "mode", "buffering", "encoding", "errors", "newline", "closefd", "opener"),
            1, args, kwargs, mapOf("mode" to "r"))
        open(p["file"], p.str("mode") ?: "r", p.str("encoding"), p.str("errors"), p["newline"], p.has("newline"))
    }

    /** `open(file, mode, encoding=, errors=, newline=)` with CPython's validation and errors. */
    fun open(file: Any?, mode: String, encoding: String?, errors: String?, newline: Any?, newlineGiven: Boolean = newline != null): BoaFile {
        if (file is BigInteger || file is Boolean) throw BoaUnsupported("open() of a file descriptor is not supported")
        val name = when (file) {
            is String -> file
            is BoaPath -> file.str
            else -> throw TypeError("expected str, bytes or os.PathLike object, not ${Py.typeName(file)}")
        }
        if (mode.any { it !in "rwxabt+" } || mode.toSet().size != mode.length) throw ValueError("invalid mode: '$mode'")
        val kinds = mode.count { it in "rwxa" }
        if (kinds != 1) throw ValueError("must have exactly one of create/read/write/append mode")
        val binary = 'b' in mode
        if (binary && 't' in mode) throw ValueError("can't have text and binary mode at once")
        if (binary && encoding != null) throw ValueError("binary mode doesn't take an encoding argument")
        if (binary && errors != null) throw ValueError("binary mode doesn't take an errors argument")
        if (binary && newlineGiven && newline != null) throw ValueError("binary mode doesn't take a newline argument")
        if (newline != null && newline !is String) throw TypeError("open() argument 'newline' must be str or None, not ${Py.typeName(newline)}")
        if (newline != null && newline !in listOf("", "\n", "\r", "\r\n")) throw ValueError("illegal newline value: $newline")
        val plus = '+' in mode
        if (plus && !binary) throw BoaUnsupported("text files opened for reading and writing ('$mode') are not supported yet; use binary mode")
        val enc = if (binary) null else Codecs.normalize(encoding ?: "utf-8").let { if (encoding == null) "utf-8" else encoding }
        val path = BoaIO.resolve(name)
        val opts = HashSet<StandardOpenOption>()
        when {
            'r' in mode -> opts.add(StandardOpenOption.READ)
            'w' in mode -> opts.addAll(listOf(StandardOpenOption.WRITE, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING))
            'a' in mode -> opts.addAll(listOf(StandardOpenOption.WRITE, StandardOpenOption.CREATE))
            'x' in mode -> opts.addAll(listOf(StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW))
        }
        if (plus) opts.addAll(listOf(StandardOpenOption.READ, StandardOpenOption.WRITE))
        if (Files.isDirectory(path)) throw Exceptions.osError(21, "Is a directory", name)
        val channel = try {
            FileChannel.open(path, opts)
        } catch (e: IOException) {
            throw BoaIO.error(e, name)
        }
        val readable = 'r' in mode || plus
        val writable = 'r' !in mode || plus
        val shownMode = if (binary) {
            val base = mode.first { it in "rwxa" }
            if (plus) "$base" + "b+" else "${base}b"
        } else mode
        return BoaFile(name, shownMode, binary, readable, writable, 'a' in mode, enc, errors ?: "strict",
            if (binary) null else newline as String?, channel)
    }
}

/**
 * A file object (`docs/BoaIO-design.md`): `TextIOWrapper` in text mode,
 * `BufferedReader` / `BufferedWriter` / `BufferedRandom` in binary, over a
 * [FileChannel]. Text is decoded incrementally ([Codecs.Decoder]) with
 * CPython's newline handling: universal newlines on read when `newline`
 * is None, `\n` written as the platform's line separator. A file left
 * open is flushed and closed when it is garbage collected, as CPython
 * closes one at deallocation.
 */
internal class BoaFile(
    val name: String,
    val mode: String,
    val binary: Boolean,
    private val readable: Boolean,
    private val writable: Boolean,
    private val appending: Boolean,
    val encoding: String?,
    val errors: String,
    val newline: String?,
    channel: FileChannel
) : PyIterator, BoaContextManager {

    /** What must survive this object for the cleaner: the channel and unwritten bytes. */
    private class State(val channel: FileChannel) : Runnable {
        val out = ByteArrayOutputStream()
        var closed = false

        fun flush() {
            if (out.size() == 0) return
            val buf = ByteBuffer.wrap(out.toByteArray())
            while (buf.hasRemaining()) channel.write(buf)
            out.reset()
        }

        override fun run() {
            if (closed) return
            closed = true
            try { flush() } catch (_: IOException) {}
            try { channel.close() } catch (_: IOException) {}
        }
    }

    private val state = State(channel)
    private val cleanable = CLEANER.register(this, state)

    private val rbuf: ByteBuffer = ByteBuffer.allocate(BUFFER).also { it.limit(0) }
    private var rawEof = false

    // text reading
    private val decoder = encoding?.let { Codecs.decoder(Codecs.normalize(it), errors) }
    private val tbuf = StringBuilder()
    private var textEof = false
    private var pendingCR = false
    private var wroteText = false

    val closed: Boolean get() = state.closed

    override val pyType: BoaType
        get() = when {
            !binary -> TEXT_TYPE
            readable && writable -> RANDOM_TYPE
            readable -> READER_TYPE
            else -> WRITER_TYPE
        }

    override fun pyRepr(): String =
        if (binary) "<_io.${pyType.name} name=${Py.repr(name)}>"
        else "<_io.TextIOWrapper name=${Py.repr(name)} mode=${Py.repr(mode)} encoding=${Py.repr(encoding)}>"

    // ── the low level ───────────────────────────────────────────────────────

    private fun checkOpen() { if (closed) closedFile() }
    private fun checkReadable() { checkOpen(); if (!readable) unsupported("not readable") }
    private fun checkWritable() { checkOpen(); if (!writable) unsupported("not writable") }

    private fun io(block: () -> Unit) = try { block() } catch (e: IOException) { throw BoaIO.error(e, name) }

    /** Refills [rbuf]; false at end of file. */
    private fun fill(): Boolean {
        if (rawEof) return false
        // In a `+` file, bytes written and not yet flushed come before what is read next.
        if (state.out.size() > 0) io { state.flush() }
        var n = 0
        io {
            rbuf.compact()
            n = state.channel.read(rbuf)
            rbuf.flip()
        }
        if (n < 0) { rawEof = true; return false }
        return true
    }

    private fun position(): Long = state.channel.position() - rbuf.remaining()

    /** Before a write in a file that also reads: put the channel where the reader is, and append at the end. */
    private fun prepareWrite() {
        if (rbuf.hasRemaining()) io { state.channel.position(position()) }
        rbuf.clear().limit(0)
        rawEof = false
        // Appends go to the end; once the buffer holds bytes, the channel is already there.
        if (appending && state.out.size() == 0) io { state.channel.position(state.channel.size()) }
    }

    private fun writeBytes(b: ByteArray) {
        prepareWrite()
        state.out.write(b)
        if (state.out.size() >= BUFFER) io { state.flush() }
    }

    private fun readRaw(n: Long): ByteArray {
        val out = ByteArrayOutputStream()
        while (n < 0 || out.size() < n) {
            if (!rbuf.hasRemaining() && !fill()) break
            val take = if (n < 0) rbuf.remaining() else minOf(rbuf.remaining().toLong(), n - out.size()).toInt()
            val chunk = ByteArray(take)
            rbuf.get(chunk)
            out.write(chunk)
        }
        return out.toByteArray()
    }

    private fun readRawLine(limit: Long): ByteArray {
        val out = ByteArrayOutputStream()
        while (limit < 0 || out.size() < limit) {
            if (!rbuf.hasRemaining() && !fill()) break
            val b = rbuf.get()
            out.write(b.toInt())
            if (b == '\n'.code.toByte()) break
        }
        return out.toByteArray()
    }

    // ── text ────────────────────────────────────────────────────────────────

    /** Decodes the next chunk into [tbuf], translating newlines; false at end of file. */
    private fun fillText(): Boolean {
        if (textEof) return false
        val chunk = readRaw(BUFFER.toLong())
        val last = chunk.isEmpty()
        var s = decoder!!.decode(chunk, 0, chunk.size, last)
        if (last) textEof = true
        if (newline == null) {
            if (pendingCR) { s = "\r" + s; pendingCR = false }
            if (!last && s.endsWith('\r')) { pendingCR = true; s = s.dropLast(1) }
            s = s.replace("\r\n", "\n").replace('\r', '\n')
        }
        tbuf.append(s)
        return !last || s.isNotEmpty()
    }

    /** Code points [count] of [tbuf] as UTF-16 length. */
    private fun charsFor(count: Long): Int {
        var i = 0; var n = 0L
        while (i < tbuf.length && n < count) { i += Character.charCount(tbuf.codePointAt(i)); n++ }
        return i
    }

    private fun take(chars: Int): String {
        val s = tbuf.substring(0, chars)
        tbuf.delete(0, chars)
        return s
    }

    private fun readText(size: Long): String {
        if (size < 0) {
            while (fillText()) {}
            return take(tbuf.length)
        }
        while (tbuf.codePointCount(0, tbuf.length) < size && fillText()) {}
        return take(charsFor(size))
    }

    /** The end (exclusive, in chars) of the first line in [tbuf], or -1 when more text is needed. */
    private fun lineEnd(): Int {
        when (newline) {
            null, "\n" -> tbuf.indexOf("\n").let { return if (it < 0) -1 else it + 1 }
            "\r" -> tbuf.indexOf("\r").let { return if (it < 0) -1 else it + 1 }
            "\r\n" -> tbuf.indexOf("\r\n").let { return if (it < 0) -1 else it + 2 }
            else -> { // "": any of \n, \r, \r\n ends a line, untranslated
                for (i in 0 until tbuf.length) {
                    val c = tbuf[i]
                    if (c == '\n') return i + 1
                    if (c == '\r') {
                        if (i + 1 < tbuf.length) return if (tbuf[i + 1] == '\n') i + 2 else i + 1
                        return if (textEof) i + 1 else -1
                    }
                }
                return -1
            }
        }
    }

    private fun readTextLine(limit: Long): String {
        while (true) {
            val end = lineEnd()
            if (end >= 0 || !fillText()) {
                val stop = if (end >= 0) end else tbuf.length
                return take(if (limit >= 0) minOf(stop, charsFor(limit)) else stop)
            }
            if (limit >= 0 && tbuf.codePointCount(0, tbuf.length) >= limit) return take(charsFor(limit))
        }
    }

    private fun writeText(s: String): BigInteger {
        val translated = when (newline) {
            null -> if (BoaIO.LINE_SEP == "\n") s else s.replace("\n", BoaIO.LINE_SEP)
            "\r", "\r\n" -> s.replace("\n", newline)
            else -> s
        }
        // A BOM-writing encoding writes its mark once, at the start of the file.
        val enc = Codecs.normalize(encoding!!).let { e ->
            if (wroteText && (e == "utf-16" || e == "utf-32")) "$e-le" else e
        }
        writeBytes(Codecs.encode(translated, enc, errors))
        wroteText = true
        return BigInteger.valueOf(s.codePointCount(0, s.length).toLong())
    }

    // ── the Python surface ──────────────────────────────────────────────────

    override fun pyNext(): Any? {
        checkReadable()
        val line: Any = if (binary) BoaBytes(readRawLine(-1)) else readTextLine(-1)
        val empty = if (line is BoaBytes) line.size == 0 else (line as String).isEmpty()
        return if (empty) PyIterator.EXHAUSTED else line
    }

    override fun attr(name: String): Any? = when (name) {
        "name" -> this.name
        "mode" -> mode
        "closed" -> closed
        "encoding" -> if (binary) PyObject.NO_ATTR else encoding
        "errors" -> if (binary) PyObject.NO_ATTR else errors
        "read" -> method(name) { a, kw ->
            val p = Args("read", listOf("size"), 0, a, kw)
            checkReadable()
            val n = intArg(p["size"])
            if (binary) BoaBytes(readRaw(n)) else readText(n)
        }
        "readline" -> method(name) { a, kw ->
            val p = Args("readline", listOf("size"), 0, a, kw)
            checkReadable()
            val n = intArg(p["size"])
            if (binary) BoaBytes(readRawLine(n)) else readTextLine(n)
        }
        "readlines" -> method(name) { a, kw ->
            val p = Args("readlines", listOf("hint"), 0, a, kw)
            checkReadable()
            val hint = intArg(p["hint"])
            val out = ArrayList<Any?>()
            var total = 0L
            while (true) {
                val line = pyNext()
                if (line === PyIterator.EXHAUSTED) break
                out.add(line)
                total += if (line is BoaBytes) line.size.toLong() else (line as String).length.toLong()
                if (hint > 0 && total >= hint) break
            }
            out
        }
        "write" -> method(name) { a, kw ->
            val p = Args("write", listOf("s"), 1, a, kw)
            checkWritable()
            val v = p["s"]
            if (binary) {
                val b = v as? BoaBytes ?: throw TypeError("a bytes-like object is required, not '${Py.typeName(v)}'")
                writeBytes(b.data)
                BigInteger.valueOf(b.size.toLong())
            } else {
                val s = v as? String ?: throw TypeError("write() argument must be str, not ${Py.typeName(v)}")
                writeText(s)
            }
        }
        "writelines" -> method(name) { a, kw ->
            val p = Args("writelines", listOf("lines"), 1, a, kw)
            checkWritable()
            for (line in Py.iterator(p["lines"])) {
                if (binary) writeBytes((line as? BoaBytes ?: throw TypeError("a bytes-like object is required, not '${Py.typeName(line)}'")).data)
                else writeText(line as? String ?: throw TypeError("write() argument must be str, not ${Py.typeName(line)}"))
            }
            null
        }
        "seek" -> method(name) { a, kw ->
            val p = Args("seek", listOf("offset", "whence"), 1, a, kw)
            checkOpen()
            val offset = intArg(p["offset"], 0)
            val whence = intArg(p["whence"], 0)
            if (!binary && !(offset == 0L && (whence == 0L || whence == 2L)))
                throw BoaUnsupported("seek() on a text file supports seek(0) and seek(0, 2) so far")
            io { state.flush() }
            val target = when (whence) {
                0L -> offset
                1L -> position() + offset
                2L -> state.channel.size() + offset
                else -> throw ValueError("invalid whence ($whence, should be 0, 1 or 2)")
            }
            if (target < 0) throw ValueError("negative seek position $target")
            io { state.channel.position(target) }
            rbuf.clear().limit(0)
            rawEof = false
            tbuf.setLength(0); textEof = false; pendingCR = false
            BigInteger.valueOf(target)
        }
        "tell" -> method(name) { a, kw ->
            Args("tell", emptyList(), 0, a, kw)
            checkOpen()
            if (!binary) throw BoaUnsupported("tell() on a text file is not supported yet")
            BigInteger.valueOf(position() + state.out.size())
        }
        "flush" -> method(name) { a, kw -> Args("flush", emptyList(), 0, a, kw); checkOpen(); io { state.flush() }; null }
        "close" -> method(name) { a, kw -> Args("close", emptyList(), 0, a, kw); close(); null }
        "readable" -> method(name) { a, kw -> Args("readable", emptyList(), 0, a, kw); checkOpen(); readable }
        "writable" -> method(name) { a, kw -> Args("writable", emptyList(), 0, a, kw); checkOpen(); writable }
        "seekable" -> method(name) { a, kw -> Args("seekable", emptyList(), 0, a, kw); checkOpen(); true }
        "isatty" -> method(name) { a, kw -> Args("isatty", emptyList(), 0, a, kw); checkOpen(); false }
        "__enter__" -> method(name) { _, _ -> enter() }
        "__exit__" -> method(name) { a, _ -> exit(a.getOrNull(0), a.getOrNull(1), a.getOrNull(2)) }
        else -> PyObject.NO_ATTR
    }

    fun close() {
        if (closed) return
        try {
            state.flush()
        } catch (e: IOException) {
            cleanable.clean()
            throw BoaIO.error(e, name)
        }
        cleanable.clean()
    }

    override fun enter(): Any? {
        checkOpen()
        return this
    }

    override fun exit(type: Any?, value: Any?, traceback: Any?): Any? {
        close()
        return false
    }

    companion object {
        private const val BUFFER = 64 * 1024
        private val CLEANER: java.lang.ref.Cleaner = java.lang.ref.Cleaner.create()

        val TEXT_TYPE = BoaType("TextIOWrapper", { it is BoaFile && !it.binary })
        val READER_TYPE = BoaType("BufferedReader", { it is BoaFile && it.binary && it.pyType.name == "BufferedReader" })
        val WRITER_TYPE = BoaType("BufferedWriter", { it is BoaFile && it.binary && it.pyType.name == "BufferedWriter" })
        val RANDOM_TYPE = BoaType("BufferedRandom", { it is BoaFile && it.binary && it.pyType.name == "BufferedRandom" })
    }
}

// ── io.StringIO and io.BytesIO ──────────────────────────────────────────

/** `io.StringIO`: text in memory, positions in code points, CPython's overwrite-at-position writes. */
internal class BoaStringIO(initial: String) : PyIterator, BoaContextManager {
    private val cps = ArrayList<Int>().apply { initial.codePoints().forEach { add(it) } }
    private var pos = 0
    private var closed = false

    override val pyType: BoaType get() = TYPE

    override fun pyRepr(): String = "<_io.StringIO object at 0x%016x>".format(System.identityHashCode(this).toLong())

    private fun check() { if (closed) throw ValueError("I/O operation on closed file") }

    private fun text(from: Int, to: Int): String {
        val sb = StringBuilder()
        for (i in from until to) sb.appendCodePoint(cps[i])
        return sb.toString()
    }

    private fun readLine(limit: Long): String {
        if (pos >= cps.size) return ""
        var end = pos
        while (end < cps.size && (limit < 0 || end - pos < limit)) {
            end++
            if (cps[end - 1] == '\n'.code) break
        }
        return text(pos, end).also { pos = end }
    }

    override fun pyNext(): Any? { check(); return readLine(-1).ifEmpty { PyIterator.EXHAUSTED } }

    override fun attr(name: String): Any? = when (name) {
        "closed" -> closed
        "getvalue" -> method(name) { a, kw -> Args("getvalue", emptyList(), 0, a, kw); check(); text(0, cps.size) }
        "read" -> method(name) { a, kw ->
            val p = Args("read", listOf("size"), 0, a, kw); check()
            val n = intArg(p["size"])
            val end = if (n < 0) cps.size else minOf(cps.size.toLong(), pos + n).toInt()
            if (pos >= end) "" else text(pos, end).also { pos = end }
        }
        "readline" -> method(name) { a, kw -> val p = Args("readline", listOf("size"), 0, a, kw); check(); readLine(intArg(p["size"])) }
        "readlines" -> method(name) { a, kw ->
            Args("readlines", listOf("hint"), 0, a, kw); check()
            val out = ArrayList<Any?>()
            while (true) { val l = readLine(-1); if (l.isEmpty()) break; out.add(l) }
            out
        }
        "write" -> method(name) { a, kw ->
            val p = Args("write", listOf("s"), 1, a, kw); check()
            val s = p["s"] as? String ?: throw TypeError("string argument expected, got '${Py.typeName(p["s"])}'")
            val add = s.codePoints().toArray()
            while (cps.size < pos) cps.add(0)
            for ((k, cp) in add.withIndex()) {
                if (pos + k < cps.size) cps[pos + k] = cp else cps.add(cp)
            }
            pos += add.size
            BigInteger.valueOf(add.size.toLong())
        }
        "writelines" -> method(name) { a, kw ->
            val p = Args("writelines", listOf("lines"), 1, a, kw)
            val write = attr("write") as BoaBoundMethod
            for (line in Py.iterator(p["lines"])) write(listOf(line), emptyMap(), NO_CALL)
            null
        }
        "seek" -> method(name) { a, kw ->
            val p = Args("seek", listOf("pos", "whence"), 1, a, kw); check()
            val off = intArg(p["pos"], 0)
            when (intArg(p["whence"], 0)) {
                0L -> { if (off < 0) throw ValueError("Negative seek position $off"); pos = off.toInt() }
                1L -> { if (off != 0L) unsupported("Can't do nonzero cur-relative seeks") }
                2L -> { if (off != 0L) unsupported("Can't do nonzero end-relative seeks"); pos = cps.size }
                else -> throw ValueError("Invalid whence (${intArg(p["whence"], 0)}, should be 0, 1 or 2)")
            }
            BigInteger.valueOf(pos.toLong())
        }
        "tell" -> method(name) { a, kw -> Args("tell", emptyList(), 0, a, kw); check(); BigInteger.valueOf(pos.toLong()) }
        "truncate" -> method(name) { a, kw ->
            val p = Args("truncate", listOf("pos"), 0, a, kw); check()
            val n = if (p["pos"] == null) pos else intArg(p["pos"]).toInt()
            while (cps.size > n) cps.removeAt(cps.size - 1)
            BigInteger.valueOf(n.toLong())
        }
        "close" -> method(name) { a, kw -> Args("close", emptyList(), 0, a, kw); closed = true; null }
        "readable", "writable", "seekable" -> method(name) { a, kw -> Args(name, emptyList(), 0, a, kw); check(); true }
        else -> PyObject.NO_ATTR
    }

    override fun enter(): Any? { check(); return this }
    override fun exit(type: Any?, value: Any?, traceback: Any?): Any? { closed = true; return false }

    companion object {
        val TYPE: BoaType = BoaType("StringIO", { it is BoaStringIO }, constructKw = { args, kwargs, _ ->
            val p = Args("StringIO", listOf("initial_value", "newline"), 0, args, kwargs)
            val nl = p["newline"]
            if (p.has("newline") && nl != "\n") throw BoaUnsupported("StringIO(newline=...) other than '\\n' is not supported yet")
            val init = p["initial_value"]
            if (init != null && init !is String) throw TypeError("initial_value must be str or None, not ${Py.typeName(init)}")
            BoaStringIO((init as String?) ?: "")
        })
    }
}

/** `io.BytesIO`: bytes in memory. */
internal class BoaBytesIO(initial: ByteArray) : PyIterator, BoaContextManager {
    private var data = initial.copyOf()
    private var size = initial.size
    private var pos = 0
    private var closed = false

    override val pyType: BoaType get() = TYPE

    override fun pyRepr(): String = "<_io.BytesIO object at 0x%016x>".format(System.identityHashCode(this).toLong())

    private fun check() { if (closed) throw ValueError("I/O operation on closed file.") }

    private fun readLine(limit: Long): ByteArray {
        if (pos >= size) return ByteArray(0)
        var end = pos
        while (end < size && (limit < 0 || end - pos < limit)) {
            end++
            if (data[end - 1] == '\n'.code.toByte()) break
        }
        return data.copyOfRange(pos, end).also { pos = end }
    }

    override fun pyNext(): Any? { check(); return readLine(-1).let { if (it.isEmpty()) PyIterator.EXHAUSTED else BoaBytes(it) } }

    override fun attr(name: String): Any? = when (name) {
        "closed" -> closed
        "getvalue" -> method(name) { a, kw -> Args("getvalue", emptyList(), 0, a, kw); check(); BoaBytes(data.copyOf(size)) }
        "read" -> method(name) { a, kw ->
            val p = Args("read", listOf("size"), 0, a, kw); check()
            val n = intArg(p["size"])
            val end = if (n < 0) size else minOf(size.toLong(), pos + n).toInt()
            if (pos >= end) BoaBytes.EMPTY else BoaBytes(data.copyOfRange(pos, end)).also { pos = end }
        }
        "readline" -> method(name) { a, kw -> val p = Args("readline", listOf("size"), 0, a, kw); check(); BoaBytes(readLine(intArg(p["size"]))) }
        "readlines" -> method(name) { a, kw ->
            Args("readlines", listOf("hint"), 0, a, kw); check()
            val out = ArrayList<Any?>()
            while (true) { val l = readLine(-1); if (l.isEmpty()) break; out.add(BoaBytes(l)) }
            out
        }
        "write" -> method(name) { a, kw ->
            val p = Args("write", listOf("b"), 1, a, kw); check()
            val b = (p["b"] as? BoaBytes)?.data ?: throw TypeError("a bytes-like object is required, not '${Py.typeName(p["b"])}'")
            val end = pos + b.size
            if (end > data.size) data = data.copyOf(maxOf(end, data.size * 2))
            if (pos > size) java.util.Arrays.fill(data, size, pos, 0)
            b.copyInto(data, pos)
            pos = end
            if (end > size) size = end
            BigInteger.valueOf(b.size.toLong())
        }
        "seek" -> method(name) { a, kw ->
            val p = Args("seek", listOf("pos", "whence"), 1, a, kw); check()
            val off = intArg(p["pos"], 0)
            val target = when (intArg(p["whence"], 0)) {
                0L -> off
                1L -> pos + off
                2L -> size + off
                else -> throw ValueError("invalid whence (${intArg(p["whence"], 0)}, should be 0, 1 or 2)")
            }
            if (target < 0) throw ValueError("negative seek value $target")
            pos = target.toInt()
            BigInteger.valueOf(target)
        }
        "tell" -> method(name) { a, kw -> Args("tell", emptyList(), 0, a, kw); check(); BigInteger.valueOf(pos.toLong()) }
        "close" -> method(name) { a, kw -> Args("close", emptyList(), 0, a, kw); closed = true; null }
        "readable", "writable", "seekable" -> method(name) { a, kw -> Args(name, emptyList(), 0, a, kw); check(); true }
        else -> PyObject.NO_ATTR
    }

    override fun enter(): Any? { check(); return this }
    override fun exit(type: Any?, value: Any?, traceback: Any?): Any? { closed = true; return false }

    companion object {
        val TYPE: BoaType = BoaType("BytesIO", { it is BoaBytesIO }, constructKw = { args, kwargs, _ ->
            val p = Args("BytesIO", listOf("initial_bytes"), 0, args, kwargs)
            val init = p["initial_bytes"]
            if (init != null && init !is BoaBytes) throw TypeError("a bytes-like object is required, not '${Py.typeName(init)}'")
            BoaBytesIO((init as BoaBytes?)?.data ?: ByteArray(0))
        })
    }
}

/** The `io` module: `open`, `StringIO`, `BytesIO`, `UnsupportedOperation`, the `SEEK_*` constants. */
internal object IoModule {
    fun attributes(): Map<String, Any?> = linkedMapOf(
        "open" to Open.OPEN,
        "StringIO" to BoaStringIO.TYPE,
        "BytesIO" to BoaBytesIO.TYPE,
        "TextIOWrapper" to BoaFile.TEXT_TYPE,
        "BufferedReader" to BoaFile.READER_TYPE,
        "BufferedWriter" to BoaFile.WRITER_TYPE,
        "BufferedRandom" to BoaFile.RANDOM_TYPE,
        "UnsupportedOperation" to Exceptions.UNSUPPORTED_OPERATION,
        "DEFAULT_BUFFER_SIZE" to BigInteger.valueOf(8192),
        "SEEK_SET" to BigInteger.ZERO,
        "SEEK_CUR" to BigInteger.ONE,
        "SEEK_END" to BigInteger.TWO,
    )
}
