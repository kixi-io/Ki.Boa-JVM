package io.kixi.boa.expr

/**
 * Python's built-in exceptions as classes (`docs/BoaFoundations-design.md`
 * section 1): real [BoaClass]es in CPython's hierarchy, so `except
 * ArithmeticError` catches a `ZeroDivisionError`, user exceptions are
 * ordinary subclasses (`class AssayError(ValueError): pass`), and
 * `isinstance`, MRO and `issubclass` need nothing new.
 *
 * Like [BoaClass.OBJECT] these classes are JVM-wide singletons, shared by
 * every interpreter, so their namespaces are immutable from scripts
 * (`Methods.setAttr` refuses writes, as CPython does for built-in types).
 *
 * An exception *in flight* is a Kotlin [BoaError]. A `raise` statement
 * throws a [BoaRaise] carrying the instance; the interpreter's own errors
 * (`1 / 0`) are plain [BoaError]s whose instance [instanceFor] creates
 * only when an `except` clause needs it, so code that never catches pays
 * nothing.
 */
object Exceptions {

    private val table = LinkedHashMap<String, BoaClass>()

    /**
     * `BaseException.__init__(self, *args)`: stores `args`. (The instance
     * already holds the call's args, set at creation as CPython's
     * `BaseException.__new__` does, so a subclass `__init__` that never calls
     * up still has them.)
     */
    private val INIT = BoaCallable("__init__", 1, -1) { args ->
        setArgs(args[0] as BoaInstance, args.drop(1))
        null
    }

    /** `BaseException.__str__` and `__repr__`, so `super().__str__()` in a subclass reaches them. */
    private val STR = BoaCallable("__str__", 1, 1) { args -> str(args[0] as BoaInstance) }
    private val REPR = BoaCallable("__repr__", 1, 1) { args -> repr(args[0] as BoaInstance) }

    /** `e.with_traceback(tb)`: sets `__traceback__` and returns `e`, so `raise e.with_traceback(tb)` continues `tb`. */
    private val WITH_TRACEBACK = BoaCallable("with_traceback", 2, 2) { args ->
        val tb = args[1]
        if (tb != null && tb !is BoaTraceback) throw TypeError("__traceback__ must be a traceback or None")
        (args[0] as BoaInstance).dict["__traceback__"] = tb
        args[0]
    }

    /** `e.add_note(note)`: appends to `__notes__`, which a traceback prints after the exception. */
    private val ADD_NOTE = BoaCallable("add_note", 2, 2) { args ->
        val note = args[1] as? String ?: throw TypeError("note must be a str, not '${Py.typeName(args[1])}'")
        val inst = args[0] as BoaInstance
        val notes = inst.dict["__notes__"]
        when (notes) {
            null -> inst.dict["__notes__"] = arrayListOf<Any?>(note)
            is MutableList<*> -> @Suppress("UNCHECKED_CAST") (notes as MutableList<Any?>).add(note)
            else -> throw TypeError("Cannot add note: __notes__ is not a list")
        }
        null
    }

    private fun define(name: String, vararg bases: BoaClass): BoaClass {
        val dict = LinkedHashMap<String, Any?>()
        if (bases.isEmpty()) {
            dict["__init__"] = INIT
            dict["__str__"] = STR
            dict["__repr__"] = REPR
            dict["with_traceback"] = WITH_TRACEBACK
            dict["add_note"] = ADD_NOTE
        }
        val cls = BoaClass(name, if (bases.isEmpty()) listOf(BoaClass.OBJECT) else bases.toList(), dict)
        table[name] = cls
        return cls
    }

    // ── the hierarchy (CPython 3.12, Warning and exception groups omitted) ──

    val BASE_EXCEPTION = define("BaseException")
    val SYSTEM_EXIT = define("SystemExit", BASE_EXCEPTION)
    val KEYBOARD_INTERRUPT = define("KeyboardInterrupt", BASE_EXCEPTION)
    val GENERATOR_EXIT = define("GeneratorExit", BASE_EXCEPTION)
    val EXCEPTION = define("Exception", BASE_EXCEPTION)

