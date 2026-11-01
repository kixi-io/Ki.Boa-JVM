package io.kixi.boa.expr

/**
 * Python's `contextvars`, for one interpreter's single flow of execution:
 * a `ContextVar` holds one value (or its default), `set` returns a `Token`
 * that `reset` restores. `decimal` keeps its context in one.
 */
internal object ContextVarsModule {

    class Token(val variable: ContextVar, val old: Any?) : PyObject {
        override val pyType: BoaType get() = TOKEN
        override fun pyRepr(): String = "<Token var=${variable.pyRepr()} at 0x${"%x".format(System.identityHashCode(this))}>"
        override fun attr(name: String): Any? = when (name) {
            "var" -> variable
            "old_value" -> if (old === MISSING) MISSING_MARKER else old
            else -> PyObject.NO_ATTR
        }
    }

    class ContextVar(val name: String, private val default: Any?) : PyObject {
        private var value: Any? = MISSING
        override val pyType: BoaType get() = CONTEXT_VAR
        override fun pyRepr(): String = "<ContextVar name=${Py.repr(name)}" +
                (if (default !== MISSING) " default=${Py.repr(default)}" else "") + " at 0x${"%x".format(System.identityHashCode(this))}>"
        override fun pyHash(): Int = System.identityHashCode(this)
        override fun attr(name: String): Any? = when (name) {
            "name" -> this.name
            "get" -> method("get") { a, _ ->
                when {
                    value !== MISSING -> value
                    a.isNotEmpty() -> a[0]
                    default !== MISSING -> default
                    else -> throw LookupErrorOf(this)
                }
            }
            "set" -> method("set") { a, _ ->
                if (a.size != 1) throw TypeError("ContextVar.set() takes exactly one argument (${a.size} given)")
                Token(this, value).also { value = a[0] }
            }
            "reset" -> method("reset") { a, _ ->
                val t = a.getOrNull(0) as? Token ?: throw TypeError("expected an instance of Token")
                if (t.variable !== this) throw ValueError("${Py.repr(t)} was created by a different ContextVar")
                value = t.old
                null
            }
            else -> PyObject.NO_ATTR
        }
    }

    private fun LookupErrorOf(v: ContextVar): BoaError = BoaError("LookupError", Py.repr(v))

    private val MISSING = Any()
    private val MISSING_MARKER = BoaType("Token.MISSING", { false })

    val CONTEXT_VAR: BoaType = BoaType("ContextVar", { it is ContextVar }, null) { a, k, _ ->
        val name = a.getOrNull(0) as? String ?: throw TypeError("context variable name must be a str")
        ContextVar(name, if (a.size > 1) a[1] else if (k.containsKey("default")) k["default"] else MISSING)
    }
    val TOKEN = BoaType("Token", { it is Token })

    fun attributes(): Map<String, Any?> = linkedMapOf(
        "ContextVar" to CONTEXT_VAR,
        "Token" to TOKEN
    )
}
