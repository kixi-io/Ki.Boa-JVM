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
        (args[0] as BoaInstance).dict["args"] = BoaTuple(args.drop(1))
        null
    }

    private fun define(name: String, vararg bases: BoaClass): BoaClass {
        val dict = LinkedHashMap<String, Any?>()
        if (bases.isEmpty()) dict["__init__"] = INIT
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

    /** Every built-in exception by name, plus Python 3's aliases of `OSError`. */
    val builtins: Map<String, BoaClass> =
        LinkedHashMap(table).apply { put("IOError", OS_ERROR); put("EnvironmentError", OS_ERROR) }

    private val builtinClasses: Set<BoaClass> = table.values.toSet()

    /** True for one of the shared built-in exception classes (immutable from scripts). */
    fun isBuiltin(v: Any?): Boolean = v is BoaClass && v in builtinClasses

    fun isExceptionClass(v: Any?): Boolean = v is BoaClass && v.isSubclassOf(BASE_EXCEPTION)

    fun isException(v: Any?): Boolean = v is BoaInstance && v.cls.isSubclassOf(BASE_EXCEPTION)

    // ── instances ───────────────────────────────────────────────────────────

    /**
     * Gives a new exception instance CPython's per-instance state: `args`
     * (as `BaseException.__new__` sets it), `__cause__`, `__context__`,
     * `__suppress_context__`.
     */
    fun prepare(instance: BoaInstance, args: List<Any?>) {
        instance.dict["args"] = BoaTuple(args)
        instance.dict["__cause__"] = null
        instance.dict["__context__"] = null
        instance.dict["__suppress_context__"] = false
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
    ).also { e.materialized = it }

    /** The class an interpreter error's kind names; an unknown kind becomes an `Exception` subclass. */
    private fun classFor(kind: String): BoaClass =
        table[kind] ?: synchronized(table) { table.getOrPut(kind) { BoaClass(kind, listOf(EXCEPTION), LinkedHashMap()) } }

    private fun args(e: BoaInstance): List<Any?> = (e.dict["args"] as? BoaTuple)?.items ?: emptyList()

    /** `str(e)`: empty, the one argument's `str` (a `KeyError`'s repr), or the tuple's repr. */
    fun str(e: BoaInstance): String {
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
