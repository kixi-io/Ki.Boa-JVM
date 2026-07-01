package io.kixi.boa.expr

/**
 * Base class for all Boa runtime/parse errors.
 *
 * Messages are modeled on CPython's so that Boa "feels" like Python at the REPL,
 * e.g. `ZeroDivisionError: division by zero`.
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
    fun render(): String = "$kind: $detail"
}

/** Raised for malformed input during lexing or parsing. */
class SyntaxError(detail: String, pos: Int = -1) : BoaError("SyntaxError", detail, pos)

/** Raised on division or modulo by zero, matching Python's messages. */
class ZeroDivisionError(detail: String) : BoaError("ZeroDivisionError", detail)

/**
 * Raised when an operation is valid Python but not yet supported by Boa's basic
 * expression system (e.g. results that would require complex numbers).
 */
class BoaUnsupported(detail: String) : BoaError("NotImplementedError", detail)
