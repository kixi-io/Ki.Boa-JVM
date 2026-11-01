package io.kixi.boa.expr

/**
 * Base class for all Boa runtime/parse errors.
 *
 * Messages are modeled on CPython's so that Boa "feels" like Python at the REPL,
 * e.g. `ZeroDivisionError: division by zero`. Every message that has a CPython
 * counterpart is byte-for-byte identical to CPython 3.12's.
 *
 * @param kind   the Python-style exception name (e.g. "SyntaxError")
 * @param detail the human-readable detail message
 * @param pos    optional 0-based column in the source line where the error occurred
 */
open class BoaError(
    val kind: String,
    val detail: String,
    val pos: Int = -1
) : RuntimeException("$kind: $detail") {

    /** Python-style single-line rendering, e.g. `ZeroDivisionError: division by zero`. */
    open fun render(): String = "$kind: $detail"

    /**
     * CPython's whole report: `Traceback (most recent call last):`, the
     * frames the error passed through with their source lines, and [render]'s
     * line last; chained exceptions first. [shownAs] turns a file's path into
     * what to print for it (a host may shorten it). See [Traceback].
     */
    fun renderTraceback(shownAs: (String) -> String = { it }): String = Traceback.render(this, shownAs)

    /** The frames the error has left, innermost first; null until the first. */
    private var trace: ArrayList<TraceEntry>? = null

    /** The frames this error passed through, outermost first, as a traceback lists them. */
    val frames: List<TraceEntry> get() = trace?.asReversed()?.toList() ?: emptyList()

    internal val traceSize: Int get() = trace?.size ?: 0

    internal fun traceAt(i: Int): TraceEntry? = trace?.getOrNull(i)

    /**
     * The frame whose entry was recorded last, so each frame is recorded once
     * as the error leaves it, at its innermost running statement.
     */
    internal var traceFrame: Any? = null

    internal fun addTrace(entry: TraceEntry) {
        (trace ?: ArrayList<TraceEntry>(4).also { trace = it }).add(entry)
    }

    /** Starts this error's frames with [earlier]'s (`raise e` again keeps where `e` has been). */
    internal fun continueTrace(earlier: BoaError) {
        val t = earlier.trace ?: return
        trace = ArrayList(t)
    }

    /**
     * For a SyntaxError: the file, line and source text of the mistake
     * ([TraceEntry.name] unused), when the code that parsed it knew them;
     * [column] is the 0-based column in that line.
     */
    var location: TraceEntry? = null
        internal set

    var column: Int = -1
        internal set

    /**
     * The Python exception object for this error, once something has needed
     * it (an `except` clause, a `with` block's `__exit__`); see
     * [Exceptions.instanceFor]. Cached so the same error is the same object
     * everywhere it is caught, as `except E as e: ... raise` requires.
     */
    internal var materialized: BoaInstance? = null
}

/** Raised for malformed input during lexing or parsing. */
open class SyntaxError : BoaError {
    constructor(detail: String, pos: Int = -1) : super("SyntaxError", detail, pos)
    protected constructor(kind: String, detail: String, pos: Int) : super(kind, detail, pos)
}

/**
 * Raised for inconsistent or missing indentation. A [SyntaxError] subclass that
 * renders as `IndentationError: ...`, matching CPython's hierarchy.
 */
class IndentationError(detail: String, pos: Int = -1) :
    SyntaxError("IndentationError", detail, pos)

/** Raised on division or modulo by zero, matching Python's messages. */
class ZeroDivisionError(detail: String) : BoaError("ZeroDivisionError", detail)

/** Raised when a name (variable or builtin) cannot be resolved. */
open class NameError : BoaError {
    constructor(detail: String, pos: Int = -1) : super("NameError", detail, pos)
    protected constructor(kind: String, detail: String, pos: Int) : super(kind, detail, pos)
}

/**
 * Raised when a local variable is read before assignment. A [NameError]
 * subclass rendering as `UnboundLocalError: ...`, matching CPython.
 */
class UnboundLocalError(detail: String, pos: Int = -1) :
    NameError("UnboundLocalError", detail, pos)

/** Raised when the call stack exceeds the recursion limit. */
class RecursionError(detail: String) : BoaError("RecursionError", detail)

/** Raised for operations on inappropriate types, matching Python's messages. */
class TypeError(detail: String, pos: Int = -1) : BoaError("TypeError", detail, pos)

/** Raised when an operation gets an argument of the right type but wrong value. */
class ValueError(detail: String) : BoaError("ValueError", detail)

/** Raised when a sequence subscript is out of range. */
class IndexError(detail: String) : BoaError("IndexError", detail)

/**
 * Raised when a dict key is missing. Python renders `KeyError` with the *repr*
 * of the key rather than a sentence, e.g. `KeyError: 'name'`, so [detail] is
 * the repr of [key]; [key] itself is the exception's `args[0]` when a script
 * catches it (`except KeyError as e: e.args[0]`).
 */
class KeyError(val key: Any?) : BoaError("KeyError", Py.repr(key))

/** Raised when a numeric result is too large to represent (e.g. int → float). */
class OverflowError(detail: String) : BoaError("OverflowError", detail)

/** Raised when attribute access fails (e.g. `print(x, file=5)` probing `.write`). */
class AttributeError(detail: String) : BoaError("AttributeError", detail)

/**
 * Raised by `next()` on an exhausted iterator. CPython renders a bare
 * `StopIteration` with no message, so [render] omits the `: detail` suffix
 * when the detail is empty.
 */
class StopIteration(detail: String = "") : BoaError("StopIteration", detail) {
    override fun render(): String = if (detail.isEmpty()) kind else super.render()
}

/**
 * Raised when an operation is valid Python but not yet supported by Boa
 * (e.g. results that would require complex numbers).
 */
class BoaUnsupported(detail: String) : BoaError("NotImplementedError", detail)

/** `ModuleNotFoundError` / `ImportError` from `import` (see [Modules]). */
class ImportError(kind: String, detail: String) : BoaError(kind, detail)

/**
 * A Python-level exception in flight: the [instance] a `raise` statement
 * raised (or that an `except` clause materialized from an interpreter
 * error and re-raised). Renders as CPython's last traceback line:
 * `AssayError: bad well`, or the bare class name when `str(e)` is empty.
 */
class BoaRaise(val instance: BoaInstance, pos: Int = -1) :
    BoaError(instance.cls.name, message(instance), pos) {
    init {
        materialized = instance
        // Raised again (`raise e`): its frames so far stay, as CPython's traceback keeps them.
        (instance.dict["__traceback__"] as? BoaTraceback)?.error?.let { continueTrace(it) }
        instance.dict["__traceback__"] = BoaTraceback(this)
    }

    override fun render(): String = if (detail.isEmpty()) kind else super.render()

    private companion object {
        /** `str(e)`, the class's own `__str__` included; CPython's text when that fails. */
        fun message(instance: BoaInstance): String =
            try { Py.str(instance) } catch (e: BoaError) { "<exception str() failed>" }
    }
}

/** A `RuntimeError` raised by the interpreter itself (`raise` with nothing to re-raise, `super()` misuse). */
class RuntimeError(detail: String) : BoaError("RuntimeError", detail)