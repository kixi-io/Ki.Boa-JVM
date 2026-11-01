package io.kixi.boa.expr

/**
 * Python's class machinery as CPython 3.12 runs it: making a class (the
 * metaclass, `__prepare__`, `type.__new__`, `__set_name__`,
 * `__init_subclass__`), calling one (`type.__call__`: `__new__`, then
 * `__init__`), and attribute access on instances and classes (the
 * descriptor protocol, `__getattribute__`, `__setattr__`, `__delattr__`,
 * a metaclass's attributes).
 *
 * ## Metaclasses
 *
 * A metaclass is a script's class deriving from `type` ([BoaClass.TYPE],
 * which scripts see as the builtin `type`). A class made with one records
 * it ([BoaClass.meta]), so `type(Color)` is `EnumType` and the class itself
 * takes part in the protocols through it: calling the class asks the
 * metaclass's `__call__`; `for c in Color`, `len(Color)`, `Color['RED']`,
 * `Color.RED in Color`, `reversed(Color)` and `repr(Color)` ask its
 * `__iter__`, `__len__`, `__getitem__`, `__contains__`, `__reversed__` and
 * `__repr__` ([SpecialMethods]); attribute reads find the metaclass's
 * methods and properties after the class's own (`Color.__members__`), and
 * assignment asks its `__setattr__`; `isinstance` and `issubclass` ask its
 * `__instancecheck__` and `__subclasscheck__`. An ordinary class has no
 * metaclass of its own and takes the fast paths, as before.
 *
 * `object` and `type` keep their methods in their dicts ([objectMethods],
 * [typeMethods]), so a script reaches them as CPython's do:
 * `super().__new__(mcls, name, bases, ns)`, `object.__setattr__(self, n, v)`,
 * `super().__call__(*args, **kw)`, `super().__init_subclass__(**kw)`.
 */
internal object ClassMachinery {

    // ── object's and type's own methods ─────────────────────────────────────

    private fun noKeywords(name: String, kwargs: Map<String, Any?>) {
        if (kwargs.isNotEmpty()) throw TypeError("$name() takes no keyword arguments")
    }

    private fun arity(name: String, args: List<Any?>, n: Int) {
        if (args.size != n) throw TypeError("expected ${n - 1} argument${if (n == 2) "" else "s"}, got ${args.size - 1}")
    }

    private fun attrName(v: Any?): String =
        v as? String ?: throw TypeError("attribute name must be string, not '${Py.typeName(v)}'")

    /** `object`'s `__new__`, `__init__`, `__setattr__`, `__delattr__`, `__getattribute__`, `__init_subclass__`, `__subclasshook__`. */
    fun objectMethods(d: LinkedHashMap<String, Any?>) {
        d["__new__"] = BoaStaticMethod(BoaNative("__new__", "object") { a, kw, _ ->
            if (a.isEmpty()) throw TypeError("object.__new__(): not enough arguments")
            val cls = a[0] as? BoaClass ?: BuiltinBases.classFor(a[0])
                ?: throw TypeError("object.__new__(X): X is not a type object (${Py.typeName(a[0])})")
            objectNew(cls, a.drop(1), kw)
        })
        d["__init__"] = BoaNative("__init__", "object") { a, kw, _ ->
            objectInit(Builtins.typeOf(a[0]) as? BoaClass ?: BoaClass.OBJECT, a.drop(1), kw)
            null
        }
        d["__setattr__"] = BoaNative("__setattr__", "object") { a, kw, _ ->
            noKeywords("__setattr__", kw)
            arity("__setattr__", a, 3)
            setGeneric(a[0], attrName(a[1]), a[2])
            null
        }
        d["__delattr__"] = BoaNative("__delattr__", "object") { a, kw, _ ->
            noKeywords("__delattr__", kw)
            arity("__delattr__", a, 2)
            delGeneric(a[0], attrName(a[1]))
            null
        }
        d["__getattribute__"] = BoaNative("__getattribute__", "object") { a, kw, _ ->
            noKeywords("__getattribute__", kw)
            arity("__getattribute__", a, 2)
            val name = attrName(a[1])
            when (val o = a[0]) {
                is BoaInstance -> genericGetAttr(o, name)
                is BoaClass -> typeGetAttr(o, name)
                else -> Methods.getAttr(o, name)
            }
        }
        d["__init_subclass__"] = BoaClassMethod(BoaNative("__init_subclass__", "object") { a, kw, _ ->
            val cls = a.firstOrNull() as? BoaClass
            val who = cls?.name ?: "object"
            if (kw.isNotEmpty()) throw TypeError("$who.__init_subclass__() takes no keyword arguments")
            if (a.size > 1) throw TypeError("$who.__init_subclass__() takes no arguments (${a.size - 1} given)")
            null
        })
        d["__subclasshook__"] = BoaClassMethod(BoaNative("__subclasshook__", "object") { _, _, _ -> BoaNotImplemented })
    }

