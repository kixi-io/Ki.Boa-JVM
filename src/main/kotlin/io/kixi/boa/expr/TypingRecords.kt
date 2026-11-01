package io.kixi.boa.expr

/**
 * `typing.NamedTuple` and `typing.TypedDict`: the typed spellings of a
 * namedtuple and of a dict with known keys, in both CPython forms, the
 * function (`NamedTuple('Reading', [('well', str), ('od', float)])`) and
 * the class statement:
 *
 * ```python
 * class Reading(NamedTuple):
 *     well: str
 *     od: float = 0.0
 *     def label(self): return f"{self.well}: {self.od}"
 * ```
 *
 * Each is a base that builds the class itself ([BoaTypeForm.buildsClass]),
 * as CPython's metaclasses for them do: a `NamedTuple` class is a namedtuple
 * class ([NamedTuples.make]) with the body's methods; a `TypedDict` class is
 * a type whose instances are plain dicts.
 */

/**
 * CPython 3.12's `typing._type_check` for a field's type: None is
 * `NoneType`, a string is a forward reference, a tuple is refused, and so
 * is a bare form that needs arguments (`Union`); anything else is kept.
 */
private fun typeCheck(v: Any?, msg: String): Any? = when {
    v == null -> Builtins.NONE_TYPE
    v is String -> ForwardRef(v)
    v is BoaTuple -> throw TypeError("$msg Got ${Py.repr(v).take(100)}.")
    v is SpecialForm && v.reprText in BARE_FORMS -> throw TypeError("Plain ${v.reprText} is not valid as type argument")
    else -> v
}

/** typing's forms that are not types until subscripted. */
private val BARE_FORMS = setOf("typing.Union", "typing.Optional", "typing.Literal", "typing.Final", "typing.ClassVar",
    "typing.Annotated", "typing.Generic", "typing.Protocol", "typing.Required", "typing.NotRequired")

/** `typing.NamedTuple`. */
internal class NamedTupleForm : BoaTypeForm(
    "NamedTuple", String.format("<function NamedTuple at 0x%016x>", System.identityHashCode(Any()).toLong()),
    "function", { false }, { args, kwargs, call -> functional(args, kwargs, call) }
) {
    override val instanceCheckError: String get() = "isinstance() arg 2 must be a type, a tuple of types, or a union"

    override fun classBases(): List<BoaClass> = emptyList()

    override val buildsClass: Boolean get() = true

    override fun buildClass(
        name: String, bases: List<Any?>, namespace: Map<String, Any?>, keywords: Map<String, Any?>, call: BoaCall
    ): Any? {
        keywords.keys.firstOrNull()?.let { throw TypeError("NamedTupleMeta.__new__() got an unexpected keyword argument '$it'") }
        for (b in bases) if (b !is NamedTupleForm && !(b is SubscriptedForm && b.name.startsWith("Generic[")))
            throw TypeError("can only inherit from a NamedTuple type and Generic")
        val types = namespace["__annotations__"] as? BoaDict ?: BoaDict()
        val fields = types.keys().map { it as String }
        val defaultNames = ArrayList<String>()
        for (f in fields) {
            if (namespace.containsKey(f)) defaultNames.add(f)
            else if (defaultNames.isNotEmpty()) throw TypeError(
                "Non-default namedtuple field $f cannot follow default field" +
                        "${if (defaultNames.size > 1) "s" else ""} ${defaultNames.joinToString(", ")}"
            )
        }
        val annotations = BoaDict().also { d ->
            for ((k, v) in types.entries()) d.setItem(k, typeCheck(v, "field $k annotation must be a type"))
        }
        val cls = NamedTuples.make(
            name, fields, rename = false, defaults = defaultNames.map { namespace[it] },
            module = namespace["__module__"] as? String ?: "__main__", call = call, annotations = annotations
        )
        for ((key, value) in namespace) {
            if (key in PROHIBITED) throw AttributeError("Cannot overwrite NamedTuple attribute $key")
            if (key in SPECIAL || key in fields) continue
            cls.dict[key] = value
            if (value is BoaFunction) value.definingClass = cls
        }
        return cls
    }

    companion object {
        private val PROHIBITED = setOf(
            "__new__", "__init__", "__slots__", "__getnewargs__", "_fields", "_field_defaults",
            "_make", "_replace", "_asdict", "_source"
        )
        private val SPECIAL = setOf("__module__", "__name__", "__annotations__")

        /** `NamedTuple(typename, fields=None, /, **kwargs)`. */
        private fun functional(args: List<Any?>, kwargs: Map<String, Any?>, call: BoaCall): Any? {
            if (args.isEmpty()) throw TypeError("NamedTuple() missing 1 required positional argument: 'typename'")
            if (args.size > 2) throw TypeError("NamedTuple() takes from 1 to 2 positional arguments but ${args.size} were given")
            val pairs: List<Pair<Any?, Any?>> = when {
                args.size < 2 || args[1] == null -> kwargs.entries.map { it.key to it.value }
                kwargs.isNotEmpty() -> throw TypeError("Either list of fields or keywords can be provided to NamedTuple, not both")
                else -> Py.iterator(args[1]).asSequence().map { p ->
                    val two = Py.iterator(p).asSequence().toList()
                    if (two.size != 2) throw ValueError(
                        if (two.size < 2) "not enough values to unpack (expected 2, got ${two.size})"
                        else "too many values to unpack (expected 2)"
                    )
                    two[0] to two[1]
                }.toList()
            }
            val annotations = BoaDict()
            for ((n, t) in pairs) annotations.setItem(n, typeCheck(t, "field $n annotation must be a type"))
            return NamedTuples.make(
                Py.str(args[0]), pairs.map { Py.str(it.first) }, rename = false, defaults = null,
                module = "__main__", call = call, annotations = annotations
            )
        }
    }
}

