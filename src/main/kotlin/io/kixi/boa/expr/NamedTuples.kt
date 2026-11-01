package io.kixi.boa.expr

import java.math.BigInteger

/**
 * The class a namedtuple's class inherits from in Boa, CPython's `tuple` as
 * a base: its instances are [BoaInstance]s that carry their tuple
 * ([BoaInstance.payload]), and its methods (`__len__`, `__getitem__`,
 * `__iter__`, `__eq__` and the ordering, `__hash__`, `count`, `index`) work
 * on that tuple, so an instance is a tuple to the value protocol
 * (`isinstance(p, tuple)`, `p[0]`, `x, y = p`, `p == (1, 2)`, hashing, `p +
 * (3,)`, `json.dumps`). A namedtuple's class is an ordinary class above it,
 * which a script subclasses as CPython's idiom does (`class
 * Point(namedtuple('Point', 'x y')): ...`). Its repr is `<class 'tuple'>`.
 */
internal object TupleBase {

    /** The tuple of an instance of a tuple subclass, or CPython's TypeError for anything else. */
    fun tupleOf(self: Any?, method: String): BoaTuple =
        (self as? BoaInstance)?.payload as? BoaTuple ?: throw TypeError(
            "descriptor '$method' requires a 'tuple' object but received a '${Py.typeName(self)}'"
        )

    /** `tuple.__new__(cls, items)`: a new instance of [cls] carrying [items]. */
    fun newInstance(cls: BoaClass, items: List<Any?>): BoaInstance =
        BoaInstance(cls).also { it.payload = BoaTuple(items) }

    private fun method(name: String, fn: (BoaTuple, List<Any?>, Map<String, Any?>) -> Any?): Pair<String, NativeMethod> =
        name to NativeMethod(name, "tuple") { self, a, k, _ -> fn(tupleOf(self, name), a, k) }

    private fun compare(name: String, op: CmpOp): Pair<String, NativeMethod> = method(name) { t, a, k ->
        CollectionsModule.exactlyOne("tuple.$name", a, k)
        val other = Py.tupleItems(a[0])
        if (other == null) BoaNotImplemented else Ops.richCompare(op, t, BoaTuple(other))
    }

    val CLASS: BoaClass = BoaClass("tuple", listOf(BoaClass.OBJECT), LinkedHashMap()).also { c ->
        // A built-in base (BuiltinBases): shared, immutable, and transparent to `__slots__`.
        c.isBuiltinBase = true
        c.dict["__new__"] = BoaCallable("__new__", 1, 2) { a ->
            val cls = a[0] as? BoaClass ?: throw TypeError("tuple.__new__(X): X is not a type object (${Py.typeName(a[0])})")
            newInstance(cls, if (a.size > 1) Py.iterator(a[1]).asSequence().toList() else emptyList())
        }
        c.dict.putAll(listOf(
            method("__len__") { t, a, k -> CollectionsModule.noArgs("tuple.__len__", a, k); t.size.toBigInteger() },
            method("__getitem__") { t, a, k -> CollectionsModule.exactlyOne("tuple.__getitem__", a, k); Ops.getItem(t, a[0]) },
            method("__iter__") { t, a, k ->
                CollectionsModule.noArgs("tuple.__iter__", a, k)
                BoaIterator("tuple_iterator", t.items.iterator())
            },
            method("__contains__") { t, a, k -> CollectionsModule.exactlyOne("tuple.__contains__", a, k); Ops.contains(t, a[0]) },
            compare("__eq__", CmpOp.EQ), compare("__ne__", CmpOp.NE),
            compare("__lt__", CmpOp.LT), compare("__le__", CmpOp.LE),
            compare("__gt__", CmpOp.GT), compare("__ge__", CmpOp.GE),
            method("__hash__") { t, a, k -> CollectionsModule.noArgs("tuple.__hash__", a, k); Py.hash(t).toBigInteger() },
            method("__repr__") { t, a, k -> CollectionsModule.noArgs("tuple.__repr__", a, k); Py.repr(t) },
            method("__getnewargs__") { t, a, k -> CollectionsModule.noArgs("tuple.__getnewargs__", a, k); BoaTuple(t.items) },
            method("count") { t, a, k -> Methods.getAttr(t, "count").let { (it as BoaBoundMethod)(a, k, NO_CALL) } },
            method("index") { t, a, k -> Methods.getAttr(t, "index").let { (it as BoaBoundMethod)(a, k, NO_CALL) } }
        ))
    }
}

/**
 * A method of a class written in Kotlin ([TupleBase], a namedtuple's own
 * `_replace`), stored in its dict: read through an instance it binds as a
 * built-in method does (`<built-in method count of Point object>`); read
 * through the class it is the plain function, called with the instance first.
 */
