package io.kixi.boa.expr

import java.math.BigInteger

/**
 * `NotImplemented`: what a class's binary or comparison method returns to
 * say "not with this operand", so the runtime tries the other operand's
 * reflected method or its own fallback ([SpecialMethods]). A singleton, as in
 * CPython: its repr is `NotImplemented`, its type `NotImplementedType`, and
 * calling that type gives the singleton back.
 */
internal object BoaNotImplemented : PyObject {

    /** `type(NotImplemented)`. */
    val TYPE: BoaType = BoaType("NotImplementedType", { it === BoaNotImplemented }, { args ->
        if (args.isNotEmpty()) throw TypeError("NotImplementedType takes no arguments")
        BoaNotImplemented
    })

    override val pyType: BoaType get() = TYPE

    override fun pyRepr(): String = "NotImplemented"
}

/**
 * Python's special methods ("dunders") on user classes: the protocols that
 * make an instance work with operators, comparisons, hashing, truth tests,
 * `len`, subscripts, `in`, iteration, calls and the numeric conversions, with
 * CPython 3.12's rules and messages. `__repr__`, `__str__` and `__format__`
 * are [Dunders]'; `__enter__` and `__exit__` are the `with` statement's.
 *
 * ## Looked up on the class
 *
 * Every special method is found along the instance's MRO, never in the
 * instance dict, as CPython's implicit lookup does: assigning `x.__len__`
 * on an instance changes nothing for `len(x)`, and `__getattr__` is never
 * consulted. A method that comes from `object` or a built-in exception class
 * means the default behavior, which the runtime has (identity equality and
 * hash, always true, not iterable, ...). A class attribute set to `None`
 * (`__hash__ = None`, `__iter__ = None`) opts out where CPython lets it.
 *
 * The method is bound as reading it through the instance would bind it
 * (`Methods.bindTo`; a property's getter runs), and called through the call
 * hook of the interpreter that defined the class ([BoaClass.call]), so an
 * exception raised inside it propagates unchanged.
 *
 * ## Built-in operands
 *
 * A built-in value meeting an instance behaves as CPython's built-in types
 * do: its own slot returns NotImplemented for a type it does not know, so
 * the instance's reflected method is tried, and only then the built-in
 * fallbacks (sequence repetition and concatenation) and messages, which
 * `Ops` keeps. The one exception is `%` with a str or bytes on the left,
 * which formats whatever the right operand is.
 */
internal object SpecialMethods {

    // ── lookup and calls ────────────────────────────────────────────────────

    /** A special method found on a class: the class that defines it and its value there. */
    private class Found(val owner: BoaClass, val value: Any?)

    /**
     * [name] along [cls]'s MRO when a class of the script's own defines it
     * (its value may be None), or null when only `object` or a built-in
     * exception class has it, or no class does. A class that stores
     * `object`'s own method (`__hash__ = object.__hash__`) has `object`'s
     * behavior, so that counts as null too.
     */
    private fun find(cls: BoaClass, name: String): Found? {
        val owner = cls.lookupOwner(name) ?: return null
        if (owner === BoaClass.OBJECT || owner === BoaClass.TYPE || Exceptions.isBuiltin(owner)) return null
        val value = owner.dict[name]
        if (isObjectMethod(value)) return null
        return Found(owner, value)
    }

    /**
     * Whether [v] is one of `object`'s own methods (`object.__hash__`): a
     * method descriptor, which binds to an instance of any class that
     * stores it, as CPython's slot wrappers do (`Methods.bindTo`).
     */
    fun isObjectMethod(v: Any?): Boolean = v is BoaCallable && BoaClass.OBJECT.dict[v.name] === v

    /** Whether [v]'s class defines [name] itself (or inherits it from a class of the script's). */
    fun defines(v: BoaInstance, name: String): Boolean = find(v.cls, name) != null

    /**
     * [f] bound to [self] as an attribute read binds it: a function gets
     * `self`, a property runs its getter. [self] is an instance of [cls], or
     * a class whose metaclass is [cls].
     */
    private fun bound(self: Any?, cls: BoaClass, name: String, f: Found): Any? = when (val v = f.value) {
        is BoaProperty -> v.get(self, name)
        else -> ClassMachinery.bindAny(v, self, cls, f.owner)
    }

    /** Calls the special method [f] of [self] with [args], through the defining interpreter's call hook. */
    private fun invoke(self: BoaInstance, name: String, f: Found, args: List<Any?>): Any? =
        invoke(self, self.cls, name, f, args)

