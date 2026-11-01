package io.kixi.boa.expr

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

/**
 * Operator semantics for Boa values — the dispatch layer between the
 * [Evaluator] and the numeric kernel in [Num].
 *
 * Everything here reproduces CPython 3.12 behavior and error messages:
 * sequence concatenation/repetition, set algebra, dict merge (`|`),
 * bool-as-int arithmetic (`True + True == 2` but `True | False` is a bool),
 * chained-comparison operators, membership, indexing and slicing.
 *
 * The Ki `Dec` type ([BigDecimal]) participates in arithmetic with `int`
 * and other `Dec` values; mixing `Dec` with `float` raises `TypeError`,
 * mirroring Python's `decimal.Decimal`.
 */
object Ops {

    private val INT_MAX = BigInteger.valueOf(Int.MAX_VALUE.toLong())

    // ── binary operators ─────────────────────────────────────────────────────

    /**
     * `l op r`. When either operand is an instance of a script's class, its
     * methods (`__add__`, `__radd__`, ...) come first, with CPython's
     * protocol ([SpecialMethods.binary]); what they leave (NotImplemented)
     * gets the built-in rules and messages of [builtinBinary], which hold
     * CPython's sequence fallbacks (`[1] * n` by `n.__index__`).
     */
    fun binary(op: TokenType, l: Any?, r: Any?): Any? {
        if (l is BoaInstance || r is BoaInstance) {
            val v = SpecialMethods.binary(op, l, r)
            if (v !== BoaNotImplemented) return v
        }
        return builtinBinary(op, l, r)
    }

    /** [binary] by the built-in types' rules alone, without asking an instance's methods. */
    internal fun builtinBinary(op: TokenType, l: Any?, r: Any?): Any? = when {
        // Ki units: `±` and `⚭` always, the arithmetic operators whenever a
        // quantity or measure meets a number, quantity or measure. Any other
        // pairing ("a" + 5cm) falls through to CPython's own message below.
        op == TokenType.PLUSMINUS || op == TokenType.COMBINE -> Quantities.binary(op, l, r)
        op in UNIT_ARITHMETIC && Quantities.applies(l, r) -> Quantities.binary(op, l, r)
        // `Path('data') / 'run1.csv'`, and `'data' / Path('run1.csv')`.
        op == TokenType.SLASH && (l is BoaPath && (r is BoaPath || r is String) || r is BoaPath && l is String) ->
            BoaPath.of(l).join(BoaPath.of(r))
        // `int | None`, `str | Path`: a union of types (types.UnionType).
        op == TokenType.PIPE && Typing.isUnion(l, r) -> Typing.union(listOf(l, r), fromTyping = false)
        // `datetime` values: `date - date`, `datetime + timedelta`, `timedelta * 2`.
        DateTimeModule.applies(l, r) ->
            DateTimeModule.binary(op, l, r).let { if (it === PyObject.NO_ATTR) pythonBinary(op, l, r) else it }
        // A Kotlin type's own operators (`Counter + Counter`, `deque * 2`, `{} | OrderedDict()`).
        else -> PyObject.binary(op, l, r).let { if (it === PyObject.NO_ATTR) pythonBinary(op, l, r) else it }
    }

    private val UNIT_ARITHMETIC = setOf(
        TokenType.PLUS, TokenType.MINUS, TokenType.STAR, TokenType.SLASH,
        TokenType.DSLASH, TokenType.PERCENT, TokenType.DSTAR
    )

    private fun pythonBinary(op: TokenType, l: Any?, r: Any?): Any? = when (op) {
        TokenType.PLUS -> plus(l, r)
        TokenType.MINUS -> minus(l, r)
        TokenType.STAR -> times(l, r)
        TokenType.SLASH -> checkedNumeric("/", op, l, r)
        TokenType.DSLASH -> checkedNumeric("//", op, l, r)
        // A str or bytes on the left formats (printf style); anything else is modulo.
        TokenType.PERCENT -> when (l) {
            is String -> StrFormat.printf(l, r)
            is BoaBytes -> StrFormat.printf(l, r)
            else -> checkedNumeric("%", op, l, r)
        }
        TokenType.DSTAR -> checkedNumeric("** or pow()", op, l, r)
        TokenType.PIPE -> pipe(l, r)
        TokenType.AMP -> amp(l, r)
        TokenType.CARET -> caret(l, r)
        TokenType.LSHIFT, TokenType.RSHIFT -> shift(op, l, r)
        // Matrix multiplication: no built-in type has it (a class gives it with __matmul__).
        TokenType.AT -> unsupported("@", l, r)
        TokenType.DOTDOT -> rangeLiteral(l, r, inclusive = true)
        TokenType.DOTDOTLT -> rangeLiteral(l, r, inclusive = false)
        else -> throw IllegalStateException("bad binary op $op")
    }