internal class NativeMethod(
    val name: String,
    private val owner: String,
    private val fn: (BoaInstance, List<Any?>, Map<String, Any?>, BoaCall) -> Any?
) : PyCallable, PyInstanceBinding {

    override val pyType: BoaType get() = TYPE

    override fun pyRepr(): String = "<method '$name' of '$owner' objects>"

    override fun attr(name: String): Any? = when (name) {
        "__name__" -> this.name
        "__qualname__" -> "$owner.${this.name}"
        else -> PyObject.NO_ATTR
    }

    override fun bindTo(receiver: BoaInstance, call: BoaCall): Any? =
        BoaBoundMethod(name, receiver.cls.name, receiver) { r, a, k, c -> fn(r as BoaInstance, a, k, c) }

    override fun pyCall(args: List<Any?>, kwargs: Map<String, Any?>, invoke: (Any?, List<Any?>, Map<String, Any?>) -> Any?): Any? {
        val self = args.firstOrNull()
            ?: throw TypeError("unbound method $owner.$name() needs an argument")
        if (self !is BoaInstance) throw TypeError(
            "descriptor '$name' for '$owner' objects doesn't apply to a '${Py.typeName(self)}' object"
        )
        return fn(self, args.drop(1), kwargs) { f, a -> invoke(f, a, emptyMap()) }
    }

    companion object {
        val TYPE = BoaType("method_descriptor", { it is NativeMethod })
    }
}

/**
 * A namedtuple field (`Point.x`), CPython's `collections._tuplegetter`:
 * read through an instance it is the item at [index] of its tuple; its
 * `__doc__` ("Alias for field number 0") may be replaced.
 */
internal class TupleGetter(val index: Int, var doc: Any?) : PyObject, PyInstanceBinding {

    override val pyType: BoaType get() = CollectionsModule.TUPLEGETTER
    override val tpName: String get() = "collections._tuplegetter"

    override fun pyRepr(): String = "_tuplegetter($index, ${Py.repr(doc)})"

    override fun attr(name: String): Any? =
        if (name == "__doc__") doc else throw AttributeError("'collections._tuplegetter' object has no attribute '$name'")

    override fun pySetAttr(name: String, value: Any?): Boolean {
        if (name != "__doc__") return false
        doc = value
        return true
    }

    override fun bindTo(receiver: BoaInstance, call: BoaCall): Any? {
        val t = receiver.payload as? BoaTuple ?: throw TypeError(
            "descriptor for index '$index' for tuple subclass doesn't apply to a '${receiver.cls.name}' object"
        )
        if (index >= t.size) throw IndexError("tuple index out of range")
        return t.items[index]
    }
}

/**
 * `collections.namedtuple` and the class it makes, as CPython 3.12's
 * `namedtuple` builds it: field validation and renaming, `defaults`,
 * `__new__` with Python's argument errors (`Point.__new__() missing 1
 * required positional argument: 'y'`), `_make`, `_replace`, `_asdict`,
 * `_fields`, `_field_defaults`, `__match_args__`, the repr `Point(x=1,
 * y=2)` and a `_tuplegetter` per field. `typing.NamedTuple` makes its
 * classes here too ([make]).
 */
internal object NamedTuples {

    /** Python's keywords (`keyword.kwlist`), which no field or type name may be. */
    private val KEYWORDS = setOf(
        "False", "None", "True", "and", "as", "assert", "async", "await", "break", "class", "continue",
        "def", "del", "elif", "else", "except", "finally", "for", "from", "global", "if", "import", "in",
        "is", "lambda", "nonlocal", "not", "or", "pass", "raise", "return", "try", "while", "with", "yield"
    )

