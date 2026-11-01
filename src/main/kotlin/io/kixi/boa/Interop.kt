package io.kixi.boa

import io.kixi.boa.expr.BoaDict
import io.kixi.boa.expr.BoaRow
import io.kixi.boa.expr.BoaSet
import io.kixi.boa.expr.BoaTag
import io.kixi.boa.expr.BoaTuple
import java.math.BigDecimal
import java.math.BigInteger

/**
 * Conversions between idiomatic Kotlin values and Boa runtime values, so Boa
 * is pleasant to embed from Kotlin and Boa results are pleasant to consume.
 *
 * | Kotlin                    | Boa                          |
 * |---------------------------|------------------------------|
 * | Int / Long / Short / Byte | int (BigInteger)             |
 * | Float / Double            | float (Double)               |
 * | BigDecimal                | Dec                          |
 * | Boolean, String, null     | bool, str, None (unchanged)  |
 * | List                      | list                         |
 * | Pair / Triple             | tuple                        |
 * | Map                       | dict                         |
 * | Set                       | set                          |
 * | Quantity, Measure (Ki)    | the same object, unchanged   |
 *
 * Ki.Core values (`io.kixi.uom.Quantity`, `io.kixi.Measure`, type bag values)
 * are Boa's own runtime values, so they cross in both directions as the
 * objects themselves: a host's `150mM` is Boa's `150mM`, and a Boa result is
 * the object KS, KD and RevDB already read.
 */
object Interop {

    /** Converts a Kotlin value into its Boa representation (deeply). */
    fun toBoa(v: Any?): Any? = when (v) {
        null, is Boolean, is String, is Double, is BigInteger, is BigDecimal -> v
        is BoaTuple, is BoaDict, is BoaSet -> v
        is Int -> BigInteger.valueOf(v.toLong())
        is Long -> BigInteger.valueOf(v)
        is Short -> BigInteger.valueOf(v.toLong())
        is Byte -> BigInteger.valueOf(v.toLong())
        is Float -> v.toDouble()
        is Char -> v.toString()
        is Pair<*, *> -> BoaTuple(listOf(toBoa(v.first), toBoa(v.second)))
        is Triple<*, *, *> -> BoaTuple(listOf(toBoa(v.first), toBoa(v.second), toBoa(v.third)))
        is Map<*, *> -> {
            val d = BoaDict()
            for ((k, value) in v) d.setItem(toBoa(k), toBoa(value))
            d
        }
        is Set<*> -> {
            val s = BoaSet()
            for (item in v) s.add(toBoa(item))
            s
        }
        is List<*> -> v.mapTo(ArrayList()) { toBoa(it) }
        // A KD tag (or annotation) is seen through Python members; it is still the tag.
        is io.kixi.Call -> BoaTag.of(v)
        else -> v
    }

    /**
     * A query result row for Boa ([BoaRow]): `row['name']`, `row[0]`,
     * `row.name`, unpacking, `dict(row)`. [values] are converted with
     * [toBoa], one per column.
     */
    @JvmStatic
    fun row(columns: List<String>, values: List<Any?>): Any = BoaRow(columns, values.map { toBoa(it) })

    /**
     * Converts a Boa value into idiomatic Kotlin (deeply): ints become [Long]
     * when they fit (otherwise stay [BigInteger]), tuples become [List],
     * dicts/sets become [LinkedHashMap]/[LinkedHashSet].
     */
    fun toKotlin(v: Any?): Any? = when (v) {
        is BigInteger ->
            if (v.bitLength() < 64) v.toLong() else v
        is BoaTuple -> v.items.map { toKotlin(it) }
        is BoaDict -> {
            val out = LinkedHashMap<Any?, Any?>()
            for ((k, value) in v.entries()) out[toKotlin(k)] = toKotlin(value)
            out
        }
        is BoaSet -> {
            val out = LinkedHashSet<Any?>()
            for (item in v.items()) out.add(toKotlin(item))
            out
        }
        is List<*> -> v.map { toKotlin(it) }
        is BoaTag -> v.call
        is BoaRow -> LinkedHashMap<String, Any?>().also { m -> for (i in v.columns.indices) m[v.columns[i]] = toKotlin(v.values[i]) }
        else -> v
    }
}
