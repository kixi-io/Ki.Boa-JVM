package io.kixi.boa.expr

import java.math.BigInteger

/**
 * Python's `...`, the one `Ellipsis` object: `tuple[int, ...]`,
 * `Callable[..., str]`, a stub body (`def area(self) -> float: ...`).
 */
internal object BoaEllipsis : PyObject {
    override val pyType: BoaType = BoaType("ellipsis", { it === BoaEllipsis }, null) { _, _, _ ->
        throw TypeError("cannot create 'ellipsis' instances")
    }

    override fun pyRepr(): String = "Ellipsis"
}

/**
 * A type that is not a class (`docs/BoaTyping-design.md`): `list[int]`,
 * `int | None`, and the forms of the `typing` module (`Optional[int]`,
 * `Any`, `TypeVar`). Each is a [BoaType], so an enforced annotation checks
 * with it as it checks with `int`; its repr and its type's name are its
 * own, as in CPython.
 */
open class BoaTypeForm(
    name: String,
    /** What `repr()` shows: `list[int]`, `typing.Optional[int]`. */
    val reprText: String,
    /** The name of its type: `types.GenericAlias`, `typing._SpecialForm`. */
    val formType: String,
    matcher: (Any?) -> Boolean,
    constructKw: ((List<Any?>, Map<String, Any?>, BoaCall) -> Any?)? = null
) : BoaType(name, matcher, null, constructKw) {

    /** `form[args]`, the subscript's items as a list. */
    open fun parameterize(args: List<Any?>): Any? = throw TypeError("$reprText is not subscriptable")

    /**
     * What this form stands for among a class statement's bases: the classes
     * it adds (none for `Generic[T]` and `Protocol`), or null when it cannot
     * be a base.
     */
    open fun classBases(): List<BoaClass>? = null

    /**
     * The type parameters a class gets from this base (`Generic[T]` gives
     * `T`), or null when this base does not make the class generic.
     */
    open fun typeParameters(): List<Any?>? = null

    /**
     * The form an enforced annotation checks with: `float` inside it accepts
     * an int (PEP 484's numeric tower), and a forward reference (`'Node'`)
     * is looked up by [resolve] the first time it is needed.
     */
    open fun annotationView(resolve: (String) -> Any?): BoaType = this

    /** Why `isinstance(x, form)` is refused, in CPython's words; null when it is allowed. */
    open val instanceCheckError: String? get() = null

    override fun toString(): String = reprText
}

/**
 * A parameterized type: `list[int]`, `dict[str, float]`, `type[Plate]`, a
 * generic class (`Stack[int]`), or typing's `List[int]`. An enforced
 * annotation checks the container only (Dan, 2026-11-01): `xs: list[float]`
 * takes any list, as cheap as `xs: list`, and never refuses what a type
 * checker accepts.
 */
class GenericAlias(
    val origin: BoaType,
    val args: List<Any?>,
    /** typing's name when made from `typing.List` and the like: its repr is `typing.List[int]`. */
    private val typingName: String? = null
) : BoaTypeForm(
    "${typingName ?: Typing.argName(origin)}[${Typing.argNames(args)}]",
    "${typingName?.let { "typing.$it" } ?: Typing.argRepr(origin)}[${Typing.argReprs(args)}]",
    if (typingName != null) "typing._GenericAlias" else "types.GenericAlias",
    { origin.matches(it) },
    Typing.constructorOf(origin)
) {
    override fun classBases(): List<BoaClass>? = (origin as? BoaClass)?.let { listOf(it) }

    override fun typeParameters(): List<Any?>? =
        if (origin is BoaClass) args.filterIsInstance<TypeVarForm>() else null

    override val instanceCheckError: String
        get() = if (typingName != null) "Subscripted generics cannot be used with class and instance checks"
        else "isinstance() argument 2 cannot be a parameterized generic"

    override fun equals(other: Any?): Boolean = other is GenericAlias && other.origin == origin && other.args == args
    override fun hashCode(): Int = origin.hashCode() * 31 + args.hashCode()
}

/**
 * A union: `int | None` (`types.UnionType`), or typing's `Union[int, str]`
 * and `Optional[int]`. A value matches when one member matches.
 */
