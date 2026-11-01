package io.kixi.boa.expr

import java.math.BigDecimal
import java.math.BigInteger

/**
 * CPython value semantics for Boa.
 *
 * A Boa value is one of:
 *
 * | Python type | Boa / Kotlin representation        |
 * |-------------|------------------------------------|
 * | NoneType    | `null`                             |
 * | bool        | [Boolean]                          |
 * | int         | [BigInteger]                       |
 * | float       | [Double]                           |
 * | str         | [String]                           |
 * | list        | [MutableList]`<Any?>`              |
 * | tuple       | [BoaTuple]                         |
 * | dict        | [BoaDict]                          |
 * | set         | [BoaSet]                           |
 * | *(Ki)* Dec  | [BigDecimal]                       |
 *
 * Mapping to plain Kotlin types wherever possible keeps Boa values directly
 * usable from Kotlin (and vice versa — see `io.kixi.boa.Interop`).
 *
 * This object implements the cross-type rules that make Python containers
 * behave: `1 == 1.0 == True`, `hash(1) == hash(1.0) == hash(True)`,
 * `[1] == [1.0]`, unhashability of mutable containers, and CPython-identical
 * `repr`/`str` output.
 */
object Py {

    // ── type names ──────────────────────────────────────────────────────────

    /**
     * The Python type name of a value, as used in error messages.
     *
     * This is CPython's `tp_name`, not its repr name: a *plain* name with no
     * module and no qualname, so a class nested in another reports `'B'` and
     * not `'A.B'`. Every call site across the runtime — operators, subscripts,
     * builtin argument checks, and Boa's own annotation-enforcement messages —
     * interpolates this directly, and each already carries the quoting idiom
     * CPython uses at that site (`'Person'`, `"Person"`, or bare `Person`), so
     * getting the name right here makes all of them right at once.
     */
    fun typeName(v: Any?): String = when (v) {
        null -> "NoneType"
        is Boolean -> "bool"
        is BigInteger -> "int"
        is Double -> "float"
        is BigDecimal -> "Dec"
        is String -> "str"
        is BoaTuple -> "tuple"
        is List<*> -> "list"
        // A dict subclass written in Kotlin (`Counter`) reports its own name.
        is BoaDict -> if (v is PyObject) v.tpName else "dict"
        is BoaSet -> if (v.frozen) "frozenset" else "set"
        is BoaRange -> "range"
        is BoaIterator -> v.pyTypeName
        is io.kixi.boa.BoaHostObject -> v.typeName
        is BoaDictView -> v.typeName
        // ── the class model ─────────────────────────────────────────────────
        // An instance reports its class's plain name: `'Person' object is not
        // callable`. Unqualified even for a nested class (`'B'`, not `'A.B'`)
        // — CPython's error path reads tp_name, while the dotted form belongs
        // to the reprs that BoaInstance.toString and BoaFunction.qualname own.
        is BoaInstance -> v.cls.name
        // Agrees with the METHOD type object in `Builtins.typeOf`, so
        // `type(alice.greet)` and this name can never drift apart.
        is BoaMethod -> "method"
        is BoaTypeForm -> v.formType.substringAfterLast('.')
        // A class is an instance of its metaclass: `type` for an ordinary
        // class, a script's metaclass otherwise (`'EnumType' object ...`). It
        // must sit above `is BoaType`, since a `when` matches in order.
        is BoaClass -> v.meta?.name ?: "type"
        is BoaType -> "type"
        is BoaFunction -> "function"
        is BoaCallable -> "builtin_function_or_method"
        is BoaBoundMethod -> "builtin_function_or_method"
        is io.kixi.uom.Quantity<*>, is io.kixi.Measure -> Quantities.typeName(v)
        is BoaModule -> "module"
        is BoaSuper -> "super"
        is PyObject -> v.tpName
        else -> Bags.typeOf(v)?.name ?: v.javaClass.simpleName
    }

    fun isNumber(v: Any?): Boolean =
        v is Boolean || v is BigInteger || v is Double || v is BigDecimal

    /** bool → 0/1, int → itself, otherwise null. */
    fun asBigInt(v: Any?): BigInteger? = when (v) {
        is Boolean -> if (v) BigInteger.ONE else BigInteger.ZERO
        is BigInteger -> v
        else -> null
    }

    /**
     * The int [v] stands for where Python needs one (CPython's
     * `PyNumber_Index`): bool → 0/1, int → itself, an instance by its class's
     * `__index__` ([SpecialMethods.index]); otherwise null, for the caller's
     * own message.
     */
    fun index(v: Any?): BigInteger? = asBigInt(v) ?: if (v is BoaInstance) SpecialMethods.index(v) else null