    val ARITHMETIC_ERROR = define("ArithmeticError", EXCEPTION)
    val FLOATING_POINT_ERROR = define("FloatingPointError", ARITHMETIC_ERROR)
    val OVERFLOW_ERROR = define("OverflowError", ARITHMETIC_ERROR)
    val ZERO_DIVISION_ERROR = define("ZeroDivisionError", ARITHMETIC_ERROR)
    val ASSERTION_ERROR = define("AssertionError", EXCEPTION)
    val ATTRIBUTE_ERROR = define("AttributeError", EXCEPTION)
    val BUFFER_ERROR = define("BufferError", EXCEPTION)
    val EOF_ERROR = define("EOFError", EXCEPTION)
    val IMPORT_ERROR = define("ImportError", EXCEPTION)
    val MODULE_NOT_FOUND_ERROR = define("ModuleNotFoundError", IMPORT_ERROR)
    val LOOKUP_ERROR = define("LookupError", EXCEPTION)
    val INDEX_ERROR = define("IndexError", LOOKUP_ERROR)
    val KEY_ERROR = define("KeyError", LOOKUP_ERROR)
    val MEMORY_ERROR = define("MemoryError", EXCEPTION)
    val NAME_ERROR = define("NameError", EXCEPTION)
    val UNBOUND_LOCAL_ERROR = define("UnboundLocalError", NAME_ERROR)
    val OS_ERROR = define("OSError", EXCEPTION)
    val FILE_EXISTS_ERROR = define("FileExistsError", OS_ERROR)
    val FILE_NOT_FOUND_ERROR = define("FileNotFoundError", OS_ERROR)
    val IS_A_DIRECTORY_ERROR = define("IsADirectoryError", OS_ERROR)
    val NOT_A_DIRECTORY_ERROR = define("NotADirectoryError", OS_ERROR)
    val PERMISSION_ERROR = define("PermissionError", OS_ERROR)
    val TIMEOUT_ERROR = define("TimeoutError", OS_ERROR)
    val RUNTIME_ERROR = define("RuntimeError", EXCEPTION)
    val NOT_IMPLEMENTED_ERROR = define("NotImplementedError", RUNTIME_ERROR)
    val RECURSION_ERROR = define("RecursionError", RUNTIME_ERROR)
    val STOP_ITERATION = define("StopIteration", EXCEPTION)
    val SYNTAX_ERROR = define("SyntaxError", EXCEPTION)
    val INDENTATION_ERROR = define("IndentationError", SYNTAX_ERROR)
    val TAB_ERROR = define("TabError", INDENTATION_ERROR)
    val SYSTEM_ERROR = define("SystemError", EXCEPTION)
    val TYPE_ERROR = define("TypeError", EXCEPTION)
    val VALUE_ERROR = define("ValueError", EXCEPTION)
    val UNICODE_ERROR = define("UnicodeError", VALUE_ERROR)
    val UNICODE_DECODE_ERROR = define("UnicodeDecodeError", UNICODE_ERROR)
    val UNICODE_ENCODE_ERROR = define("UnicodeEncodeError", UNICODE_ERROR)
    // The warning categories (`warnings.warn(message, DeprecationWarning)`).
    val WARNING = define("Warning", EXCEPTION)
    val USER_WARNING = define("UserWarning", WARNING)
    val DEPRECATION_WARNING = define("DeprecationWarning", WARNING)
    val PENDING_DEPRECATION_WARNING = define("PendingDeprecationWarning", WARNING)
    val RUNTIME_WARNING = define("RuntimeWarning", WARNING)
    val SYNTAX_WARNING = define("SyntaxWarning", WARNING)
    val FUTURE_WARNING = define("FutureWarning", WARNING)
    val IMPORT_WARNING = define("ImportWarning", WARNING)
    val UNICODE_WARNING = define("UnicodeWarning", WARNING)
    val BYTES_WARNING = define("BytesWarning", WARNING)
    val RESOURCE_WARNING = define("ResourceWarning", WARNING)
    val ENCODING_WARNING = define("EncodingWarning", WARNING)

    /** Every built-in exception by name, plus Python 3's aliases of `OSError`. */
    val builtins: Map<String, BoaClass> =
        LinkedHashMap(table).apply { put("IOError", OS_ERROR); put("EnvironmentError", OS_ERROR) }