    /** `type`'s methods: [BoaClass.TYPE]'s dict, which every metaclass inherits. */
    fun typeMethods(d: LinkedHashMap<String, Any?>) {
        d["__call__"] = BoaNative("__call__", "type") { a, kw, call ->
            val cls = classArg("__call__", a)
            typeCall(cls, a.drop(1), kw, call)
        }
        d["__new__"] = BoaStaticMethod(BoaNative("__new__", "type") { a, kw, call -> typeNewCall(a, kw, call) })
        d["__init__"] = BoaNative("__init__", "type") { a, _, _ ->
            if (a.size != 2 && a.size != 4) throw TypeError("type.__init__() takes 1 or 3 arguments")
            null
        }
        d["__prepare__"] = BoaClassMethod(BoaNative("__prepare__", "type") { _, _, _ -> BoaDict() })
        d["mro"] = BoaNative("mro", "type") { a, _, _ ->
            classArg("mro", a).mro.mapTo(ArrayList<Any?>()) { BuiltinBases.public(it) }
        }
        d["__subclasses__"] = BoaNative("__subclasses__", "type") { a, _, _ ->
            classArg("__subclasses__", a).subclasses().toMutableList<Any?>()
        }
        d["__instancecheck__"] = BoaNative("__instancecheck__", "type") { a, _, _ ->
            arity("__instancecheck__", a, 2)
            classArg("__instancecheck__", a).matches(a[1])
        }
        d["__subclasscheck__"] = BoaNative("__subclasscheck__", "type") { a, _, _ ->
            arity("__subclasscheck__", a, 2)
            val sub = a[1] as? BoaType ?: throw TypeError("issubclass() arg 1 must be a class")
            isPlainSubclass(sub, classArg("__subclasscheck__", a))
        }
        d["__setattr__"] = BoaNative("__setattr__", "type") { a, kw, _ ->
            noKeywords("__setattr__", kw)
            arity("__setattr__", a, 3)
            typeSetAttr(classArg("__setattr__", a), attrName(a[1]), a[2])
            null
        }
        d["__delattr__"] = BoaNative("__delattr__", "type") { a, kw, _ ->
            noKeywords("__delattr__", kw)
            arity("__delattr__", a, 2)
            typeDelAttr(classArg("__delattr__", a), attrName(a[1]))
            null
        }
        d["__repr__"] = BoaNative("__repr__", "type") { a, _, _ ->
            val c = classArg("__repr__", a)
            "<class '${c.module?.let { "$it." } ?: ""}${c.name}'>"
        }
    }

    private fun classArg(method: String, a: List<Any?>): BoaClass = when (val c = a.firstOrNull()) {
        is BoaClass -> c
        is BoaType -> BuiltinBases.classFor(c)
            ?: throw TypeError("descriptor '$method' for 'type' objects doesn't apply to a '${c.name}' object")
        else -> throw TypeError("descriptor '$method' for 'type' objects doesn't apply to a '${Py.typeName(c)}' object")
    }

    /** `issubclass(sub, cls)` by the MRO alone, as `type.__subclasscheck__` decides. */
    fun isPlainSubclass(sub: BoaType, cls: BoaClass): Boolean = when {
        cls === BoaClass.OBJECT -> true
        sub is BoaClass -> sub.isSubclassOf(cls)
        else -> BuiltinBases.classFor(sub) === cls || (sub === Builtins.BOOL && cls === BuiltinBases.INT)
    }

    // ── making a class ──────────────────────────────────────────────────────

    /** A base as the class it stands for: a class, or `type`, `int`, `str` or `float`. */
    fun asBase(v: Any?): BoaClass = when (v) {
        is BoaClass -> v
        is BoaType -> BuiltinBases.classFor(v)
            ?: throw TypeError("inheriting from builtin type '${v.name}' is not supported")
        else -> throw TypeError("bases must be types")
    }

    /**
     * The most derived of [start] and the metaclasses of [bases], CPython's
     * `_PyType_CalculateMetaclass`, or its TypeError when two are unrelated.
     */
    fun calculateMeta(start: BoaClass, bases: List<BoaClass>): BoaClass {
        var winner = start
        for (b in bases) {
            val t = b.metaclass()
            if (winner.isSubclassOf(t)) continue
            if (t.isSubclassOf(winner)) {
                winner = t
                continue
            }
            throw TypeError(
                "metaclass conflict: the metaclass of a derived class must be a (non-strict) " +
                        "subclass of the metaclasses of all its bases"
            )
        }
        return winner
    }

    /**
     * What a class statement's metaclass decided before its body runs: the
     * metaclass, and `__prepare__`'s namespace: a dict whose items the body
     * starts with, or a mapping object of a script's class that sees every
     * binding ([hook]).
     */
    class Prepared(val meta: Any?, val namespace: BoaDict?, val mapping: BoaInstance? = null) {
        val hook: NamespaceHook? = mapping?.let { NamespaceHook(it) }
    }

    /**
     * A class body's namespace object (a mapping from `__prepare__`, not a
     * dict): a binding the body makes is `ns[name] = value` (its
     * `__setitem__`, which may change or refuse it, as enum's `_EnumDict`
     * resolves `auto()`), and the body reads back `ns[name]` afterwards;
     * `del name` is `del ns[name]`.
     */
    class NamespaceHook(val ns: BoaInstance) {
        fun set(name: String, value: Any?): Any? {
            Ops.setItem(ns, name, value)
            return try {
                Ops.getItem(ns, name)
            } catch (e: BoaError) {
                if (!SpecialMethods.raised(e, Exceptions.KEY_ERROR)) throw e
                value
            }
        }

        fun delete(name: String) {
            Ops.delItem(ns, name)
        }
    }

