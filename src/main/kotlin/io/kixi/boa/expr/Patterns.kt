package io.kixi.boa.expr

import java.math.BigInteger

/**
 * Runs the patterns of Python's `match` statement (PEP 634) as CPython 3.12
 * runs them: the same checks in the same order, calling the same methods of
 * the subject (`__len__`, `__iter__`, `__getitem__`, `get`, `keys`,
 * attribute reads) at the same points, with CPython's messages.
 *
 * A pattern either matches, adding the names it binds to `binds` in the
 * order CPython stores them, or fails, adding nothing; the interpreter binds
 * them only once the whole pattern has matched. The checks CPython makes when
 * it compiles a pattern (one binding per name, irrefutable patterns, repeated
 * keys) are the parser's.
 *
 * What counts as a sequence and a mapping is what CPython's type flags say:
 * a list, tuple, range or deque, or an instance of a class deriving from (or
 * registered with) `collections.abc.Sequence`, but never a str or bytes; a
 * dict (`Counter`, `OrderedDict` and `defaultdict` too), a mappingproxy, or
 * an instance of a `collections.abc.Mapping` class (`UserDict`, `ChainMap`).
 */
internal object Patterns {

    /**
     * Whether [p] matches [subject]; on a match, the names it binds have
     * been added to [binds], and on a failure [binds] is as it was.
     */
    fun match(ev: Evaluator, p: Pattern, subject: Any?, binds: MutableList<Pair<String, Any?>>): Boolean {
        val mark = binds.size
        val matched = when (p) {
            is MatchAs -> {
                val inner = p.pattern
                if (inner != null && !match(ev, inner, subject, binds)) false
                else {
                    p.name?.let { binds.add(it to subject) }
                    true
                }
            }
            is MatchValue -> Py.truthy(Ops.richCompare(CmpOp.EQ, subject, ev.eval(p.value)))
            is MatchSingleton -> Py.identical(subject, p.value)
            is MatchOr -> matchOr(ev, p, subject, binds)
            is MatchSequence -> matchSequence(ev, p, subject, binds)
            is MatchMapping -> matchMapping(ev, p, subject, binds)
            is MatchClass -> matchClass(ev, p, subject, binds)
            is MatchStar -> error("a star pattern outside a sequence pattern") // the parser allows none
        }
        if (!matched) truncate(binds, mark)
        return matched
    }

    private fun truncate(binds: MutableList<Pair<String, Any?>>, size: Int) {
        if (binds.size > size) binds.subList(size, binds.size).clear()
    }

    /** CPython's `_` check (`WILDCARD_CHECK`): matches anything and binds nothing, so it is skipped. */
    private fun isWildcard(p: Pattern): Boolean = p is MatchAs && p.pattern == null && p.name == null

    // ── or ──────────────────────────────────────────────────────────────────

    /** The first alternative that matches; its names are stored in the first alternative's order, as CPython does. */
    private fun matchOr(ev: Evaluator, p: MatchOr, subject: Any?, binds: MutableList<Pair<String, Any?>>): Boolean {
        val mark = binds.size
        for (alt in p.patterns) {
            if (!match(ev, alt, subject, binds)) continue
            if (p.names.size > 1) {
                val got = HashMap<String, Any?>()
                for ((name, value) in binds.subList(mark, binds.size)) got[name] = value
                truncate(binds, mark)
                for (name in p.names) binds.add(name to got[name])
            }
            return true
        }
        return false
    }

    // ── sequences ───────────────────────────────────────────────────────────

    /** Whether [v] is a sequence to `match`: CPython's `Py_TPFLAGS_SEQUENCE`, which str and bytes do not have. */
    fun isSequence(v: Any?): Boolean = when (v) {
        is BoaTuple, is List<*>, is BoaRange, is BoaDeque -> true
        is BoaInstance -> Abcs.isInstance("Sequence", v)
        else -> false
    }

    /**
     * `[a, b]`, `[first, *rest]`, `(x, *_, y)`. The length is checked first
     * (exactly the item count, or at least the others when there is a star,
     * and not at all for a lone star); then, as CPython compiles it, nothing
     * more when every item is a wildcard, the items needed read by index
     * when the star is `*_`, and otherwise the whole subject unpacked by
     * iterating it.
     */
    private fun matchSequence(ev: Evaluator, p: MatchSequence, subject: Any?, binds: MutableList<Pair<String, Any?>>): Boolean {
        if (!isSequence(subject)) return false
        val patterns = p.patterns
        val size = patterns.size
        val star = patterns.indexOfFirst { it is MatchStar }
        if (star < 0) {
            if (length(ev, subject) != BigInteger.valueOf(size.toLong())) return false
        } else if (size > 1) {
            if (length(ev, subject) < BigInteger.valueOf(size - 1L)) return false
        }
        val starWildcard = star >= 0 && (patterns[star] as MatchStar).name == null
        if (patterns.all { isWildcard(it) || (it is MatchStar && it.name == null) }) return true
        if (starWildcard) {
            for ((i, sub) in patterns.withIndex()) {
                if (i == star || isWildcard(sub)) continue
                // The subject may not take negative indexes: CPython computes `len(subject) - (size - i)`.
                val index = if (i < star) BigInteger.valueOf(i.toLong())
                else length(ev, subject).subtract(BigInteger.valueOf((size - i).toLong()))
                if (!match(ev, sub, Ops.getItem(subject, index), binds)) return false
            }
            return true
        }
        val items = unpack(subject, size, star)
        for ((i, sub) in patterns.withIndex()) {
            if (sub is MatchStar) {
                sub.name?.let { binds.add(it to items[i]) }
                continue
            }
            if (!match(ev, sub, items[i], binds)) return false
        }
        return true
    }

