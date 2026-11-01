package io.kixi.boa.expr

import java.math.BigInteger

/**
 * `int`, `str` and `float` as base classes, so a script's class can derive
 * from them (`class Level(int)`, `class Tag(str)`) and the standard library's
 * `IntEnum`, `StrEnum` and `IntFlag` are what CPython makes them: members
 * that are ints and strings. `tuple` is [TupleBase] (namedtuple's), listed
 * here too, so `class Pair(tuple)` and `tuple.__new__` work and scripts see
 * `tuple` in `__bases__`.
 *
 * Each built-in type gets a [BoaClass] standing for it in MROs, named as the
 * type (`int`), whose dict holds the type's special methods written in
 * Kotlin over the instance's [BoaInstance.payload], the built-in value it
 * stands for. `int.__new__(cls, 3)` makes an instance of `cls` carrying `3`;
 * its arithmetic, comparisons, hash, truth, conversions, formatting and (for
 * `str`) length, indexing, membership and iteration are the payload's, and a
 * method the class does not define is the payload's own (`tag.upper()`), as
 * CPython's subclass instances inherit them. Scripts see these classes as
 * the built-in types themselves: `Level.__bases__` is `(int,)`, and
 * `isinstance(Level(3), int)` holds because the built-in types match an
 * instance with a payload of their kind (`Builtins.INT`).
 *
 * The special methods return NotImplemented for an operand they cannot
 * take, so the other operand's reflected method and CPython's messages
 * (naming the script's class) follow. `str` also gets the reflected `+`
 * and `*` (`__radd__`, `__rmul__`), which CPython's `str` does without
 * because its subclasses are strs to the built-in code.
 */
internal object BuiltinBases {

    val INT: BoaClass by lazy { make(Builtins.INT, intMethods()) }
    val STR: BoaClass by lazy { make(Builtins.STR, strMethods()) }
    val FLOAT: BoaClass by lazy { make(Builtins.FLOAT, floatMethods()) }

    private val byType: Map<BoaType, BoaClass> by lazy {
        mapOf(
            Builtins.INT to INT, Builtins.STR to STR, Builtins.FLOAT to FLOAT, Builtins.TYPE to BoaClass.TYPE,
            Builtins.TUPLE to TupleBase.CLASS
        )
    }

    private val byClass: Map<BoaClass, BoaType> by lazy { byType.entries.associate { (t, c) -> c to t } }

    /** The class standing for the built-in type [t] among a class's bases, or null when [t] cannot be a base. */
    fun classFor(t: Any?): BoaClass? = if (t is BoaType && t !is BoaClass) byType[t] else null

    /** The built-in type [c] stands for, or null when [c] is not one of these classes. */
    fun typeFor(c: BoaClass): BoaType? = if (c.isBuiltinBase) byClass[c] else null

    /** What scripts see for [c] in `__bases__` and `__mro__`: the built-in type for one of these classes. */
    fun public(c: BoaClass): Any = typeFor(c) ?: c

    /** The class standing for a built-in value's type (`super(Level, 3)`), or null. */
    fun classOf(v: Any?): BoaClass? = byType[Builtins.typeOf(v)]

    /**
     * [v]'s payload when it is an instance of an `int`, `str` or `float`
     * subclass, else [v] itself (a namedtuple keeps its own identity here).
     */
    fun unwrap(v: Any?): Any? = if (v is BoaInstance && v.payload != null && v.payload !is BoaTuple) v.payload else v

    /** An instance of a script's class with no payload: the built-in methods give it NotImplemented. */
    private fun foreign(v: Any?): Boolean = v is BoaInstance && v.payload == null

    private fun make(t: BoaType, methods: Map<String, Any?>): BoaClass {
        val dict = LinkedHashMap<String, Any?>()
        val cls = BoaClass(t.name, listOf(BoaClass.OBJECT), dict)
        cls.isBuiltinBase = true
        dict["__new__"] = BoaStaticMethod(BoaNative("__new__", t.name) { args, kwargs, call ->
            newInstance(t, cls, args, kwargs, call)
        })
        dict.putAll(methods)
        return cls
    }

    /**
     * `int.__new__(cls, *args)`: the built-in value the arguments make, as
     * `int(*args)` would; for a class deriving from the type, an instance of
     * that class carrying it.
     */
    private fun newInstance(t: BoaType, base: BoaClass, args: List<Any?>, kwargs: Map<String, Any?>, call: BoaCall): Any? {
        if (args.isEmpty()) throw TypeError("${t.name}.__new__(): not enough arguments")
        val target = args[0]
        val rest = args.drop(1)
        val value = t.constructKw?.invoke(rest, kwargs, call) ?: run {
            if (kwargs.isNotEmpty()) throw TypeError("${t.name}() takes no keyword arguments")
            t.construct!!(rest)
        }
        return when {
            target === t || target === base -> value
            target is BoaClass && target.isSubclassOf(base) -> BoaInstance(target).also { it.payload = value }
            target is BoaType -> throw TypeError("${t.name}.__new__(${target.name}): ${target.name} is not a subtype of ${t.name}")
            else -> throw TypeError("${t.name}.__new__(X): X is not a type object (${Py.typeName(target)})")
        }
    }

    // ── the special methods ─────────────────────────────────────────────────

