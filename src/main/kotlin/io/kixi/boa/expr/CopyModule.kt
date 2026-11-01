package io.kixi.boa.expr

import java.util.IdentityHashMap

/**
 * Python's `copy`: `copy(x)` and `deepcopy(x)`, as CPython 3.12 copies.
 * Immutable values are their own copies; a list, dict or set is copied with
 * its type; an instance of a script's class gets a new instance with its
 * attributes copied (its `__init__` is not run), unless the class defines
 * `__copy__` / `__deepcopy__(memo)`. `deepcopy` keeps shared and cyclic
 * references shared, as CPython's memo does.
 */
internal object CopyModule {

    private fun isImmutable(v: Any?): Boolean = when (v) {
        null, is Boolean, is java.math.BigInteger, is Double, is java.math.BigDecimal, is String,
        is BoaRange, is BoaType, is BoaFunction, is BoaCallable, is BoaModule, is BoaBytes,
        is io.kixi.uom.Quantity<*>, is io.kixi.Measure -> true
        is BoaSet -> v.frozen
        else -> v === BoaEllipsis || Bags.isValue(v)
    }

    /** Calls [name] on [v] if its class defines it (a script's `__copy__`), else null. */
    private fun own(v: Any?, name: String, args: List<Any?>, call: BoaCall): Any? {
        if (v !is BoaInstance || v.cls.lookup(name) == null) return NONE
        return call(Methods.getAttr(v, name), args)
    }

    private val NONE = Any()

    fun copy(v: Any?, call: BoaCall): Any? {
        if (isImmutable(v) || v is BoaTuple) return v
        own(v, "__copy__", emptyList(), call).let { if (it !== NONE) return it }
        return when (v) {
            is MutableList<*> -> ArrayList(v)
            is BoaDict, is BoaSet -> call(Methods.getAttr(v, "copy"), emptyList())
            // An int, str, float or tuple subclass's instance keeps the value it stands for.
            is BoaInstance -> BoaInstance(v.cls).also { it.payload = v.payload; it.dict.putAll(v.dict) }
            else -> try { call(Methods.getAttr(v, "copy"), emptyList()) } catch (e: AttributeError) { v }
        }
    }

    fun deepcopy(v: Any?, memo: IdentityHashMap<Any, Any?>, userMemo: BoaDict, call: BoaCall): Any? {
        if (isImmutable(v)) return v
        if (v != null) memo[v]?.let { return it }
        if (v != null && memo.containsKey(v)) return memo[v]
        own(v, "__deepcopy__", listOf(userMemo), call).let { if (it !== NONE) { memo[v!!] = it; return it } }
        return when (v) {
            is BoaTuple -> {
                val items = v.items.map { deepcopy(it, memo, userMemo, call) }
                // A tuple whose items all copy to themselves is its own copy, as in CPython.
                memo[v]?.let { return it }
                val out = if (items.indices.all { items[it] === v.items[it] }) v else BoaTuple(items)
                memo[v] = out
                out
            }
            is MutableList<*> -> {
                val out = ArrayList<Any?>(v.size)
                memo[v] = out
                for (item in v) out.add(deepcopy(item, memo, userMemo, call))
                out
            }
            is BoaDict -> {
                val out = call(Methods.getAttr(v, "copy"), emptyList()) as BoaDict
                memo[v] = out
                for (k in v.keys()) out.setItem(deepcopy(k, memo, userMemo, call), deepcopy(v.getItem(k), memo, userMemo, call))
                out
            }
            is BoaSet -> {
                val out = BoaSet(v.frozen)
                memo[v] = out
                for (item in v.items()) out.add(deepcopy(item, memo, userMemo, call))
                out
            }
            is BoaInstance -> {
                val out = BoaInstance(v.cls)
                memo[v] = out
                out.payload = v.payload?.let { deepcopy(it, memo, userMemo, call) }
                for ((k, x) in v.dict) out.dict[k] = deepcopy(x, memo, userMemo, call)
                out
            }
            else -> copy(v, call).also { if (v != null) memo[v] = it }
        }
    }

    private val COPY = BoaCallable("copy", 1, 1) { a, call -> copy(a[0], call) }

    private val DEEPCOPY = BoaCallable("deepcopy", 1, 2, setOf("memo")) { a, k, call ->
        val userMemo = (if (a.size > 1) a[1] else k["memo"]) as? BoaDict ?: BoaDict()
        deepcopy(a[0], IdentityHashMap(), userMemo, call)
    }

    fun attributes(): Map<String, Any?> = linkedMapOf(
        "copy" to COPY,
        "deepcopy" to DEEPCOPY,
        "Error" to Exceptions.builtins["Exception"],
        "error" to Exceptions.builtins["Exception"]
    )
}
