package io.kixi.boa.expr

import io.kixi.boa.Boa
import io.kixi.boa.Interpreter
import java.math.BigInteger

/**
 * Python's `sys` for one interpreter: what a script asks about the
 * interpreter running it. Boa reports CPython 3.12 compatibility
 * (`sys.version_info >= (3, 12)` holds) and says it is Boa
 * (`sys.implementation.name == 'boa'`, `sys.version` names Boa's version).
 *
 * - `argv`: [Interpreter.argv], copied into a list at import (empty unless the host sets it)
 * - `version`, `version_info`, `hexversion`, `implementation`
 * - `platform` (`'linux'`, `'darwin'`, `'win32'`), `byteorder`, `maxsize`, `float_info`
 * - `getrecursionlimit()`: the interpreter's limit on nested calls
 * - `exit(code=None)`: raises `SystemExit`, whose `code` is the argument
 * - `stdout` and `stderr`: text streams whose `write` goes where `print`
 *   goes ([Interpreter.printOut]), so `print(x, file=sys.stderr)` and
 *   `sys.stdout.write(...)` reach the host's output
 *
 * Documented deviations: `stderr` writes go to the same sink as `stdout`,
 * because a host gives Boa one output (LabNexus's Scripts pane); and
 * `sys.modules` and `sys.path` are not provided. The interpreter's loaded
 * modules and its import folders ([Interpreter.importPath]) follow Boa's own
 * rules (an empty import path means the working directory, built-in modules
 * cannot be shadowed), so a list or dict a script could change would not
 * mean what it means in CPython.
 */
internal object SysModule {

    /** The CPython release Boa reports compatibility with. */
    private val VERSION_INFO = listOf<Any?>(
        BigInteger.valueOf(3), BigInteger.valueOf(12), BigInteger.valueOf(3), "final", BigInteger.ZERO
    )

    private val VERSION_INFO_TYPE = StructSeqType("sys.version_info", listOf("major", "minor", "micro", "releaselevel", "serial"))

    private val FLOAT_INFO_TYPE = StructSeqType(
        "sys.float_info",
        listOf("max", "max_exp", "max_10_exp", "min", "min_exp", "min_10_exp", "dig", "mant_dig", "epsilon", "radix", "rounds")
    )

    private val HASH_INFO_TYPE = StructSeqType(
        "sys.hash_info",
        listOf("width", "modulus", "inf", "nan", "imag", "algorithm", "hash_bits", "seed_bits", "cutoff")
    )

    /** A Python int. */
    private fun int(n: Long): BigInteger = BigInteger.valueOf(n)

    /** `sys.platform`, as CPython spells the host operating system. */
    private val PLATFORM: String = System.getProperty("os.name").lowercase().let {
        when {
            it.startsWith("windows") -> "win32"
            it.startsWith("mac") || it.contains("darwin") -> "darwin"
            it.startsWith("linux") -> "linux"
            else -> it.replace(" ", "")
        }
    }

    /** The module's namespace for [interp]. */
    fun attributes(interp: Interpreter): Map<String, Any?> {
        val versionInfo = VERSION_INFO_TYPE.of(*VERSION_INFO.toTypedArray())
        val version = "3.12.3 (Boa ${Boa.VERSION})"
        return linkedMapOf(
            "argv" to interp.argv.toMutableList<Any?>(),
            "exc_info" to BoaCallable("exc_info", 0, 0) { _ ->
                val e = interp.currentException()
                if (e == null) BoaTuple(listOf(null, null, null))
                else Exceptions.instanceFor(e).let { BoaTuple(listOf(it.cls, it, it.dict["__traceback__"])) }
            },
            "exception" to BoaCallable("exception", 0, 0) { _ -> interp.currentException()?.let { Exceptions.instanceFor(it) } },
            "version" to version,
            "version_info" to versionInfo,
            "hexversion" to int(0x030C03F0),
            "implementation" to Namespace(
                linkedMapOf("name" to "boa", "cache_tag" to null, "version" to versionInfo, "hexversion" to int(0x030C03F0))
            ),
            "platform" to PLATFORM,
            "byteorder" to if (java.nio.ByteOrder.nativeOrder() == java.nio.ByteOrder.LITTLE_ENDIAN) "little" else "big",
            "maxsize" to int(Long.MAX_VALUE),
            "float_info" to FLOAT_INFO_TYPE.of(
                Double.MAX_VALUE, int(1024), int(308), java.lang.Double.MIN_NORMAL, int(-1021), int(-307),
                int(15), int(53), Math.ulp(1.0), int(2), int(1)
            ),
            // CPython's numeric hash parameters, which Boa's hash() of numbers follows (decimal needs them).
            "hash_info" to HASH_INFO_TYPE.of(
                int(64), int((1L shl 61) - 1), int(314159), int(0), int(1000003), "siphash13", int(64), int(128), int(0)
            ),
            "getrecursionlimit" to BoaCallable("getrecursionlimit", 0, 0) { int(Interpreter.RECURSION_LIMIT.toLong()) },
            "exit" to BoaCallable("exit", 0, -1) { a ->
                if (a.size > 1) throw TypeError("exit expected at most 1 argument, got ${a.size}")
                throw BoaRaise(systemExit(a.firstOrNull()))
            },
            "stdout" to StdStream("<stdout>", interp),
            "stderr" to StdStream("<stderr>", interp),
            "__stdout__" to StdStream("<stdout>", interp),
            "__stderr__" to StdStream("<stderr>", interp),
        )
    }

