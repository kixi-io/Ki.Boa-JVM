package io.kixi.boa

import io.kixi.boa.expr.Args
import io.kixi.boa.expr.BoaBoundMethod
import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.BoaType
import io.kixi.boa.expr.AttributeError
import io.kixi.boa.expr.Py
import io.kixi.boa.expr.TypeError
import java.util.concurrent.ConcurrentHashMap

/**
 * An object a host gives Boa scripts as a Python object with methods and
 * properties, such as LabNexus's `db` (`docs/BoaRevDB-design.md`). The host
 * declares what scripts may use, and Boa does the rest: attribute access,
 * calls with Python's argument binding and messages, `type()`, `repr()`.
 *
 * ```kotlin
 * class Counter : BoaHostObject("Counter") {
 *     private var n = 0L
 *     init {
 *         property("count") { n }
 *         method("add", "by?") { a -> n += (a["by"] as Long?) ?: 1; n }
 *     }
 * }
 * interpreter["counter"] = Counter()      // counter.add(by=2), counter.count
 * ```
 *
 * Methods receive Kotlin values ([Interop.toKotlin]: an int as a Long, a
 * dict as a map, a KD tag as the tag itself) and return Kotlin values, which
 * Boa converts back ([Interop.toBoa]). A method reports a script's mistake
 * by throwing one of Boa's errors ([io.kixi.boa.expr.TypeError],
 * [io.kixi.boa.expr.ValueError], [hostError] for a kind of the host's own);
 * any other exception propagates to the host.
 *
 * Boa never depends on what a host object is for: RevDB, for one, stays
 * entirely on the host's side.
 */
abstract class BoaHostObject(
    /** The type name scripts see: `type(db).__name__`, reprs and error messages. */
    val typeName: String
) {
    private sealed class Member
    private class Method(val params: List<String>, val required: Int, val keywords: Boolean, val body: (HostArgs) -> Any?) : Member()
    private class Property(val get: () -> Any?) : Member()

    private val members = LinkedHashMap<String, Member>()

    /** The names scripts can use, in the order they were declared. */
    val memberNames: Set<String> get() = members.keys

    /**
     * Declares method [name]. [params] are its parameters in order; one
     * ending in `?` is optional (its value is null, None, when not given).
     * With [keywords], any other keyword arguments are accepted and reach
     * the body as [HostArgs.keywords] (Python's `**kwargs`).
     */
    protected fun method(name: String, vararg params: String, keywords: Boolean = false, body: (HostArgs) -> Any?) {
        val names = params.map { it.removeSuffix("?") }
        val required = params.indexOfFirst { it.endsWith("?") }.let { if (it < 0) params.size else it }
        members[name] = Method(names, required, keywords, body)
    }

    /** Declares read-only property [name], read on every access. */
    protected fun property(name: String, get: () -> Any?) {
        members[name] = Property(get)
    }

    /** What `repr(obj)` and `str(obj)` show. */
    open fun repr(): String = "<$typeName object>"

    override fun toString(): String = repr()

    /** `obj.name` in a script: a property's value or a bound method (Boa values). */
    internal fun attribute(name: String): Any? = when (val m = members[name]) {
        is Property -> Interop.toBoa(m.get())
        is Method -> BoaBoundMethod(name, typeName, this) { _, args, kwargs, _ ->
            val named = if (m.keywords) kwargs.filterKeys { it in m.params } else kwargs
            val extra = if (m.keywords) kwargs.filterKeys { it !in m.params } else emptyMap()
            Interop.toBoa(m.body(HostArgs(m.params, Args(name, m.params, m.required, args, named), extra)))
        }
        null -> throw AttributeError("'$typeName' object has no attribute '$name'")
    }

    companion object {
        private val types = ConcurrentHashMap<String, BoaType>()

        /** The type object for host objects named [name], one per name, so `type(a) is type(b)` holds. */
        internal fun typeFor(name: String): BoaType =
            types.computeIfAbsent(name) { n -> BoaType(n, { it is BoaHostObject && it.typeName == n }) }

        /**
         * An exception of the host's own [kind] (`KQError`) with [message], as
         * scripts see it: `KQError: line 1, column 6: ...`, caught by
         * `except Exception` (the class is an `Exception` subclass).
         */
        @JvmStatic
        fun hostError(kind: String, message: String): BoaError = BoaError(kind, message)

        /**
         * The class of the host's errors of [kind], for a host to bind under
         * that name so scripts can catch them by it:
         * `interpreter["DeviceError"] = BoaHostObject.errorType("DeviceError")`
         * makes `except DeviceError as e:` take what [hostError] raised with
         * that kind. One class per kind, an `Exception` subclass, shared by
         * every interpreter.
         */
        @JvmStatic
        fun errorType(kind: String): Any = io.kixi.boa.expr.Exceptions.classFor(kind)
    }
}

/** The arguments of one call of a [BoaHostObject] method, bound by name, as Kotlin values. */
class HostArgs internal constructor(
    private val params: List<String>,
    private val bound: Args,
    /** Keyword arguments beyond the declared parameters (when the method takes them). */
    keywords: Map<String, Any?>
) {
    /** The extra keyword arguments, as Kotlin values. */
    val keywords: Map<String, Any?> = keywords.mapValues { Interop.toKotlin(it.value) }

    /** Parameter [name]'s value as Kotlin sees it, or null (None, or not given). */
    operator fun get(name: String): Any? {
        require(name in params) { "no parameter '$name'" }
        return Interop.toKotlin(bound[name])
    }

    /** Whether the script passed parameter [name]. */
    fun has(name: String): Boolean = bound.has(name)

    /** Parameter [name] as a str, with Python's TypeError when it is something else. */
    fun string(name: String): String {
        val v = bound[name]
        return v as? String ?: throw TypeError("argument '$name' must be str, not ${Py.typeName(v)}")
    }
}