    /**
     * Before a class body runs: the metaclass ([explicit] when the statement
     * names one, else its bases'), and its `__prepare__` namespace when a
     * script's metaclass defines one. A metaclass that is not a class
     * deriving from `type` (a function) is called as it is, with no
     * derivation.
     */
    fun prepare(
        explicit: Any?, hasExplicit: Boolean, name: String, bases: List<BoaClass>,
        kwargs: Map<String, Any?>, call: BoaCall
    ): Prepared {
        val meta: Any? = when {
            !hasExplicit -> calculateMeta(BoaClass.TYPE, bases)
            explicit === Builtins.TYPE -> calculateMeta(BoaClass.TYPE, bases)
            explicit is BoaClass && explicit.isSubclassOf(BoaClass.TYPE) -> calculateMeta(explicit, bases)
            else -> explicit
        }
        if (meta !is BoaClass || meta === BoaClass.TYPE) return Prepared(meta, null)
        val owner = meta.lookupOwner("__prepare__")
        if (owner == null || owner === BoaClass.TYPE) return Prepared(meta, null)
        val prep = Methods.getAttr(meta, "__prepare__")
        val ns = call.callKw(prep, listOf(name, BoaTuple(bases.map { BuiltinBases.public(it) })), kwargs)
        if (ns is BoaDict) return Prepared(meta, ns)
        if (ns is BoaInstance && SpecialMethods.defines(ns, "__setitem__") && SpecialMethods.defines(ns, "__getitem__"))
            return Prepared(meta, null, ns)
        throw TypeError("${meta.name}.__prepare__() must return a mapping, not ${Py.typeName(ns)}")
    }

    /** A class body whose namespace a metaclass is handling: its frame's map, which becomes the class dict, and its functions. */
    private class PendingBody(val frameMap: LinkedHashMap<String, Any?>, val functions: List<BoaFunction>)

    /** The class bodies in the hands of a metaclass, by their namespace's identity. */
    private val pending = java.util.Collections.synchronizedMap(java.util.IdentityHashMap<Any, PendingBody>())

    /**
     * The same bodies by their functions, for a metaclass that hands
     * `type.__new__` a namespace of its own (enum copies `_EnumDict` into a
     * dict): the functions travel with the namespace, as CPython's
     * `__classcell__` does.
     */
    private val pendingByFunction = java.util.Collections.synchronizedMap(java.util.IdentityHashMap<BoaFunction, PendingBody>())

    /**
     * After a class body has run in [frameMap]: the class, made by
     * `type.__new__` directly for an ordinary class (the frame's map becomes
     * the class dict, so `CLASS_SCOPE` methods share it), or by calling the
     * metaclass with `(name, bases, namespace, **kwargs)`.
     */
    fun finish(
        prepared: Prepared, name: String, bases: List<BoaClass>, frameMap: LinkedHashMap<String, Any?>,
        kwargs: Map<String, Any?>, functions: List<BoaFunction>, call: BoaCall
    ): Any? {
        val meta = prepared.meta
        if (meta === BoaClass.TYPE) return typeNew(BoaClass.TYPE, name, bases, frameMap, kwargs, call, functions)
        val ns: Any = prepared.mapping ?: BoaDict().also { d -> for ((k, v) in frameMap) d.setItem(k, v) }
        val body = PendingBody(frameMap, functions)
        pending[ns] = body
        for (fn in functions) pendingByFunction[fn] = body
        val result = try {
            call.callKw(meta, listOf(name, BoaTuple(bases.map { BuiltinBases.public(it) }), ns), kwargs)
        } finally {
            pending.remove(ns)
            for (fn in functions) pendingByFunction.remove(fn)
        }
        if (result is BoaClass) for (fn in functions) if (fn.definingClass == null) fn.definingClass = result
        return result
    }

    /** `type.__new__(mcls, name, bases, namespace, **kwargs)` called with its arguments as a list. */
    private fun typeNewCall(a: List<Any?>, kw: Map<String, Any?>, call: BoaCall): Any? {
        if (a.isEmpty()) throw TypeError("type.__new__(): not enough arguments")
        val mcls = when (val m = a[0]) {
            Builtins.TYPE -> BoaClass.TYPE
            is BoaClass -> if (m.isSubclassOf(BoaClass.TYPE)) m
            else throw TypeError("type.__new__(${m.name}): ${m.name} is not a subtype of type")
            is BoaType -> throw TypeError("type.__new__(${m.name}): ${m.name} is not a subtype of type")
            else -> throw TypeError("type.__new__(X): X is not a type object (${Py.typeName(m)})")
        }
        if (a.size != 4) throw TypeError("type.__new__() takes exactly 3 arguments (${a.size - 1} given)")
        val name = a[1] as? String
            ?: throw TypeError("type.__new__() argument 1 must be str, not ${Py.typeName(a[1])}")
        val bases = a[2] as? BoaTuple
            ?: throw TypeError("type.__new__() argument 2 must be tuple, not ${Py.typeName(a[2])}")
        val ns = a[3] as? BoaDict
            ?: throw TypeError("type.__new__() argument 3 must be dict, not ${Py.typeName(a[3])}")
        return typeNew(mcls, name, bases.items, ns, kw, call, null)
    }

    /**
     * `type(name, bases, namespace, **kwargs)`: a class made by the most
     * derived metaclass of [bases], called through it when that is a
     * script's metaclass (`type('Color', (Enum,), {...})`).
     */
    fun typeOfThree(args: List<Any?>, kwargs: Map<String, Any?>, call: BoaCall): Any? {
        val items = (args[1] as? BoaTuple)?.items
        if (items == null || items.any { it !is BoaType }) return typeNewCall(listOf(Builtins.TYPE) + args, kwargs, call)
        val bases = items.map { asBase(it) }
        val winner = calculateMeta(BoaClass.TYPE, bases)
        if (winner === BoaClass.TYPE) return typeNewCall(listOf(Builtins.TYPE) + args, kwargs, call)
        return classCall(winner, args, kwargs, call)
    }