    /**
     * The Boa range literal: `a..b` (inclusive) and `a..<b` (exclusive end).
     * Pure surface syntax over the Python `range` type — `1..3` is the same
     * object as `range(1, 4)`, with all of BoaRange's semantics (laziness,
     * O(1) membership, slicing, sequence equality). Step is always 1; bounds
     * must be ints (bool counts, as everywhere in Python). An empty span
     * (`5..1`) is an empty range, matching both Kotlin and `range(5, 1)`.
     */
    private fun rangeLiteral(l: Any?, r: Any?, inclusive: Boolean): BoaRange {
        val op = if (inclusive) ".." else "..<"
        val lo = Py.index(l)
            ?: throw TypeError("'$op' range bounds must be int, not '${Py.typeName(l)}'")
        val hi = Py.index(r)
            ?: throw TypeError("'$op' range bounds must be int, not '${Py.typeName(r)}'")
        val stop = if (inclusive) hi.add(java.math.BigInteger.ONE) else hi
        return BoaRange(lo, stop, java.math.BigInteger.ONE)
    }

    private fun plus(l: Any?, r: Any?): Any? = when {
        Py.isNumber(l) && Py.isNumber(r) -> numeric(TokenType.PLUS, l, r)
        l is String ->
            if (r is String) l + r
            else throw TypeError("can only concatenate str (not \"${Py.typeName(r)}\") to str")
        l is BoaTuple -> Py.tupleItems(r)?.let { BoaTuple(l.items + it) }
            ?: throw TypeError("can only concatenate tuple (not \"${Py.typeName(r)}\") to tuple")
        // An instance of a tuple subclass (a namedtuple) concatenates as its tuple.
        l is BoaInstance && l.payload is BoaTuple -> plus(l.payload, r)
        l is List<*> ->
            if (r is List<*> && r !is BoaTuple) ArrayList<Any?>(l).apply { addAll(r) }
            else throw TypeError("can only concatenate list (not \"${Py.typeName(r)}\") to list")
        l is BoaBytes ->
            if (r is BoaBytes) BoaBytes(l.data + r.data)
            else throw TypeError("can't concat ${Py.typeName(r)} to bytes")
        else -> unsupported("+", l, r)
    }

    private fun minus(l: Any?, r: Any?): Any? = when {
        Py.isNumber(l) && Py.isNumber(r) -> numeric(TokenType.MINUS, l, r)
        l is BoaSet && r is BoaSet -> l.difference(r)
        else -> unsupported("-", l, r)
    }

    private fun times(l: Any?, r: Any?): Any? = when {
        Py.isNumber(l) && Py.isNumber(r) -> numeric(TokenType.STAR, l, r)
        // The left operand repeats when it is a sequence, as in CPython, so
        // `[1] * 'a'` names the str; an instance of a tuple subclass (a
        // namedtuple) repeats as its tuple.
        l is String -> l.repeat(repeatCount(r))
        l is BoaTuple -> BoaTuple(repeatList(l.items, repeatCount(r)))
        l is List<*> -> repeatList(l, repeatCount(r))
        l is BoaBytes -> repeatBytes(l, repeatCount(r))
        l is BoaInstance && l.payload is BoaTuple -> times(l.payload, r)
        r is String -> r.repeat(repeatCount(l))
        r is BoaTuple -> BoaTuple(repeatList(r.items, repeatCount(l)))
        r is List<*> -> repeatList(r, repeatCount(l))
        r is BoaBytes -> repeatBytes(r, repeatCount(l))
        r is BoaInstance && r.payload is BoaTuple -> times(l, r.payload)
        else -> unsupported("*", l, r)
    }

    internal fun repeatCount(v: Any?): Int {
        val n = Py.index(v)
            ?: throw TypeError("can't multiply sequence by non-int of type '${Py.typeName(v)}'")
        if (n.signum() <= 0) return 0
        if (n > INT_MAX) throw OverflowError("repeated sequence is too long")
        return n.toInt()
    }

    private fun repeatBytes(b: BoaBytes, count: Int): BoaBytes {
        if (count.toLong() * b.size > Int.MAX_VALUE) throw OverflowError("repeated bytes are too long")
        val out = ByteArray(b.size * count)
        for (k in 0 until count) b.data.copyInto(out, k * b.size)
        return BoaBytes(out)
    }

    private fun repeatList(items: List<Any?>, count: Int): MutableList<Any?> {
        val out = ArrayList<Any?>(items.size * count)
        for (i in 0 until count) out.addAll(items)
        return out
    }

    private fun pipe(l: Any?, r: Any?): Any? = when {
        l is Boolean && r is Boolean -> l || r
        isIntLike(l) && isIntLike(r) -> Py.asBigInt(l)!!.or(Py.asBigInt(r)!!)
        l is BoaSet && r is BoaSet -> l.union(r)
        l is BoaDict && r is BoaDict -> l.merged(r)
        else -> unsupported("|", l, r)
    }

