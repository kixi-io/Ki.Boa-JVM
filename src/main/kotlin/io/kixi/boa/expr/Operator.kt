package io.kixi.boa.expr

import java.math.BigInteger

/**
 * Python's `operator`: the operators as functions (`operator.add`,
 * `operator.lt`), for `functools.reduce`, `sorted(key=...)` and
 * `itertools.accumulate`; and `itemgetter`, `attrgetter`, `methodcaller`.
 * Each goes through the same [Ops] the operators do, so `operator.add(2cm,
 * 3mm)` adds quantities as `+` does.
 */
internal object OperatorModule {

    private fun binary(name: String, op: TokenType) = BoaCallable(name, 2, 2) { a -> Ops.binary(op, a[0], a[1]) }
    private fun compare(name: String, op: CmpOp) = BoaCallable(name, 2, 2) { a -> Ops.compare(op, a[0], a[1]) }
    private fun unary(name: String, op: TokenType) = BoaCallable(name, 1, 1) { a -> Ops.unary(op, a[0]) }

    private fun isSequence(v: Any?): Boolean = v is String || v is List<*> || v is BoaBytes

    private fun index(v: Any?): BigInteger = when (v) {
        is Boolean, is BigInteger -> Py.asBigInt(v)!!
        else -> throw TypeError("'${Py.typeName(v)}' object cannot be interpreted as an integer")
    }

    /** `itemgetter(1)`, `itemgetter('a', 'b')`: one item, or a tuple of several. */
    class ItemGetter(private val items: List<Any?>) : PyCallable {
        override val pyType: BoaType get() = ITEMGETTER
        override fun pyRepr(): String = "operator.itemgetter(${items.joinToString(", ") { Py.repr(it) }})"
        override fun pyCall(args: List<Any?>, kwargs: Map<String, Any?>, invoke: (Any?, List<Any?>, Map<String, Any?>) -> Any?): Any? {
            if (kwargs.isNotEmpty()) throw TypeError("itemgetter() takes no keyword arguments")
            if (args.size != 1) throw TypeError("itemgetter expected 1 argument, got ${args.size}")
            val obj = args[0]
            return if (items.size == 1) Ops.getItem(obj, items[0]) else BoaTuple(items.map { Ops.getItem(obj, it) })
        }
    }

    /** `attrgetter('name')`, `attrgetter('plate.barcode', 'well')`: dotted names follow attributes. */
    class AttrGetter(private val names: List<String>) : PyCallable {
        override val pyType: BoaType get() = ATTRGETTER
        override fun pyRepr(): String = "operator.attrgetter(${names.joinToString(", ") { Py.repr(it) }})"
        private fun get(obj: Any?, dotted: String): Any? = dotted.split('.').fold(obj) { o, n -> Methods.getAttr(o, n) }
        override fun pyCall(args: List<Any?>, kwargs: Map<String, Any?>, invoke: (Any?, List<Any?>, Map<String, Any?>) -> Any?): Any? {
            if (kwargs.isNotEmpty()) throw TypeError("attrgetter() takes no keyword arguments")
            if (args.size != 1) throw TypeError("attrgetter expected 1 argument, got ${args.size}")
            return if (names.size == 1) get(args[0], names[0]) else BoaTuple(names.map { get(args[0], it) })
        }
    }

    /** `methodcaller('strip', 'x')`: calls that method, with those arguments, on its argument. */
    class MethodCaller(private val name: String, private val callArgs: List<Any?>, private val callKwargs: Map<String, Any?>) : PyCallable {
        override val pyType: BoaType get() = METHODCALLER
        override fun pyRepr(): String = "operator.methodcaller(" +
                (listOf(Py.repr(name)) + callArgs.map { Py.repr(it) } + callKwargs.map { (k, v) -> "$k=${Py.repr(v)}" })
                    .joinToString(", ") + ")"
        override fun pyCall(args: List<Any?>, kwargs: Map<String, Any?>, invoke: (Any?, List<Any?>, Map<String, Any?>) -> Any?): Any? {
            if (kwargs.isNotEmpty()) throw TypeError("methodcaller() takes no keyword arguments")
            if (args.size != 1) throw TypeError("methodcaller expected 1 argument, got ${args.size}")
            return invoke(Methods.getAttr(args[0], name), callArgs, callKwargs)
        }
    }

    val ITEMGETTER = BoaType("operator.itemgetter", { it is ItemGetter }, null) { args, kwargs, _ ->
        if (kwargs.isNotEmpty()) throw TypeError("itemgetter() takes no keyword arguments")
        if (args.isEmpty()) throw TypeError("itemgetter expected 1 argument, got 0")
        ItemGetter(args)
    }