class UnionType internal constructor(
    val members: List<BoaType>,
    private val fromTyping: Boolean
) : BoaTypeForm(
    members.joinToString(" | ") { Typing.argName(it) },
    when {
        !fromTyping -> members.joinToString(" | ") { Typing.argRepr(it) }
        members.size == 2 && Builtins.NONE_TYPE in members ->
            "typing.Optional[${Typing.argRepr(members.first { it !== Builtins.NONE_TYPE })}]"
        else -> "typing.Union[${members.joinToString(", ") { if (it === Builtins.NONE_TYPE) "NoneType" else Typing.argRepr(it) }}]"
    },
    if (fromTyping) "typing._UnionGenericAlias" else "types.UnionType",
    { v -> members.any { it.matches(v) } }
) {
    override fun annotationView(resolve: (String) -> Any?): BoaType =
        UnionType(members.map { Typing.annotationType(it, resolve) }, fromTyping)

    override val instanceCheckError: String?
        get() = members.firstNotNullOfOrNull { (it as? BoaTypeForm)?.instanceCheckError }

    override fun equals(other: Any?): Boolean = other is UnionType && other.members.toSet() == members.toSet()
    override fun hashCode(): Int = members.toSet().hashCode()
}

/** `T = TypeVar('T', bound=Number)`: a type parameter. An annotation checks its bound or constraints, or nothing. */
class TypeVarForm(
    name: String,
    val bound: Any?,
    val constraints: List<Any?>
) : BoaTypeForm(name, "~$name", "typing.TypeVar", { v ->
    when {
        bound != null -> (bound as? BoaType)?.matches(v) ?: true
        constraints.isNotEmpty() -> constraints.any { (it as? BoaType)?.matches(v) ?: true }
        else -> true
    }
}) {
    override fun annotationView(resolve: (String) -> Any?): BoaType = when {
        bound != null -> Typing.annotationType(bound, resolve)
        constraints.isNotEmpty() -> Typing.union(constraints, fromTyping = true).let { Typing.annotationType(it, resolve) }
        else -> Typing.ANY
    }

    override val instanceCheckError: String get() = "isinstance() arg 2 must be a type, a tuple of types, or a union"
}

/**
 * A forward reference: an annotation written as a string (`'Node'`), or
 * every annotation under `from __future__ import annotations`. Unbound, as
 * typing's `ForwardRef` or inside `Optional['Node']`, it only names the
 * type; [annotationView] binds it to the scope that can look it up.
 */
class ForwardRef(val text: String) : BoaTypeForm(text, "ForwardRef(${Py.repr(text)})", "typing.ForwardRef", { false }) {
    override fun annotationView(resolve: (String) -> Any?): BoaType = BoundForwardRef(text, resolve)
    override val instanceCheckError: String get() = "Forward references cannot be used with isinstance()"
    override fun equals(other: Any?): Boolean = other is ForwardRef && other.text == text
    override fun hashCode(): Int = text.hashCode()
}

/**
 * A forward reference an enforced annotation checks with: [text] is looked
 * up the first time a value is checked (by then `class Node` has run), and
 * the type it names is kept. A name that is not defined (yet) checks
 * nothing, and is looked up again next time: CPython never evaluates it,
 * and code imports names for annotations only under `if TYPE_CHECKING:`.
 */
internal class BoundForwardRef(text: String, private val resolve: (String) -> Any?) :
    BoaTypeForm(text, "ForwardRef(${Py.repr(text)})", "typing.ForwardRef", { false }) {
    private var target: BoaType? = null

    override fun matches(v: Any?): Boolean {
        val t = target ?: try {
            Typing.annotationType(resolve(name), resolve).also { target = it }
        } catch (e: NameError) {
            return true
        }
        return t.matches(v)
    }
}

/**
 * One of typing's forms with its own matching and subscripting: `Any`,
 * `Optional`, `Callable`, `Iterable`, `Literal`...
 */