    /**
     * The subject's items for [size] patterns, the one at [star] (when there
     * is one) a list of what the others leave: CPython's `UNPACK_SEQUENCE` /
     * `UNPACK_EX`, with their messages when the iteration disagrees with
     * `__len__`.
     */
    private fun unpack(subject: Any?, size: Int, star: Int): List<Any?> {
        val all: List<Any?> = when (subject) {
            is BoaTuple -> subject.items
            is List<*> -> subject
            else -> ArrayList<Any?>().also { out -> for (x in Py.iterator(subject)) out.add(x) }
        }
        if (star < 0) {
            if (all.size > size) throw ValueError("too many values to unpack (expected $size)")
            if (all.size < size) throw ValueError("not enough values to unpack (expected $size, got ${all.size})")
            return all
        }
        if (all.size < size - 1) throw ValueError(
            "not enough values to unpack (expected at least ${size - 1}, got ${all.size})"
        )
        val after = size - star - 1
        val out = ArrayList<Any?>(size)
        for (k in 0 until star) out.add(all[k])
        out.add(ArrayList(all.subList(star, all.size - after)))
        for (k in 0 until after) out.add(all[all.size - after + k])
        return out
    }

    /** `len(v)`, the builtin's answer (a class's `__len__` included). */
    private fun length(ev: Evaluator, v: Any?): BigInteger = when (v) {
        is BoaTuple -> BigInteger.valueOf(v.size.toLong())
        is List<*> -> BigInteger.valueOf(v.size.toLong())
        is BoaDict -> BigInteger.valueOf(v.size.toLong())
        else -> Py.index((Builtins.python["len"] as BoaCallable)(listOf(v), emptyMap(), ev.callHook))!!
    }

    // ── mappings ────────────────────────────────────────────────────────────

    /** Whether [v] is a mapping to `match`: CPython's `Py_TPFLAGS_MAPPING`. */
    fun isMapping(v: Any?): Boolean = when (v) {
        is BoaDict, is BoaMappingProxy -> true
        is BoaInstance -> Abcs.isInstance("Mapping", v)
        else -> false
    }

    /**
     * `{"k": v, Color.RED: c, **rest}`, as CPython runs it: the length
     * (when there are keys), then the keys evaluated and looked up with
     * `subject.get(key, marker)`, which neither raises nor creates a
     * `defaultdict` entry, then the value patterns, then `rest`, a new dict
     * of the subject's entries without those keys.
     */
    private fun matchMapping(ev: Evaluator, p: MatchMapping, subject: Any?, binds: MutableList<Pair<String, Any?>>): Boolean {
        if (!isMapping(subject)) return false
        val size = p.keys.size
        if (size == 0 && p.rest == null) return true
        if (size > 0 && length(ev, subject) < BigInteger.valueOf(size.toLong())) return false
        val keys = p.keys.map { ev.eval(it) }
        val values = ArrayList<Any?>(size)
        if (size > 0) {
            val seen = BoaSet()
            // A dict written in Kotlin (`Counter`, `defaultdict`) reads as `dict.get` does.
            val get = if (subject is BoaDict) null else Methods.getAttr(subject, "get")
            val marker = BoaInstance(BoaClass.OBJECT)
            for (key in keys) {
                if (seen.contains(key)) throw ValueError("mapping pattern checks duplicate key (${Py.repr(key)})")
                seen.add(key)
                if (subject is BoaDict) {
                    if (!subject.contains(key)) return false
                    values.add(subject.getOrNull(key))
                } else {
                    val v = ev.invokeCallee(get, listOf(key, marker), emptyMap())
                    if (v === marker) return false
                    values.add(v)
                }
            }
        }
        for (i in 0 until size) if (!match(ev, p.patterns[i], values[i], binds)) return false
        val rest = p.rest ?: return true
        val d = BoaDict()
        when (subject) {
            is BoaDict -> for ((k, v) in subject.entries()) d.setItem(k, v)
            is BoaInstance -> Methods.dictMergeFrom(d, subject)
            else -> {
                val ks = ev.invokeCallee(Methods.getAttr(subject, "keys"), emptyList(), emptyMap())
                for (k in Py.iterator(ks)) d.setItem(k, Ops.getItem(subject, k))
            }
        }
        for (key in keys) {
            if (!d.contains(key)) throw KeyError(key)
            d.delItem(key)
        }
        binds.add(rest to d)
        return true
    }