    /**
     * `type.__new__`: the class [name] with [basesIn] and the namespace
     * [namespace] (a class body's own map, or a dict), as CPython makes it:
     * the most derived metaclass, `__qualname__` and `__doc__`, `__new__`
     * made a static method and `__init_subclass__` and `__class_getitem__`
     * class methods, `__slots__` checked; then `__set_name__` on each
     * attribute that has it and the parent's `__init_subclass__` with
     * [kwargs].
     */
    fun typeNew(
        mcls: BoaClass, name: String, basesIn: List<Any?>, namespace: Any?,
        kwargs: Map<String, Any?>, call: BoaCall, functions: List<BoaFunction>?
    ): BoaClass {
        val bases = ArrayList<BoaClass>()
        for (b in basesIn) {
            // CPython derives the metaclass from each base's type first, so a
            // base that is not a class (`type('X', (1,), {})`) is a conflict.
            if (b !is BoaType) throw TypeError(
                "metaclass conflict: the metaclass of a derived class must be a (non-strict) " +
                        "subclass of the metaclasses of all its bases"
            )
            val c = asBase(b)
            if (bases.any { it === c }) throw TypeError("duplicate base class ${c.name}")
            bases.add(c)
        }
        if (bases.isEmpty()) bases.add(BoaClass.OBJECT)
        val meta = calculateMeta(mcls, bases)

        var fns = functions
        val dict: LinkedHashMap<String, Any?> = when (namespace) {
            is LinkedHashMap<*, *> -> @Suppress("UNCHECKED_CAST") (namespace as LinkedHashMap<String, Any?>)
            is BoaDict -> {
                val body = pending[namespace]
                val target = body?.frameMap?.also { it.clear() } ?: LinkedHashMap()
                if (body != null) fns = body.functions
                for ((k, v) in namespace.entries()) if (k is String) target[k] = v
                if (fns == null) fns = bodyOf(target.values)?.functions
                target
            }
            else -> throw IllegalStateException("class namespace $namespace")
        }

        var qualname = name
        if (dict.containsKey("__qualname__")) {
            val q = dict.remove("__qualname__")
            qualname = q as? String ?: throw TypeError("type __qualname__ must be a str, not ${Py.typeName(q)}")
        }
        if (!dict.containsKey("__doc__")) dict["__doc__"] = null
        (dict["__new__"] as? BoaFunction)?.let { dict["__new__"] = BoaStaticMethod(it) }
        for (n in listOf("__init_subclass__", "__class_getitem__"))
            (dict[n] as? BoaFunction)?.let { dict[n] = BoaClassMethod(it) }
        checkSlots(dict)

        val cls = BoaClass(name, bases, dict, meta = meta.takeIf { it !== BoaClass.TYPE })
        cls.qualname = qualname
        cls.call = call
        fns?.forEach { it.definingClass = cls }
        cls.registerWithBases()
        setNames(cls, call)
        initSubclass(cls, kwargs, call)
        return cls
    }

    /** The pending class body one of [values] (a function, or one a descriptor wraps) was defined in, or null. */
    private fun bodyOf(values: Collection<Any?>): PendingBody? {
        if (pendingByFunction.isEmpty()) return null
        for (v in values) {
            val f = when (v) {
                is BoaStaticMethod -> v.func
                is BoaClassMethod -> v.func
                is BoaProperty -> v.fget
                else -> v
            }
            if (f is BoaFunction) pendingByFunction[f]?.let { return it }
        }
        return null
    }

    /** CPython's check that a `__slots__` name is not also a class attribute. */
    private fun checkSlots(dict: Map<String, Any?>) {
        val slots = dict["__slots__"] ?: return
        val names = if (slots is String) listOf(slots) else try {
            Py.iterator(slots).asSequence().toList()
        } catch (e: BoaError) {
            return
        }
        for (n in names) {
            if (n !is String) throw TypeError("__slots__ items must be strings, not '${Py.typeName(n)}'")
            if (n != "__dict__" && n != "__weakref__" && dict.containsKey(n))
                throw ValueError("'$n' in __slots__ conflicts with class variable")
        }
    }

    /** `__set_name__(cls, name)` on every attribute of the new class that defines it. */
    private fun setNames(cls: BoaClass, call: BoaCall) {
        for ((k, v) in ArrayList(cls.dict.entries)) when (v) {
            is BoaInstance -> if (SpecialMethods.defines(v, "__set_name__"))
                SpecialMethods.callSpecial(v, "__set_name__", listOf(cls, k))
            is FunctoolsModule.CachedProperty -> v.attrName = k
        }
    }

    /** `super(cls, cls).__init_subclass__(**kwargs)`: the nearest parent's hook. */
    private fun initSubclass(cls: BoaClass, kwargs: Map<String, Any?>, call: BoaCall) {
        val mro = cls.mro
        for (i in 1 until mro.size) {
            val c = mro[i]
            if (!c.dict.containsKey("__init_subclass__")) continue
            when (val hook = c.dict["__init_subclass__"]) {
                is BoaClassMethod -> call.callKw(hook.func, listOf(cls), kwargs)
                else -> call.callKw(hook, emptyList(), kwargs)
            }
            return
        }
    }

    // ── calling a class ─────────────────────────────────────────────────────

    /** Whether [owner] is `object`, `type` or a built-in exception class: their machinery is the runtime's. */
    private fun isRuntime(owner: BoaClass?): Boolean =
        owner == null || owner === BoaClass.OBJECT || owner === BoaClass.TYPE || Exceptions.isBuiltin(owner)