    /** [invoke] for a receiver that is an instance of [cls] or a class whose metaclass is [cls]. */
    private fun invoke(self: Any?, cls: BoaClass, name: String, f: Found, args: List<Any?>): Any? {
        val call = f.owner.call ?: cls.call ?: NO_CALL
        val v = f.value
        return if (v is BoaFunction) call(v, listOf(self) + args) else call(bound(self, cls, name, f), args)
    }

    /** [v]'s [name], which its class must define (`defines`), called with [args]. */
    fun callSpecial(v: BoaInstance, name: String, args: List<Any?>): Any? {
        val f = find(v.cls, name) ?: throw AttributeError(name)
        return invoke(v, name, f, args)
    }

    /** [self]'s [name] called with [args], or NotImplemented when its class has no such method. */
    private fun callOrNot(self: BoaInstance, name: String, args: List<Any?>): Any? {
        val f = find(self.cls, name) ?: return BoaNotImplemented
        return invoke(self, name, f, args)
    }

    /** Whether the error [e] is (or derives from) the Python exception [cls], as `except cls:` decides. */
    fun raised(e: BoaError, cls: BoaClass): Boolean = Exceptions.instanceFor(e).cls.isSubclassOf(cls)

    // ── binary and in-place operators ───────────────────────────────────────

    /** One binary operator: its symbol in messages and its three method names. */
    private class Operator(val symbol: String, name: String) {
        val method = "__${name}__"
        val reflected = "__r${name}__"
        val inPlace = "__i${name}__"
    }

    private val OPERATORS: Map<TokenType, Operator> = mapOf(
        TokenType.PLUS to Operator("+", "add"),
        TokenType.MINUS to Operator("-", "sub"),
        TokenType.STAR to Operator("*", "mul"),
        TokenType.SLASH to Operator("/", "truediv"),
        TokenType.DSLASH to Operator("//", "floordiv"),
        TokenType.PERCENT to Operator("%", "mod"),
        TokenType.DSTAR to Operator("**", "pow"),
        TokenType.LSHIFT to Operator("<<", "lshift"),
        TokenType.RSHIFT to Operator(">>", "rshift"),
        TokenType.AMP to Operator("&", "and"),
        TokenType.PIPE to Operator("|", "or"),
        TokenType.CARET to Operator("^", "xor"),
        TokenType.AT to Operator("@", "matmul")
    )

    /** Whether [cls] takes part in [o] at all: CPython gives a class the slot when it defines either method. */
    private fun takesPart(cls: BoaClass, o: Operator): Boolean =
        find(cls, o.method) != null || find(cls, o.reflected) != null

    /**
     * `l op r` by the operands' own methods, with at least one of them an
     * instance, or NotImplemented when neither handles it: CPython's
     * `binary_op1` with its slot functions. The left operand's `__add__`
     * first, then the right operand's `__radd__` when the two types differ;
     * but when the right operand's class is a proper subclass of the left's
     * and overrides `__radd__`, that goes first.
     */
    fun binary(op: TokenType, l: Any?, r: Any?): Any? {
        val o = OPERATORS[op] ?: return BoaNotImplemented
        // str and bytes take `%` themselves whatever the right operand is: formatting.
        if (op == TokenType.PERCENT && (l is String || l is BoaBytes)) return BoaNotImplemented
        return binary(o, l, r)
    }

    /** [binary] for the operator [o]. */
    private fun binary(o: Operator, l: Any?, r: Any?): Any? {
        val left = l is BoaInstance && takesPart(l.cls, o)
        val right = r is BoaInstance && (l !is BoaInstance || r.cls !== l.cls) && takesPart(r.cls, o)
        if (left) {
            var reflect = right
            if (reflect && r.cls.isSubclassOf(l.cls) && overrides(l.cls, r.cls, o.reflected)) {
                val res = callOrNot(r, o.reflected, listOf(l))
                if (res !== BoaNotImplemented) return res
                reflect = false
            }
            val res = callOrNot(l, o.method, listOf(r))
            if (res !== BoaNotImplemented || !reflect) return res
        }
        return if (right) callOrNot(r, o.reflected, listOf(l)) else BoaNotImplemented
    }

    private val DIVMOD = Operator("divmod()", "divmod")

    /**
     * `divmod(l, r)` with an instance operand: `__divmod__` / `__rdivmod__` by
     * the binary protocol, CPython's TypeError when neither answers.
     */
    fun divmod(l: Any?, r: Any?): Any? {
        val v = binary(DIVMOD, l, r)
        if (v !== BoaNotImplemented) return v
        throw TypeError("unsupported operand type(s) for divmod(): '${Py.typeName(l)}' and '${Py.typeName(r)}'")
    }