    /**
     * The exact integer value of [v], or null when it has none: bool → 0/1,
     * int → itself, float and Dec → their value only when it is
     * mathematically an integer (`2.0` yes, `2.5`/nan/inf no).
     *
     * This is the `==`-style conversion behind range membership — CPython
     * scans a range with equality, so `2.0 in range(5)` is True — shared by
     * `Ops.rangeContains` and the `range.index`/`range.count` methods so the
     * three can never disagree about which values count as range elements.
     */
    fun exactInt(v: Any?): BigInteger? = when (v) {
        is Boolean -> asBigInt(v)
        is BigInteger -> v
        is Double ->
            if (v.isFinite() && Math.floor(v) == v) BigDecimal(v).toBigIntegerExact()
            else null
        is BigDecimal ->
            try { v.toBigIntegerExact() } catch (e: ArithmeticException) { null }
        else -> null
    }

    /** Exact decimal form of any finite number; null for NaN/±inf and non-numbers. */
    private fun exactDecimal(v: Any?): BigDecimal? = when (v) {
        is Boolean -> if (v) BigDecimal.ONE else BigDecimal.ZERO
        is BigInteger -> BigDecimal(v)
        is Double -> if (v.isNaN() || v.isInfinite()) null else BigDecimal(v)
        is BigDecimal -> v
        else -> null
    }

    // ── truthiness ──────────────────────────────────────────────────────────

    fun truthy(v: Any?): Boolean = when (v) {
        null -> false
        is Boolean -> v
        is BigInteger -> v.signum() != 0
        is Double -> v != 0.0 && !v.isNaN() || v.isNaN() // NaN is truthy in Python
        is BigDecimal -> v.signum() != 0
        is String -> v.isNotEmpty()
        is BoaTuple -> v.items.isNotEmpty()
        is List<*> -> v.isNotEmpty()
        is BoaDict -> v.size > 0
        is BoaSet -> v.size > 0
        is BoaDictView -> v.size > 0
        is BoaRange -> v.length.signum() != 0
        is io.kixi.uom.Quantity<*> -> Quantities.truthy(v)
        is PyObject -> v.pyBool()
        is BoaInstance -> SpecialMethods.truthy(v)
        is BoaClass -> v.meta == null || SpecialMethods.classTruthy(v)
        else -> if (Bags.isValue(v)) Bags.truthy(v) else true
    }

    // ── equality ────────────────────────────────────────────────────────────

    /**
     * Python `==`, including numeric cross-type equality and deep container
     * equality; an instance's class's `__eq__` (and the reflected protocol,
     * [SpecialMethods.richCompare]) decides, its result read for truth.
     */
    fun eq(a: Any?, b: Any?): Boolean {
        if (a is BoaInstance || b is BoaInstance) return truthy(SpecialMethods.richCompare(CmpOp.EQ, a, b))
        if (a == null || b == null) return a == null && b == null
        if (a is Double && a.isNaN()) return false
        if (b is Double && b.isNaN()) return false
        if (isNumber(a) && isNumber(b)) return numCompare(a, b) == 0
        if (Quantities.isUnitValue(a) || Quantities.isUnitValue(b)) return Quantities.eq(a, b)
        return when {
            a is String && b is String -> a == b
            a is BoaTuple && b is BoaTuple -> seqEq(a.items, b.items)
            a is List<*> && b is List<*> && a !is BoaTuple && b !is BoaTuple -> seqEq(a, b)
            a is BoaDict && b is BoaDict -> a.pyEquals(b)
            a is BoaSet && b is BoaSet -> a.pyEquals(b)
            a is BoaDictView -> a.pyEquals(b)
            b is BoaDictView -> b.pyEquals(a)
            a is BoaRange && b is BoaRange -> a.pyEquals(b)
            a is BoaBoundMethod && b is BoaBoundMethod -> a == b
            a is BoaMethod && b is BoaMethod -> a == b
            a is BoaTypeForm || b is BoaTypeForm -> a == b
            a is PyObject -> a.pyEq(b)
            b is PyObject -> b.pyEq(a)
            // A type bag value: its Kotlin class's equality (type bags design, 2).
            Bags.isValue(a) -> a == b
            else -> a === b
        }
    }

    /**
     * Element compare with the identity shortcut CPython's containers use
     * (`PyObject_RichCompareBool`): an object is equal to itself whatever
     * its `__eq__` says, so `x in [x]` holds. [x] is the container's element,
     * whose `__eq__` CPython asks first.
     */
    internal fun elemEq(x: Any?, y: Any?): Boolean = (x != null && x === y) || eq(x, y)