    private fun amp(l: Any?, r: Any?): Any? = when {
        l is Boolean && r is Boolean -> l && r
        isIntLike(l) && isIntLike(r) -> Py.asBigInt(l)!!.and(Py.asBigInt(r)!!)
        l is BoaSet && r is BoaSet -> l.intersection(r)
        else -> unsupported("&", l, r)
    }

    private fun caret(l: Any?, r: Any?): Any? = when {
        l is Boolean && r is Boolean -> l != r
        isIntLike(l) && isIntLike(r) -> Py.asBigInt(l)!!.xor(Py.asBigInt(r)!!)
        l is BoaSet && r is BoaSet -> l.symmetricDifference(r)
        else -> unsupported("^", l, r)
    }

    private fun shift(op: TokenType, l: Any?, r: Any?): Any? {
        val sym = if (op == TokenType.LSHIFT) "<<" else ">>"
        if (!isIntLike(l) || !isIntLike(r)) unsupported(sym, l, r)
        val base = Py.asBigInt(l)!!
        val count = Py.asBigInt(r)!!
        if (count.signum() < 0) throw ValueError("negative shift count")
        if (count > INT_MAX) throw OverflowError("shift count too large")
        return if (op == TokenType.LSHIFT) base.shiftLeft(count.toInt())
        else base.shiftRight(count.toInt())
    }

    private fun isIntLike(v: Any?): Boolean = v is Boolean || v is BigInteger

    /**
     * The number-only gate in front of [numeric] for `/`, `//`, `%` and `**`
     * — the same [Py.isNumber] screen [plus]/[minus]/[times] apply in their
     * own dispatch. Without it a non-number reaches [Num.toDouble] and leaks
     * a Kotlin exception (`"a" / 2`, `None ** 2`) instead of raising
     * CPython's TypeError.
     *
     * [sym] is the operator as CPython names it in the message: the plain
     * symbol for `/`, `//` and `%`, but `** or pow()` for exponentiation —
     * `unsupported operand type(s) for ** or pow(): 'str' and 'int'`.
     *
     * `str % x` and `bytes % x` never reach it: [pythonBinary] sends them to
     * printf-style formatting ([StrFormat.printf]), as CPython does.
     */
    private fun checkedNumeric(sym: String, op: TokenType, l: Any?, r: Any?): Any {
        if (!Py.isNumber(l) || !Py.isNumber(r)) unsupported(sym, l, r)
        return numeric(op, l, r)
    }

    /** Arithmetic between numbers, with bools coerced to ints and Dec handled here. */
    private fun numeric(op: TokenType, l0: Any?, r0: Any?): Any {
        val l = if (l0 is Boolean) Py.asBigInt(l0)!! else l0!!
        val r = if (r0 is Boolean) Py.asBigInt(r0)!! else r0!!
        if (l is BigDecimal || r is BigDecimal) return decimal(op, l, r, l0, r0)
        return when (op) {
            TokenType.PLUS -> Num.add(l, r)
            TokenType.MINUS -> Num.sub(l, r)
            TokenType.STAR -> Num.mul(l, r)
            TokenType.SLASH -> Num.trueDiv(l, r)
            TokenType.DSLASH -> Num.floorDiv(l, r)
            TokenType.PERCENT -> Num.mod(l, r)
            TokenType.DSTAR -> Num.pow(l, r)
            else -> throw IllegalStateException("bad numeric op $op")
        }
    }

    // ── Dec (Ki) arithmetic ─────────────────────────────────────────────────

    /** 28 significant digits, like Python's default `decimal` context. */
    private val DEC_CONTEXT = MathContext(28, RoundingMode.HALF_EVEN)

    private fun decimal(op: TokenType, l: Any?, r: Any?, l0: Any?, r0: Any?): Any {
        val sym = when (op) {
            TokenType.PLUS -> "+"; TokenType.MINUS -> "-"; TokenType.STAR -> "*"
            TokenType.SLASH -> "/"; TokenType.DSLASH -> "//"; TokenType.PERCENT -> "%"
            TokenType.DSTAR -> "**"
            else -> "?"
        }
        val a = asDec(l) ?: unsupported(sym, l0, r0)
        val b = asDec(r) ?: unsupported(sym, l0, r0)
        return when (op) {
            TokenType.PLUS -> a.add(b)
            TokenType.MINUS -> a.subtract(b)
            TokenType.STAR -> a.multiply(b)
            TokenType.SLASH -> {
                if (b.signum() == 0) throw ZeroDivisionError("division by zero")
                a.divide(b, DEC_CONTEXT)
            }
            TokenType.DSLASH -> {
                if (b.signum() == 0) throw ZeroDivisionError("integer division or modulo by zero")
                a.divideToIntegralValue(b) // Decimal // truncates toward zero, like Python's decimal
            }
            TokenType.PERCENT -> {
                if (b.signum() == 0) throw ZeroDivisionError("integer division or modulo by zero")
                a.remainder(b) // sign of dividend, like Python's decimal
            }
            TokenType.DSTAR -> {
                val exp = Py.asBigInt(r)
                    ?: throw BoaUnsupported("Dec ** requires an int exponent")
                if (exp.bitLength() > 31) throw BoaUnsupported("exponent too large")
                val e = exp.toInt()
                if (e >= 0) a.pow(e)
                else {
                    if (a.signum() == 0)
                        throw ZeroDivisionError("0.0 cannot be raised to a negative power")
                    BigDecimal.ONE.divide(a.pow(-e), DEC_CONTEXT)
                }
            }
            else -> throw IllegalStateException("bad Dec op $op")
        }
    }