internal class SpecialForm(
    name: String,
    reprText: String,
    matcher: (Any?) -> Boolean,
    private val instanceError: String? = "$reprText cannot be used with isinstance()",
    private val params: ((List<Any?>) -> Any?)? = null,
    private val bases: List<BoaClass>? = null,
    private val generic: Boolean = false,
    formType: String = "typing._SpecialForm",
    constructKw: ((List<Any?>, Map<String, Any?>, BoaCall) -> Any?)? = null,
    private val view: ((SpecialForm, (String) -> Any?) -> BoaType)? = null
) : BoaTypeForm(name, reprText, formType, matcher, constructKw) {
    override fun parameterize(args: List<Any?>): Any? = params?.invoke(args) ?: super.parameterize(args)
    override fun classBases(): List<BoaClass>? = bases
    override fun typeParameters(): List<Any?>? = if (generic) emptyList() else null
    override val instanceCheckError: String? get() = instanceError
    override fun annotationView(resolve: (String) -> Any?): BoaType = view?.invoke(this, resolve) ?: this
}

/**
 * A subscripted typing form that is not a container: `Literal['a', 'b']`,
 * `Final[int]`, `Annotated[float, 'mM']`, `Generic[T]`. [inner] is the type
 * an annotation checks with (null: [matcher] decides).
 */
internal class SubscriptedForm(
    name: String,
    reprText: String,
    matcher: (Any?) -> Boolean,
    private val inner: Any? = NO_INNER,
    private val params: List<Any?>? = null,
    /** What `typing.get_args` returns: `('a', 'b')` for `Literal['a', 'b']`. */
    val formArgs: List<Any?> = emptyList()
) : BoaTypeForm(name, reprText, "typing._GenericAlias", matcher) {
    override fun classBases(): List<BoaClass>? = if (params != null) emptyList() else null
    override fun typeParameters(): List<Any?>? = params
    override fun annotationView(resolve: (String) -> Any?): BoaType =
        if (inner === NO_INNER) this else Typing.annotationType(inner, resolve)
    override val instanceCheckError: String get() = "Subscripted generics cannot be used with class and instance checks"
    override fun equals(other: Any?): Boolean = other is SubscriptedForm && other.reprText == reprText
    override fun hashCode(): Int = reprText.hashCode()

    companion object {
        val NO_INNER = Any()
    }
}

/** A `NewType('UserId', int)`: calling it returns its argument; an annotation checks the base type. */
internal class NewTypeForm(name: String, val base: Any?) :
    BoaTypeForm(name, "__main__.$name", "typing.NewType", { (base as? BoaType)?.matches(it) ?: true },
        { args, kwargs, _ ->
            if (kwargs.isNotEmpty() || args.size != 1) throw TypeError("NewType.__call__() takes 2 positional arguments but ${args.size + 1} were given")
            args[0]
        }) {
    override fun annotationView(resolve: (String) -> Any?): BoaType = Typing.annotationType(base, resolve)
    override val instanceCheckError: String get() = "isinstance() arg 2 must be a type, a tuple of types, or a union"
}

/**
 * Type forms in Boa: subscripting types (`list[int]`), `|` between types,
 * how annotations become the types enforcement checks with, and the
 * `typing` and `__future__` modules.
 */
object Typing {

    /** `typing.Any`: every value. */
    val ANY: BoaType = SpecialForm("Any", "typing.Any", { true })

    /**
     * `float` as an annotation: an int (or bool) is accepted too, PEP 484's
     * numeric tower, so typed Python (`def scale(c: float, factor: float = 10)`)
     * runs (Dan, 2026-11-01). The value is not converted. `isinstance(1, float)`
     * stays False.
     */
    val FLOAT_ANNOTATION = BoaType("float", { it is Double || it is BigInteger || it is Boolean })

    /** The builtin types that `[...]` parameterizes, as in CPython 3.9+. */
    private val GENERIC_BUILTINS: Set<BoaType> by lazy {
        setOf(Builtins.LIST, Builtins.DICT, Builtins.SET, Builtins.FROZENSET, Builtins.TUPLE, Builtins.TYPE)
    }

    /** `t[index]` on a type: a generic alias, a typing form's own subscript, or a generic class's. */
    fun subscript(t: BoaType, index: Any?): Any? {
        val args = if (index is BoaTuple) index.items else listOf(index)
        return when {
            t is BoaTypeForm -> t.parameterize(args)
            t in GENERIC_BUILTINS -> GenericAlias(t, args)
            t is BoaClass -> classSubscript(t, index, args)
            else -> throw TypeError("type '${t.name}' is not subscriptable")
        }
    }

