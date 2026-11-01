package io.kixi.boa.expr

import java.math.BigInteger

/**
 * CPython's `_string`, the two helpers `string.Formatter` is built on:
 * `formatter_parser(s)` splits a format string into
 * `(literal, field_name, format_spec, conversion)` tuples, and
 * `formatter_field_name_split(name)` splits `a.b[0]` into `'a'` and its
 * `(is_attribute, key)` steps, as CPython's C code does.
 */
internal object StringModule {

    private fun fail(message: String): Nothing = throw ValueError(message)

    fun parse(s: String): List<BoaTuple> {
        val out = ArrayList<BoaTuple>()
        var i = 0
        val n = s.length
        while (i < n) {
            val lit = StringBuilder()
            var escaped = false
            var field = false
            while (i < n) {
                val c = s[i]
                if (c == '{' || c == '}') {
                    if (i + 1 < n && s[i + 1] == c) { lit.append(c); i += 2; escaped = true; break }
                    if (c == '}') fail("Single '}' encountered in format string")
                    if (i + 1 >= n) fail("Single '{' encountered in format string")
                    field = true
                    i++
                    break
                }
                lit.append(c)
                i++
            }
            if (!field) {
                if (escaped || lit.isNotEmpty()) out.add(BoaTuple(listOf(lit.toString(), null, null, null)))
                continue
            }
            // The field, to its matching '}'.
            var depth = 1
            val start = i
            while (i < n) {
                when (s[i]) {
                    '{' -> depth++
                    '}' -> { depth--; if (depth == 0) break }
                }
                i++
            }
            if (depth != 0) fail("expected '}' before end of string")
            val body = s.substring(start, i)
            i++
            // The name ends at ':' or '!', skipping over [...] keys.
            var k = 0
            while (k < body.length) {
                val c = body[k]
                if (c == '[') { while (k < body.length && body[k] != ']') k++; if (k < body.length) k++; continue }
                if (c == '{') fail("unexpected '{' in field name")
                if (c == ':' || c == '!') break
                k++
            }
            val name = body.substring(0, k)
            var conversion: String? = null
            var spec = ""
            if (k < body.length && body[k] == '!') {
                if (k + 1 >= body.length) fail("end of string while looking for conversion specifier")
                conversion = body[k + 1].toString()
                k += 2
                if (k < body.length) {
                    if (body[k] != ':') fail("expected ':' after conversion specifier")
                    spec = body.substring(k + 1)
                }
            } else if (k < body.length) spec = body.substring(k + 1)
            out.add(BoaTuple(listOf(lit.toString(), name, spec, conversion)))
        }
        return out
    }

    private fun key(text: String): Any = if (text.isNotEmpty() && text.all { it in '0'..'9' }) BigInteger(text) else text

    fun splitFieldName(name: String): BoaTuple {
        var i = 0
        while (i < name.length && name[i] != '.' && name[i] != '[') i++
        val first = key(name.substring(0, i))
        val steps = ArrayList<Any?>()
        while (i < name.length) {
            if (name[i] == '.') {
                var j = i + 1
                while (j < name.length && name[j] != '.' && name[j] != '[') j++
                val attr = name.substring(i + 1, j)
                if (attr.isEmpty()) fail("Empty attribute in format string")
                steps.add(BoaTuple(listOf(true, attr)))
                i = j
            } else {
                val close = name.indexOf(']', i)
                if (close < 0) fail("Missing ']' in format string")
                val k = name.substring(i + 1, close)
                if (k.isEmpty()) fail("Empty attribute in format string")
                steps.add(BoaTuple(listOf(false, key(k))))
                i = close + 1
                if (i < name.length && name[i] != '.' && name[i] != '[') fail("Only '.' or '[' may follow ']' in format field specifier")
            }
        }
        return BoaTuple(listOf(first, BoaIterator("fieldnameiterator", steps.iterator())))
    }

    fun attributes(): Map<String, Any?> = linkedMapOf(
        "formatter_parser" to BoaCallable("formatter_parser", 1, 1) { a ->
            val s = a[0] as? String ?: throw TypeError("expected str, got ${Py.typeName(a[0])}")
            BoaIterator("formatteriterator", parse(s).iterator())
        },
        "formatter_field_name_split" to BoaCallable("formatter_field_name_split", 1, 1) { a ->
            splitFieldName(a[0] as? String ?: throw TypeError("expected str, got ${Py.typeName(a[0])}"))
        }
    )
}