    /** Dec mixes with int (and bool) but not float — like Python's `decimal.Decimal`. */
    private fun asDec(v: Any?): BigDecimal? = when (v) {
        is BigDecimal -> v
        is BigInteger -> BigDecimal(v)
        else -> null
    }

    // ── unary operators ──────────────────────────────────────────────────────

    /** `-v`, `+v`, `~v`; an instance by its class's `__neg__`, `__pos__`, `__invert__`. */
    fun unary(op: TokenType, v: Any?): Any? {
        if (v is BoaInstance) return SpecialMethods.unary(op, v)
        if (v is PyObject) v.pyUnary(op).let { if (it !== PyObject.NO_ATTR) return it }
        if (Quantities.isUnitValue(v)) Quantities.unary(op, v)?.let { return it }
        DateTimeModule.unary(op, v)?.let { return it }
        return pythonUnary(op, v)
    }

    private fun pythonUnary(op: TokenType, v: Any?): Any? = when (op) {
        TokenType.MINUS -> when (v) {
            is Boolean -> Py.asBigInt(v)!!.negate()
            is BigInteger -> v.negate()
            is Double -> -v
            is BigDecimal -> v.negate()
            else -> throw TypeError("bad operand type for unary -: '${Py.typeName(v)}'")
        }
        TokenType.PLUS -> when (v) {
            is Boolean -> Py.asBigInt(v)
            is BigInteger, is Double, is BigDecimal -> v
            else -> throw TypeError("bad operand type for unary +: '${Py.typeName(v)}'")
        }
        TokenType.TILDE -> when (v) {
            is Boolean -> Py.asBigInt(v)!!.not()
            is BigInteger -> v.not()
            else -> throw TypeError("bad operand type for unary ~: '${Py.typeName(v)}'")
        }
        else -> throw IllegalStateException("bad unary op $op")
    }

    // ── comparison / membership / identity ──────────────────────────────────

    /** `l op r` read for truth: what `sorted`, `min`, `max`, rules and `when` matchers ask. */
    fun compare(op: CmpOp, l: Any?, r: Any?): Boolean = when (op) {
        CmpOp.EQ -> Py.eq(l, r)
        CmpOp.NE ->
            if (l is BoaInstance || r is BoaInstance) Py.truthy(SpecialMethods.richCompare(op, l, r))
            else !Py.eq(l, r)
        CmpOp.IS -> Py.identical(l, r)
        CmpOp.IS_NOT -> !Py.identical(l, r)
        CmpOp.IN -> contains(r, l)
        CmpOp.NOT_IN -> !contains(r, l)
        CmpOp.LT, CmpOp.LE, CmpOp.GT, CmpOp.GE -> Py.truthy(ordered(op, l, r))
    }

    /**
     * `l op r` as the comparison operators give it: a bool, except that a
     * class's comparison method may return any object (`==`, `!=` and the
     * ordering operators), which a list or tuple comparison passes on from
     * the first items that differ.
     */
    fun richCompare(op: CmpOp, l: Any?, r: Any?): Any? = when (op) {
        CmpOp.EQ, CmpOp.NE ->
            if (l is BoaInstance || r is BoaInstance) SpecialMethods.richCompare(op, l, r) else compare(op, l, r)
        CmpOp.LT, CmpOp.LE, CmpOp.GT, CmpOp.GE -> ordered(op, l, r)
        else -> compare(op, l, r)
    }

