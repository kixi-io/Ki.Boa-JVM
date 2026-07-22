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
 * of the key rather than a sentence, e.g. `KeyError: 'name'` — [detail] must
 * therefore already be the repr of the missing key.
 */
class KeyError(detail: String) : BoaError("KeyError", detail)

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