    /** `io.UnsupportedOperation`: an OSError and a ValueError, reached through `io`, not a builtin name. */
    val UNSUPPORTED_OPERATION = BoaClass("UnsupportedOperation", listOf(OS_ERROR, VALUE_ERROR), LinkedHashMap(), module = "io")

    /** Exception classes the interpreter raises by kind that are not builtin names. */
    private val modular: Map<String, BoaClass> = mapOf("UnsupportedOperation" to UNSUPPORTED_OPERATION)

    private val builtinClasses: Set<BoaClass> = table.values.toSet() + modular.values

    /** The classes built-in modules define in Kotlin ([moduleClass]): `re.error`, `json.JSONDecodeError`, ... */
    private val moduleClasses: MutableSet<BoaClass> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * Makes [cls], a class a built-in module defines in Kotlin (`re.error`,
     * `json.JSONEncoder`), one of the shared built-in classes: immutable from
     * scripts, with the Kotlin methods in its dict (`__init__`) bound to an
     * instance as the built-in exceptions' are, so a script's subclass can
     * call `super().__init__(...)`. Returns [cls].
     */
    fun moduleClass(cls: BoaClass): BoaClass {
        moduleClasses.add(cls)
        return cls
    }

    /** True for one of the shared built-in classes (immutable from scripts). */
    fun isBuiltin(v: Any?): Boolean = v is BoaClass && (v in builtinClasses || v in moduleClasses)

    fun isExceptionClass(v: Any?): Boolean = v is BoaClass && v.isSubclassOf(BASE_EXCEPTION)

    fun isException(v: Any?): Boolean = v is BoaInstance && v.cls.isSubclassOf(BASE_EXCEPTION)

    // ── instances ───────────────────────────────────────────────────────────

    /**
     * Gives a new exception instance CPython's per-instance state: `args`
     * (as `BaseException.__new__` sets it), `__cause__`, `__context__`,
     * `__suppress_context__`.
     */
    fun prepare(instance: BoaInstance, args: List<Any?>) {
        instance.dict["__cause__"] = null
        instance.dict["__context__"] = null
        instance.dict["__suppress_context__"] = false
        instance.dict["__traceback__"] = null
        setArgs(instance, args)
    }

    /** `args`, and for an OSError its `errno`, `strerror` and `filename`. */
    private fun setArgs(instance: BoaInstance, args: List<Any?>) {
        instance.dict["args"] = BoaTuple(args)
        // CPython's StopIteration carries `value`: a generator's return value, else None.
        if (instance.cls.isSubclassOf(STOP_ITERATION)) instance.dict["value"] = args.firstOrNull()
        if (instance.cls.isSubclassOf(OS_ERROR)) {
            // CPython's OSError: (errno, strerror[, filename]) fill the
            // attributes, and args keep only the first two.
            val full = args.size in 2..5
            instance.dict["errno"] = if (full) args[0] else null
            instance.dict["strerror"] = if (full) args[1] else null
            instance.dict["filename"] = if (full) args.getOrNull(2) else null
            if (full && args.size > 2) instance.dict["args"] = BoaTuple(args.subList(0, 2))
        }
    }

    /** CPython's errno to OSError subclass mapping (`OSError(2, 'x')` is a FileNotFoundError). */
    fun osErrorClassFor(errno: Any?): BoaClass = when (Py.asBigInt(errno)?.toInt()) {
        1, 13 -> PERMISSION_ERROR
        2 -> FILE_NOT_FOUND_ERROR
        17 -> FILE_EXISTS_ERROR
        20 -> NOT_A_DIRECTORY_ERROR
        21 -> IS_A_DIRECTORY_ERROR
        60, 110 -> TIMEOUT_ERROR
        else -> OS_ERROR
    }

    /** An OSError of the class [errno] names: `[Errno 2] No such file or directory: 'x.txt'`. */
    fun osError(errno: Int, strerror: String, filename: String?): BoaRaise {
        val code = java.math.BigInteger.valueOf(errno.toLong())
        return BoaRaise(create(osErrorClassFor(code), listOfNotNull(code, strerror, filename)))
    }

    /** A fresh instance of [cls] with [args], without running any `__init__`. */
    fun create(cls: BoaClass, args: List<Any?>): BoaInstance =
        BoaInstance(cls).also { prepare(it, args) }