    /**
     * `Stack[int]`: a class's own `__class_getitem__` (implicitly a class
     * method, as in CPython), else a generic alias when the class is generic
     * (`class Stack(Generic[T])`).
     */
    private fun classSubscript(cls: BoaClass, index: Any?, args: List<Any?>): Any? {
        cls.lookup("__class_getitem__")?.let { hook ->
            val fn = (hook as? BoaClassMethod)?.func ?: hook
            val call = cls.call ?: throw TypeError("type '${cls.name}' is not subscriptable")
            return call(fn, listOf(cls, index))
        }
        val params = cls.lookup("__parameters__")
        if (params is BoaTuple && params.items.isNotEmpty()) return GenericAlias(cls, args)
        throw TypeError("type '${cls.name}' is not subscriptable")
    }

    /** True when `a | b` builds a union: both sides types or None, at least one a type. */
    fun isUnion(l: Any?, r: Any?): Boolean =
        (l is BoaType || r is BoaType) && (l == null || l is BoaType) && (r == null || r is BoaType)

    /**
     * The union of [items] (types, None, unions, and for typing's forms
     * strings as forward references): flattened, duplicates dropped, a
     * single member returned as itself (`Union[int]` is `int`).
     */
    fun union(items: List<Any?>, fromTyping: Boolean): BoaType {
        val members = ArrayList<BoaType>()
        fun add(v: Any?) {
            val t: BoaType = when (v) {
                null -> Builtins.NONE_TYPE
                is UnionType -> { v.members.forEach { add(it) }; return }
                is BoaType -> v
                is String -> if (fromTyping) ForwardRef(v) else throw TypeError(
                    "unsupported operand type(s) for |: 'str' and 'type'"
                )
                else -> throw TypeError(
                    if (fromTyping) "Union[arg, ...]: each arg must be a type. Got ${Py.repr(v)}."
                    else "unsupported operand type(s) for |: '${Py.typeName(v)}' and 'type'"
                )
            }
            if (members.none { it == t }) members.add(t)
        }
        items.forEach { add(it) }
        return members.singleOrNull() ?: UnionType(members, fromTyping)
    }

    /**
     * An annotation's value as the type enforcement checks with: None is
     * `NoneType` (`-> None`), `float` takes ints too, a string is a forward
     * reference looked up by [resolve] when first needed, and typing's forms
     * give their own view. Anything else is not a type.
     */
    fun annotationType(v: Any?, resolve: (String) -> Any?): BoaType = when (v) {
        null -> Builtins.NONE_TYPE
        Builtins.FLOAT -> FLOAT_ANNOTATION
        is BoaTypeForm -> v.annotationView(resolve)
        is BoaType -> v
        is String -> BoundForwardRef(v, resolve)
        else -> throw TypeError("annotations must be types, not '${Py.typeName(v)}'")
    }

    // ── names and reprs ─────────────────────────────────────────────────────

    /** An argument as it reads in a form's name, which enforcement errors show: `int`, `None`, `list[int]`. */
    internal fun argName(a: Any?): String = when {
        a == null || a === Builtins.NONE_TYPE -> "None"
        a === BoaEllipsis -> "..."
        a is BoaTypeForm -> a.name
        a is BoaType -> a.name
        a is BoaTuple && a.items.isEmpty() -> "()"
        a is List<*> && a !is BoaTuple -> a.joinToString(", ", "[", "]") { argName(it) }
        else -> Py.repr(a)
    }

    internal fun argNames(args: List<Any?>): String =
        if (args.isEmpty()) "()" else args.joinToString(", ") { argName(it) }

    /** An argument as it reads in a form's repr: `int`, `None`, `typing.Any`, `...`. */
    internal fun argRepr(a: Any?): String = when {
        a == null || a === Builtins.NONE_TYPE -> "None"
        a === BoaEllipsis -> "..."
        a is BoaTypeForm -> a.reprText
        a is BoaClass && a.module == null && a.dict["__module__"] is String && a.dict["__module__"] != "builtins" ->
            "${a.dict["__module__"]}.${a.name}"
        a is BoaType -> a.name
        a is BoaTuple && a.items.isEmpty() -> "()"
        a is List<*> && a !is BoaTuple -> a.joinToString(", ", "[", "]") { argRepr(it) }
        else -> Py.repr(a)
    }