    private fun seqEq(a: List<Any?>, b: List<Any?>): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) if (!elemEq(a[i], b[i])) return false
        return true
    }

    /** Python `is` — identity, with None and bool as singletons. */
    fun identical(a: Any?, b: Any?): Boolean = when {
        a == null || b == null -> a == null && b == null
        a is Boolean && b is Boolean -> a == b
        // Two views of one KD tag are the tag itself.
        a is BoaTag && b is BoaTag -> a.call === b.call
        else -> a === b
    }

    // ── ordering ────────────────────────────────────────────────────────────

    /**
     * Exact comparison of two numbers (no double rounding for int vs float).
     * NaN must be screened out by the caller.
     */
    fun numCompare(a: Any?, b: Any?): Int {
        val da = a as? Double
        val db = b as? Double
        if (da != null && da.isInfinite()) {
            return if (db != null && db.isInfinite() && (da > 0) == (db > 0)) 0
            else if (da > 0) 1 else -1
        }
        if (db != null && db.isInfinite()) return if (db > 0) -1 else 1
        return exactDecimal(a)!!.compareTo(exactDecimal(b)!!)
    }

    /**
     * Python `<`-style ordering. Returns null when the operands are unorderable
     * (the caller raises `TypeError` with the operator symbol) — except that
     * comparisons involving NaN are handled by the caller before this point.
     */
    fun tryCompare(a: Any?, b: Any?): Int? = when {
        isNumber(a) && isNumber(b) -> numCompare(a, b)
        a is String && b is String -> {
            // Str.compare, not String.compareTo: Python orders by code
            // point, Java by UTF-16 char — see Str.compare's KDoc.
            val c = Str.compare(a, b)
            if (c < 0) -1 else if (c > 0) 1 else 0
        }
        a is BoaTuple && b is BoaTuple -> seqCompare(a.items, b.items)
        a is List<*> && b is List<*> && a !is BoaTuple && b !is BoaTuple -> seqCompare(a, b)
        a is PyObject -> a.pyCompare(b)
        Bags.isValue(a) || Bags.isValue(b) -> Bags.compare(a, b)
        else -> Quantities.compare(a, b)
    }

    private fun seqCompare(a: List<Any?>, b: List<Any?>): Int? {
        val n = minOf(a.size, b.size)
        for (i in 0 until n) {
            if (elemEq(a[i], b[i])) continue
            val x = a[i]
            val y = b[i]
            if (x is Double && x.isNaN() || y is Double && y.isNaN())
                throw TypeError("'<' not supported between instances of 'float' and 'float'")
            return tryCompare(x, y)
                ?: throw TypeError("'<' not supported between instances of '${typeName(x)}' and '${typeName(y)}'")
        }
        return a.size.compareTo(b.size)
    }

    // ── hashing ─────────────────────────────────────────────────────────────

    /**
     * Hash consistent with [eq]: `hash(1) == hash(1.0) == hash(True)`.
     * Raises Python's `TypeError: unhashable type: '...'` for mutable containers.
     */
    fun hash(v: Any?): Int = when (v) {
        null -> 0x6e6f6e65
        is Boolean, is BigInteger, is BigDecimal -> numHash(v)
        is Double ->
            if (v.isNaN()) 0x6e616e
            else if (v.isInfinite()) (if (v > 0) 0x696e66 else -0x696e66)
            else numHash(v)
        is String -> v.hashCode()
        is BoaTuple -> {
            var h = 0x345678
            for (item in v.items) h = h * 31 + hash(item)
            h
        }
        is List<*> -> throw TypeError("unhashable type: 'list'")
        is BoaDict -> throw TypeError("unhashable type: '${typeName(v)}'")
        is BoaSet -> v.hashCode()
        is BoaDictView -> throw TypeError("unhashable type: '${v.kind.typeName}'")
        is BoaRange -> v.pyHash()
        is io.kixi.uom.Quantity<*>, is io.kixi.Measure -> Quantities.hash(v)
        is PyObject -> v.pyHash()
        is BoaInstance -> SpecialMethods.hash(v)
        else -> v.hashCode()
    }

    /** A number's slot hash: CPython's numeric hash ([Builtins.numericHash]), folded to an Int as [foldHash] folds. */
    private fun numHash(v: Any?): Int = foldHash(Builtins.numericHash(v))

    /**
     * A Python hash as the Int the dict and set slots use: the value itself
     * when it fits, folded otherwise. Numbers and instances fold alike, so an
     * int subclass's instance lands where its int does.
     */
    fun foldHash(h: BigInteger): Int {
        if (h.bitLength() < 32) return h.toInt()
        val x = h.toLong()
        return (x xor (x ushr 32)).toInt()
    }

    // ── iteration ───────────────────────────────────────────────────────────

    /**
     * Python's iteration protocol for Boa's iterable types. Lazy, so
     * `for i in range(10 ** 12)` doesn't materialize anything. Raises the
     * CPython TypeError for non-iterables.
     */
    fun iterator(v: Any?): Iterator<Any?> = when (v) {
        is BoaIterator -> v
        is String -> Str.codePoints(v).iterator()
        is BoaTuple -> v.items.iterator()
        is List<*> -> v.iterator()
        is BoaSet -> v.items().iterator()
        is BoaDict -> v.keys().iterator()
        is BoaDictView -> v.elements().iterator()
        is BoaRange -> v.iterator()
        is PyObject -> v.pyIter() ?: throw TypeError("'${typeName(v)}' object is not iterable")
        is BoaInstance -> SpecialMethods.iterator(v)
        is BoaClass -> SpecialMethods.classIterator(v)
        else -> throw TypeError("'${typeName(v)}' object is not iterable")
    }

    /**
     * The items of a tuple, or of an instance of a tuple subclass (a
     * `namedtuple`, [BoaInstance.payload]), where CPython takes any tuple:
     * `json.dumps`, `%` formatting, `(0,) + p`. Null for anything else.
     */
    fun tupleItems(v: Any?): List<Any?>? = when (v) {
        is BoaTuple -> v.items
        is BoaInstance -> (v.payload as? BoaTuple)?.items
        else -> null
    }

    // ── repr / str ──────────────────────────────────────────────────────────

    /** Renders a value the way Python's `repr` would. */
    /**
     * `ascii(v)`: the [repr] with every non-ASCII character escaped
     * (`\xe9`, ` `, `\U0001f600`), as CPython writes it.
     */
    fun ascii(v: Any?): String {
        val r = repr(v)
        if (r.all { it.code < 0x80 }) return r
        val sb = StringBuilder()
        var k = 0
        while (k < r.length) {
            val cp = r.codePointAt(k)
            k += Character.charCount(cp)
            when {
                cp < 0x80 -> sb.appendCodePoint(cp)
                cp < 0x100 -> sb.append("\\x").append("%02x".format(cp))
                cp < 0x10000 -> sb.append("\\u").append("%04x".format(cp))
                else -> sb.append("\\U").append("%08x".format(cp))
            }
        }
        return sb.toString()
    }

    fun repr(v: Any?): String = when (v) {
        null -> "None"
        is Boolean -> if (v) "True" else "False"
        is BigInteger -> v.toString()
        is Double -> Num.repr(v)
        is BigDecimal -> "Dec('" + v.toPlainString() + "')"
        is String -> strRepr(v)
        is BoaTuple ->
            if (v.items.size == 1) "(" + repr(v.items[0]) + ",)"
            else "(" + v.items.joinToString(", ") { repr(it) } + ")"
        is List<*> -> "[" + v.joinToString(", ") { repr(it) } + "]"
        is BoaDict -> if (v is PyObject) v.pyRepr() else
            "{" + v.entries().joinToString(", ") { repr(it.first) + ": " + repr(it.second) } + "}"
        is BoaSet -> when {
            v.frozen && v.size == 0 -> "frozenset()"
            v.frozen -> "frozenset({" + v.items().joinToString(", ") { repr(it) } + "})"
            v.size == 0 -> "set()"
            else -> "{" + v.items().joinToString(", ") { repr(it) } + "}"
        }
        is BoaRange -> v.pyRepr()
        is BoaDictView ->
            v.typeName + "(" + Py.repr(v.elements()) + ")"
        is BoaBoundMethod ->
            String.format(
                "<built-in method %s of %s object at 0x%016x>",
                v.name, v.typeName, System.identityHashCode(v.receiver).toLong()
            )
        is BoaGenerator -> v.pyRepr()
        is BoaIterator ->
            String.format("<%s object at 0x%016x>", v.pyTypeName, System.identityHashCode(v).toLong())
        is BoaClass -> v.toString()
        is BoaTypeForm -> v.reprText
        is BoaType -> "<class '" + v.reprName + "'>"
        is BoaFunction ->
            String.format("<function %s at 0x%016x>", v.qualname, System.identityHashCode(v).toLong())
        is BoaCallable -> "<built-in function " + v.name + ">"
        is io.kixi.uom.Quantity<*>, is io.kixi.Measure -> Quantities.repr(v)
        is BoaInstance -> Dunders.repr(v) ?: if (Exceptions.isException(v)) Exceptions.repr(v) else v.toString()
        is BoaModule, is BoaSuper -> v.toString()
        is PyObject -> v.pyRepr()
        else -> if (Bags.isValue(v)) Bags.repr(v) else v.toString()
    }

    /** Renders a value the way Python's `str` would (strings unquoted, an exception's message). */
    fun str(v: Any?): String = when {
        v is String -> v
        // The number, as Python's str(Decimal('1.5')) is '1.5'; only the repr
        // names the type. Plain form, as Boa's repr writes it (Dec('1000')).
        v is BigDecimal -> v.toPlainString()
        // A class's own `__str__`; else an exception's message, or `object`'s rule: the repr.
        v is BoaInstance -> Dunders.str(v) ?: if (Exceptions.isException(v)) Exceptions.str(v) else repr(v)
        v is PyObject -> v.pyStr()
        Bags.isValue(v) -> Bags.str(v!!)
        else -> repr(v)
    }

    /** Python's `repr` for strings: quote selection + escapes. */
    private fun strRepr(s: String): String {
        val quote = if (s.contains('\'') && !s.contains('"')) '"' else '\''
        val sb = StringBuilder()
        sb.append(quote)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' -> sb.append("\\\\")
                c == quote -> sb.append('\\').append(quote)
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c.code < 0x20 || c.code == 0x7f ->
                    sb.append("\\x").append(String.format("%02x", c.code))
                // A valid pair is one astral character: raw when printable.
                Character.isHighSurrogate(c) && i + 1 < s.length &&
                        Character.isLowSurrogate(s[i + 1]) -> {
                    val cp = Character.toCodePoint(c, s[i + 1])
                    if (printable(cp)) sb.append(c).append(s[i + 1])
                    else sb.append("\\U").append(String.format("%08x", cp))
                    i++
                }
                // A *lone* surrogate (mintable via chr()) is escaped, as
                // CPython does: repr(chr(0xDC00)) is "'\\udc00'". Emitting
                // the raw char would hand consumers malformed UTF-16.
                Character.isSurrogate(c) ->
                    sb.append("\\u").append(String.format("%04x", c.code))
                // CPython escapes every character str.isprintable() rejects:
                // C1 controls ('\x82'), no-break space ('\xa0'), format characters.
                !printable(c.code) ->
                    if (c.code < 0x100) sb.append("\\x").append(String.format("%02x", c.code))
                    else sb.append("\\u").append(String.format("%04x", c.code))
                else -> sb.append(c)
            }
            i++
        }
        sb.append(quote)
        return sb.toString()
    }

    /**
     * CPython's `Py_UNICODE_ISPRINTABLE`: not a control, format, surrogate,
     * private-use or unassigned character, nor a separator other than the
     * ASCII space. Java 21 and CPython 3.12 both use Unicode 15.0.
     */
    internal fun printable(cp: Int): Boolean {
        if (cp == ' '.code) return true
        return when (Character.getType(cp).toByte()) {
            Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE,
            Character.UNASSIGNED, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
            Character.SPACE_SEPARATOR -> false
            else -> true
        }
    }
}