    /**
     * CPython's `method_is_overloaded`: whether [right] has [name] and it is
     * not the very method [left] has (a subclass that only inherits its
     * base's `__radd__` gets no priority).
     */
    private fun overrides(left: BoaClass, right: BoaClass, name: String): Boolean {
        val b = right.lookupOwner(name) ?: return false
        val a = left.lookupOwner(name) ?: return true
        val av = a.dict[name]
        val bv = b.dict[name]
        return !Py.identical(av, bv) && Ops.compare(CmpOp.NE, av, bv)
    }

    /**
     * `l op= r` by the operands' own methods: the left operand's `__iadd__`
     * first, then the binary protocol ([binary]); NotImplemented when none
     * handles it, for the caller's built-in fallbacks.
     */
    fun inPlace(op: TokenType, l: Any?, r: Any?): Any? {
        val o = OPERATORS[op] ?: return BoaNotImplemented
        if (l is BoaInstance) {
            val res = callOrNot(l, o.inPlace, listOf(r))
            if (res !== BoaNotImplemented) return res
        }
        return binary(op, l, r)
    }

    /** CPython's error when nothing handles `l op= r`: `unsupported operand type(s) for +=: 'V' and 'int'`. */
    fun inPlaceError(op: TokenType, l: Any?, r: Any?): TypeError = TypeError(
        "unsupported operand type(s) for ${OPERATORS.getValue(op).symbol}=: '${Py.typeName(l)}' and '${Py.typeName(r)}'"
    )

    // ── unary operators and abs ─────────────────────────────────────────────

    /** `-v`, `+v`, `~v` by `__neg__`, `__pos__`, `__invert__`. */
    fun unary(op: TokenType, v: BoaInstance): Any? {
        val (name, sym) = when (op) {
            TokenType.MINUS -> "__neg__" to "-"
            TokenType.PLUS -> "__pos__" to "+"
            TokenType.TILDE -> "__invert__" to "~"
            else -> throw IllegalStateException("bad unary op $op")
        }
        val f = find(v.cls, name) ?: throw TypeError("bad operand type for unary $sym: '${v.cls.name}'")
        return invoke(v, name, f, emptyList())
    }

    /** `abs(v)` by `__abs__`. */
    fun abs(v: BoaInstance): Any? {
        val f = find(v.cls, "__abs__") ?: throw TypeError("bad operand type for abs(): '${v.cls.name}'")
        return invoke(v, "__abs__", f, emptyList())
    }

    // ── rich comparisons ────────────────────────────────────────────────────

    private val COMPARE_NAMES: Map<CmpOp, String> = mapOf(
        CmpOp.EQ to "__eq__", CmpOp.NE to "__ne__", CmpOp.LT to "__lt__",
        CmpOp.LE to "__le__", CmpOp.GT to "__gt__", CmpOp.GE to "__ge__"
    )

    /** The operator a reflected comparison uses: `a < b` asks `b.__gt__(a)`. */
    private val REFLECTED: Map<CmpOp, CmpOp> = mapOf(
        CmpOp.EQ to CmpOp.EQ, CmpOp.NE to CmpOp.NE, CmpOp.LT to CmpOp.GT,
        CmpOp.LE to CmpOp.GE, CmpOp.GT to CmpOp.LT, CmpOp.GE to CmpOp.LE
    )

    /**
     * `l op r` for a comparison operator with at least one instance operand,
     * as CPython's `do_richcompare`: the right operand's reflected method
     * first when its class is a proper subclass of the left's, then the left
     * operand's method, then the right's reflected one. The result is
     * whatever the method returned (a class may return any object). When all
     * say NotImplemented, `==` and `!=` fall back to identity and the
     * ordering operators raise CPython's TypeError. A built-in operand's own
     * comparison returns NotImplemented for an instance.
     */
    fun richCompare(op: CmpOp, l: Any?, r: Any?): Any? {
        val swapped = REFLECTED.getValue(op)
        val lc = (l as? BoaInstance)?.cls
        var checkedReverse = false
        if (r is BoaInstance && lc != null && r.cls !== lc && r.cls.isSubclassOf(lc)) {
            checkedReverse = true
            val res = compareMethod(r, swapped, l)
            if (res !== BoaNotImplemented) return res
        }
        if (l is BoaInstance) {
            val res = compareMethod(l, op, r)
            if (res !== BoaNotImplemented) return res
        }
        if (!checkedReverse && r is BoaInstance) {
            val res = compareMethod(r, swapped, l)
            if (res !== BoaNotImplemented) return res
        }
        return when (op) {
            CmpOp.EQ -> Py.identical(l, r)
            CmpOp.NE -> !Py.identical(l, r)
            else -> throw TypeError(
                "'${op.sym}' not supported between instances of '${Py.typeName(l)}' and '${Py.typeName(r)}'"
            )
        }
    }