    /**
     * The `SystemExit` `sys.exit(code)` raises, as CPython builds it: no
     * arguments for None, the items of a tuple, else the one value; `code`
     * is None, the one argument, or the tuple.
     */
    internal fun systemExit(code: Any?): BoaInstance {
        val args = when (code) {
            null -> emptyList()
            is BoaTuple -> code.items
            else -> listOf(code)
        }
        val e = Exceptions.create(Exceptions.SYSTEM_EXIT, args)
        e.dict["code"] = if (args.size == 1) args[0] else if (args.isEmpty()) null else BoaTuple(args)
        return e
    }
}

/**
 * `sys.stdout` and `sys.stderr`: write-only text streams whose output goes
 * to the interpreter's `print` sink ([Interpreter.printOut]), read at each
 * write so a host's later redirection applies. `write` returns the number of
 * characters written, as a text file's does.
 */
internal class StdStream(private val streamName: String, private val interp: Interpreter) : PyObject {

    override val pyType: BoaType get() = TYPE

    override fun pyRepr(): String = "<_io.TextIOWrapper name='$streamName' mode='w' encoding='utf-8'>"

    override fun attr(name: String): Any? = when (name) {
        "name" -> streamName
        "mode" -> "w"
        "encoding" -> "utf-8"
        "closed" -> false
        "write" -> method(name) { a, kw ->
            if (kw.isNotEmpty()) throw TypeError("write() takes no keyword arguments")
            if (a.size != 1) throw TypeError("write() takes exactly one argument (${a.size} given)")
            val s = a[0] as? String ?: throw TypeError("write() argument must be str, not ${Py.typeName(a[0])}")
            interp.printOut(s)
            BigInteger.valueOf(Str.len(s).toLong())
        }
        "writelines" -> method(name) { a, kw ->
            if (kw.isNotEmpty() || a.size != 1) throw TypeError("writelines() takes exactly one argument (${a.size} given)")
            for (line in Py.iterator(a[0])) {
                interp.printOut(line as? String ?: throw TypeError("write() argument must be str, not ${Py.typeName(line)}"))
            }
            null
        }
        "flush" -> method(name) { a, _ ->
            if (a.isNotEmpty()) throw TypeError("flush() takes no arguments (${a.size} given)")
            null
        }
        "isatty", "readable", "seekable" -> method(name) { a, _ ->
            if (a.isNotEmpty()) throw TypeError("$name() takes no arguments (${a.size} given)")
            false
        }
        "writable" -> method(name) { a, _ ->
            if (a.isNotEmpty()) throw TypeError("writable() takes no arguments (${a.size} given)")
            true
        }
        else -> PyObject.NO_ATTR
    }

    companion object {
        val TYPE = BoaType("_io.TextIOWrapper", { it is StdStream })
    }
}

/**
 * A read-only bag of named values, as CPython's `types.SimpleNamespace`
 * prints: `namespace(name='boa', ...)`. Used for `sys.implementation`.
 */
internal class Namespace(private val values: LinkedHashMap<String, Any?>) : PyObject {

    override val pyType: BoaType get() = TYPE

    override fun pyRepr(): String =
        values.entries.joinToString(", ", "namespace(", ")") { "${it.key}=${Py.repr(it.value)}" }

    override fun attr(name: String): Any? = if (values.containsKey(name)) values[name] else PyObject.NO_ATTR

    companion object {
        val TYPE = BoaType("types.SimpleNamespace", { it is Namespace })
    }
}