// ── container types ─────────────────────────────────────────────────────────

/**
 * A dict/set key wrapper giving Kotlin hash containers Python's key semantics:
 * `d[1]`, `d[1.0]` and `d[True]` address the same slot.
 */
class PyKey(val v: Any?) {
    private val h = Py.hash(v)
    override fun hashCode(): Int = h
    // A Kotlin hash map asks the key being looked up to equal the stored
    // one; CPython asks the stored key's `__eq__` first, so this passes them
    // to Py.elemEq that way round.
    override fun equals(other: Any?): Boolean = other is PyKey && Py.elemEq(other.v, v)
}

/**
 * Python `tuple`: an immutable sequence. Kept distinct from Kotlin's [List]
 * (which represents Python `list`) so the two types never blur.
 */
class BoaTuple(val items: List<Any?>) {
    val size: Int get() = items.size

    override fun equals(other: Any?): Boolean = other is BoaTuple && Py.eq(this, other)
    override fun hashCode(): Int = Py.hash(this)
    override fun toString(): String = Py.repr(this)

    companion object {
        val EMPTY = BoaTuple(emptyList())
        fun of(vararg items: Any?): BoaTuple = BoaTuple(items.toList())
    }
}

/**
 * Python `dict`: insertion-ordered, Python key semantics. The first-inserted
 * key object is retained on re-assignment, exactly like CPython.
 *
 * Open for the dict subclasses written in Kotlin (`collections.Counter`,
 * `OrderedDict`, `defaultdict`): each is a dict to every part of the runtime
 * (`isinstance(c, dict)`, the dict methods, `json.dumps`) and implements
 * [PyObject] for its own name, repr, methods and operators.
 */