    /** [self]'s class's comparison method for [op] alone, or `object`'s when the class has none. */
    private fun compareMethod(self: BoaInstance, op: CmpOp, other: Any?): Any? {
        val name = COMPARE_NAMES.getValue(op)
        val f = find(self.cls, name) ?: return objectCompare(self, op, other)
        return invoke(self, name, f, listOf(other))
    }

    /**
     * `object`'s comparison methods (`object.__eq__` and friends, which
     * `super().__eq__(other)` reaches): `==` is identity or NotImplemented;
     * `!=` asks the class's own `==` and inverts its truth, passing
     * NotImplemented through; the ordering operators are NotImplemented.
     *
     * For a built-in [self] (`object.__ne__(1, 2)`, a direct call), `!=`
     * uses Boa's `==` for the two values, since the built-in types have no
     * single-sided comparison to ask.
     */
    fun objectCompare(self: Any?, op: CmpOp, other: Any?): Any? = when (op) {
        CmpOp.EQ -> if (Py.identical(self, other)) true else BoaNotImplemented
        CmpOp.NE -> {
            val eq = when {
                self is BoaInstance -> compareMethod(self, CmpOp.EQ, other)
                other is BoaInstance -> BoaNotImplemented
                else -> Py.eq(self, other)
            }
            if (eq === BoaNotImplemented) BoaNotImplemented else !Py.truthy(eq)
        }
        else -> BoaNotImplemented
    }

    // ── hashing ─────────────────────────────────────────────────────────────

    /** CPython's modulus for hashing ints that do not fit a machine word, 2**61 - 1. */
    private val HASH_MODULUS: BigInteger = BigInteger.ONE.shiftLeft(61).subtract(BigInteger.ONE)

    private val MINUS_ONE: BigInteger = BigInteger.ONE.negate()
    private val MINUS_TWO: BigInteger = BigInteger.valueOf(-2)

    /**
     * `hash(v)` exactly as CPython gives it: the identity hash when the class
     * has no `__hash__` of its own; CPython's TypeError when it is None (a
     * class that defines `__eq__` without `__hash__` gets that at creation,
     * [BoaClass]); else the method's int, kept when it fits a 64-bit word and
     * reduced as CPython hashes a big int otherwise, with -1 becoming -2.
     */
    fun hashValue(v: BoaInstance): BigInteger {
        val f = find(v.cls, "__hash__") ?: return BigInteger.valueOf(System.identityHashCode(v).toLong())
        if (f.value == null) throw TypeError("unhashable type: '${v.cls.name}'")
        val res = invoke(v, "__hash__", f, emptyList())
        val n = Py.asBigInt(res) ?: throw TypeError("__hash__ method should return an integer")
        val h = if (n.bitLength() < 64) n
        else n.abs().mod(HASH_MODULUS).let { if (n.signum() < 0) it.negate() else it }
        return if (h == MINUS_ONE) MINUS_TWO else h
    }

    /**
     * [hashValue] as the Kotlin hash the dict and set slots use ([Py.hash]):
     * the value itself when it fits an Int, so an instance whose `__hash__`
     * returns `hash(y)` lands where `y` does; folded otherwise.
     */
    fun hash(v: BoaInstance): Int {
        val h = hashValue(v)
        if (h.bitLength() < 32) return h.toInt()
        val x = h.toLong()
        return (x xor (x ushr 32)).toInt()
    }

    // ── truth, length and integers ──────────────────────────────────────────

    /**
     * `bool(v)`: `__bool__`, which must return a bool; else `__len__`
     * (non-zero is true, with [len]'s checks); else true.
     */
    fun truthy(v: BoaInstance): Boolean {
        val f = find(v.cls, "__bool__")
        if (f != null) {
            val res = invoke(v, "__bool__", f, emptyList())
            return res as? Boolean ?: throw TypeError("__bool__ should return bool, returned ${Py.typeName(res)}")
        }
        if (find(v.cls, "__len__") != null) return len(v).signum() != 0
        return true
    }

