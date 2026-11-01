package io.kixi.boa.expr

import java.math.BigDecimal
import java.math.BigInteger

/**
 * What a class claims beyond its subclasses ([BoaClass.virtual]), CPython's
 * `__instancecheck__` and `__subclasscheck__` of an abstract base class.
 */
internal interface VirtualSubclasses {
    /** `isinstance(v, cls)` for a [v] that is not an instance of a subclass. */
    fun claims(v: Any?): Boolean

    /** `issubclass(c, cls)` for a [c] that does not inherit from it. */
    fun claimsClass(c: BoaType): Boolean
}

/**
 * The abstract base classes of `collections.abc` (CPython's
 * `_collections_abc`), shared with `typing`'s forms of the same names: which
 * values and classes each one claims besides its subclasses.
 *
 * The classes themselves, with their mixin methods (`Mapping` gives `get`,
 * `keys`, `items`, `__contains__`... to a class that defines
 * `__getitem__`, `__len__` and `__iter__`), are written in Boa
 * (`lib/_collections_abc.boa`); each is set up here by name ([SETUP]),
 * which attaches its checks ([AbcVirtual]) and `register`:
 *
 * * the built-in types CPython registers (`list` is a `MutableSequence`,
 *   `dict` a `MutableMapping`, `frozenset` a `Set`, `deque` a
 *   `MutableSequence`), and the values every type has (`Hashable`,
 *   `Callable`);
 * * CPython's `__subclasshook__` of the one-method classes: a class with
 *   `__iter__` is `Iterable`, with `__len__` `Sized`, and so on, unless a
 *   class on the way sets the method to None;
 * * the classes registered with `register()`, which count for the
 *   registering class and every abstract class above it.
 */
internal object Abcs {

    /** Each abstract class's bases among the others, as `_collections_abc` declares them. */
    private val PARENTS: Map<String, List<String>> = mapOf(
        "Hashable" to emptyList(), "Awaitable" to emptyList(), "Coroutine" to listOf("Awaitable"),
        "AsyncIterable" to emptyList(), "AsyncIterator" to listOf("AsyncIterable"),
        "AsyncGenerator" to listOf("AsyncIterator"), "Iterable" to emptyList(), "Iterator" to listOf("Iterable"),
        "Reversible" to listOf("Iterable"), "Generator" to listOf("Iterator"), "Sized" to emptyList(),
        "Container" to emptyList(), "Collection" to listOf("Sized", "Iterable", "Container"),
        "Buffer" to emptyList(), "Callable" to emptyList(), "Set" to listOf("Collection"),
        "MutableSet" to listOf("Set"), "Mapping" to listOf("Collection"), "MutableMapping" to listOf("Mapping"),
        "MappingView" to listOf("Sized"), "KeysView" to listOf("MappingView", "Set"),
        "ItemsView" to listOf("MappingView", "Set"), "ValuesView" to listOf("MappingView", "Collection"),
        "Sequence" to listOf("Reversible", "Collection"), "ByteString" to listOf("Sequence"),
        "MutableSequence" to listOf("Sequence")
    )

    /** [name] and every abstract class above it. */
    private fun closure(name: String): Set<String> {
        val out = LinkedHashSet<String>()
        fun add(n: String) { if (out.add(n)) PARENTS[n]?.forEach { add(it) } }
        add(name)
        return out
    }

    private val closures = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    /** The abstract classes a built-in value belongs to, from the most specific CPython registers. */
    private fun names(vararg leaves: String): Set<String> =
        leaves.flatMapTo(LinkedHashSet()) { leaf -> closures.computeIfAbsent(leaf) { closure(it) } }

