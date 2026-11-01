package io.kixi.boa.expr

/**
 * One frame of a traceback: the statement that was running in a frame when
 * an error left it. [file] is the script's or module's path as Boa was given
 * it (`<string>` for code without a file), [line] is 1-based, [name] is the
 * function's name (`<module>` at the top of a file, the class's name in a
 * class body), and [text] is the source line, when Boa has the source.
 */
data class TraceEntry(val file: String, val line: Int, val name: String, val text: String?)

/**
 * CPython's tracebacks for Boa errors.
 *
 * An error records a [TraceEntry] in each frame it leaves (the interpreter's
 * statement loop does, `Interpreter.noteFrame`), innermost first, so a
 * traceback is the entries reversed. [render] writes CPython 3.12's layout:
 *
 * ```
 * Traceback (most recent call last):
 *   File "stats.boa", line 8, in <module>
 *     report([[1, 2], []])
 *   File "stats.boa", line 2, in mean
 *     return sum(xs) / len(xs)
 * ZeroDivisionError: division by zero
 * ```
 *
 * with the exception's cause or context first, as CPython chains them, a
 * frame repeated more than three times in a row folded into
 * `[Previous line repeated N more times]`, and a SyntaxError's own
 * file, line and caret. Boa does not draw CPython 3.11's `^^^^` markers
 * under the failing part of a line (documented deviation).
 *
 * Scripts see the frames as `e.__traceback__` ([BoaTraceback]), which
 * `traceback.format_exc()` and `logging.exception` read.
 */
object Traceback {

    private const val CAUSE = "\nThe above exception was the direct cause of the following exception:\n\n"
    private const val CONTEXT = "\nDuring handling of the above exception, another exception occurred:\n\n"

    /** [e]'s full report, its chained exceptions first; [shownAs] turns a file into what to print for it. */
    fun render(e: BoaError, shownAs: (String) -> String = { it }): String {
        val sb = StringBuilder()
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        seen.add(e.materialized ?: e)
        chained(e.materialized, sb, seen, shownAs)
        body(e, sb, shownAs)
        return sb.toString().trimEnd('\n')
    }

    /** What [inst] was caused by, or raised while handling, rendered ahead of it. */
    private fun chained(inst: BoaInstance?, sb: StringBuilder, seen: MutableSet<Any>, shownAs: (String) -> String) {
        if (inst == null) return
        val cause = inst.dict["__cause__"] as? BoaInstance
        val context = inst.dict["__context__"] as? BoaInstance
        val (next, message) = when {
            cause != null -> cause to CAUSE
            context != null && !Py.truthy(inst.dict["__suppress_context__"]) -> context to CONTEXT
            else -> return
        }
        if (!seen.add(next)) return
        chained(next, sb, seen, shownAs)
        val error = (next.dict["__traceback__"] as? BoaTraceback)?.error
        if (error != null) body(error, sb, shownAs)
        else {
            sb.append(lastLine(next)).append('\n')
            notes(next, sb)
        }
        sb.append(message)
    }

    private fun body(e: BoaError, sb: StringBuilder, shownAs: (String) -> String) {
        val frames = e.frames
        if (frames.isNotEmpty()) {
            sb.append("Traceback (most recent call last):\n")
            appendFrames(frames, sb, shownAs)
        }
        e.location?.let { loc ->
            sb.append("  File \"").append(shownAs(loc.file)).append("\", line ").append(loc.line).append('\n')
            val text = loc.text
            if (!text.isNullOrBlank()) {
                val stripped = text.trimStart()
                sb.append("    ").append(stripped.trimEnd()).append('\n')
                val col = e.column - (text.length - stripped.length)
                if (col >= 0 && col <= stripped.length) sb.append("    ").append(" ".repeat(col)).append("^\n")
            }
        }
        sb.append(e.materialized?.let { lastLine(it) } ?: e.render()).append('\n')
        notes(e.materialized, sb)
    }

    /** The notes `add_note` gave [inst], each on its own line after the exception, as CPython prints them. */
    private fun notes(inst: BoaInstance?, sb: StringBuilder) {
        val notes = inst?.dict?.get("__notes__") as? List<*> ?: return
        for (n in notes) sb.append(if (n is String) n else Py.str(n)).append('\n')
    }