    private fun ordered(op: CmpOp, l: Any?, r: Any?): Any? {
        if (l is BoaInstance || r is BoaInstance) return SpecialMethods.richCompare(op, l, r)
        // Lists and tuples order at their first unequal items, by those
        // items' own comparison for [op] (CPython's list and tuple
        // richcompare), so `(P(1), 'x') < (P(2), 'y')` asks `P.__lt__`.
        if (l is BoaTuple && r is BoaTuple) return sequenceOrdered(op, l.items, r.items)
        if (l is List<*> && r is List<*>) return sequenceOrdered(op, l, r)
        // Slices order as the tuples of their start, stop and step.
        if (l is BoaSlice && r is BoaSlice) return ordered(op, l.asTuple(), r.asTuple())
        // Any comparison involving NaN is False.
        if (Py.isNumber(l) && Py.isNumber(r)) {
            if (l is Double && l.isNaN() || r is Double && r.isNaN()) return false
        }
        // A Kotlin type's own ordering (a deque's, Counter's inclusion).
        if (l is PyObject) l.pyRichCompare(op, r).let { if (it !== PyObject.NO_ATTR) return it }
        // Sets order by subset relation (a partial order).
        if (l is BoaSet && r is BoaSet) {
            return when (op) {
                CmpOp.LE -> l.isSubsetOf(r)
                CmpOp.GE -> r.isSubsetOf(l)
                CmpOp.LT -> l.size < r.size && l.isSubsetOf(r)
                CmpOp.GT -> r.size < l.size && r.isSubsetOf(l)
                else -> throw IllegalStateException()
            }
        }
        val c = Py.tryCompare(l, r) ?: throw TypeError(
            "'${op.sym}' not supported between instances of '${Py.typeName(l)}' and '${Py.typeName(r)}'"
        )
        return when (op) {
            CmpOp.LT -> c < 0
            CmpOp.LE -> c <= 0
            CmpOp.GT -> c > 0
            CmpOp.GE -> c >= 0
            else -> throw IllegalStateException()
        }
    }

    /** [ordered] for two lists or two tuples: the first unequal items decide; else the lengths. */
    private fun sequenceOrdered(op: CmpOp, a: List<Any?>, b: List<Any?>): Any? {
        val n = minOf(a.size, b.size)
        for (i in 0 until n) {
            if (Py.elemEq(a[i], b[i])) continue
            return ordered(op, a[i], b[i])
        }
        return when (op) {
            CmpOp.LT -> a.size < b.size
            CmpOp.LE -> a.size <= b.size
            CmpOp.GT -> a.size > b.size
            CmpOp.GE -> a.size >= b.size
            else -> throw IllegalStateException()
        }
    }

    /**
     * Python `item in container`. A container's elements are compared as
     * `element == item` after an identity check, CPython's order, so an
     * element's `__eq__` is asked first; an instance container answers by
     * its class's `__contains__` or by iteration ([SpecialMethods.contains]).
     */
    fun contains(container: Any?, item: Any?): Boolean = when (container) {
        is String ->
            // Str.indexOf rather than char contains: a lone-surrogate item
            // must not match inside a surrogate pair (see Str.indexOf KDoc).
            // A str subclass (a StrEnum member) is searched for as its text.
            if (item is String) Str.indexOf(container, item, 0, Str.len(container)) >= 0
            else if (item is BoaInstance && item.payload is String) contains(container, item.payload)
            else throw TypeError("'in <string>' requires string as left operand, not ${Py.typeName(item)}")
        is BoaTuple -> container.items.any { Py.elemEq(it, item) }
        is List<*> -> container.any { Py.elemEq(it, item) }
        is BoaSet -> container.contains(item)
        is BoaDict -> container.contains(item)
        is BoaDictView -> container.containsElement(item)
        // An instance is searched for with `==`, as CPython does for anything but an int.
        is BoaRange -> if (item is BoaInstance) container.iterator().asSequence().any { Py.elemEq(it, item) }
        else rangeContains(container, item)
        is BoaInstance -> SpecialMethods.contains(container, item)
        is BoaClass -> SpecialMethods.classContains(container, item)
        is BoaIterator -> {
            // Membership over an iterator searches (and consumes) it, like CPython.
            var found = false
            while (container.hasNext()) {
                val elem = container.next()
                if (Py.elemEq(elem, item)) {
                    found = true
                    break
                }
            }
            found
        }
        is PyObject -> container.pyContains(item) ?: run {
            val it = Py.iterator(container)
            var found = false
            while (it.hasNext()) {
                val elem = it.next()
                if (Py.elemEq(elem, item)) { found = true; break }
            }
            found
        }
        else -> (if (Bags.isValue(container)) Bags.contains(container!!, item) else null)
            ?: throw TypeError("argument of type '${Py.typeName(container)}' is not iterable")
    }

    // ── subscripting & slicing ──────────────────────────────────────────────