    /**
     * `len(v)` by `__len__`: its result read as an index (an int, or an
     * object with `__index__`), which must be non-negative and fit a 64-bit
     * size, with CPython's errors in CPython's order.
     */
    fun len(v: BoaInstance): BigInteger {
        val f = find(v.cls, "__len__") ?: throw TypeError("object of type '${v.cls.name}' has no len()")
        val res = invoke(v, "__len__", f, emptyList())
        val n = Py.index(res) ?: throw TypeError("'${Py.typeName(res)}' object cannot be interpreted as an integer")
        if (n.signum() < 0) throw ValueError("__len__() should return >= 0")
        if (n.bitLength() > 63) throw OverflowError("cannot fit 'int' into an index-sized integer")
        return n
    }

    /**
     * `v.__index__()`, the int an object stands for where Python needs one
     * (subscripts, `range`, `bin`): null when the class has no `__index__`
     * (the caller raises its own message); CPython's TypeError when it
     * returns something other than an int (a bool counts, as 0 or 1).
     */
    fun index(v: BoaInstance): BigInteger? {
        val f = find(v.cls, "__index__") ?: return null
        val res = invoke(v, "__index__", f, emptyList())
        return Py.asBigInt(res) ?: throw TypeError("__index__ returned non-int (type ${Py.typeName(res)})")
    }

    /** Whether [key] is an index to CPython (`_PyIndex_Check`): an int, a bool, or an object with `__index__`. */
    private fun isIndex(key: Any?): Boolean =
        key is BigInteger || key is Boolean || (key is BoaInstance && find(key.cls, "__index__") != null)

    /** CPython's `PyNumber_AsSsize_t(key, IndexError)`: the index must fit a 64-bit size. */
    private fun checkIndexSized(key: Any?) {
        val n = Py.index(key) ?: return
        if (n.bitLength() > 63) throw IndexError("cannot fit 'int' into an index-sized integer")
    }

    /**
     * `int(v)`: `__int__`, which must return an int; else `__index__`; else
     * CPython's TypeError.
     */
    fun toInt(v: BoaInstance): BigInteger {
        val f = find(v.cls, "__int__")
        if (f != null) {
            val res = invoke(v, "__int__", f, emptyList())
            return Py.asBigInt(res) ?: throw TypeError("__int__ returned non-int (type ${Py.typeName(res)})")
        }
        return index(v) ?: throw TypeError(
            "int() argument must be a string, a bytes-like object or a real number, not '${v.cls.name}'"
        )
    }

    /**
     * `float(v)`: `__float__`, which must return a float; else `__index__`,
     * converted (too large is CPython's OverflowError); else CPython's
     * TypeError.
     */
    fun toFloat(v: BoaInstance): Double {
        val f = find(v.cls, "__float__")
        if (f != null) {
            val res = invoke(v, "__float__", f, emptyList())
            return res as? Double
                ?: throw TypeError("${v.cls.name}.__float__ returned non-float (type ${Py.typeName(res)})")
        }
        val n = index(v) ?: throw TypeError("float() argument must be a string or a real number, not '${v.cls.name}'")
        val d = n.toDouble()
        if (d.isInfinite()) throw OverflowError("int too large to convert to float")
        return d
    }

    /** `round(v)` and `round(v, ndigits)` by `__round__`, which gets [ndigits] as given (None means no argument). */
    fun round(v: BoaInstance, ndigits: Any?): Any? {
        val f = find(v.cls, "__round__") ?: throw TypeError("type ${v.cls.name} doesn't define __round__ method")
        return invoke(v, "__round__", f, if (ndigits == null) emptyList() else listOf(ndigits))
    }

    // ── subscripts ──────────────────────────────────────────────────────────

    /** `v[index]` by `__getitem__`; a slice arrives as a `slice` object. */
    fun getItem(v: BoaInstance, index: Any?): Any? {
        val f = find(v.cls, "__getitem__") ?: throw TypeError("'${v.cls.name}' object is not subscriptable")
        return invoke(v, "__getitem__", f, listOf(index))
    }

    /**
     * `v[index] = value` by `__setitem__`. CPython gives a class one slot for
     * assignment and deletion, so a class with only `__delitem__` fails
     * looking for `__setitem__`.
     */
    fun setItem(v: BoaInstance, index: Any?, value: Any?) {
        val f = find(v.cls, "__setitem__")
        if (f != null) {
            invoke(v, "__setitem__", f, listOf(index, value))
            return
        }
        if (find(v.cls, "__delitem__") != null) throw AttributeError("__setitem__")
        if (isIndex(index)) checkIndexSized(index)
        throw TypeError("'${v.cls.name}' object does not support item assignment")
    }

