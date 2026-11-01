package io.kixi.boa.expr

import java.math.BigInteger

/**
 * A Boa value implemented in Kotlin that carries its own Python behavior:
 * `bytes`, file objects, `io.StringIO` / `BytesIO`, `pathlib.Path`
 * (`docs/BoaIO-design.md`). The value protocol in `Py`, `Methods` and
 * `Builtins` asks the object instead of growing a branch per type, so each
 * type's behavior stays in one class. The defaults are an `object`'s:
 * identity equality and hash, unordered, true, not iterable, no length.
 */
internal interface PyObject {

    /** The type object: what `type(x)` returns and `isinstance` checks. */
    val pyType: BoaType

    /**
     * The type's name in error messages, CPython's `tp_name`: the type's
     * name, or with its module for a type written in C (`collections.deque`).
     */
    val tpName: String get() = pyType.name

    /** `x.name`: a data attribute's value or a bound method, or [NO_ATTR]. */
    fun attr(name: String): Any? = NO_ATTR

    fun pyRepr(): String

    fun pyStr(): String = pyRepr()

    fun pyEq(other: Any?): Boolean = this === other

    fun pyHash(): Int = System.identityHashCode(this)

    /** `<`-style order against [other], or null when the two don't order. */
    fun pyCompare(other: Any?): Int? = null

    fun pyBool(): Boolean = pyLen()?.let { it.signum() != 0 } ?: true

    fun pyLen(): BigInteger? = null

    /** `iter(x)`, or null when the type is not iterable. */
    fun pyIter(): Iterator<Any?>? = null

    /** `item in x`, or null to fall back to iteration. */
    fun pyContains(item: Any?): Boolean? = null

    /** `x[index]`, or [NO_ATTR] when the type is not subscriptable. */
    fun pyGetItem(index: Any?): Any? = NO_ATTR

    /** `x[index] = value`; false when the type does not support item assignment. */
    fun pySetItem(index: Any?, value: Any?): Boolean = false

    /** `del x[index]`; false when the type does not support item deletion. */
    fun pyDelItem(index: Any?): Boolean = false

    /** `x.name = value`; false when the type has no attribute of that name to set. */
    fun pySetAttr(name: String, value: Any?): Boolean = false

    /**
     * `format(x, spec)` and an f-string field (`f"{when:%Y-%m-%d}"`): the
     * type's own `__format__`, or null when it has none (the general rules apply).
     */
    fun pyFormat(spec: String): String? = null

    /**
     * `x op other` by this type's own operator (`Counter + Counter`, `deque * 2`),
     * or [NO_ATTR] when it has none for [other], CPython's NotImplemented.
     * [reflected] when this object is the right operand (`__radd__`).
     */
    fun pyBinary(op: TokenType, other: Any?, reflected: Boolean): Any? = NO_ATTR

    /** `x op= other` in place (`deque += iterable`, `Counter |= c`), or [NO_ATTR] for the binary operator. */
    fun pyInPlace(op: TokenType, other: Any?): Any? = NO_ATTR

    /** `-x`, `+x`, `~x`, or [NO_ATTR] when the type has no such operator. */
    fun pyUnary(op: TokenType): Any? = NO_ATTR

    /**
     * An ordering comparison (`<`, `<=`, `>`, `>=`) with [other] by this type's
     * own rule, which may be a partial order (Counter's inclusion), or [NO_ATTR]
     * for the general rules ([pyCompare]).
     */
    fun pyRichCompare(op: CmpOp, other: Any?): Any? = NO_ATTR

    /** `reversed(x)`, or null when the type is not reversible. */
    fun pyReversed(): Any? = null

    /** A method of this object: [name] bound to it, with keyword arguments. */
    fun method(name: String, body: (List<Any?>, Map<String, Any?>) -> Any?): BoaBoundMethod =
        BoaBoundMethod(name, tpName, this) { _, args, kwargs, _ -> body(args, kwargs) }