open class BoaDict {
    private val map = LinkedHashMap<PyKey, Any?>()

    val size: Int get() = map.size

    /**
     * `d[key]`, raising Python's `KeyError` (whose message is the key's repr).
     * A subclass answers a missing key with its `__missing__` (`defaultdict`).
     */
    open fun getItem(key: Any?): Any? {
        val k = PyKey(key)
        if (!map.containsKey(k)) throw KeyError(key)
        return map[k]
    }

    fun getOrNull(key: Any?): Any? = map[PyKey(key)]

    fun contains(key: Any?): Boolean = map.containsKey(PyKey(key))

    fun setItem(key: Any?, value: Any?) {
        map[PyKey(key)] = value
    }

    /** Removes [key] if present; returns true when a mapping was removed. */
    fun delItem(key: Any?): Boolean = map.remove(PyKey(key)) != null

    /** Removes and returns the most recently inserted entry (dict.popitem, LIFO). */
    fun popLastEntry(): Pair<Any?, Any?>? {
        val last = map.entries.lastOrNull() ?: return null
        map.remove(last.key)
        return last.key.v to last.value
    }

    /** Removes and returns the first entry in order (`OrderedDict.popitem(last=False)`). */
    internal fun popFirstEntry(): Pair<Any?, Any?>? {
        val first = map.entries.firstOrNull() ?: return null
        map.remove(first.key)
        return first.key.v to first.value
    }

    /**
     * Moves [key]'s entry to the end, or to the front when not [last]
     * (`OrderedDict.move_to_end`); false when the key is missing.
     */
    internal fun moveToEnd(key: Any?, last: Boolean): Boolean {
        val k = PyKey(key)
        if (!map.containsKey(k)) return false
        val stored = map.keys.first { it == k }
        val value = map.remove(k)
        if (last) map[stored] = value
        else {
            val rest = LinkedHashMap(map)
            map.clear()
            map[stored] = value
            map.putAll(rest)
        }
        return true
    }

    /** The prefix of the type names of this dict's views: `dict_keys`, or `odict_keys` for an OrderedDict. */
    internal open val viewPrefix: String get() = "dict"