    private fun isIdentifier(s: String): Boolean {
        if (s.isEmpty() || !Str.isIdentifierStart(s.codePointAt(0))) return false
        var i = Character.charCount(s.codePointAt(0))
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (!Str.isIdentifierPart(cp)) return false
            i += Character.charCount(cp)
        }
        return true
    }

    /** `namedtuple(typename, field_names, *, rename=False, defaults=None, module=None)`, a Python function in CPython. */
    val NAMEDTUPLE: PyCallable = object : PyCallable {
        override val pyType: BoaType get() = Builtins.FUNCTION
        override fun pyRepr(): String = String.format("<function namedtuple at 0x%016x>", System.identityHashCode(this).toLong())
        override fun attr(name: String): Any? = when (name) {
            "__name__", "__qualname__" -> "namedtuple"
            "__module__" -> "collections"
            else -> throw AttributeError("'function' object has no attribute '$name'")
        }
        override fun pyCall(args: List<Any?>, kwargs: Map<String, Any?>, invoke: (Any?, List<Any?>, Map<String, Any?>) -> Any?): Any? =
            namedtuple(args, kwargs) { f, a -> invoke(f, a, emptyMap()) }
    }

    private fun namedtuple(args: List<Any?>, kwargs: Map<String, Any?>, call: BoaCall): BoaClass {
        for (k in kwargs.keys) if (k !in setOf("typename", "field_names", "rename", "defaults", "module"))
            throw TypeError("namedtuple() got an unexpected keyword argument '$k'")
        if (args.size > 2) throw TypeError("namedtuple() takes 2 positional arguments but ${args.size} were given")
        val params = listOf("typename", "field_names")
        val values = arrayOfNulls<Any?>(2)
        val given = BooleanArray(2)
        for (i in args.indices) { values[i] = args[i]; given[i] = true }
        for (i in params.indices) if (kwargs.containsKey(params[i])) {
            if (given[i]) throw TypeError("namedtuple() got multiple values for argument '${params[i]}'")
            values[i] = kwargs[params[i]]; given[i] = true
        }
        val missing = params.indices.filter { !given[it] }.map { params[it] }
        if (missing.isNotEmpty()) throw TypeError(
            "namedtuple() missing ${missing.size} required positional argument${if (missing.size > 1) "s" else ""}: " +
                    missing.joinToString(" and ") { "'$it'" }
        )
        val fieldNames = when (val f = values[1]) {
            is String -> f.replace(',', ' ').split(Regex("\\s+")).filter { it.isNotEmpty() }
            else -> Py.iterator(f).asSequence().map { Py.str(it) }.toList()
        }
        val defaults = kwargs["defaults"]?.let { Py.iterator(it).asSequence().toList() }
        return make(Py.str(values[0]), fieldNames, Py.truthy(kwargs["rename"]), defaults,
            kwargs["module"] as? String ?: "__main__", call)
    }

    /**
     * A namedtuple class: [typename] with [fieldNames] (validated, or renamed
     * when [rename]), the last fields defaulting to [defaults], bound to the
     * interpreter whose hook is [call].
     */
    fun make(
        typename: String, fieldNames: List<String>, rename: Boolean, defaults: List<Any?>?,
        module: String, call: BoaCall, annotations: BoaDict? = null
    ): BoaClass {
        val fields = fieldNames.toMutableList()
        if (rename) {
            val seen = HashSet<String>()
            for ((i, name) in fields.withIndex()) {
                if (!isIdentifier(name) || name in KEYWORDS || name.startsWith("_") || name in seen) fields[i] = "_$i"
                seen.add(fields[i])
            }
        }
        for (name in listOf(typename) + fields) {
            if (!isIdentifier(name)) throw ValueError("Type names and field names must be valid identifiers: ${Py.repr(name)}")
            if (name in KEYWORDS) throw ValueError("Type names and field names cannot be a keyword: ${Py.repr(name)}")
        }
        val seen = HashSet<String>()
        for (name in fields) {
            if (name.startsWith("_") && !rename) throw ValueError("Field names cannot start with an underscore: ${Py.repr(name)}")
            if (!seen.add(name)) throw ValueError("Encountered duplicate field name: ${Py.repr(name)}")
        }
        if (defaults != null && defaults.size > fields.size) throw TypeError("Got more default values than field names")
        val fieldDefaults = BoaDict()
        if (defaults != null) for ((i, d) in defaults.withIndex()) fieldDefaults.setItem(fields[fields.size - defaults.size + i], d)

        val argList = fields.joinToString(", ")
        val dict = LinkedHashMap<String, Any?>()
        dict["__doc__"] = "$typename($argList)"
        dict["__slots__"] = BoaTuple.EMPTY
        dict["_fields"] = BoaTuple(fields)
        dict["_field_defaults"] = fieldDefaults
        dict["__new__"] = NamedTupleNew(typename, fields, defaults?.let { BoaTuple(it) })
        dict["_make"] = BoaClassMethod(BoaCallable("_make", 2, 2) { a ->
            val cls = a[0] as BoaClass
            val result = TupleBase.newInstance(cls, Py.iterator(a[1]).asSequence().toList())
            val n = (result.payload as BoaTuple).size
            if (n != fields.size) throw TypeError("Expected ${fields.size} arguments, got $n")
            result
        })
        dict["_replace"] = NativeMethod("_replace", typename) { self, a, k, c ->
            if (a.isNotEmpty()) throw TypeError("$typename._replace() takes 1 positional argument but ${a.size + 1} were given")
            val kw = LinkedHashMap(k)
            val items = TupleBase.tupleOf(self, "_replace").items
            val values = fields.mapIndexed { i, f -> if (kw.containsKey(f)) kw.remove(f) else items.getOrNull(i) }
            val result = c(Methods.getAttr(self, "_make"), listOf(values.toMutableList()))
            if (kw.isNotEmpty()) throw ValueError("Got unexpected field names: ${Py.repr(kw.keys.toMutableList<Any?>())}")
            result
        }
        dict["__repr__"] = NativeMethod("__repr__", typename) { self, a, k, _ ->
            CollectionsModule.noArgs("$typename.__repr__", a, k)
            val items = TupleBase.tupleOf(self, "__repr__").items
            self.cls.name + "(" + fields.indices.joinToString(", ") { i -> "${fields[i]}=${Py.repr(items.getOrNull(i))}" } + ")"
        }
        dict["_asdict"] = NativeMethod("_asdict", typename) { self, a, k, _ ->
            CollectionsModule.noArgs("$typename._asdict", a, k)
            val names = Py.iterator(Methods.getAttr(self, "_fields")).asSequence().toList()
            val items = TupleBase.tupleOf(self, "_asdict").items
            BoaDict().also { d -> for (i in 0 until minOf(names.size, items.size)) d.setItem(names[i], items[i]) }
        }
        dict["__getnewargs__"] = NativeMethod("__getnewargs__", typename) { self, a, k, _ ->
            CollectionsModule.noArgs("$typename.__getnewargs__", a, k)
            BoaTuple(TupleBase.tupleOf(self, "__getnewargs__").items)
        }
        dict["__match_args__"] = BoaTuple(fields)
        for ((i, f) in fields.withIndex()) dict[f] = TupleGetter(i, "Alias for field number $i")
        annotations?.let { dict["__annotations__"] = it }
        dict["__module__"] = module
        val cls = BoaClass(typename, listOf(TupleBase.CLASS), dict)
        cls.call = call
        return cls
    }
}