    /**
     * The exception instance for an error in flight: a raised instance as
     * itself; an interpreter error as an instance of the class its kind
     * names, `args` holding its message (a `KeyError`'s holding the key).
     */
    fun instanceFor(e: BoaError): BoaInstance = e.materialized ?: create(
        classFor(e.kind),
        when {
            e is KeyError -> listOf(e.key)
            e.detail.isEmpty() -> emptyList()
            else -> listOf(e.detail)
        }
    ).also {
        e.materialized = it
        it.dict["__traceback__"] = BoaTraceback(e)
        if (e is SyntaxError) {
            // CPython's SyntaxError attributes; Boa knows where only when the parse was located.
            val loc = e.location
            it.dict["msg"] = e.detail
            it.dict["filename"] = loc?.file
            it.dict["lineno"] = loc?.line?.toBigInteger()
            it.dict["offset"] = if (loc != null && e.column >= 0) (e.column + 1).toBigInteger() else null
            it.dict["text"] = loc?.text?.let { t -> t + "\n" }
            it.dict["end_lineno"] = null
            it.dict["end_offset"] = null
        }
    }

    /** The class an interpreter error's kind names; an unknown kind becomes an `Exception` subclass. */
    internal fun classFor(kind: String): BoaClass =
        table[kind] ?: modular[kind] ?: synchronized(table) { table.getOrPut(kind) { BoaClass(kind, listOf(EXCEPTION), LinkedHashMap()) } }

    private fun args(e: BoaInstance): List<Any?> = (e.dict["args"] as? BoaTuple)?.items ?: emptyList()

    /** `str(e)`: empty, the one argument's `str` (a `KeyError`'s repr), or the tuple's repr. */
    fun str(e: BoaInstance): String {
        if (e.cls.isSubclassOf(OS_ERROR) && e.dict["errno"] != null && e.dict["strerror"] != null) {
            val head = "[Errno ${Py.str(e.dict["errno"])}] ${Py.str(e.dict["strerror"])}"
            return e.dict["filename"]?.let { "$head: ${Py.repr(it)}" } ?: head
        }
        val a = args(e)
        return when (a.size) {
            0 -> ""
            1 -> if (e.cls.isSubclassOf(KEY_ERROR)) Py.repr(a[0]) else Py.str(a[0])
            else -> Py.repr(BoaTuple(a))
        }
    }

    /** `repr(e)`: `ValueError('x')`, `ValueError()`, `ValueError('a', 1)`. */
    fun repr(e: BoaInstance): String = e.cls.name + "(" + args(e).joinToString(", ") { Py.repr(it) } + ")"

    // ── raise and except ────────────────────────────────────────────────────

    /**
     * What `raise v` raises: an exception instance as itself, an exception
     * class instantiated with no arguments ([instantiate] runs its
     * `__init__`); anything else is CPython's TypeError.
     */
    fun raisable(v: Any?, instantiate: (BoaClass) -> Any?): BoaInstance = when {
        isException(v) -> v as BoaInstance
        isExceptionClass(v) -> {
            val made = instantiate(v as BoaClass)
            if (!isException(made)) throw TypeError(
                "calling ${Py.repr(v)} should have returned an instance of BaseException, not ${Py.typeName(made)}"
            )
            made as BoaInstance
        }
        else -> throw TypeError("exceptions must derive from BaseException")
    }

    /** Whether `except handled:` catches [instance]; [handled] is a class or a tuple of them. */
    fun matches(instance: BoaInstance, handled: Any?): Boolean = when {
        isExceptionClass(handled) -> instance.cls.isSubclassOf(handled as BoaClass)
        handled is BoaTuple -> handled.items.any { matches(instance, it) }
        else -> throw TypeError("catching classes that do not inherit from BaseException is not allowed")
    }
}

/**
 * A native object usable in a `with` statement — what `__enter__` and
 * `__exit__` are for a user class. [exit] receives the exception's class,
 * the instance and the traceback (always None in Boa), all null on a normal
 * exit, and returns a value whose truth suppresses the exception.
 */
interface BoaContextManager {
    fun enter(): Any?
    fun exit(type: Any?, value: Any?, traceback: Any?): Any?
}