    internal fun argReprs(args: List<Any?>): String =
        if (args.isEmpty()) "()" else args.joinToString(", ") { argRepr(it) }

    /** How a generic alias of [origin] constructs: `list[int]()` is `list()`, `Stack[int]()` is `Stack()`. */
    internal fun constructorOf(origin: BoaType): ((List<Any?>, Map<String, Any?>, BoaCall) -> Any?)? {
        if (origin is BoaClass) return { args, kwargs, call ->
            if (kwargs.isNotEmpty()) throw TypeError("${origin.name}[...]() takes no keyword arguments in Boa; call ${origin.name}(...)")
            call(origin, args)
        }
        origin.constructKw?.let { return it }
        val ctor = origin.construct ?: return null
        return { args, kwargs, _ ->
            if (kwargs.isNotEmpty()) throw TypeError("${origin.name}() takes no keyword arguments")
            ctor(args)
        }
    }

    // ── the source of a deferred annotation ─────────────────────────────────

    /**
     * An annotation's source text, as CPython keeps it under `from
     * __future__ import annotations` (PEP 563): names, attributes,
     * subscripts, `|`, literals. Null for anything else, which is then
     * evaluated at once instead.
     */
    fun unparse(node: Node): String? = when (node) {
        is Name -> node.id
        is Attribute -> unparse(node.target)?.let { "$it.${node.name}" }
        is Subscript -> {
            val target = unparse(node.target)
            val index = when (val ix = node.index) {
                is TupleLit -> if (ix.items.isEmpty()) "()" else ix.items.map { unparse(it) ?: return null }.joinToString(", ")
                else -> unparse(ix)
            }
            if (target == null || index == null) null else "$target[$index]"
        }
        is BinOp -> if (node.op != TokenType.PIPE) null else {
            val l = unparse(node.left)
            val r = unparse(node.right)
            if (l == null || r == null) null else "$l | $r"
        }
        is Literal -> when (val v = node.value) {
            null -> "None"
            BoaEllipsis -> "..."
            is String, is Boolean, is BigInteger, is Double -> Py.repr(v)
            else -> null
        }
        is ListLit -> node.items.map { unparse(it) ?: return null }.joinToString(", ", "[", "]")
        is TupleLit -> if (node.items.isEmpty()) "()" else node.items.map { unparse(it) ?: return null }
            .joinToString(", ", "(", if (node.items.size == 1) ",)" else ")")
        else -> null
    }

    // ── the typing module ───────────────────────────────────────────────────

    private fun isCallable(v: Any?): Boolean = when (v) {
        is BoaFunction, is BoaCallable, is BoaBoundMethod, is BoaMethod, is BoaType,
        is BoaStaticMethod, is BoaClassMethod -> true
        is BoaInstance -> v.cls.lookup("__call__") != null
        else -> false
    }

    private fun has(v: Any?, method: String): Boolean = v is BoaInstance && v.cls.lookup(method) != null

    internal fun isIterable(v: Any?): Boolean = when (v) {
        is String, is List<*>, is BoaDict, is BoaSet, is BoaRange, is BoaIterator, is BoaDictView -> true
        is BoaInstance -> has(v, "__iter__") || has(v, "__getitem__")
        is PyObject -> v.pyIter() != null
        else -> false
    }

    private fun isIterator(v: Any?): Boolean = when (v) {
        is BoaIterator, is PyIterator -> true
        is BoaInstance -> has(v, "__next__") && has(v, "__iter__")
        else -> false
    }

    private fun isSized(v: Any?): Boolean = when (v) {
        is String, is List<*>, is BoaDict, is BoaSet, is BoaRange, is BoaDictView -> true
        is BoaInstance -> has(v, "__len__")
        is PyObject -> v.pyLen() != null
        else -> false
    }

    private fun isContainer(v: Any?): Boolean = when (v) {
        is String, is List<*>, is BoaDict, is BoaSet, is BoaRange, is BoaDictView -> true
        is BoaInstance -> has(v, "__contains__")
        is PyObject -> v is BoaBytes || v.pyContains(null) != null
        else -> false
    }

    private fun isSequence(v: Any?): Boolean = v is String || v is List<*> || v is BoaRange || v is BoaBytes