    private fun binary(name: String, op: TokenType, reflected: Boolean) =
        "__${if (reflected) "r" else ""}${name}__" to BoaCallable("__${if (reflected) "r" else ""}${name}__", 2, 2) { a ->
            val other = a[1]
            if (foreign(other)) return@BoaCallable BoaNotImplemented
            val self = unwrap(a[0])
            val o = unwrap(other)
            try {
                if (reflected) Ops.binary(op, o, self) else Ops.binary(op, self, o)
            } catch (e: TypeError) {
                BoaNotImplemented
            }
        }

    private fun divmod(name: String, reflected: Boolean) = name to BoaCallable(name, 2, 2) { a ->
        val other = a[1]
        if (foreign(other)) return@BoaCallable BoaNotImplemented
        val self = unwrap(a[0])
        val o = unwrap(other)
        try {
            builtin("divmod")(if (reflected) listOf(o, self) else listOf(self, o))
        } catch (e: TypeError) {
            BoaNotImplemented
        }
    }

    private fun both(name: String, op: TokenType) = listOf(binary(name, op, false), binary(name, op, true))

    private fun compare(name: String, op: CmpOp) = name to BoaCallable(name, 2, 2) { a ->
        val other = a[1]
        if (foreign(other)) return@BoaCallable BoaNotImplemented
        val self = unwrap(a[0])
        val o = unwrap(other)
        when (op) {
            CmpOp.EQ -> Py.eq(self, o)
            CmpOp.NE -> !Py.eq(self, o)
            else -> try {
                Ops.compare(op, self, o)
            } catch (e: TypeError) {
                BoaNotImplemented
            }
        }
    }

    private fun unary(name: String, f: (Any?) -> Any?) = name to BoaCallable(name, 1, 1) { a -> f(unwrap(a[0])) }

    private fun builtin(name: String): BoaCallable = Builtins.python.getValue(name) as BoaCallable

    /** What every one of the three types has: comparisons, hash, truth, text. */
    private fun common(): List<Pair<String, Any?>> = listOf(
        compare("__eq__", CmpOp.EQ), compare("__ne__", CmpOp.NE),
        compare("__lt__", CmpOp.LT), compare("__le__", CmpOp.LE),
        compare("__gt__", CmpOp.GT), compare("__ge__", CmpOp.GE),
        unary("__hash__") { BigInteger.valueOf(Py.hash(it).toLong()) },
        unary("__bool__") { Py.truthy(it) },
        unary("__repr__") { Py.repr(it) },
        unary("__str__") { Py.str(it) },
        "__format__" to BoaCallable("__format__", 2, 2) { a ->
            val spec = a[1] as? String
                ?: throw TypeError("__format__() argument must be str, not ${Py.typeName(a[1])}")
            Builtins.formatValue(unwrap(a[0]), spec)
        }
    )

    private fun numeric(): List<Pair<String, Any?>> = listOf(
        unary("__neg__") { Ops.unary(TokenType.MINUS, it) },
        unary("__pos__") { Ops.unary(TokenType.PLUS, it) },
        unary("__abs__") { builtin("abs")(listOf(it)) },
        unary("__int__") { Builtins.INT.constructKw!!(listOf(it), emptyMap(), NO_CALL) },
        unary("__float__") { Builtins.FLOAT.construct!!(listOf(it)) },
        "__round__" to BoaCallable("__round__", 1, 2) { a -> builtin("round")(listOf(unwrap(a[0])) + a.drop(1)) },
        divmod("__divmod__", false), divmod("__rdivmod__", true)
    ) + both("add", TokenType.PLUS) + both("sub", TokenType.MINUS) + both("mul", TokenType.STAR) +
            both("truediv", TokenType.SLASH) + both("floordiv", TokenType.DSLASH) +
            both("mod", TokenType.PERCENT) + both("pow", TokenType.DSTAR)

    private fun intMethods(): Map<String, Any?> = linkedMapOf<String, Any?>().apply {
        putAll(common())
        putAll(numeric())
        putAll(listOf(unary("__index__") { it }, unary("__invert__") { Ops.unary(TokenType.TILDE, it) }))
        putAll(both("lshift", TokenType.LSHIFT) + both("rshift", TokenType.RSHIFT) + both("and", TokenType.AMP) +
                both("or", TokenType.PIPE) + both("xor", TokenType.CARET))
    }

    private fun floatMethods(): Map<String, Any?> = linkedMapOf<String, Any?>().apply {
        putAll(common())
        putAll(numeric())
    }

    private fun strMethods(): Map<String, Any?> = linkedMapOf<String, Any?>().apply {
        putAll(common())
        putAll(both("add", TokenType.PLUS) + both("mul", TokenType.STAR))
        put("__mod__", binary("mod", TokenType.PERCENT, false).second)
        put("__len__", BoaCallable("__len__", 1, 1) { a -> builtin("len")(listOf(unwrap(a[0]))) })
        put("__getitem__", BoaCallable("__getitem__", 2, 2) { a -> Ops.getItem(unwrap(a[0]), a[1]) })
        put("__contains__", BoaCallable("__contains__", 2, 2) { a -> Ops.contains(unwrap(a[0]), unwrap(a[1])) })
        put("__iter__", BoaCallable("__iter__", 1, 1) { a -> Builtins.ITER(listOf(unwrap(a[0]))) })
    }
}