    /** `cls(*args, **kwargs)`: a script's metaclass's `__call__` when it has one, else [typeCall]. */
    fun classCall(cls: BoaClass, args: List<Any?>, kwargs: Map<String, Any?>, call: BoaCall): Any? {
        val meta = cls.meta
        if (meta != null) {
            val owner = meta.lookupOwner("__call__")
            if (!isRuntime(owner)) {
                val f = owner!!.dict["__call__"]
                return call.callKw(bindToClass(f, cls, owner), args, kwargs)
            }
        }
        return typeCall(cls, args, kwargs, call)
    }

    /**
     * `type.__call__(cls, *args, **kwargs)`: `cls.__new__(cls, *args)`, then,
     * when that gives an instance of [cls], its class's
     * `__init__(*args)`, which must return None. `OSError(2, 'x')` makes the
     * subclass its errno names, as in CPython.
     */
    fun typeCall(cls: BoaClass, args: List<Any?>, kwargs: Map<String, Any?>, call: BoaCall): Any? {
        val target = if (cls === Exceptions.OS_ERROR && args.size in 2..5) Exceptions.osErrorClassFor(args[0]) else cls
        val newOwner = target.lookupOwner("__new__")
        val obj: Any? = if (newOwner == null || newOwner === BoaClass.OBJECT || Exceptions.isBuiltin(newOwner)) {
            if (Exceptions.isExceptionClass(target)) {
                // BaseException.__new__ takes any arguments and keeps them as `args`.
                if (kwargs.isNotEmpty() && Exceptions.isBuiltin(target.lookupOwner("__init__")))
                    throw TypeError("${cls.name}() takes no keyword arguments")
                Exceptions.create(target, args)
            } else objectNew(target, args, kwargs)
        } else {
            val nv = newOwner.dict["__new__"]
            call.callKw(if (nv is BoaStaticMethod) nv.func else nv, listOf(target) + args, kwargs)
        }
        val objClass = when {
            obj is BoaInstance && obj.cls.isSubclassOf(cls) -> obj.cls
            obj is BoaClass && obj.metaclass().isSubclassOf(cls) -> obj.metaclass()
            else -> return obj
        }
        val initOwner = objClass.lookupOwner("__init__")
        if (initOwner == null || initOwner === BoaClass.OBJECT) {
            objectInit(objClass, args, kwargs)
            return obj
        }
        val init = initOwner.dict["__init__"]
        val result = when (init) {
            is BoaFunction, is BoaCallable, is BoaNative -> call.callKw(init, listOf(obj) + args, kwargs)
            else -> call.callKw(bindAny(init, obj, objClass, initOwner), args, kwargs)
        }
        if (result != null) throw TypeError("__init__() should return None, not '${Py.typeName(result)}'")
        return obj
    }

    /** Whether [cls] (or a class it derives from) has a `__new__` other than `object`'s. */
    private fun overridesNew(cls: BoaClass): Boolean = !isRuntime(cls.lookupOwner("__new__"))

    /** Whether [cls] (or a class it derives from) has an `__init__` other than `object`'s. */
    private fun overridesInit(cls: BoaClass): Boolean = cls.lookupOwner("__init__") !== BoaClass.OBJECT

    /**
     * `object.__new__(cls, *args)`: a new instance, with CPython's checks:
     * extra arguments are an error unless the class has an `__init__` of
     * its own (and no `__new__`), and an abstract class (one whose
     * `__abstractmethods__` is not empty) cannot be instantiated.
     */
    fun objectNew(cls: BoaClass, args: List<Any?>, kwargs: Map<String, Any?>): Any? {
        if (cls === BoaClass.TYPE || cls.isSubclassOf(BoaClass.TYPE))
            throw TypeError("object.__new__(${cls.name}) is not safe, use type.__new__()")
        if (args.isNotEmpty() || kwargs.isNotEmpty()) {
            if (overridesNew(cls)) throw TypeError("object.__new__() takes exactly one argument (the type to instantiate)")
            if (!overridesInit(cls)) throw TypeError("${cls.name}() takes no arguments")
        }
        checkAbstract(cls)
        if (Exceptions.isExceptionClass(cls)) return Exceptions.create(cls, args)
        // `int`, `str` and `float` instances carry a value only their own `__new__`
        // gives; CPython names the nearest class whose `__new__` is not a script's.
        if (cls.mro.any { it.isBuiltinBase }) {
            val base = cls.mro.first { c ->
                val own = c.dict["__new__"]
                (own as? BoaStaticMethod)?.func !is BoaFunction && own !is NamedTupleNew
            }
            throw TypeError("object.__new__(${cls.name}) is not safe, use ${base.name}.__new__()")
        }
        return BoaInstance(cls)
    }

    /** `object.__init__(self, *args)`: extra arguments are an error unless the class has a `__new__` of its own. */
    fun objectInit(cls: BoaClass, args: List<Any?>, kwargs: Map<String, Any?>) {
        if (args.isEmpty() && kwargs.isEmpty()) return
        if (overridesInit(cls)) throw TypeError("object.__init__() takes exactly one argument (the instance to initialize)")
        if (!overridesNew(cls)) throw TypeError("${cls.name}() takes no arguments")
    }

