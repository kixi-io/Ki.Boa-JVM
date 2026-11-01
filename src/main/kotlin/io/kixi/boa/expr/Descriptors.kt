package io.kixi.boa.expr

/**
 * Python's three built-in descriptors for classes: `staticmethod`,
 * `classmethod` and `property`, usually written as decorators
 * (`@property`). Each is a value stored in a class dict that changes what
 * reading the attribute gives (`Methods.getAttr`): the function unbound, the
 * function bound to the class, or the result of a getter. A property is a
 * data descriptor, so it also decides what assigning and deleting the
 * attribute on an instance do (`Methods.setAttr`, `Methods.delAttr`), and it
 * wins over the instance dict, as in CPython.
 */
internal object Descriptors {

    /** `getattr(f, '__isabstractmethod__', False)`, read for truth: what `abc.abstractmethod` marks. */
    fun isAbstract(f: Any?): Boolean = when (f) {
        null -> false
        is BoaFunction -> f.attributes.contains("__isabstractmethod__") && Py.truthy(f.attributes.getOrNull("__isabstractmethod__"))
        is BoaStaticMethod, is BoaClassMethod, is BoaProperty -> Py.truthy((f as PyObject).attr("__isabstractmethod__"))
        else -> false
    }

    /** `staticmethod(f)`: CPython's argument check, then the wrapper. */
    val STATICMETHOD: BoaType = BoaType("staticmethod", { it is BoaStaticMethod }, constructKw = { args, kwargs, _ ->
        if (kwargs.isNotEmpty()) throw TypeError("staticmethod() takes no keyword arguments")
        if (args.size != 1) throw TypeError("staticmethod expected 1 argument, got ${args.size}")
        BoaStaticMethod(args[0])
    })

    /** `classmethod(f)`. */
    val CLASSMETHOD: BoaType = BoaType("classmethod", { it is BoaClassMethod }, constructKw = { args, kwargs, _ ->
        if (kwargs.isNotEmpty()) throw TypeError("classmethod() takes no keyword arguments")
        if (args.size != 1) throw TypeError("classmethod expected 1 argument, got ${args.size}")
        BoaClassMethod(args[0])
    })

    /** `property(fget=None, fset=None, fdel=None, doc=None)`. */
    val PROPERTY: BoaType = BoaType("property", { it is BoaProperty }, constructKw = { args, kwargs, _ ->
        val a = Args("property", listOf("fget", "fset", "fdel", "doc"), 0, args, kwargs)
        BoaProperty(a["fget"], a["fset"], a["fdel"], a["doc"], null)
    })
}

/**
 * `staticmethod(f)`: read through a class or an instance, it gives [func]
 * itself, unbound. Callable directly too, as since Python 3.10.
 */
internal class BoaStaticMethod(val func: Any?) : PyObject {
    override val pyType: BoaType get() = Descriptors.STATICMETHOD
    override fun pyRepr(): String = "<staticmethod(${Py.repr(func)})>"
    override fun attr(name: String): Any? = when (name) {
        "__func__", "__wrapped__" -> func
        "__isabstractmethod__" -> Descriptors.isAbstract(func)
        else -> PyObject.NO_ATTR
    }
}

/** `classmethod(f)`: read through a class or an instance, it gives [func] bound to the class. */
internal class BoaClassMethod(val func: Any?) : PyObject {
    override val pyType: BoaType get() = Descriptors.CLASSMETHOD
    override fun pyRepr(): String = "<classmethod(${Py.repr(func)})>"
    override fun attr(name: String): Any? = when (name) {
        "__func__", "__wrapped__" -> func
        "__isabstractmethod__" -> Descriptors.isAbstract(func)
        else -> PyObject.NO_ATTR
    }

    /** [func] bound to [cls]: a method whose first argument is the class. */
    fun bind(cls: BoaClass): Any? = when (val f = func) {
        is BoaFunction -> BoaMethod(f, cls, cls)
        is BoaNative -> f.bind(cls)
        else -> BoaBoundMethod("classmethod", "method", cls) { _, args, kwargs, call -> call.callKw(f, listOf(cls) + args, kwargs) }
    }
}

/**
 * `property(fget, fset, fdel, doc)`: reading the attribute on an instance
 * calls [fget], assigning calls [fset], deleting calls [fdel], each through
 * the class's call hook; a missing one is CPython's AttributeError, which
 * names the attribute. Read through the class it is the property itself.
 * `getter`, `setter` and `deleter` return a copy with one function replaced,
 * which is how `@v.setter` builds the full property.
 */
internal class BoaProperty(
    val fget: Any?,
    val fset: Any?,
    val fdel: Any?,
    val doc: Any?,
    /** The attribute name it was first read as, for messages (CPython's `__set_name__`). */
    private var name: String?
) : PyObject {

    override val pyType: BoaType get() = Descriptors.PROPERTY

    override fun pyRepr(): String = String.format("<property object at 0x%016x>", System.identityHashCode(this).toLong())

    override fun attr(name: String): Any? = when (name) {
        "fget" -> fget
        "fset" -> fset
        "fdel" -> fdel
        "__doc__" -> doc
        "__isabstractmethod__" -> Descriptors.isAbstract(fget) || Descriptors.isAbstract(fset) || Descriptors.isAbstract(fdel)
        "getter" -> replacing(name) { BoaProperty(it, fset, fdel, doc, this.name) }
        "setter" -> replacing(name) { BoaProperty(fget, it, fdel, doc, this.name) }
        "deleter" -> replacing(name) { BoaProperty(fget, fset, it, doc, this.name) }
        else -> PyObject.NO_ATTR
    }

    private fun replacing(method: String, make: (Any?) -> BoaProperty) =
        BoaBoundMethod(method, "property", this) { _, args, kwargs, _ ->
            if (kwargs.isNotEmpty()) throw TypeError("property.$method() takes no keyword arguments")
            if (args.size != 1) throw TypeError("property.$method() takes exactly one argument (${args.size} given)")
            make(args[0])
        }

    /** `instance.attr`; the instance may be a class, for a metaclass's property (`Color.__members__`). */
    fun get(instance: Any?, attr: String): Any? {
        val f = fget ?: throw missing(instance, attr, "getter")
        return call(instance)(f, listOf(instance))
    }

    /** `instance.attr = value`. */
    fun set(instance: Any?, attr: String, value: Any?) {
        val f = fset ?: throw missing(instance, attr, "setter")
        call(instance)(f, listOf(instance, value))
    }

    /** `del instance.attr`. */
    fun delete(instance: Any?, attr: String) {
        val f = fdel ?: throw missing(instance, attr, "deleter")
        call(instance)(f, listOf(instance))
    }

    private fun call(instance: Any?): BoaCall = when (instance) {
        is BoaInstance -> instance.cls.call
        is BoaClass -> instance.metaclass().call
        else -> null
    } ?: NO_CALL

    private fun missing(instance: Any?, attr: String, what: String): AttributeError {
        if (name == null) name = attr
        return AttributeError("property '$name' of '${Py.typeName(instance)}' object has no $what")
    }
}