    /** `target[index]`; an instance by its class's `__getitem__`, which gets a slice as a `slice` object. */
    fun getItem(target: Any?, index: Any?): Any? {
        return when (target) {
            is BoaInstance -> SpecialMethods.getItem(target, index)
            is BoaBytes -> {
                if (index is BoaSlice) {
                    val idx = sliceIndices(target.size, index)
                    return BoaBytes(ByteArray(idx.size) { target.data[idx[it]] })
                }
                val i = intIndex(index, "byte")
                val j = normIndex(i, target.size) ?: throw IndexError("index out of range")
                BigInteger.valueOf(target[j].toLong())
            }
            is String -> {
                if (index is BoaSlice) return sliceString(target, index)
                val i = Py.index(index)
                    ?: throw TypeError("string indices must be integers, not '${Py.typeName(index)}'")
                val j = normIndex(i, Str.len(target)) ?: throw IndexError("string index out of range")
                Str.at(target, j)
            }
            is BoaTuple -> {
                if (index is BoaSlice) return BoaTuple(sliceList(target.items, index))
                val i = intIndex(index, "tuple")
                val j = normIndex(i, target.items.size) ?: throw IndexError("tuple index out of range")
                target.items[j]
            }
            is List<*> -> {
                if (index is BoaSlice) return sliceList(target, index)
                val i = intIndex(index, "list")
                val j = normIndex(i, target.size) ?: throw IndexError("list index out of range")
                target[j]
            }
            // A slice is a key like any other (hashable since Python 3.12).
            is BoaDict -> target.getItem(index)
            is BoaRange -> {
                if (index is BoaSlice) return rangeSlice(target, index)
                val i = intIndex(index, "range")
                val j = if (i.signum() < 0) i.add(target.length) else i
                if (j.signum() < 0 || j >= target.length)
                    throw IndexError("range object index out of range")
                target.elementAt(j)
            }
            // A class: its metaclass's `__getitem__` (`Color['RED']`), else `__class_getitem__`.
            is BoaClass -> SpecialMethods.classGetItem(target, index).let {
                if (it !== PyObject.NO_ATTR) it else Typing.subscript(target, index)
            }
            is BoaType -> Typing.subscript(target, index)
            is PyObject -> {
                val v = target.pyGetItem(index)
                if (v === PyObject.NO_ATTR) throw TypeError("'${Py.typeName(target)}' object is not subscriptable")
                v
            }
            else -> throw TypeError("'${Py.typeName(target)}' object is not subscriptable")
        }
    }

    /** `target[index] = value`; an instance by its class's `__setitem__`. */
    fun setItem(target: Any?, index: Any?, value: Any?) {
        when (target) {
            is BoaInstance -> SpecialMethods.setItem(target, index, value)
            is MutableList<*> -> {
                @Suppress("UNCHECKED_CAST")
                if (index is BoaSlice) return assignSlice(target as MutableList<Any?>, index, value)
                val i = intIndex(index, "list")
                val j = normIndex(i, target.size)
                    ?: throw IndexError("list assignment index out of range")
                @Suppress("UNCHECKED_CAST")
                (target as MutableList<Any?>)[j] = value
            }
            is BoaDict -> target.setItem(index, value)
            is BoaTuple -> throw TypeError("'tuple' object does not support item assignment")
            is String -> throw TypeError("'str' object does not support item assignment")
            else -> if (!(target is PyObject && target.pySetItem(index, value)))
                throw TypeError("'${Py.typeName(target)}' object does not support item assignment")
        }
    }

    /**
     * `xs[a:b] = items` and `xs[a:b:c] = items`, as CPython's list does: the
     * items are read first (so `xs[1:3] = xs` sees the old list); a simple
     * slice (step 1) is replaced by any number of items, inserting when it
     * is empty (`xs[5:] = [7]` appends); an extended slice takes exactly as
     * many items as it selects.
     */
    private fun assignSlice(list: MutableList<Any?>, s: BoaSlice, value: Any?) {
        val items = ArrayList<Any?>()
        val it = try {
            Py.iterator(value)
        } catch (e: TypeError) {
            throw TypeError("can only assign an iterable")
        }
        while (it.hasNext()) items.add(it.next())
        // Each bound is read once, step first, as CPython's PySlice_Unpack does.
        val step = s.step
        val lower = s.lower
        val upper = s.upper
        if (step == null || step == BigInteger.ONE) {
            val len = list.size
            fun clamp(v: BigInteger?, default: Int): Int {
                if (v == null) return default
                val big = if (v.signum() < 0) v.add(BigInteger.valueOf(len.toLong())) else v
                return when {
                    big.signum() < 0 -> 0
                    big > BigInteger.valueOf(len.toLong()) -> len
                    else -> big.toInt()
                }
            }
            val start = clamp(lower, 0)
            val stop = maxOf(start, clamp(upper, len))
            list.subList(start, stop).clear()
            list.addAll(start, items)
            return
        }
        val indices = sliceIndices(list.size, BoaSlice(lower, upper, step))
        if (indices.size != items.size) throw ValueError(
            "attempt to assign sequence of size ${items.size} to extended slice of size ${indices.size}"
        )
        for (k in indices.indices) list[indices[k]] = items[k]
    }