    // ── classes ─────────────────────────────────────────────────────────────

    /** The built-in types whose instances match themselves (`case int(n):`), CPython's `_Py_TPFLAGS_MATCH_SELF`. */
    private val SELF_MATCHING: Set<BoaType> by lazy {
        java.util.Collections.newSetFromMap(java.util.IdentityHashMap<BoaType, Boolean>()).apply {
            addAll(listOf(
                Builtins.BOOL, Builtins.BYTES, Builtins.DICT, Builtins.FLOAT, Builtins.FROZENSET,
                Builtins.INT, Builtins.LIST, Builtins.SET, Builtins.STR, Builtins.TUPLE
            ))
        }
    }

    /**
     * Whether a positional sub-pattern of [t] matches the subject itself:
     * one of the types above or a class deriving from one (`class Level(int)`,
     * a namedtuple, `Counter`), unless it defines `__match_args__`.
     */
    private fun matchesSelf(t: BoaType): Boolean = when (t) {
        is BoaClass -> t.mro.any { c ->
            val base = BuiltinBases.typeFor(c)
            base != null && base in SELF_MATCHING
        }
        is LibraryType -> t.isSubtypeOf(Builtins.DICT)
        else -> t in SELF_MATCHING
    }

    /** CPython's `tp_name`, which the messages about class patterns show. */
    private fun tpName(t: BoaType): String = if (t is LibraryType) t.instanceName else t.name

    /** Marks an attribute the subject does not have. */
    private val MISSING = Any()

    /**
     * `Point(0, y=y)`, as CPython's `MATCH_CLASS` runs it: the class must be
     * a class; the subject must be an instance of it (`isinstance`, a
     * metaclass's `__instancecheck__` included); each positional
     * sub-pattern reads the attribute `__match_args__` names (or is the
     * subject itself, for `int(x)` and the like), each keyword one its own
     * attribute, all of them before any sub-pattern is tried. A missing
     * attribute fails the match; any other error is raised.
     */
    private fun matchClass(ev: Evaluator, p: MatchClass, subject: Any?, binds: MutableList<Pair<String, Any?>>): Boolean {
        val cls = ev.eval(p.cls)
        if (!Builtins.TYPE.matches(cls)) throw TypeError("called match pattern must be a class")
        cls as BoaType
        (cls as? BoaTypeForm)?.instanceCheckError?.let { throw TypeError(it) }
        if (!ClassMachinery.isInstance(subject, cls)) return false
        val nargs = p.patterns.size
        val attrs = ArrayList<Any?>(nargs + p.kwdAttrs.size)
        val seen = HashSet<String>()
        if (nargs > 0) {
            val matchArgs = lookupAttr(cls, "__match_args__")
            val names: List<Any?>
            var matchSelf = false
            if (matchArgs !== MISSING) {
                if (matchArgs !is BoaTuple) throw TypeError(
                    "${tpName(cls)}.__match_args__ must be a tuple (got ${Py.typeName(matchArgs)})"
                )
                names = matchArgs.items
            } else {
                names = emptyList()
                matchSelf = matchesSelf(cls)
            }
            val allowed = if (matchSelf) 1 else names.size
            if (allowed < nargs) throw TypeError(
                "${tpName(cls)}() accepts $allowed positional sub-pattern${if (allowed == 1) "" else "s"} ($nargs given)"
            )
            if (matchSelf) attrs.add(subject)
            else for (i in 0 until nargs) {
                val name = names[i]
                if (name !is String) throw TypeError(
                    "__match_args__ elements must be strings (got ${Py.typeName(name)})"
                )
                val a = classAttr(cls, subject, name, seen)
                if (a === MISSING) return false
                attrs.add(a)
            }
        }
        for (name in p.kwdAttrs) {
            val a = classAttr(cls, subject, name, seen)
            if (a === MISSING) return false
            attrs.add(a)
        }
        for ((i, value) in attrs.withIndex()) {
            val sub = if (i < nargs) p.patterns[i] else p.kwdPatterns[i - nargs]
            if (isWildcard(sub)) continue
            if (!match(ev, sub, value, binds)) return false
        }
        return true
    }

    /** One attribute a class pattern reads, or [MISSING]; naming one twice is CPython's TypeError. */
    private fun classAttr(cls: BoaType, subject: Any?, name: String, seen: MutableSet<String>): Any? {
        if (!seen.add(name)) throw TypeError(
            "${tpName(cls)}() got multiple sub-patterns for attribute ${Py.repr(name)}"
        )
        return lookupAttr(subject, name)
    }

    /** `getattr(v, name)`, or [MISSING] when that raises AttributeError (CPython's `_PyObject_LookupAttr`). */
    private fun lookupAttr(v: Any?, name: String): Any? = try {
        Methods.getAttr(v, name)
    } catch (e: BoaError) {
        if (!SpecialMethods.raised(e, Exceptions.ATTRIBUTE_ERROR)) throw e
        MISSING
    }
}
