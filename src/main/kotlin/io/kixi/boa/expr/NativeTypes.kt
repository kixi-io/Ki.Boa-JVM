package io.kixi.boa.expr

import java.math.BigInteger

/**
 * A type object implemented in Kotlin that answers attributes of its own,
 * as a CPython type does: `date.today()`, `timedelta.max`,
 * `datetime.strptime(...)`. Calling it constructs a value ([construct]);
 * `isinstance` asks [matcher]; any other attribute comes from
 * [classAttribute], [PyObject.NO_ATTR] for a miss (CPython's
 * `type object 'datetime.date' has no attribute 'x'`).
 *
 * [name] is CPython's `tp_name` (`datetime.date`), which error messages
 * and the repr use; [shortName] is its `__qualname__` (`date`).
 */
internal open class NativeType(
    name: String,
    val shortName: String,
    matcher: (Any?) -> Boolean,
    construct: (List<Any?>, Map<String, Any?>, BoaCall) -> Any?,
    private val classAttribute: (String) -> Any? = { PyObject.NO_ATTR }
) : BoaType(name, matcher, constructKw = construct), PyObject {

    override val pyType: BoaType get() = Builtins.TYPE

    override fun pyRepr(): String = "<class '$name'>"

    override fun attr(name: String): Any? = when (name) {
        "__qualname__" -> shortName
        "__module__" -> this.name.substringBeforeLast('.', "builtins")
        else -> classAttribute(name)
    }
}

/**
 * The shape of a [StructSeq]: CPython's struct sequence types
 * (`time.struct_time`, `sys.version_info`, `sys.float_info`,
 * `datetime.IsoCalendarDate`). [name] is the type's `tp_name`; the first
 * [visible] [fields] are the tuple's items, any after them are attributes
 * only (`struct_time.tm_zone`).
 */
internal class StructSeqType(
    val name: String,
    val fields: List<String>,
    val visible: Int = fields.size,
    construct: ((List<Any?>, Map<String, Any?>, BoaCall) -> Any?)? = null
) {
    /** The type object: what `type(x)` returns. */
    val type: BoaType = BoaType(name, { it is StructSeq && it.shape === this }, constructKw = construct)

    /** A value of this shape: [values] holds every field, the visible ones first. */
    fun of(vararg values: Any?): StructSeq = StructSeq(this, values.toList())
}

/**
 * A named tuple implemented in Kotlin, as CPython's struct sequences are:
 * a read-only sequence of its visible fields (`len`, iteration, indexing,
 * slices, equal to the tuple of the same items, hashable, ordered like a
 * tuple) whose fields are also attributes (`sys.version_info.major`,
 * `t.tm_year`). The repr names every visible field:
 * `sys.version_info(major=3, minor=12, ...)`.
 *
 * Documented deviation: `isinstance(x, tuple)` is False (CPython's struct
 * sequences subclass `tuple`), and ordering answers only with the struct
 * sequence on the left (`sys.version_info >= (3, 8)`, not
 * `(3, 8) <= sys.version_info`), as Boa asks the left operand.
 */
internal class StructSeq(val shape: StructSeqType, val values: List<Any?>) : PyObject {

    init {
        require(values.size == shape.fields.size) { "${shape.name} has ${shape.fields.size} fields, not ${values.size}" }
    }

    /** The tuple items: the visible fields. */
    val items: List<Any?> get() = values.subList(0, shape.visible)

    override val pyType: BoaType get() = shape.type

    override fun pyRepr(): String =
        (0 until shape.visible).joinToString(", ", "${shape.name}(", ")") { "${shape.fields[it]}=${Py.repr(values[it])}" }

    /** The items of a tuple or struct sequence, or null for anything else. */
    private fun asTuple(other: Any?): List<Any?>? = when (other) {
        is StructSeq -> other.items
        is BoaTuple -> other.items
        else -> null
    }

    override fun pyEq(other: Any?): Boolean {
        val o = asTuple(other) ?: return false
        return Py.eq(BoaTuple(items), BoaTuple(o))
    }

    override fun pyHash(): Int = Py.hash(BoaTuple(items))

    override fun pyCompare(other: Any?): Int? {
        val o = asTuple(other) ?: return null
        return Py.tryCompare(BoaTuple(items), BoaTuple(o))
    }

    override fun pyLen(): BigInteger = BigInteger.valueOf(shape.visible.toLong())

    override fun pyIter(): Iterator<Any?> = items.iterator()

    override fun pyContains(item: Any?): Boolean = items.any { Py.eq(it, item) }

    override fun pyGetItem(index: Any?): Any? = Ops.getItem(BoaTuple(items), index)

    override fun attr(name: String): Any? {
        val i = shape.fields.indexOf(name)
        if (i >= 0) return values[i]
        return when (name) {
            "n_fields" -> BigInteger.valueOf(shape.fields.size.toLong())
            "n_sequence_fields" -> BigInteger.valueOf(shape.visible.toLong())
            "count", "index" -> method(name) { a, kw ->
                (Methods.getAttr(BoaTuple(items), name) as BoaBoundMethod)(a, kw, NO_CALL)
            }
            else -> PyObject.NO_ATTR
        }
    }

    override fun pySetAttr(name: String, value: Any?): Boolean {
        if (name in shape.fields) throw AttributeError("readonly attribute")
        return false
    }
}