    /** CPython 3.12's refusal to instantiate a class with abstract methods, which it lists sorted. */
    private fun checkAbstract(cls: BoaClass) {
        val abstracts = cls.dict["__abstractmethods__"] ?: return
        if (!Py.truthy(abstracts)) return
        val names = Py.iterator(abstracts).asSequence().map { Py.str(it) }.toList().sortedWith { a, b -> Str.compare(a, b) }
        throw TypeError(
            "Can't instantiate abstract class ${cls.name} without an implementation for abstract " +
                    "method${if (names.size == 1) "" else "s"} ${names.joinToString(", ") { "'$it'" }}"
        )
    }

    // ── descriptors ─────────────────────────────────────────────────────────

    /** A data descriptor: a property, or an instance whose class defines `__set__` or `__delete__`. */
    private fun isDataDescriptor(v: Any?): Boolean =
        v is BoaProperty || (v is BoaInstance && (SpecialMethods.defines(v, "__set__") || SpecialMethods.defines(v, "__delete__")))

    /** An instance whose class defines `__get__`. */
    private fun hasGet(v: Any?): Boolean = v is BoaInstance && SpecialMethods.defines(v, "__get__")

    /** `desc.__get__(obj, owner)`. */
    private fun descriptorGet(desc: BoaInstance, obj: Any?, owner: BoaClass): Any? =
        SpecialMethods.callSpecial(desc, "__get__", listOf(obj, owner))

    /** [v], a class attribute, read through [obj] (an instance or a class whose type is [objClass]) as CPython binds it. */
    fun bindAny(v: Any?, obj: Any?, objClass: BoaClass, owner: BoaClass): Any? = when {
        obj is BoaInstance -> Methods.bindTo(v, obj, owner)
        obj is BoaClass -> bindToClass(v, obj, owner)
        else -> v
    }

    /**
     * [v], an attribute of a class's metaclass (defined in [owner]), read
     * through the class [cls]: a function binds to the class, a property
     * runs its getter on it, a class method binds to the metaclass.
     */
    fun bindToClass(v: Any?, cls: BoaClass, owner: BoaClass): Any? = when (v) {
        is BoaFunction -> BoaMethod(v, cls, owner)
        is BoaStaticMethod -> v.func
        is BoaClassMethod -> v.bind(cls.metaclass())
        is BoaNative -> v.bind(cls)
        is BoaCallable -> BoaBoundMethod(v.name, cls.metaclass().name, cls) { r, args, kwargs, c ->
            v(listOf(r) + args, kwargs, c)
        }
        is BoaInstance -> if (hasGet(v)) descriptorGet(v, cls, cls.metaclass()) else v
        else -> v
    }

    // ── instance attributes ─────────────────────────────────────────────────

    /**
     * `obj.name`: the class's `__getattribute__` when a script defines one,
     * else [genericGetAttr]; `__getattr__` answers an AttributeError of
     * either.
     */
    fun getInstanceAttr(obj: BoaInstance, name: String): Any? {
        if (!SpecialMethods.defines(obj, "__getattribute__"))
            return SpecialMethods.getAttr(obj, name) { genericGetAttr(obj, name) }
        return SpecialMethods.getAttr(obj, name) { SpecialMethods.callSpecial(obj, "__getattribute__", listOf(name)) }
    }

    /**
     * `object.__getattribute__(obj, name)`: a data descriptor on the class
     * (a property, or an object with `__set__` or `__delete__`) first, then
     * the instance dict, then the class attribute, bound (a function becomes
     * a method, a descriptor's `__get__` runs); for an instance of a class
     * deriving from `int`, `str` or `float`, the payload's own methods.
     */
    fun genericGetAttr(obj: BoaInstance, name: String): Any? {
        when (name) {
            "__class__" -> return obj.cls
            "__dict__" -> if (obj.cls.slotNames == null) return obj.attrDict()
            else throw AttributeError("'${obj.cls.name}' object has no attribute '__dict__'")
        }
        val owner = obj.cls.lookupOwner(name)
        val v = owner?.dict?.get(name)
        if (owner != null) {
            if (v is BoaProperty) return v.get(obj, name)
            if (v is BoaInstance && isDataDescriptor(v) && hasGet(v)) return descriptorGet(v, obj, obj.cls)
        }
        if (obj.dict.containsKey(name)) return obj.dict[name]
        if (owner != null) {
            if (v is BoaInstance) return if (hasGet(v)) descriptorGet(v, obj, obj.cls) else v
            return Methods.bindTo(v, obj, owner)
        }
        obj.payload?.let { p ->
            try {
                return Methods.getAttr(p, name)
            } catch (e: AttributeError) {
                // the class's own message below
            }
        }
        throw AttributeError("'${obj.cls.name}' object has no attribute '$name'")
    }

    /** `obj.name = value`: the class's `__setattr__` when a script defines one, else [genericSetAttr]. */
    fun setInstanceAttr(obj: BoaInstance, name: String, value: Any?) {
        if (SpecialMethods.defines(obj, "__setattr__")) SpecialMethods.callSpecial(obj, "__setattr__", listOf(name, value))
        else genericSetAttr(obj, name, value)
    }