/**
 * A namedtuple's `__new__(_cls, x, y, ...)`, binding its arguments as a
 * Python function's are bound, with CPython's messages (`Point.__new__()
 * got an unexpected keyword argument 'z'`); its `__defaults__` may be
 * replaced, an old idiom for giving fields defaults.
 */
internal class NamedTupleNew(
    private val typename: String,
    private val fields: List<String>,
    private var defaults: BoaTuple?
) : PyCallable {

    override val pyType: BoaType get() = Builtins.FUNCTION

    private val qual = "$typename.__new__"

    override fun pyRepr(): String = String.format("<function %s at 0x%016x>", qual, System.identityHashCode(this).toLong())

    override fun attr(name: String): Any? = when (name) {
        "__name__" -> "__new__"
        "__qualname__" -> qual
        "__defaults__" -> defaults
        "__doc__" -> "Create new instance of $typename(${fields.joinToString(", ")})"
        else -> throw AttributeError("'function' object has no attribute '$name'")
    }

    override fun pySetAttr(name: String, value: Any?): Boolean {
        if (name != "__defaults__") return false
        defaults = when (value) {
            null -> null
            is BoaTuple -> value
            else -> throw TypeError("__defaults__ must be set to a tuple object")
        }
        return true
    }

    override fun pyCall(args: List<Any?>, kwargs: Map<String, Any?>, invoke: (Any?, List<Any?>, Map<String, Any?>) -> Any?): Any? {
        val params = listOf("_cls") + fields
        val n = params.size
        val values = arrayOfNulls<Any?>(n)
        val given = BooleanArray(n)
        for (i in 0 until minOf(args.size, n)) { values[i] = args[i]; given[i] = true }
        for ((k, v) in kwargs) {
            val i = params.indexOf(k)
            if (i < 0) throw TypeError("$qual() got an unexpected keyword argument '$k'")
            if (given[i]) throw TypeError("$qual() got multiple values for argument '$k'")
            values[i] = v; given[i] = true
        }
        val d = defaults?.items ?: emptyList()
        val required = n - minOf(d.size, n)
        if (args.size > n) {
            val takes = if (required == n) "$n positional argument${if (n == 1) "" else "s"}"
            else "from $required to $n positional arguments"
            throw TypeError("$qual() takes $takes but ${args.size} ${if (args.size == 1) "was" else "were"} given")
        }
        for (i in required until n) if (!given[i]) { values[i] = d[i - (n - d.size)]; given[i] = true }
        val missing = (0 until n).filter { !given[it] }.map { "'${params[it]}'" }
        if (missing.isNotEmpty()) throw TypeError(
            "$qual() missing ${missing.size} required positional argument${if (missing.size > 1) "s" else ""}: " +
                    when (missing.size) {
                        1 -> missing[0]
                        2 -> "${missing[0]} and ${missing[1]}"
                        else -> missing.dropLast(1).joinToString(", ") + ", and " + missing.last()
                    }
        )
        val cls = values[0] as? BoaClass ?: throw TypeError("tuple.__new__(X): X is not a type object (${Py.typeName(values[0])})")
        return TupleBase.newInstance(cls, values.drop(1))
    }
}
