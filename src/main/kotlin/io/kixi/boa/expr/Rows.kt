package io.kixi.boa.expr

import java.math.BigInteger

/**
 * One row of a query result, as a host gives it to Boa (LabNexus's
 * `db.kq(...)`; `docs/BoaRevDB-design.md`): Python's `sqlite3.Row` with a
 * named tuple's attribute access, so a script reads a value the way that
 * suits it:
 *
 * ```
 * for row in db.kq("from c in compounds select c.name, c.mw"):
 *     row['name'], row[1], row.name     # by column, by position, by attribute
 * for name, mw in db.kq(...):            # unpacked, like a tuple
 * dict(row), row.keys()                  # the columns
 * ```
 *
 * A row is read-only and a sequence of its values: `len`, iteration, `in`
 * and slices (a tuple) work on the values. An unknown column is
 * `IndexError: No item with that key`, sqlite3's message. Equal rows have
 * the same columns and equal values. Hosts make rows with
 * [io.kixi.boa.Interop.row].
 */
internal class BoaRow(val columns: List<String>, val values: List<Any?>) : PyObject {

    init {
        require(columns.size == values.size) { "a row has ${columns.size} columns but ${values.size} values" }
    }

    override val pyType: BoaType get() = TYPE

    override fun pyRepr(): String =
        columns.indices.joinToString(", ", "Row(", ")") { "${columns[it]}=${Py.repr(values[it])}" }

    override fun pyEq(other: Any?): Boolean =
        other is BoaRow && other.columns == columns && values.indices.all { Py.eq(values[it], other.values[it]) }

    override fun pyHash(): Int = columns.hashCode() * 31 + Py.hash(BoaTuple(values))

    override fun pyLen(): BigInteger = BigInteger.valueOf(values.size.toLong())

    override fun pyIter(): Iterator<Any?> = values.iterator()

    override fun pyContains(item: Any?): Boolean = values.any { Py.eq(it, item) }

    override fun attr(name: String): Any? {
        val i = columns.indexOf(name)
        if (i >= 0) return values[i]
        return when (name) {
            "keys" -> method("keys") { args, _ ->
                if (args.isNotEmpty()) throw TypeError("Row.keys() takes no arguments (${args.size} given)")
                ArrayList<Any?>(columns)
            }
            "_fields" -> BoaTuple(columns)
            "_asdict" -> method("_asdict") { args, _ ->
                if (args.isNotEmpty()) throw TypeError("Row._asdict() takes no arguments (${args.size} given)")
                asDict()
            }
            else -> PyObject.NO_ATTR
        }
    }

    override fun pyGetItem(index: Any?): Any? = when (index) {
        is String -> {
            val i = columns.indexOf(index)
            if (i < 0) throw IndexError("No item with that key")
            values[i]
        }
        is Ops.BoaSlice -> BoaTuple(Ops.sliceIndices(values.size, index).map { values[it] })
        else -> {
            val i = Py.asBigInt(index) ?: throw TypeError("Row indices must be integers, slices or column names, not ${Py.typeName(index)}")
            val len = BigInteger.valueOf(values.size.toLong())
            val j = if (i.signum() < 0) i.add(len) else i
            if (j.signum() < 0 || j >= len) throw IndexError("Row index out of range")
            values[j.toInt()]
        }
    }

    /** The row as a dict, column to value, for `dict(row)` and `row._asdict()`. */
    fun asDict(): BoaDict = BoaDict().also { d -> for (i in columns.indices) d.setItem(columns[i], values[i]) }

    companion object {
        val TYPE = BoaType("Row", { it is BoaRow })
    }
}