    /**
     * `object.__setattr__(obj, name, value)`: a data descriptor's `__set__`
     * (a property's setter), else the instance dict; `__class__` and
     * `__dict__` replace the class and the dict; a class with `__slots__`
     * takes only its slot names.
     */
    fun genericSetAttr(obj: BoaInstance, name: String, value: Any?) {
        when (name) {
            "__class__" -> {
                val c = value as? BoaClass
                    ?: throw TypeError("__class__ must be set to a class, not '${Py.typeName(value)}' object")
                if (c.call == null || BuiltinBases.typeFor(c) != null) throw TypeError(
                    "__class__ assignment only supported for mutable types or ModuleType subclasses"
                )
                obj.cls = c
                return
            }
            "__dict__" -> {
                if (obj.cls.slotNames != null) throw AttributeError("'${obj.cls.name}' object has no attribute '__dict__'")
                val d = value as? BoaDict
                    ?: throw TypeError("__dict__ must be set to a dictionary, not a '${Py.typeName(value)}'")
                obj.replaceDict(d)
                return
            }
        }
        val v = obj.cls.lookup(name)
        if (v is BoaProperty) return v.set(obj, name, value)
        // A namedtuple field is a read-only data descriptor (CPython's _tuplegetter).
        if (v is TupleGetter) throw AttributeError("can't set attribute")
        if (v is BoaInstance) {
            if (SpecialMethods.defines(v, "__set__")) {
                SpecialMethods.callSpecial(v, "__set__", listOf(obj, value))
                return
            }
            if (SpecialMethods.defines(v, "__delete__")) throw AttributeError("__set__")
        }
        obj.cls.slotNames?.let { slots ->
            if (name !in slots) throw AttributeError("'${obj.cls.name}' object has no attribute '$name'")
        }
        obj.dict[name] = value
    }

    /** `del obj.name`: the class's `__delattr__` when a script defines one, else [genericDelAttr]. */
    fun delInstanceAttr(obj: BoaInstance, name: String) {
        if (SpecialMethods.defines(obj, "__delattr__")) SpecialMethods.callSpecial(obj, "__delattr__", listOf(name))
        else genericDelAttr(obj, name)
    }

    /** `object.__delattr__(obj, name)`: a data descriptor's `__delete__` (a property's deleter), else the instance dict. */
    fun genericDelAttr(obj: BoaInstance, name: String) {
        val v = obj.cls.lookup(name)
        if (v is BoaProperty) return v.delete(obj, name)
        if (v is TupleGetter) throw AttributeError("can't delete attribute")
        if (v is BoaInstance) {
            if (SpecialMethods.defines(v, "__delete__")) {
                SpecialMethods.callSpecial(v, "__delete__", listOf(obj))
                return
            }
            if (SpecialMethods.defines(v, "__set__")) throw AttributeError("__delete__")
        }
        if (!obj.dict.containsKey(name)) throw AttributeError("'${obj.cls.name}' object has no attribute '$name'")
        obj.dict.remove(name)
    }

    /** `object.__setattr__` on any receiver: an instance's generic rule, a class's `type.__setattr__`. */
    private fun setGeneric(o: Any?, name: String, value: Any?) = when (o) {
        is BoaInstance -> genericSetAttr(o, name, value)
        is BoaClass -> throw TypeError("can't apply this __setattr__ to type object")
        else -> Methods.setAttr(o, name, value)
    }

    private fun delGeneric(o: Any?, name: String) = when (o) {
        is BoaInstance -> genericDelAttr(o, name)
        is BoaClass -> throw TypeError("can't apply this __delattr__ to type object")
        else -> Methods.delAttr(o, name)
    }

    // ── class attributes ────────────────────────────────────────────────────

    /** `Cls.name`: [typeGetAttr], with a script's metaclass's `__getattr__` answering its AttributeError. */
    fun getClassAttr(cls: BoaClass, name: String): Any? {
        val meta = cls.meta ?: return typeGetAttr(cls, name)
        val owner = meta.lookupOwner("__getattr__")
        if (isRuntime(owner)) return typeGetAttr(cls, name)
        return try {
            typeGetAttr(cls, name)
        } catch (e: BoaError) {
            if (!SpecialMethods.raised(e, Exceptions.ATTRIBUTE_ERROR)) throw e
            (meta.call ?: NO_CALL)(bindToClass(owner!!.dict["__getattr__"], cls, owner), listOf(name))
        }
    }

    /**
     * `type.__getattribute__(cls, name)`: the type's own attributes
     * (`__name__`, `__mro__`, `__dict__`, ...), then a data descriptor of
     * the metaclass (a property: `Color.__members__`), then the class's own
     * attribute across its MRO (a static method unwrapped, a class method
     * bound to the class, a descriptor's `__get__(None, cls)`), then the
     * metaclass's attribute bound to the class (a metaclass method,
     * `Color.mro`).
     */
    fun typeGetAttr(cls: BoaClass, name: String): Any? {
        typeSpecial(cls, name).let { if (it !== PyObject.NO_ATTR) return it }
        var metaOwner: BoaClass? = null
        for (m in cls.metaclass().mro) if (m.dict.containsKey(name)) {
            metaOwner = m
            break
        }
        val metaAttr = metaOwner?.dict?.get(name)
        if (metaAttr is BoaProperty) return metaAttr.get(cls, name)
        if (metaOwner != null && metaAttr is BoaInstance && isDataDescriptor(metaAttr) && hasGet(metaAttr))
            return descriptorGet(metaAttr, cls, cls.metaclass())
        val owner = cls.lookupOwner(name)
        if (owner != null) return when (val v = owner.dict[name]) {
            is BoaStaticMethod -> v.func
            is BoaClassMethod -> v.bind(cls)
            is BoaInstance -> if (hasGet(v)) descriptorGet(v, null, cls) else v
            else -> v
        }
        if (metaOwner != null) return bindToClass(metaAttr, cls, metaOwner)
        throw AttributeError("type object '${cls.name}' has no attribute '$name'")
    }