    companion object {
        val NO_ATTR = Any()

        /**
         * `l op r` by the operands' own Kotlin operators ([pyBinary]): the left
         * operand's, then the right operand's reflected one; [NO_ATTR] when
         * neither has one for the other operand.
         */
        fun binary(op: TokenType, l: Any?, r: Any?): Any? {
            if (l is PyObject) {
                val v = l.pyBinary(op, r, reflected = false)
                if (v !== NO_ATTR) return v
            }
            if (r is PyObject && r !== l) {
                val v = r.pyBinary(op, l, reflected = true)
                if (v !== NO_ATTR) return v
            }
            return NO_ATTR
        }
    }
}

/** A native object that is its own iterator (a file): `next(x)` and `for` call [pyNext]. */
internal interface PyIterator : PyObject {
    /** The next item, or [EXHAUSTED]. */
    fun pyNext(): Any?

    override fun pyIter(): Iterator<Any?> = object : Iterator<Any?> {
        private var pending: Any? = EXHAUSTED
        override fun hasNext(): Boolean {
            if (pending === EXHAUSTED) pending = pyNext()
            return pending !== EXHAUSTED
        }
        override fun next(): Any? {
            if (!hasNext()) throw NoSuchElementException()
            return pending.also { pending = EXHAUSTED }
        }
    }

    companion object {
        val EXHAUSTED = Any()
    }
}

/**
 * Binds a builtin's arguments the way CPython's argument clinic does, with
 * its messages: [params] in order, the first [required] of them required;
 * the rest default to null (None) unless [defaults] gives a value.
 */
internal class Args(
    private val fname: String,
    private val params: List<String>,
    private val required: Int,
    args: List<Any?>,
    kwargs: Map<String, Any?>,
    defaults: Map<String, Any?> = emptyMap()
) {
    private val values = arrayOfNulls<Any?>(params.size)
    private val given = BooleanArray(params.size)

    init {
        if (args.size > params.size) {
            val n = args.size + kwargs.size
            throw TypeError(
                if (params.size == 1) "$fname() takes exactly one argument ($n given)"
                else "$fname() takes at most ${params.size} arguments ($n given)"
            )
        }
        for (i in args.indices) { values[i] = args[i]; given[i] = true }
        for ((k, v) in kwargs) {
            val i = params.indexOf(k)
            if (i < 0) throw TypeError("'$k' is an invalid keyword argument for $fname()")
            if (given[i]) throw TypeError("argument for $fname() given by name ('$k') and position (${i + 1})")
            values[i] = v; given[i] = true
        }
        for (i in 0 until required) if (!given[i])
            throw TypeError("$fname() missing required argument '${params[i]}' (pos ${i + 1})")
        for (i in params.indices) if (!given[i] && defaults.containsKey(params[i])) values[i] = defaults[params[i]]
    }

    operator fun get(name: String): Any? = values[params.indexOf(name)]

    fun has(name: String): Boolean = given[params.indexOf(name)]

    /** [name] as a str, or null when it is None; CPython's TypeError otherwise. */
    fun str(name: String): String? = when (val v = get(name)) {
        null -> null
        is String -> v
        else -> throw TypeError("$fname() argument '$name' must be str or None, not ${Py.typeName(v)}")
    }

    fun int(name: String): BigInteger? = when (val v = get(name)) {
        null -> null
        else -> Py.index(v) ?: throw TypeError("'${Py.typeName(v)}' object cannot be interpreted as an integer")
    }

    fun bool(name: String): Boolean = Py.truthy(get(name))
}

/**
 * A Kotlin object scripts call with their own repr and attributes:
 * `operator.itemgetter(1)`, `functools.partial(f, 2)`. [invoke] calls any
 * Boa callable with keyword arguments.
 */
internal interface PyCallable : PyObject {
    fun pyCall(
        args: List<Any?>,
        kwargs: Map<String, Any?>,
        invoke: (Any?, List<Any?>, Map<String, Any?>) -> Any?
    ): Any?
}

/**
 * A Kotlin object in a class's namespace that does something of its own when
 * read through an instance: a method-like wrapper (`lru_cache` on a method,
 * `total_ordering`'s comparisons) binds to the instance;
 * `functools.cached_property` computes and stores the value.
 */
internal interface PyInstanceBinding {
    fun bindTo(receiver: BoaInstance, call: BoaCall): Any?
}