    fun clear() {
        map.clear()
    }

    fun keys(): List<Any?> = map.keys.map { it.v }

    fun entries(): List<Pair<Any?, Any?>> = map.entries.map { it.key.v to it.value }

    /** `d1 | d2` (Python 3.9 merge) — right side wins on duplicate keys. */
    fun merged(other: BoaDict): BoaDict {
        val out = BoaDict()
        for ((k, v) in entries()) out.setItem(k, v)
        for ((k, v) in other.entries()) out.setItem(k, v)
        return out
    }

    /** `==` with another dict; a subclass may add its own rule (an OrderedDict's order). */
    open fun pyEquals(other: BoaDict): Boolean {
        if (size != other.size) return false
        for ((k, v) in entries()) {
            if (!other.contains(k)) return false
            if (!Py.elemEq(v, other.getOrNull(k))) return false
        }
        return true
    }

    /** Kotlin interop: a plain LinkedHashMap copy (keys unwrapped). */
    fun toKotlinMap(): LinkedHashMap<Any?, Any?> {
        val out = LinkedHashMap<Any?, Any?>()
        for ((k, v) in entries()) out[k] = v
        return out
    }

    override fun equals(other: Any?): Boolean = other is BoaDict && pyEquals(other)
    override fun hashCode(): Int = throw TypeError("unhashable type: 'dict'")
    override fun toString(): String = Py.repr(this)

    companion object {
        fun of(vararg pairs: Pair<Any?, Any?>): BoaDict {
            val d = BoaDict()
            for ((k, v) in pairs) d.setItem(k, v)
            return d
        }
    }
}

/**
 * Python `set` with Python key semantics, or a `frozenset` when [frozen]:
 * immutable and hashable. Iteration order is insertion order
 * (deterministic), a Boa refinement of CPython's hash-dependent ordering.
 * An operation's result is frozen when its left operand is, as in CPython.
 */
class BoaSet(val frozen: Boolean = false) {
    private val set = LinkedHashSet<PyKey>()

    val size: Int get() = set.size

    fun add(item: Any?) {
        set.add(PyKey(item))
    }

    /** Removes [item] if present; returns true when it was removed. */
    fun removeItem(item: Any?): Boolean = set.remove(PyKey(item))

    /** Removes and returns the first element in insertion order (set.pop). */
    fun popFirst(): Any? {
        val first = set.first()
        set.remove(first)
        return first.v
    }

    fun clear() {
        set.clear()
    }

    fun contains(item: Any?): Boolean = set.contains(PyKey(item))

    fun items(): List<Any?> = set.map { it.v }

    fun union(other: BoaSet): BoaSet = copyWith { s -> other.items().forEach { s.add(it) } }

    fun intersection(other: BoaSet): BoaSet {
        val out = BoaSet(frozen)
        for (item in items()) if (other.contains(item)) out.add(item)
        return out
    }

    fun difference(other: BoaSet): BoaSet {
        val out = BoaSet(frozen)
        for (item in items()) if (!other.contains(item)) out.add(item)
        return out
    }

    fun symmetricDifference(other: BoaSet): BoaSet {
        val out = difference(other)
        for (item in other.items()) if (!contains(item)) out.add(item)
        return out
    }

    fun isSubsetOf(other: BoaSet): Boolean = items().all { other.contains(it) }

    fun pyEquals(other: BoaSet): Boolean = size == other.size && isSubsetOf(other)

    private fun copyWith(fill: (BoaSet) -> Unit): BoaSet {
        val out = BoaSet(frozen)
        for (item in items()) out.add(item)
        fill(out)
        return out
    }

    /** Kotlin interop: a plain LinkedHashSet copy (elements unwrapped). */
    fun toKotlinSet(): LinkedHashSet<Any?> = LinkedHashSet(items())

    /** A copy with the same elements, frozen or not as asked. */
    fun copy(frozen: Boolean = this.frozen): BoaSet {
        val out = BoaSet(frozen)
        for (item in items()) out.add(item)
        return out
    }

    override fun equals(other: Any?): Boolean = other is BoaSet && pyEquals(other)

    /** A frozenset's hash: independent of order, as two equal frozensets need. */
    override fun hashCode(): Int =
        if (frozen) items().fold(0x1f2e3d) { h, item -> h xor (Py.hash(item) * 0x2f0b3a1 + 0x5bd1e995) }
        else throw TypeError("unhashable type: 'set'")
    override fun toString(): String = Py.repr(this)

    companion object {
        fun of(vararg items: Any?): BoaSet {
            val s = BoaSet()
            for (item in items) s.add(item)
            return s
        }
    }
}

/**
 * Python's `range` type: a lazy arithmetic progression over arbitrary-precision
 * integers. Immutable, hashable, and equal to another range iff they denote
 * the same sequence (CPython semantics: `range(0) == range(2, 2, 3)`).
 */
class BoaRange(val start: BigInteger, val stop: BigInteger, val step: BigInteger) {