    /**
     * `del v[index]` by `__delitem__` (a class with only `__setitem__` fails
     * looking for `__delitem__`). Without either, CPython's two wordings: an
     * index goes through the sequence protocol, which says "doesn't".
     */
    fun delItem(v: BoaInstance, index: Any?) {
        val f = find(v.cls, "__delitem__")
        if (f != null) {
            invoke(v, "__delitem__", f, listOf(index))
            return
        }
        if (find(v.cls, "__setitem__") != null) throw AttributeError("__delitem__")
        if (isIndex(index)) {
            checkIndexSized(index)
            throw TypeError("'${v.cls.name}' object doesn't support item deletion")
        }
        throw TypeError("'${v.cls.name}' object does not support item deletion")
    }

    // ── membership and iteration ────────────────────────────────────────────

    /**
     * `item in v`: `__contains__` (its result's truth; None means "not a
     * container"); else a search of `iter(v)`, each element compared as
     * `element == item` after an identity check. A TypeError from getting
     * the iterator becomes CPython's "is not iterable" for `in`.
     */
    fun contains(v: BoaInstance, item: Any?): Boolean {
        val f = find(v.cls, "__contains__")
        if (f != null) {
            if (f.value == null) throw TypeError("'${v.cls.name}' object is not a container")
            return Py.truthy(invoke(v, "__contains__", f, listOf(item)))
        }
        val it = try {
            iterator(v)
        } catch (e: BoaError) {
            if (raised(e, Exceptions.TYPE_ERROR)) throw TypeError("argument of type '${v.cls.name}' is not iterable")
            throw e
        }
        while (it.hasNext()) if (Py.elemEq(it.next(), item)) return true
        return false
    }

    /**
     * `iter(v)`, the iterator object: what `__iter__` returns, which must be
     * an iterator; else, for a class with `__getitem__`, CPython's sequence
     * iterator (type `iterator`), which asks for items 0, 1, 2, ... until
     * IndexError or StopIteration; else CPython's TypeError.
     */
    fun iter(v: BoaInstance): Any? {
        val f = find(v.cls, "__iter__")
        if (f != null) {
            if (f.value == null) throw TypeError("'${v.cls.name}' object is not iterable")
            val res = invoke(v, "__iter__", f, emptyList())
            if (!isIterator(res)) throw TypeError("iter() returned non-iterator of type '${Py.typeName(res)}'")
            return res
        }
        if (find(v.cls, "__getitem__") == null) throw TypeError("'${v.cls.name}' object is not iterable")
        return BoaIterator("iterator", sequenceIterator(v))
    }

    /** Whether [v] is an iterator to CPython: a built-in iterator or file, or an instance with `__next__`. */
    fun isIterator(v: Any?): Boolean =
        v is BoaIterator || v is PyIterator || (v is BoaInstance && find(v.cls, "__next__") != null)

    /** `for x in v` and every other consumer: [iter], read as a Kotlin iterator. */
    fun iterator(v: BoaInstance): Iterator<Any?> = when (val it = iter(v)) {
        is BoaInstance -> NextIterator(it)
        else -> Py.iterator(it)
    }

    /**
     * `next(v)` and `next(v, default)` by `__next__`: a StopIteration from it
     * propagates unchanged without a default and gives the default with one.
     */
    fun next(v: BoaInstance, args: List<Any?>): Any? {
        val f = find(v.cls, "__next__") ?: throw TypeError("'${v.cls.name}' object is not an iterator")
        if (args.size < 2) return invoke(v, "__next__", f, emptyList())
        return try {
            invoke(v, "__next__", f, emptyList())
        } catch (e: BoaError) {
            if (!raised(e, Exceptions.STOP_ITERATION)) throw e
            args[1]
        }
    }

    /** Marks a lookahead slot with nothing in it. */
    private val EMPTY = Any()

    /** An instance iterator read from Kotlin: each step calls its `__next__`; StopIteration ends it. */
    private class NextIterator(private val target: BoaInstance) : Iterator<Any?> {
        private var pending: Any? = EMPTY
        private var done = false

        override fun hasNext(): Boolean {
            if (pending !== EMPTY) return true
            if (done) return false
            try {
                pending = SpecialMethods.next(target, emptyList())
            } catch (e: BoaError) {
                if (!raised(e, Exceptions.STOP_ITERATION)) throw e
                done = true
                return false
            }
            return true
        }

