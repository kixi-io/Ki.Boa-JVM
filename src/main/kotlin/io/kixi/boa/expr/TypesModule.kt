package io.kixi.boa.expr

/**
 * `types.SimpleNamespace`: attributes given as keyword arguments, set and
 * read freely; `__dict__` (and `vars(ns)`) is the live attribute dict.
 */
internal class SimpleNamespace(val attrs: BoaDict) : PyObject {
    override val pyType: BoaType get() = TYPE

    override fun attr(name: String): Any? = when {
        attrs.contains(name) -> attrs.getItem(name)
        name == "__dict__" -> attrs
        else -> PyObject.NO_ATTR
    }

    override fun pySetAttr(name: String, value: Any?): Boolean {
        attrs.setItem(name, value)
        return true
    }

    override fun pyRepr(): String {
        if (!reprActive.add(this)) return "namespace(...)"
        try {
            return "namespace(" + attrs.keys().joinToString(", ") { k -> "$k=${Py.repr(attrs.getItem(k))}" } + ")"
        } finally {
            reprActive.remove(this)
        }
    }

    override fun pyEq(other: Any?): Boolean = other is SimpleNamespace && Py.eq(attrs, other.attrs)
    override fun pyHash(): Int = throw TypeError("unhashable type: 'types.SimpleNamespace'")

    companion object {
        private val reprActive: MutableSet<SimpleNamespace> =
            java.util.Collections.newSetFromMap(java.util.IdentityHashMap())

        val TYPE = BoaType("types.SimpleNamespace", { it is SimpleNamespace }, null) { args, kwargs, _ ->
            if (args.isNotEmpty()) throw TypeError("no positional arguments expected")
            val d = BoaDict()
            for ((k, v) in kwargs) d.setItem(k, v)
            SimpleNamespace(d)
        }
    }
}

/**
 * Python's `types`: the type objects of Boa's values, `SimpleNamespace`, and
 * `MappingProxyType`, the read-only view of a dict that `enum` and
 * `dataclasses` hand out.
 */
internal object TypesModule {
    fun attributes(): Map<String, Any?> = linkedMapOf(
        "SimpleNamespace" to SimpleNamespace.TYPE,
        "MappingProxyType" to BoaMappingProxy.TYPE,
        "FunctionType" to Builtins.FUNCTION,
        "LambdaType" to Builtins.FUNCTION,
        "MethodType" to Builtins.METHOD,
        "BuiltinFunctionType" to Builtins.BUILTIN_FUNCTION_OR_METHOD,
        "BuiltinMethodType" to Builtins.BUILTIN_FUNCTION_OR_METHOD,
        "ModuleType" to Builtins.MODULE,
        "GeneratorType" to Builtins.iteratorType("generator"),
        "NoneType" to Builtins.NONE_TYPE,
        "EllipsisType" to BoaEllipsis.pyType,
        "NotImplementedType" to BoaNotImplemented.TYPE,
        "GenericAlias" to Builtins.typeOf(GenericAlias(Builtins.LIST, listOf(Builtins.INT))),
        "UnionType" to Builtins.typeOf(Typing.union(listOf(Builtins.INT, null), fromTyping = false))
    )
}