    /** `type`'s own attributes of a class, which nothing in its dict shadows; [PyObject.NO_ATTR] for any other name. */
    private fun typeSpecial(cls: BoaClass, name: String): Any? = when (name) {
        "__name__" -> cls.name
        "__qualname__" -> cls.qualname
        "__mro__" -> BoaTuple(cls.mro.map { BuiltinBases.public(it) })
        "__bases__" -> BoaTuple(cls.bases.map { BuiltinBases.public(it) })
        "__base__" -> cls.bases.firstOrNull()?.let { BuiltinBases.public(it) }
        "__dict__" -> BoaMappingProxy(cls)
        "__class__" -> Builtins.typeOf(cls)
        "__module__" -> if (cls.dict.containsKey("__module__")) cls.dict["__module__"] else cls.module ?: "builtins"
        "__doc__" -> if (cls.dict.containsKey("__doc__")) PyObject.NO_ATTR else null
        "__abstractmethods__" ->
            if (cls.dict.containsKey("__abstractmethods__") && cls !== BoaClass.TYPE) cls.dict["__abstractmethods__"]
            else throw AttributeError("__abstractmethods__")
        "__annotations__" -> cls.dict["__annotations__"] as? BoaDict ?: if (cls.call != null) BoaDict().also {
            cls.dict["__annotations__"] = it
        } else throw AttributeError("type object '${cls.name}' has no attribute '__annotations__'")
        else -> PyObject.NO_ATTR
    }

    /** `Cls.name = value`: a script's metaclass's `__setattr__`, else [typeSetAttr]. */
    fun setClassAttr(cls: BoaClass, name: String, value: Any?) {
        val meta = cls.meta
        if (meta != null) {
            val owner = meta.lookupOwner("__setattr__")
            if (!isRuntime(owner)) {
                (meta.call ?: NO_CALL)(bindToClass(owner!!.dict["__setattr__"], cls, owner), listOf(name, value))
                return
            }
        }
        typeSetAttr(cls, name, value)
    }

    /**
     * Whether [cls] is one of the classes every interpreter shares, which
     * scripts cannot change: `object`, `type`, the built-in bases and the
     * built-in exception classes.
     */
    fun isShared(cls: BoaClass): Boolean =
        cls === BoaClass.OBJECT || cls.isBuiltinBase || Exceptions.isBuiltin(cls)

    /** `type.__setattr__(cls, name, value)`: a metaclass's data descriptor's setter, else the class dict. */
    fun typeSetAttr(cls: BoaClass, name: String, value: Any?) {
        if (isShared(cls)) throw TypeError("cannot set '$name' attribute of immutable type '${cls.name}'")
        when (name) {
            "__qualname__" -> {
                cls.qualname = value as? String
                    ?: throw TypeError("can only assign string to ${cls.name}.__qualname__, not '${Py.typeName(value)}'")
                return
            }
            "__name__" -> throw BoaUnsupported("assigning a class's __name__ is not supported")
            "__dict__", "__mro__", "__bases__", "__class__" ->
                throw AttributeError("attribute '$name' of 'type' objects is not writable")
        }
        for (m in cls.metaclass().mro) if (m.dict.containsKey(name)) {
            val d = m.dict[name]
            if (d is BoaProperty) return d.set(cls, name, value)
            if (d is BoaInstance && SpecialMethods.defines(d, "__set__")) {
                SpecialMethods.callSpecial(d, "__set__", listOf(cls, value))
                return
            }
            break
        }
        cls.dict[name] = value
    }

    /** `del Cls.name`: a script's metaclass's `__delattr__`, else [typeDelAttr]. */
    fun delClassAttr(cls: BoaClass, name: String) {
        val meta = cls.meta
        if (meta != null) {
            val owner = meta.lookupOwner("__delattr__")
            if (!isRuntime(owner)) {
                (meta.call ?: NO_CALL)(bindToClass(owner!!.dict["__delattr__"], cls, owner), listOf(name))
                return
            }
        }
        typeDelAttr(cls, name)
    }

    /** `type.__delattr__(cls, name)`: removes [name] from the class dict. */
    fun typeDelAttr(cls: BoaClass, name: String) {
        if (isShared(cls)) throw TypeError(
            // CPython's wording for deletes too (one setattro slot), pinned 3.12.3.
            "cannot set '$name' attribute of immutable type '${cls.name}'"
        )
        for (m in cls.metaclass().mro) if (m.dict.containsKey(name)) {
            val d = m.dict[name]
            if (d is BoaProperty) return d.delete(cls, name)
            break
        }
        if (!cls.dict.containsKey(name)) throw AttributeError("type object '${cls.name}' has no attribute '$name'")
        cls.dict.remove(name)
    }

    // ── isinstance and issubclass ───────────────────────────────────────────

    /**
     * `isinstance(v, t)`: an exact class match first, then a script's
     * metaclass's `__instancecheck__` (ABCMeta's virtual subclasses), then
     * the type's own rule.
     */
    fun isInstance(v: Any?, t: BoaType): Boolean {
        if (t is BoaClass && t.meta != null) {
            if (v is BoaInstance && v.cls === t) return true
            SpecialMethods.classInstanceCheck(t, v)?.let { return it }
        }
        return t.matches(v)
    }

    /** `issubclass(c, t)` by a script's metaclass's `__subclasscheck__`, or null when [t]'s metaclass has none. */
    fun subclassHook(c: BoaType, t: BoaType): Boolean? =
        if (t is BoaClass && t.meta != null) SpecialMethods.classSubclassCheck(t, c) else null
}