/**
 * `typing.TypedDict` ([ROOT]) and each class made with it (`class
 * Movie(TypedDict): title: str`): calling one makes a plain dict; its
 * `__annotations__`, `__required_keys__`, `__optional_keys__` and
 * `__total__` are CPython's; `isinstance` refuses it, as CPython does. As an
 * annotation it checks for a dict.
 */
internal class TypedDictForm private constructor(
    name: String,
    reprText: String,
    private val annotations: BoaDict,
    private val required: List<Any?>,
    private val optional: List<Any?>,
    private val total: Boolean,
    private val module: String,
    root: Boolean
) : BoaTypeForm(
    name, reprText, if (root) "function" else "typing._TypedDictMeta", { false },
    if (root) { args, kwargs, call -> functional(args, kwargs, call) }
    else { args, kwargs, call -> Builtins.DICT.constructKw!!(args, kwargs, call) }
), PyObject {

    private val isRoot = root

    override val pyType: BoaType get() = if (isRoot) Builtins.FUNCTION else META

    override fun pyRepr(): String = reprText

    override val instanceCheckError: String
        get() = if (isRoot) "isinstance() arg 2 must be a type, a tuple of types, or a union"
        else "TypedDict does not support instance and class checks"

    override val subclassCheckError: String?
        get() = if (isRoot) null else "TypedDict does not support instance and class checks"

    override fun annotationView(resolve: (String) -> Any?): BoaType = Builtins.DICT

    override fun classBases(): List<BoaClass> = emptyList()

    override val buildsClass: Boolean get() = true

    override fun attr(name: String): Any? = when {
        isRoot -> PyObject.NO_ATTR
        name == "__annotations__" -> annotations
        name == "__required_keys__" -> frozen(required)
        name == "__optional_keys__" -> frozen(optional)
        name == "__total__" -> total
        name == "__module__" -> module
        name == "__qualname__" -> this.name
        else -> throw AttributeError("type object '${this.name}' has no attribute '$name'")
    }

    private fun frozen(keys: List<Any?>): BoaSet = BoaSet(frozen = true).also { s -> keys.forEach { s.add(it) } }

    override fun buildClass(
        name: String, bases: List<Any?>, namespace: Map<String, Any?>, keywords: Map<String, Any?>, call: BoaCall
    ): Any? {
        for (k in keywords.keys) if (k != "total")
            throw TypeError("_TypedDictMeta.__new__() got an unexpected keyword argument '$k'")
        for (b in bases) if (b !is TypedDictForm && !(b is SubscriptedForm && b.name.startsWith("Generic[")))
            throw TypeError("cannot inherit from both a TypedDict type and a non-TypedDict base class")
        val own = namespace["__annotations__"] as? BoaDict ?: BoaDict()
        return make(
            name, bases.filterIsInstance<TypedDictForm>().filter { !it.isRoot }, own,
            Py.truthy(keywords["total"] ?: true), namespace["__module__"] as? String ?: "__main__"
        )
    }

    companion object {
        val META = BoaClass("_TypedDictMeta", listOf(BoaClass.OBJECT), LinkedHashMap(), module = "typing")

        val ROOT = TypedDictForm(
            "TypedDict", String.format("<function TypedDict at 0x%016x>", System.identityHashCode(META).toLong()),
            BoaDict(), emptyList(), emptyList(), true, "typing", root = true
        )

        /** Whether [t] is marked `Required[...]` (true), `NotRequired[...]` (false), or neither (null), through `Annotated`. */
        private fun qualifier(t: Any?): Boolean? {
            if (t !is SubscriptedForm) return null
            return when {
                t.name.startsWith("Required[") -> true
                t.name.startsWith("NotRequired[") -> false
                t.name.startsWith("Annotated[") -> qualifier(t.formArgs.firstOrNull())
                else -> null
            }
        }

        /** A TypedDict class: the bases' keys first, then its own, each required unless [total] is false or marked. */
        private fun make(name: String, bases: List<TypedDictForm>, own: BoaDict, total: Boolean, module: String): TypedDictForm {
            val msg = "TypedDict('Name', {f0: t0, f1: t1, ...}); each t must be a type"
            val annotations = BoaDict()
            val required = LinkedHashSet<PyKey>()
            val optional = LinkedHashSet<PyKey>()
            for (b in bases) {
                for ((k, v) in b.annotations.entries()) annotations.setItem(k, v)
                for (k in b.required) { required.add(PyKey(k)); optional.remove(PyKey(k)) }
                for (k in b.optional) { required.remove(PyKey(k)); optional.add(PyKey(k)) }
            }
            for ((k, v) in own.entries()) {
                annotations.setItem(k, typeCheck(v, msg))
                val isRequired = qualifier(v) ?: total
                if (isRequired) { required.add(PyKey(k)); optional.remove(PyKey(k)) }
                else { optional.add(PyKey(k)); required.remove(PyKey(k)) }
            }
            return TypedDictForm(
                name, "<class '$name'>", annotations, required.map { it.v }, optional.map { it.v },
                total, module, root = false
            )
        }

        /** `TypedDict(typename, fields=None, /, *, total=True, **kwargs)`. */
        private fun functional(args: List<Any?>, kwargs: Map<String, Any?>, call: BoaCall): Any? {
            if (args.isEmpty()) throw TypeError("TypedDict() missing 1 required positional argument: 'typename'")
            if (args.size > 2) throw TypeError("TypedDict() takes from 1 to 2 positional arguments but ${args.size} were given")
            val total = if (kwargs.containsKey("total")) Py.truthy(kwargs["total"]) else true
            val rest = kwargs.filterKeys { it != "total" }
            val fields = BoaDict()
            when {
                args.size < 2 || args[1] == null -> rest.forEach { (k, v) -> fields.setItem(k, v) }
                rest.isNotEmpty() -> throw TypeError("TypedDict takes either a dict or keyword arguments, but not both")
                else -> Methods.dictMergeFrom(fields, args[1])
            }
            return make(Py.str(args[0]), emptyList(), fields, total, "__main__")
        }
    }
}