    private fun isHashable(v: Any?): Boolean = try {
        Py.hash(v); true
    } catch (e: TypeError) {
        false
    }

    /** A typing alias of a builtin container: `List`, bare (`typing.List`) or subscripted (`typing.List[int]`). */
    private fun alias(name: String, origin: BoaType): SpecialForm = SpecialForm(
        name, "typing.$name", { origin.matches(it) }, instanceError = null,
        params = { args -> GenericAlias(origin, args, name) },
        formType = "typing._GenericAlias",
        constructKw = { _, _, _ ->
            throw TypeError("Type $name cannot be instantiated; use ${origin.name}() instead")
        }
    )

    /** One of typing's abstract collection types (`Iterable`, `Mapping`): a structural check. */
    private fun abc(name: String, matcher: (Any?) -> Boolean): SpecialForm {
        lateinit var form: SpecialForm
        form = SpecialForm(
            name, "typing.$name", matcher, instanceError = null,
            params = { args -> GenericAlias(form, args, name) },
            formType = "typing._GenericAlias"
        )
        return form
    }

    /** A form that only wraps a type (`Final[int]`, `ClassVar[int]`): an annotation checks the type inside. */
    private fun wrapper(name: String, minArgs: Int = 1, maxArgs: Int = 1): SpecialForm = SpecialForm(
        name, "typing.$name", { true },
        params = { args ->
            if (args.size < minArgs || args.size > maxArgs) throw TypeError(
                if (minArgs == maxArgs) "typing.$name accepts only single type. Got ${Py.repr(BoaTuple(args))}."
                else "typing.$name must be used as $name[T, *metadata]"
            )
            val inner = args[0]
            SubscriptedForm(
                "$name[${argNames(args)}]", "typing.$name[${argReprs(args)}]",
                { (inner as? BoaType)?.matches(it) ?: true }, inner, formArgs = args
            )
        },
        view = { _, _ -> ANY }
    )

    private fun literal(args: List<Any?>): BoaType {
        for (a in args) if (!(a == null || a is String || a is BigInteger || a is Boolean || a is BoaBytes || a is SubscriptedForm))
            throw TypeError("Parameters to Literal must be literals, not ${Py.repr(a)}")
        val values = args.flatMap { a -> if (a is SubscriptedForm && a.name.startsWith("Literal[")) emptyList() else listOf(a) }
        return SubscriptedForm(
            "Literal[${values.joinToString(", ") { Py.repr(it) }}]",
            "typing.Literal[${values.joinToString(", ") { Py.repr(it) }}]",
            { v -> values.any { Py.typeName(it) == Py.typeName(v) && Py.eq(it, v) } },
            formArgs = values
        )
    }

    /** `Generic[T, U]` and `Protocol[T]`: a base that makes the class generic and adds no class of its own. */
    private fun genericBase(name: String, args: List<Any?>): SubscriptedForm {
        for (a in args) if (a !is TypeVarForm) throw TypeError(
            "Parameters to $name[...] must all be type variables or parameter specification variables."
        )
        return SubscriptedForm("$name[${argNames(args)}]", "typing.$name[${argReprs(args)}]", { false }, params = args, formArgs = args)
    }

    private val TYPEVAR = BoaCallable("TypeVar", 1, -1, setOf("bound", "covariant", "contravariant", "infer_variance")) { args, kwargs, _ ->
        val name = args[0] as? String ?: throw TypeError("TypeVar name must be a string")
        val constraints = args.drop(1)
        if (constraints.size == 1) throw TypeError("A single constraint is not allowed")
        val bound = kwargs["bound"]
        if (bound != null && constraints.isNotEmpty()) throw TypeError("Constraints cannot be combined with bound=...")
        TypeVarForm(name, bound, constraints)
    }

    private val NEWTYPE = BoaCallable("NewType", 2, 2) { args ->
        NewTypeForm(args[0] as? String ?: throw TypeError("NewType() argument 'name' must be str"), args[1])
    }

    private val CAST = BoaCallable("cast", 2, 2) { args -> args[1] }
    private val IDENTITY_DECORATORS = listOf("overload", "final", "no_type_check", "runtime_checkable", "override")
        .associateWith { n -> BoaCallable(n, 1, 1) { args -> args[0] } }