    /**
     * `del container[index]`: a list's item or slice, a dict's key, with
     * CPython's errors (note its two wordings: a tuple or str "doesn't
     * support item deletion", anything else "does not").
     */
    fun delItem(target: Any?, index: Any?) {
        // An instance by its class's `__delitem__`.
        if (target is BoaInstance) return SpecialMethods.delItem(target, index)
        when (target) {
            is MutableList<*> -> {
                if (index is BoaSlice) {
                    val indices = sliceIndices(target.size, index)
                    for (i in indices.sortedDescending()) target.removeAt(i)
                    return
                }
                val i = intIndex(index, "list")
                val j = normIndex(i, target.size) ?: throw IndexError("list assignment index out of range")
                target.removeAt(j)
            }
            is BoaDict -> {
                // A dict subclass's own `__delitem__` (Counter's ignores a missing key).
                if (target is PyObject && target.pyDelItem(index)) return
                if (!target.contains(index)) throw KeyError(index)
                target.delItem(index)
            }
            is BoaTuple -> throw TypeError("'tuple' object doesn't support item deletion")
            is String -> throw TypeError("'str' object doesn't support item deletion")
            else -> if (!(target is PyObject && target.pyDelItem(index)))
                throw TypeError("'${Py.typeName(target)}' object does not support item deletion")
        }
    }

    private fun intIndex(index: Any?, container: String): BigInteger =
        Py.index(index)
            ?: throw TypeError("$container indices must be integers or slices, not ${Py.typeName(index)}")

    /** Maps a possibly-negative index into [0, len); null when out of range. */
    private fun normIndex(i: BigInteger, len: Int): Int? {
        val big = if (i.signum() < 0) i.add(BigInteger.valueOf(len.toLong())) else i
        if (big.signum() < 0 || big >= BigInteger.valueOf(len.toLong())) return null
        return big.toInt()
    }

    /**
     * Python's `slice`: what `x[a:b:c]` passes to the container, and what
     * `slice(a, b, c)` makes. Its bounds are whatever the expressions gave
     * ([startValue], [stopValue], [stepValue], None when left out), so a
     * class's `__getitem__` gets `slice('A', 'C', None)` for `plate['A':'C']`.
     * The built-in sequences read them as ints through [lower], [upper] and
     * [step], with CPython's message for anything else; each read converts
     * (calling `__index__` on an object that has it), so a reader takes each
     * once. Equal, ordered and hashed as the tuple of its three values
     * (hashable since Python 3.12); its attributes are read-only.
     */
    internal class BoaSlice(val startValue: Any?, val stopValue: Any?, val stepValue: Any?) : PyObject {

        /** The start as an int, or null when it is None. */
        val lower: BigInteger? get() = bound(startValue)

        /** The stop as an int, or null when it is None. */
        val upper: BigInteger? get() = bound(stopValue)

        /** The step as an int, or null when it is None. */
        val step: BigInteger? get() = bound(stepValue)

        private fun bound(v: Any?): BigInteger? = if (v == null) null else Py.index(v)
            ?: throw TypeError("slice indices must be integers or None or have an __index__ method")

        /** `(start, stop, step)`, which equality, ordering and hashing go by. */
        fun asTuple(): BoaTuple = BoaTuple(listOf(startValue, stopValue, stepValue))

        override val pyType: BoaType get() = Builtins.SLICE

        override fun pyRepr(): String =
            "slice(${Py.repr(startValue)}, ${Py.repr(stopValue)}, ${Py.repr(stepValue)})"

        override fun pyEq(other: Any?): Boolean = other is BoaSlice && Py.eq(asTuple(), other.asTuple())

        override fun pyHash(): Int = Py.hash(asTuple())

        override fun attr(name: String): Any? = when (name) {
            "start" -> startValue
            "stop" -> stopValue
            "step" -> stepValue
            "indices" -> method("indices") { args, kwargs ->
                if (kwargs.isNotEmpty()) throw TypeError("slice.indices() takes no keyword arguments")
                if (args.size != 1) throw TypeError("slice.indices() takes exactly one argument (${args.size} given)")
                indices(args[0])
            }
            else -> PyObject.NO_ATTR
        }

        override fun pySetAttr(name: String, value: Any?): Boolean {
            if (name == "start" || name == "stop" || name == "step") throw AttributeError("readonly attribute")
            return false
        }