    /** The methods CPython's `__subclasshook__` asks of a class, for the classes that have one. */
    private val HOOKS: Map<String, List<String>> = mapOf(
        "Hashable" to listOf("__hash__"), "Awaitable" to listOf("__await__"),
        "Coroutine" to listOf("__await__", "send", "throw", "close"), "AsyncIterable" to listOf("__aiter__"),
        "AsyncIterator" to listOf("__anext__", "__aiter__"),
        "AsyncGenerator" to listOf("__aiter__", "__anext__", "asend", "athrow", "aclose"),
        "Iterable" to listOf("__iter__"), "Iterator" to listOf("__iter__", "__next__"),
        "Reversible" to listOf("__reversed__", "__iter__"),
        "Generator" to listOf("__iter__", "__next__", "send", "throw", "close"), "Sized" to listOf("__len__"),
        "Container" to listOf("__contains__"), "Collection" to listOf("__len__", "__iter__", "__contains__"),
        "Buffer" to listOf("__buffer__"), "Callable" to listOf("__call__")
    )

    /** CPython's `_check_methods`: each of [methods] is on [cls]'s MRO, and not set to None there. */
    private fun hasMethods(cls: BoaClass, methods: List<String>): Boolean = methods.all { m ->
        val owner = cls.lookupOwner(m)
        owner != null && owner.dict[m] != null
    }

    /** The abstract classes a built-in value (not an instance of a script's class) belongs to. */
    private fun builtinNames(v: Any?): Set<String> = when (v) {
        null, is Boolean, is BigInteger, is Double, is BigDecimal -> names("Hashable")
        is String -> names("Sequence", "Hashable")
        is BoaTuple -> names("Sequence", "Hashable")
        is BoaRange -> names("Sequence", "Hashable")
        is BoaBytes -> names("ByteString", "Hashable", "Buffer")
        is MutableList<*> -> names("MutableSequence")
        is BoaDict -> names("MutableMapping", "Reversible")
        is BoaSet -> if (v.frozen) names("Set", "Hashable") else names("MutableSet")
        is BoaDictView -> when (v.kind) {
            BoaDictView.Kind.KEYS -> names("KeysView", "Reversible")
            BoaDictView.Kind.ITEMS -> names("ItemsView", "Reversible")
            BoaDictView.Kind.VALUES -> names("ValuesView", "Reversible", "Hashable")
        }
        is BoaDeque -> names("MutableSequence")
        is BoaGenerator -> names("Generator", "Hashable")
        is BoaIterator -> names("Iterator", "Hashable")
        is BoaType, is BoaFunction, is BoaCallable, is BoaBoundMethod, is BoaMethod -> names("Callable", "Hashable")
        is PyObject -> {
            val out = LinkedHashSet<String>()
            if (v is PyIterator) out.addAll(names("Iterator"))
            if (v.pyIter() != null) out.addAll(names("Iterable"))
            if (v.pyLen() != null) out.add("Sized")
            if (v.pyContains(null) != null) out.add("Container")
            if (v is PyCallable) out.add("Callable")
            if (try { Py.hash(v); true } catch (e: BoaError) { false }) out.add("Hashable")
            out
        }
        else -> if (Bags.isValue(v)) names("Hashable") else emptySet()
    }

    /** Classes registered with an abstract class: for each, the abstract classes it now counts for. */
    private val registered = java.util.Collections.synchronizedMap(java.util.WeakHashMap<BoaType, MutableSet<BoaClass>>())

    /** The `collections.abc` name of [cls] when it is one of those classes. */
    private fun abcName(cls: BoaClass): String? = (cls.virtual as? AbcVirtual)?.name

    /** Whether [c] (a class) was registered with [abc] or with a class below it. */
    private fun registeredWith(c: BoaType, abc: BoaClass): Boolean = registered[c]?.contains(abc) == true

    /**
     * `isinstance(v, abc)` beyond subclassing, for [abc] named [name] (null
     * for a script's abstract class that only has registrations).
     */
    fun claims(abc: BoaClass, name: String?, v: Any?): Boolean {
        if (v is BoaInstance) {
            if (v.cls.mro.any { registeredWith(it, abc) }) return true
            if (name == null) return false
            HOOKS[name]?.let { if (hasMethods(v.cls, it)) return true }
            return v.cls.mro.any { it === TupleBase.CLASS } && name in builtinNames(BoaTuple.EMPTY)
        }
        if (registeredWith(Builtins.typeOf(v), abc)) return true
        return name != null && name in builtinNames(v)
    }