    private val GET_ORIGIN = BoaCallable("get_origin", 1, 1) { args ->
        when (val t = args[0]) {
            is GenericAlias -> t.origin
            is UnionType -> null
            else -> null
        }
    }

    private val GET_ARGS = BoaCallable("get_args", 1, 1) { args ->
        when (val t = args[0]) {
            is GenericAlias -> BoaTuple(t.args)
            is UnionType -> BoaTuple(t.members)
            is SubscriptedForm -> BoaTuple(t.formArgs)
            else -> BoaTuple(emptyList())
        }
    }

    private val ASSERT_NEVER = BoaCallable("assert_never", 1, 1) { args ->
        throw BoaError("AssertionError", "Expected code to be unreachable, but got: ${Py.repr(args[0])}")
    }

    /** The `typing` module's names, for `import typing` and `from typing import Optional`. */
    fun module(): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        m["Any"] = ANY
        m["Optional"] = SpecialForm("Optional", "typing.Optional", { false }, params = { args ->
            if (args.size != 1) throw TypeError("typing.Optional requires a single type. Got ${Py.repr(BoaTuple(args))}.")
            union(listOf(args[0], null), fromTyping = true)
        })
        m["Union"] = SpecialForm("Union", "typing.Union", { false }, params = { args ->
            if (args.isEmpty()) throw TypeError("Cannot take a Union of no types.")
            union(args, fromTyping = true)
        })
        for ((n, t) in listOf("List" to Builtins.LIST, "Dict" to Builtins.DICT, "Set" to Builtins.SET,
            "Tuple" to Builtins.TUPLE, "Type" to Builtins.TYPE, "FrozenSet" to Builtins.FROZENSET)) m[n] = alias(n, t)
        m["Text"] = Builtins.STR
        m["Callable"] = abc("Callable", ::isCallable)
        m["Iterable"] = abc("Iterable", ::isIterable)
        m["Iterator"] = abc("Iterator", ::isIterator)
        m["Generator"] = abc("Generator") { it is BoaGenerator }
        m["Sized"] = abc("Sized", ::isSized)
        m["Container"] = abc("Container", ::isContainer)
        m["Collection"] = abc("Collection") { isSized(it) && isIterable(it) && isContainer(it) }
        m["Reversible"] = abc("Reversible") { isSequence(it) || it is BoaDict || has(it, "__reversed__") }
        m["Sequence"] = abc("Sequence", ::isSequence)
        m["MutableSequence"] = abc("MutableSequence") { it is MutableList<*> && it !is BoaTuple }
        m["Mapping"] = abc("Mapping") { it is BoaDict }
        m["MutableMapping"] = abc("MutableMapping") { it is BoaDict }
        m["AbstractSet"] = abc("AbstractSet") { it is BoaSet }
        m["MutableSet"] = abc("MutableSet") { it is BoaSet && !it.frozen }
        m["Hashable"] = abc("Hashable", ::isHashable)
        m["KeysView"] = abc("KeysView") { it is BoaDictView && it.kind == BoaDictView.Kind.KEYS }
        m["ValuesView"] = abc("ValuesView") { it is BoaDictView && it.kind == BoaDictView.Kind.VALUES }
        m["ItemsView"] = abc("ItemsView") { it is BoaDictView && it.kind == BoaDictView.Kind.ITEMS }
        m["SupportsInt"] = abc("SupportsInt") { it is BigInteger || it is Double || it is Boolean || has(it, "__int__") }
        m["SupportsFloat"] = abc("SupportsFloat") { it is BigInteger || it is Double || it is Boolean || has(it, "__float__") }
        m["SupportsIndex"] = abc("SupportsIndex") { it is BigInteger || it is Boolean || has(it, "__index__") }
        m["SupportsAbs"] = abc("SupportsAbs") { it is BigInteger || it is Double || it is Boolean || has(it, "__abs__") }
        m["SupportsRound"] = abc("SupportsRound") { it is BigInteger || it is Double || it is Boolean || has(it, "__round__") }
        m["TypeVar"] = TYPEVAR
        m["AnyStr"] = TypeVarForm("AnyStr", null, listOf(Builtins.STR, Builtins.BYTES))
        m["Generic"] = SpecialForm("Generic", "typing.Generic", { false }, instanceError = null,
            params = { args -> genericBase("Generic", args) }, bases = emptyList(), generic = true)
        m["Protocol"] = SpecialForm("Protocol", "typing.Protocol", { false }, instanceError = null,
            params = { args -> genericBase("Protocol", args) }, bases = emptyList(), generic = true)
        m["Literal"] = SpecialForm("Literal", "typing.Literal", { false }, params = ::literal)
        m["Final"] = wrapper("Final")
        m["ClassVar"] = wrapper("ClassVar")
        m["Annotated"] = wrapper("Annotated", minArgs = 2, maxArgs = Int.MAX_VALUE)
        m["Required"] = wrapper("Required")
        m["NotRequired"] = wrapper("NotRequired")
        m["NoReturn"] = SpecialForm("NoReturn", "typing.NoReturn", { false })
        m["Never"] = SpecialForm("Never", "typing.Never", { false })
        m["Self"] = SpecialForm("Self", "typing.Self", { true })
        m["LiteralString"] = SpecialForm("LiteralString", "typing.LiteralString", { it is String })
        m["TypeAlias"] = SpecialForm("TypeAlias", "typing.TypeAlias", { true })
        m["ForwardRef"] = BoaCallable("ForwardRef", 1, 1) { args ->
            ForwardRef(args[0] as? String ?: throw TypeError("Forward reference must be a string -- got ${Py.repr(args[0])}"))
        }
        m["NewType"] = NEWTYPE
        m["cast"] = CAST
        m.putAll(IDENTITY_DECORATORS)
        m["get_origin"] = GET_ORIGIN
        m["get_args"] = GET_ARGS
        m["assert_never"] = ASSERT_NEVER
        m["TYPE_CHECKING"] = false
        return m
    }

    /**
     * `from __future__ import annotations`: CPython's future features. Only
     * `annotations` changes anything in Boa (PEP 563: annotations are kept
     * as their source text, looked up only when enforcement needs them);
     * the others are on already, as in Python 3.
     */
    internal class FutureFeature(val featureName: String, private val optional: String, private val mandatory: String?, private val flag: Int) : PyObject {
        override val pyType: BoaType get() = FEATURE
        override fun pyRepr(): String = "_Feature($optional, ${mandatory ?: "None"}, $flag)"

        companion object {
            val FEATURE = BoaType("_Feature", { it is FutureFeature })
        }
    }

    fun futureModule(): Map<String, Any?> = linkedMapOf(
        "nested_scopes" to FutureFeature("nested_scopes", "(2, 1, 0, 'beta', 1)", "(2, 2, 0, 'alpha', 0)", 16),
        "generators" to FutureFeature("generators", "(2, 2, 0, 'alpha', 1)", "(2, 3, 0, 'final', 0)", 0),
        "division" to FutureFeature("division", "(2, 2, 0, 'alpha', 2)", "(3, 0, 0, 'alpha', 0)", 131072),
        "absolute_import" to FutureFeature("absolute_import", "(2, 5, 0, 'alpha', 1)", "(3, 0, 0, 'alpha', 0)", 262144),
        "with_statement" to FutureFeature("with_statement", "(2, 5, 0, 'alpha', 1)", "(2, 6, 0, 'alpha', 0)", 524288),
        "print_function" to FutureFeature("print_function", "(2, 6, 0, 'alpha', 2)", "(3, 0, 0, 'alpha', 0)", 1048576),
        "unicode_literals" to FutureFeature("unicode_literals", "(2, 6, 0, 'alpha', 2)", "(3, 0, 0, 'alpha', 0)", 2097152),
        "barry_as_FLUFL" to FutureFeature("barry_as_FLUFL", "(3, 1, 0, 'alpha', 2)", "(4, 0, 0, 'alpha', 0)", 4194304),
        "generator_stop" to FutureFeature("generator_stop", "(3, 5, 0, 'beta', 1)", "(3, 7, 0, 'alpha', 0)", 8388608),
        "annotations" to FutureFeature("annotations", "(3, 7, 0, 'beta', 1)", null, 16777216),
        "all_feature_names" to mutableListOf<Any?>("nested_scopes", "generators", "division", "absolute_import",
            "with_statement", "print_function", "unicode_literals", "barry_as_FLUFL", "generator_stop", "annotations")
    )
}