        /**
         * `s.indices(length)`: the start, stop and step a sequence of that
         * length would use, as CPython's `_PySlice_GetLongIndices` computes
         * them, in full precision.
         */
        private fun indices(length: Any?): BoaTuple {
            val len = Py.index(length)
                ?: throw TypeError("'${Py.typeName(length)}' object cannot be interpreted as an integer")
            if (len.signum() < 0) throw ValueError("length should not be negative")
            val st = step ?: BigInteger.ONE
            if (st.signum() == 0) throw ValueError("slice step cannot be zero")
            val negative = st.signum() < 0
            val low = if (negative) BigInteger.ONE.negate() else BigInteger.ZERO
            val high = if (negative) len.add(low) else len
            fun clamp(v: BigInteger?, default: BigInteger): BigInteger {
                if (v == null) return default
                val x = if (v.signum() < 0) v.add(len) else v
                return when {
                    x < low -> low
                    x > high -> high
                    else -> x
                }
            }
            val start = clamp(lower, if (negative) high else low)
            val stop = clamp(upper, if (negative) low else high)
            return BoaTuple(listOf(start, stop, st))
        }
    }

    private fun sliceList(items: List<Any?>, s: BoaSlice): MutableList<Any?> {
        val out = ArrayList<Any?>()
        for (i in sliceIndices(items.size, s)) out.add(items[i])
        return out
    }

    /**
     * String slicing over *code points* ([Str], `BoaStrings-design.md`): the
     * slice length and every picked position are code-point values, so
     * `"a😀b"[::-1]` reverses to `"b😀a"` instead of splitting the surrogate
     * pair. Flat strings keep the original char loop untouched.
     */
    private fun sliceString(s: String, sl: BoaSlice): String {
        val sb = StringBuilder()
        if (Str.isFlat(s)) {
            for (i in sliceIndices(s.length, sl)) sb.append(s[i])
        } else {
            val cps = Str.codePoints(s)
            for (i in sliceIndices(cps.size, sl)) sb.append(cps[i])
        }
        return sb.toString()
    }

    /** CPython `slice.indices(len)` logic. */
    internal fun sliceIndices(len: Int, s: BoaSlice): List<Int> {
        val step = s.step?.let {
            if (it.signum() == 0) throw ValueError("slice step cannot be zero")
            if (it.abs() > INT_MAX) if (it.signum() > 0) Int.MAX_VALUE else -Int.MAX_VALUE
            else it.toInt()
        } ?: 1

        fun clampIndex(v: BigInteger?, default: Int, negDefault: Int): Int {
            if (v == null) return if (step > 0) default else negDefault
            var x = if (v.abs() > INT_MAX) (if (v.signum() > 0) Int.MAX_VALUE else -Int.MAX_VALUE).toLong()
            else v.toLong()
            if (x < 0) x += len
            return when {
                x < 0 -> if (step > 0) 0 else -1
                x >= len -> if (step > 0) len else len - 1
                else -> x.toInt()
            }
        }

        val start = clampIndex(s.lower, 0, len - 1)
        val stop = clampIndex(s.upper, len, -1)
        val out = ArrayList<Int>()
        if (step > 0) {
            var i = start
            while (i < stop) { out.add(i); i += step }
        } else {
            var i = start
            while (i > stop) { out.add(i); i += step }
        }
        return out
    }

    // ── range support ───────────────────────────────────────────────────────

    /**
     * `x in range(...)` — CPython scans with `==` (O(1) fast path for ints),
     * so any numerically integral value can match and non-numbers are simply
     * absent rather than an error. The conversion is [Py.exactInt], shared
     * with `range.index`/`range.count` in `Methods` so membership and the
     * methods can never disagree about which values are range elements.
     */
    private fun rangeContains(r: BoaRange, item: Any?): Boolean {
        val exact = Py.exactInt(item)
        return exact != null && r.containsInt(exact)
    }

    /** Slicing a range yields a range (CPython), computed in full precision. */
    private fun rangeSlice(r: BoaRange, s: BoaSlice): BoaRange {
        val len = r.length
        val sstep = s.step ?: java.math.BigInteger.ONE
        if (sstep.signum() == 0) throw ValueError("slice step cannot be zero")
        val one = java.math.BigInteger.ONE
        val zero = java.math.BigInteger.ZERO
        val negOne = one.negate()

        fun clamp(v: java.math.BigInteger?, def: java.math.BigInteger, negDef: java.math.BigInteger): java.math.BigInteger {
            if (v == null) return if (sstep.signum() > 0) def else negDef
            var x: java.math.BigInteger = v
            if (x.signum() < 0) x = x.add(len)
            return when {
                x.signum() < 0 -> if (sstep.signum() > 0) zero else negOne
                x >= len -> if (sstep.signum() > 0) len else len.subtract(one)
                else -> x
            }
        }

        val istart = clamp(s.lower, zero, len.subtract(one))
        val istop = clamp(s.upper, len, negOne)
        return BoaRange(
            r.start.add(istart.multiply(r.step)),
            r.start.add(istop.multiply(r.step)),
            r.step.multiply(sstep)
        )
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private fun unsupported(sym: String, l: Any?, r: Any?): Nothing =
        throw TypeError(
            "unsupported operand type(s) for $sym: '${Py.typeName(l)}' and '${Py.typeName(r)}'"
        )
}