    /** `issubclass(c, abc)` beyond subclassing. */
    fun claimsClass(abc: BoaClass, name: String?, c: BoaType): Boolean {
        if (c is BoaClass) {
            if (c.mro.any { registeredWith(it, abc) }) return true
            if (name == null) return false
            HOOKS[name]?.let { if (hasMethods(c, it)) return true }
            return TupleBase.CLASS in c.mro && name in builtinNames(BoaTuple.EMPTY)
        }
        if (registeredWith(c, abc)) return true
        return name != null && name in builtinNames(sample(c) ?: return false)
    }

    /** An empty value of the built-in type [c], whose memberships stand for the type's. */
    private fun sample(c: BoaType): Any? = when (c) {
        is LibraryType -> c.sample()
        Builtins.LIST -> ArrayList<Any?>()
        Builtins.TUPLE -> BoaTuple.EMPTY
        Builtins.STR -> ""
        Builtins.DICT -> BoaDict()
        Builtins.SET -> BoaSet()
        Builtins.FROZENSET -> BoaSet(frozen = true)
        Builtins.RANGE -> BoaRange(BigInteger.ZERO, BigInteger.ZERO, BigInteger.ONE)
        Builtins.BYTES -> BoaBytes(ByteArray(0))
        Builtins.INT -> BigInteger.ZERO
        Builtins.FLOAT -> 0.0
        Builtins.BOOL -> false
        Builtins.NONE_TYPE -> null
        Builtins.DEC -> BigDecimal.ZERO
        else -> null
    }

    /**
     * `isinstance(v, X)` for the `collections.abc` class named [name], as
     * `typing`'s forms of the same name check it: a built-in value by its
     * type, an instance by its class's bases, registrations and methods.
     */
    fun isInstance(name: String, v: Any?): Boolean {
        if (v !is BoaInstance) {
            if (name in builtinNames(v)) return true
            return registered[Builtins.typeOf(v)]?.any { abcName(it) == name } == true
        }
        for (c in v.cls.mro) {
            if (abcName(c) == name) return true
            if (registered[c]?.any { abcName(it) == name } == true) return true
        }
        HOOKS[name]?.let { if (hasMethods(v.cls, it)) return true }
        return TupleBase.CLASS in v.cls.mro && name in builtinNames(BoaTuple.EMPTY)
    }

    /** `ABC.register(subclass)`: [c] counts as a subclass of [abc] and of every abstract class above it. */
    fun register(abc: BoaClass, c: Any?): Any? {
        if (c !is BoaType) throw TypeError("Can only register classes")
        if (c is BoaClass && c.isSubclassOf(abc)) return c
        if (c is BoaClass && abc.isSubclassOf(c)) throw RuntimeError("Refusing to create an inheritance cycle")
        if (abc.virtual == null) abc.virtual = AbcVirtual(abc, null)
        val marks = registered.getOrPut(c) { java.util.Collections.newSetFromMap(java.util.IdentityHashMap()) }
        for (k in abc.mro) if (k !== BoaClass.OBJECT) marks.add(k)
        return c
    }

    /** One `collections.abc` class's checks: [name] for the built-in and method rules, null for registrations only. */
    class AbcVirtual(private val cls: BoaClass, val name: String?) : VirtualSubclasses {
        override fun claims(v: Any?): Boolean = claims(cls, name, v)
        override fun claimsClass(c: BoaType): Boolean = claimsClass(cls, name, c)
    }

    /**
     * `_abc_setup(cls, name)`, run by `lib/_collections_abc.boa` for each of
     * its classes: the checks for [name] and `register`, a class method every
     * subclass inherits.
     */
    val SETUP = BoaCallable("_abc_setup", 2, 2) { a ->
        val cls = a[0] as? BoaClass ?: throw TypeError("_abc_setup() argument 1 must be a class")
        val name = a[1] as? String ?: throw TypeError("_abc_setup() argument 2 must be str")
        cls.virtual = AbcVirtual(cls, name)
        if (!cls.dict.containsKey("register")) cls.dict["register"] = REGISTER
        cls
    }

    private val REGISTER = BoaClassMethod(BoaCallable("register", 2, 2) { a ->
        register(a[0] as? BoaClass ?: throw TypeError("register() must be called on a class"), a[1])
    })
}