        override fun next(): Any? {
            if (!hasNext()) throw NoSuchElementException()
            return pending.also { pending = EMPTY }
        }
    }

    /** CPython's sequence iterator over [v]'s `__getitem__`: items 0, 1, 2, ... until IndexError or StopIteration. */
    private fun sequenceIterator(v: BoaInstance): Iterator<Any?> = object : Iterator<Any?> {
        private var i = BigInteger.ZERO
        private var pending: Any? = EMPTY
        private var done = false

        override fun hasNext(): Boolean {
            if (pending !== EMPTY) return true
            if (done) return false
            try {
                pending = getItem(v, i)
            } catch (e: BoaError) {
                if (!raised(e, Exceptions.INDEX_ERROR) && !raised(e, Exceptions.STOP_ITERATION)) throw e
                done = true
                return false
            }
            i = i.add(BigInteger.ONE)
            return true
        }

        override fun next(): Any? {
            if (!hasNext()) throw NoSuchElementException()
            return pending.also { pending = EMPTY }
        }
    }

    /**
     * `reversed(v)`: what `__reversed__` returns (None means "not
     * reversible"); else, for a class with `__getitem__` and `__len__`, a
     * `reversed` iterator asking for items len-1 down to 0 (IndexError or
     * StopIteration ends it early); else CPython's TypeError.
     */
    fun reversed(v: BoaInstance): Any? {
        val f = find(v.cls, "__reversed__")
        if (f != null) {
            if (f.value == null) throw TypeError("'${v.cls.name}' object is not reversible")
            return invoke(v, "__reversed__", f, emptyList())
        }
        if (find(v.cls, "__getitem__") == null) throw TypeError("'${v.cls.name}' object is not reversible")
        val n = len(v)
        return BoaIterator("reversed", object : Iterator<Any?> {
            private var i = n.subtract(BigInteger.ONE)
            private var pending: Any? = EMPTY

            override fun hasNext(): Boolean {
                if (pending !== EMPTY) return true
                if (i.signum() < 0) return false
                try {
                    pending = getItem(v, i)
                } catch (e: BoaError) {
                    if (!raised(e, Exceptions.INDEX_ERROR) && !raised(e, Exceptions.STOP_ITERATION)) throw e
                    i = MINUS_ONE
                    return false
                }
                i = i.subtract(BigInteger.ONE)
                return true
            }

            override fun next(): Any? {
                if (!hasNext()) throw NoSuchElementException()
                return pending.also { pending = EMPTY }
            }
        })
    }

    // ── calls and attributes ────────────────────────────────────────────────

    /** `callable(v)`: whether its class defines `__call__` (even as None, as CPython has it). */
    fun callable(v: BoaInstance): Boolean = find(v.cls, "__call__") != null

    /**
     * What calling [v] calls: its class's `__call__` bound to it, which the
     * caller invokes with the call's arguments, keywords included; or
     * [PyObject.NO_ATTR] when the class has none.
     */
    fun callTarget(v: BoaInstance): Any? {
        val f = find(v.cls, "__call__") ?: return PyObject.NO_ATTR
        return bound(v, v.cls, "__call__", f)
    }

    /**
     * An instance attribute read with the class's `__getattr__`: [normal] is
     * the ordinary lookup (instance dict, class, MRO, properties); when it
     * raises AttributeError, from anywhere inside it (a property's getter
     * included), `__getattr__(name)` answers, as CPython's
     * `slot_tp_getattr_hook` does.
     */
    fun getAttr(v: BoaInstance, name: String, normal: () -> Any?): Any? {
        val f = find(v.cls, "__getattr__") ?: return normal()
        return try {
            normal()
        } catch (e: BoaError) {
            if (!raised(e, Exceptions.ATTRIBUTE_ERROR)) throw e
            invoke(v, "__getattr__", f, listOf(name))
        }
    }

    // ── classes with a metaclass ────────────────────────────────────────────
    //
    // A class whose metaclass is a script's (`class Color(Enum)`, whose
    // metaclass is EnumType) is an instance of that metaclass, so the
    // protocols ask the metaclass for its special methods with the class as
    // `self`: `for c in Color`, `len(Color)`, `Color['RED']`, `x in Color`,
    // `reversed(Color)`, `repr(Color)`, `isinstance(x, Color)`.

    /** [name] on [cls]'s metaclass when a script's metaclass defines it. */
    private fun findMeta(cls: BoaClass, name: String): Found? = cls.meta?.let { find(it, name) }