    init {
        require(step.signum() != 0) { "step must not be zero (checked by the constructor builtin)" }
    }

    /** Number of elements — `max(0, ceil((stop - start) / step))`. */
    val length: BigInteger by lazy {
        val span = if (step.signum() > 0) stop.subtract(start) else start.subtract(stop)
        val mag = step.abs()
        if (span.signum() <= 0) BigInteger.ZERO
        else span.add(mag).subtract(BigInteger.ONE).divide(mag)
    }

    /** The element at [index]; caller has already normalized/bounds-checked. */
    fun elementAt(index: BigInteger): BigInteger = start.add(index.multiply(step))

    /** O(1) membership for an exact integer value. */
    fun containsInt(v: BigInteger): Boolean {
        val inBounds =
            if (step.signum() > 0) v >= start && v < stop
            else v <= start && v > stop
        return inBounds && v.subtract(start).mod(step.abs()).signum() == 0
    }

    operator fun iterator(): Iterator<Any?> = object : Iterator<Any?> {
        private var cur = start
        private var remaining = length
        override fun hasNext(): Boolean = remaining.signum() > 0
        override fun next(): Any? {
            val v = cur
            cur = cur.add(step)
            remaining = remaining.subtract(BigInteger.ONE)
            return v
        }
    }

    /** CPython sequence equality: equal length, and same start/step where they matter. */
    fun pyEquals(other: BoaRange): Boolean {
        if (length != other.length) return false
        if (length.signum() == 0) return true
        if (start != other.start) return false
        if (length == BigInteger.ONE) return true
        return step == other.step
    }

    /** Hash consistent with [pyEquals]. */
    fun pyHash(): Int {
        var h = 0x72616e67
        h = h * 31 + length.hashCode()
        if (length.signum() != 0) h = h * 31 + start.hashCode()
        if (length > BigInteger.ONE) h = h * 31 + step.hashCode()
        return h
    }

    /** `range(0, 5)` / `range(1, 10, 2)` — step shown only when it isn't 1. */
    fun pyRepr(): String =
        if (step == BigInteger.ONE) "range($start, $stop)"
        else "range($start, $stop, $step)"

    override fun equals(other: Any?): Boolean = other is BoaRange && pyEquals(other)
    override fun hashCode(): Int = pyHash()
    override fun toString(): String = pyRepr()
}


/**
 * A user-defined function — the value a `def` statement binds.
 *
 * [defaults] were evaluated once, at def time (so a mutable default is the
 * same object across calls, faithfully reproducing Python's classic gotcha).
 * [closure] is the defining environment; calls create a child frame of it,
 * which is what makes closures and `nonlocal` work.
 *
 * [qualname] is the dotted path CPython 3.10+ reports in reprs and call
 * errors: `Person.greet` for a method, plain `name` (the default) everywhere
 * else. Set at construction by whoever knows the defining context — the
 * interpreter's `defineFunction` when executing a class body — so a
 * module-level function later *assigned* into a class body correctly keeps
 * its own name, as in CPython.
 *
 * [paramTypes] and [returnType] carry enforced annotations (`def f(x: int)
 * -> str`), populated by `defineFunction` **only** under `TYPE_ENFORCEMENT`;
 * with the feature off they stay empty/null and annotations are evaluated
 * and discarded, exactly CPython. `*args` / `**kwargs` annotations are never
 * enforced (per-element enforcement is a deferred design question), so those
 * names never appear in [paramTypes].
 */
class BoaFunction(
    name: String,
    val def: FunctionDef,
    val defaults: Map<String, Any?>,
    val closure: io.kixi.boa.Environment,
    qualname: String = name,
    val paramTypes: Map<String, BoaType> = emptyMap(),
    val returnType: BoaType? = null
) {
    /** `__name__`; a script may set it (functools.wraps copies the wrapped function's). */
    var name: String = name
        internal set

    /** `__qualname__`, which reprs and call errors show; settable as [name] is. */
    var qualname: String = qualname
        internal set

    /**
     * The function's own attributes, CPython's function `__dict__`:
     * `counter.calls = 0` on a function, `__wrapped__` and `__doc__` as
     * decorators set them. Live, so `f.__dict__.update(...)` works.
     */
    val attributes = BoaDict()

    /** `__annotations__`: each annotated parameter's annotation and `return`'s, as evaluated at the def (text under PEP 563). */
    var annotations: BoaDict? = null
        internal set

    /** `__doc__`: one set on the function, else the body's docstring, else None. */
    val doc: Any?
        get() = if (attributes.contains("__doc__")) attributes.getOrNull("__doc__")
        else (def.body.firstOrNull() as? ExprStmt)?.let { (it.expr as? Literal)?.value as? String }

    /**
     * The class whose body defined this function, set when that class is
     * created: CPython's `__class__` cell, which zero-argument `super()`
     * reads. Null for functions defined anywhere else.
     */
    var definingClass: BoaClass? = null
        internal set

    override fun toString(): String = Py.repr(this)
}