    val ATTRGETTER = BoaType("operator.attrgetter", { it is AttrGetter }, null) { args, kwargs, _ ->
        if (kwargs.isNotEmpty()) throw TypeError("attrgetter() takes no keyword arguments")
        if (args.isEmpty()) throw TypeError("attrgetter expected 1 argument, got 0")
        AttrGetter(args.map { it as? String ?: throw TypeError("attribute name must be a string") })
    }

    val METHODCALLER = BoaType("operator.methodcaller", { it is MethodCaller }, null) { args, kwargs, _ ->
        if (args.isEmpty()) throw TypeError("methodcaller needs at least one argument, the method name")
        MethodCaller(args[0] as? String ?: throw TypeError("method name must be a string"), args.drop(1), kwargs)
    }

    fun attributes(): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        for ((n, op) in listOf(
            "add" to TokenType.PLUS, "sub" to TokenType.MINUS, "mul" to TokenType.STAR,
            "truediv" to TokenType.SLASH, "floordiv" to TokenType.DSLASH, "mod" to TokenType.PERCENT,
            "pow" to TokenType.DSTAR, "matmul" to TokenType.AT, "and_" to TokenType.AMP,
            "or_" to TokenType.PIPE, "xor" to TokenType.CARET, "lshift" to TokenType.LSHIFT,
            "rshift" to TokenType.RSHIFT
        )) {
            m[n] = binary(n, op)
            // The in-place forms: a list's `+=` extends it, as `a += b` does; the rest rebind.
            val inPlace = "i" + n.removeSuffix("_")
            m[inPlace] = if (op == TokenType.PLUS) BoaCallable(inPlace, 2, 2) { a ->
                val target = a[0]
                if (target is MutableList<*> && target !is BoaTuple) {
                    @Suppress("UNCHECKED_CAST")
                    (target as MutableList<Any?>).addAll(Py.iterator(a[1]).asSequence().toList())
                    target
                } else Ops.binary(op, target, a[1])
            } else binary(inPlace, op)
        }
        for ((n, op) in listOf("lt" to CmpOp.LT, "le" to CmpOp.LE, "eq" to CmpOp.EQ, "ne" to CmpOp.NE,
            "ge" to CmpOp.GE, "gt" to CmpOp.GT, "is_" to CmpOp.IS, "is_not" to CmpOp.IS_NOT)) m[n] = compare(n, op)
        m["neg"] = unary("neg", TokenType.MINUS)
        m["pos"] = unary("pos", TokenType.PLUS)
        m["invert"] = unary("invert", TokenType.TILDE)
        m["inv"] = unary("inv", TokenType.TILDE)
        m["not_"] = BoaCallable("not_", 1, 1) { a -> !Py.truthy(a[0]) }
        m["truth"] = BoaCallable("truth", 1, 1) { a -> Py.truthy(a[0]) }
        m["abs"] = Builtins.python["abs"]
        m["index"] = BoaCallable("index", 1, 1) { a -> index(a[0]) }
        m["contains"] = BoaCallable("contains", 2, 2) { a -> Ops.contains(a[0], a[1]) }
        m["concat"] = BoaCallable("concat", 2, 2) { a ->
            if (!isSequence(a[0])) throw TypeError("'${Py.typeName(a[0])}' object can't be concatenated")
            Ops.binary(TokenType.PLUS, a[0], a[1])
        }
        m["iconcat"] = m["iadd"]
        m["getitem"] = BoaCallable("getitem", 2, 2) { a -> Ops.getItem(a[0], a[1]) }
        m["setitem"] = BoaCallable("setitem", 3, 3) { a -> Ops.setItem(a[0], a[1], a[2]); null }
        m["delitem"] = BoaCallable("delitem", 2, 2) { a -> Ops.delItem(a[0], a[1]); null }
        m["countOf"] = BoaCallable("countOf", 2, 2) { a ->
            BigInteger.valueOf(Py.iterator(a[0]).asSequence().count { Py.identical(it, a[1]) || Py.eq(it, a[1]) }.toLong())
        }
        m["indexOf"] = BoaCallable("indexOf", 2, 2) { a ->
            val i = Py.iterator(a[0]).asSequence().indexOfFirst { Py.identical(it, a[1]) || Py.eq(it, a[1]) }
            if (i < 0) throw ValueError("sequence.index(x): x not in sequence")
            BigInteger.valueOf(i.toLong())
        }
        m["itemgetter"] = ITEMGETTER
        m["attrgetter"] = ATTRGETTER
        m["methodcaller"] = METHODCALLER
        return m
    }
}