    /** Calls the metaclass's [f] with the class as `self`. */
    private fun invokeMeta(cls: BoaClass, name: String, f: Found, args: List<Any?>): Any? =
        invoke(cls, cls.metaclass(), name, f, args)

    /** `repr(cls)` by its metaclass's `__repr__`, or null for the default `<class 'X'>`. */
    fun classRepr(cls: BoaClass): String? {
        val f = findMeta(cls, "__repr__") ?: return null
        val r = invokeMeta(cls, "__repr__", f, emptyList())
        return r as? String ?: throw TypeError("__repr__ returned non-string (type ${Py.typeName(r)})")
    }

    /** `iter(cls)` by its metaclass's `__iter__`, or by its `__getitem__` as a sequence. */
    fun classIter(cls: BoaClass): Any? {
        val name = cls.metaclass().name
        val f = findMeta(cls, "__iter__")
        if (f != null) {
            if (f.value == null) throw TypeError("'$name' object is not iterable")
            val res = invokeMeta(cls, "__iter__", f, emptyList())
            if (!isIterator(res)) throw TypeError("iter() returned non-iterator of type '${Py.typeName(res)}'")
            return res
        }
        throw TypeError("'$name' object is not iterable")
    }

    /** `for x in cls`: [classIter] read as a Kotlin iterator. */
    fun classIterator(cls: BoaClass): Iterator<Any?> = when (val it = classIter(cls)) {
        is BoaInstance -> NextIterator(it)
        else -> Py.iterator(it)
    }

    /** `len(cls)` by its metaclass's `__len__`, with [len]'s checks. */
    fun classLen(cls: BoaClass): BigInteger {
        val f = findMeta(cls, "__len__") ?: throw TypeError("object of type '${cls.metaclass().name}' has no len()")
        val res = invokeMeta(cls, "__len__", f, emptyList())
        val n = Py.index(res) ?: throw TypeError("'${Py.typeName(res)}' object cannot be interpreted as an integer")
        if (n.signum() < 0) throw ValueError("__len__() should return >= 0")
        return n
    }

    /** `cls[index]` by its metaclass's `__getitem__`, or [PyObject.NO_ATTR] when it has none (`__class_getitem__` follows). */
    fun classGetItem(cls: BoaClass, index: Any?): Any? {
        val f = findMeta(cls, "__getitem__") ?: return PyObject.NO_ATTR
        return invokeMeta(cls, "__getitem__", f, listOf(index))
    }

    /** `item in cls` by its metaclass's `__contains__`, else by iterating it. */
    fun classContains(cls: BoaClass, item: Any?): Boolean {
        val f = findMeta(cls, "__contains__")
        if (f != null) return Py.truthy(invokeMeta(cls, "__contains__", f, listOf(item)))
        if (findMeta(cls, "__iter__") == null) throw TypeError("argument of type '${cls.metaclass().name}' is not iterable")
        val it = classIterator(cls)
        while (it.hasNext()) if (Py.elemEq(it.next(), item)) return true
        return false
    }

    /** `reversed(cls)` by its metaclass's `__reversed__`. */
    fun classReversed(cls: BoaClass): Any? {
        val f = findMeta(cls, "__reversed__") ?: throw TypeError("'${cls.metaclass().name}' object is not reversible")
        return invokeMeta(cls, "__reversed__", f, emptyList())
    }

    /** `bool(cls)`: its metaclass's `__bool__`, then `__len__`; a class is true otherwise. */
    fun classTruthy(cls: BoaClass): Boolean {
        val f = findMeta(cls, "__bool__")
        if (f != null) {
            val res = invokeMeta(cls, "__bool__", f, emptyList())
            return res as? Boolean ?: throw TypeError("__bool__ should return bool, returned ${Py.typeName(res)}")
        }
        if (findMeta(cls, "__len__") != null) return classLen(cls).signum() != 0
        return true
    }

    /** `isinstance(v, t)` by [t]'s metaclass's `__instancecheck__`, or null when it has none. */
    fun classInstanceCheck(t: BoaClass, v: Any?): Boolean? {
        val f = findMeta(t, "__instancecheck__") ?: return null
        return Py.truthy(invokeMeta(t, "__instancecheck__", f, listOf(v)))
    }

    /** `issubclass(c, t)` by [t]'s metaclass's `__subclasscheck__`, or null when it has none. */
    fun classSubclassCheck(t: BoaClass, c: Any?): Boolean? {
        val f = findMeta(t, "__subclasscheck__") ?: return null
        return Py.truthy(invokeMeta(t, "__subclasscheck__", f, listOf(c)))
    }
}