    /** The frames, outermost first, folding a run of one frame as CPython does. */
    fun appendFrames(frames: List<TraceEntry>, sb: StringBuilder, shownAs: (String) -> String = { it }) {
        var last: TraceEntry? = null
        var count = 0
        fun flushRepeats() {
            if (count > 3) {
                val more = count - 3
                sb.append("  [Previous line repeated ").append(more).append(" more time").append(if (more == 1) "" else "s").append("]\n")
            }
        }
        for (f in frames) {
            if (f == last) {
                count++
                if (count > 3) continue
            } else {
                flushRepeats()
                last = f
                count = 1
            }
            sb.append("  File \"").append(shownAs(f.file)).append("\", line ").append(f.line)
                .append(", in ").append(f.name).append('\n')
            val text = f.text?.trim()
            if (!text.isNullOrEmpty()) sb.append("    ").append(text).append('\n')
        }
        flushRepeats()
    }

    /** CPython's last line for an exception object: `module.Class: message`, or the bare name. */
    fun lastLine(inst: BoaInstance): String {
        val cls = inst.cls
        val module = (cls.module ?: cls.dict["__module__"] as? String)?.takeIf { it != "__main__" && it != "builtins" }
        val name = if (module != null) "$module.${cls.name}" else cls.name
        val text = try { Py.str(inst) } catch (e: BoaError) { "<exception str() failed>" }
        return if (text.isEmpty()) name else "$name: $text"
    }
}

/**
 * A traceback as scripts see it, `e.__traceback__` and `sys.exc_info()[2]`:
 * CPython's `traceback` object over one of [error]'s frames, the outermost
 * by default, with `tb_next` going inward. Live: a frame the error leaves
 * later is in it too, as CPython's chain grows while it propagates.
 * `tb_frame` is a small frame object with `f_code.co_name`,
 * `f_code.co_filename` and `f_lineno`.
 */
class BoaTraceback internal constructor(internal val error: BoaError, private val index: Int = -1) : PyObject {
    override val pyType: BoaType get() = TYPE

    /** The frame this object stands for, innermost-first index into the error's entries. */
    private val at: Int get() = if (index >= 0) index else error.traceSize - 1

    private val entry: TraceEntry? get() = error.traceAt(at)

    override fun attr(name: String): Any? = when (name) {
        "tb_lineno" -> entry?.line?.toBigInteger()
        "tb_next" -> if (at > 0) BoaTraceback(error, at - 1) else null
        "tb_frame" -> entry?.let { BoaFrame(it) }
        "tb_lasti" -> java.math.BigInteger.ZERO
        "_boa_line" -> entry?.text
        else -> PyObject.NO_ATTR
    }

    override fun pyRepr(): String = "<traceback object at 0x${Integer.toHexString(System.identityHashCode(this))}>"

    companion object {
        val TYPE = BoaType("traceback", { it is BoaTraceback }, null) { _, _, _ ->
            throw TypeError("cannot create 'traceback' instances")
        }
    }
}

/** A traceback's `tb_frame`: where in which function, as far as Boa keeps it. */
internal class BoaFrame(private val entry: TraceEntry) : PyObject {
    override val pyType: BoaType get() = TYPE

    override fun attr(name: String): Any? = when (name) {
        "f_code" -> BoaCode(entry)
        "f_lineno" -> entry.line.toBigInteger()
        else -> PyObject.NO_ATTR
    }

    override fun pyRepr(): String =
        "<frame at 0x${Integer.toHexString(System.identityHashCode(this))}, file '${entry.file}', line ${entry.line}, code ${entry.name}>"

    companion object {
        val TYPE = BoaType("frame", { it is BoaFrame }, null) { _, _, _ ->
            throw TypeError("cannot create 'frame' instances")
        }
    }
}

/** A frame's `f_code`: the function's name and file. */
internal class BoaCode(private val entry: TraceEntry) : PyObject {
    override val pyType: BoaType get() = TYPE

    override fun attr(name: String): Any? = when (name) {
        "co_name", "co_qualname" -> entry.name
        "co_filename" -> entry.file
        else -> PyObject.NO_ATTR
    }

    override fun pyRepr(): String = "<code object ${entry.name}, file \"${entry.file}\">"

    companion object {
        val TYPE = BoaType("code", { it is BoaCode }, null) { _, _, _ ->
            throw TypeError("cannot create 'code' instances")
        }
    }
}