/**
 * A lazy, single-pass iterator value — what `map`, `filter`, `zip`,
 * `enumerate`, `reversed`, and `iter` return.
 *
 * [pyTypeName] is the CPython type name reported by `type()` and used in
 * reprs and error messages: `map`, `filter`, `zip`, `enumerate`, `reversed`,
 * `list_iterator`, `list_reverseiterator`, `range_iterator`,
 * `str_ascii_iterator`, `callable_iterator`, and so on. Like CPython
 * iterators, a BoaIterator is its own iterator (`iter(it) is it`), is always
 * truthy, hashes and compares by identity, and is consumed by iteration —
 * a second `list(it)` yields `[]`.
 */
open class BoaIterator(
    val pyTypeName: String,
    private val source: Iterator<Any?>
) : Iterator<Any?> {
    override fun hasNext(): Boolean = source.hasNext()
    override fun next(): Any? = source.next()
    override fun toString(): String = Py.repr(this)
}


/**
 * A dict view — what `d.keys()`, `d.values()`, and `d.items()` return.
 *
 * Views are *live*: they hold the dict, not a snapshot, so later insertions
 * show up (`k = d.keys(); d['b'] = 2; list(k)` includes `'b'`), exactly like
 * CPython. Reprs are `dict_keys([...])` / `dict_values([...])` /
 * `dict_items([...])`; keys and items views compare equal to sets (and to
 * each other) set-wise, while values views only ever equal themselves —
 * CPython's rules, pinned by the attr cross-check suite.
 */
class BoaDictView(val kind: Kind, val dict: BoaDict) {

    enum class Kind(val typeName: String, val iterName: String, val reversedName: String) {
        KEYS("dict_keys", "dict_keyiterator", "dict_reversekeyiterator"),
        VALUES("dict_values", "dict_valueiterator", "dict_reversevalueiterator"),
        ITEMS("dict_items", "dict_itemiterator", "dict_reverseitemiterator")
    }

    val size: Int get() = dict.size

    /** The view's type name: `dict_keys`, or `odict_keys` for an OrderedDict. */
    val typeName: String get() = dict.viewPrefix + kind.typeName.removePrefix("dict")

    /** The current elements, in dict insertion order (computed per use — live). */
    fun elements(): List<Any?> = when (kind) {
        Kind.KEYS -> dict.keys()
        Kind.VALUES -> dict.entries().map { it.second }
        Kind.ITEMS -> dict.entries().map { BoaTuple(listOf(it.first, it.second)) }
    }

    /** Membership: keys/items are O(1)-ish via the dict; values scan. */
    fun containsElement(item: Any?): Boolean = when (kind) {
        Kind.KEYS -> dict.contains(item)
        Kind.VALUES -> dict.entries().any { Py.elemEq(it.second, item) }
        Kind.ITEMS -> item is BoaTuple && item.size == 2 &&
                dict.contains(item.items[0]) &&
                Py.elemEq(dict.getOrNull(item.items[0]), item.items[1])
    }

    /**
     * CPython equality: keys and items views are set-like — equal to sets and
     * other keys/items views with the same elements; values views compare by
     * identity only (`d.values() == d.values()` is False).
     */
    fun pyEquals(other: Any?): Boolean {
        if (kind == Kind.VALUES) return this === other
        val otherElems: List<Any?> = when {
            other is BoaSet -> other.items()
            other is BoaDictView && other.kind != Kind.VALUES -> other.elements()
            else -> return false
        }
        val mine = elements()
        if (mine.size != otherElems.size) return false
        val mineSet = BoaSet()
        for (e in mine) mineSet.add(e)
        return otherElems.all { mineSet.contains(it) }
    }

    override fun equals(other: Any?): Boolean = pyEquals(other)
    override fun hashCode(): Int = System.identityHashCode(this)
    override fun toString(): String = Py.repr(this)
}


/**
 * A builtin method bound to its receiver — what `xs.append` evaluates to.
 *
 * Created fresh on every attribute access, but carrying CPython's equality:
 * two bound methods are `==` iff they are the same method of the *identical*
 * receiver (`x.append == x.append` is True; `[].append == [].append` is
 * False; `x.append is x.append` is False). [typeName] is the receiver's
 * Python type name, used in the repr and in qualified error messages
 * (`list.append() takes exactly one argument (2 given)`).
 *
 * Calling goes through [invoke], which receives the keyword map and the
 * BoaCall hook — so `xs.sort(key=lambda ...)` can call back into user code
 * exactly like `sorted(key=)` does.
 */
class BoaBoundMethod(
    val name: String,
    val typeName: String,
    val receiver: Any?,
    private val fn: (Any?, List<Any?>, Map<String, Any?>, BoaCall) -> Any?
) {
    operator fun invoke(args: List<Any?>, kwargs: Map<String, Any?>, call: BoaCall): Any? =
        fn(receiver, args, kwargs, call)

    override fun equals(other: Any?): Boolean =
        other is BoaBoundMethod && other.name == name &&
                Py.identical(other.receiver, receiver)

    override fun hashCode(): Int = name.hashCode() * 31 + System.identityHashCode(receiver)
    override fun toString(): String = Py.repr(this)
}