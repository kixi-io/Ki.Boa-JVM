package io.kixi.boa.expr

import java.math.BigInteger

/** A method implementation: (receiver, args, kwargs, callHook) → result. */
private typealias Impl = (Any?, List<Any?>, Map<String, Any?>, BoaCall) -> Any?

/**
 * Attribute access on the builtin types: `xs.append`, `d.items`, `s.add`,
 * `t.index`, `r.count` — plus `range`'s `start`/`stop`/`step` data attributes.
 *
 * [getAttr] resolves `target.name` to a [BoaBoundMethod] (or a data-attribute
 * value); the ordinary call machinery invokes it, threading the keyword map
 * and the [BoaCall] hook so methods like `xs.sort(key=f)` can call back into
 * user code. Misses raise CPython's `'X' object has no attribute 'name'`.
 *
 * Every message reproduces CPython 3.12 byte-for-byte, inconsistencies
 * included — the same method family mixes qualified (`list.append() takes
 * exactly one argument (2 given)`), unqualified (`insert expected 2
 * arguments, got 1`), and special (`sort() takes no positional arguments`)
 * shapes, so each method validates its own arity with the template CPython
 * uses for it.
 *
 * Since C1 this is also the front door for user-defined classes: [getAttr],
 * [setAttr] and [delAttr] handle [BoaInstance] and [BoaClass] receivers ahead
 * of the builtin tables, so `alice.name`, `getattr(alice, 'name')` and the
 * `.` operator can never disagree — they are one code path.
 *
 * Still deferred (raising the right errors meanwhile): type-level attribute
 * access on *builtin* types (`str.upper` as an unbound method), data-descriptor
 * precedence (the instance dict always wins until the descriptor protocol in
 * C5 — a real deviation, not an oversight), and the `__setattr__` and
 * `__getattribute__` hooks (C6). `__getattr__` is [SpecialMethods.getAttr].
 */
object Methods {

    // ── message templates (each matches a CPython METH_* calling convention) ──

    /** METH_O: `list.append() takes exactly one argument (2 given)`. */
    private fun exactlyOne(qual: String, args: List<Any?>, kwargs: Map<String, Any?>) {
        if (kwargs.isNotEmpty()) throw TypeError("$qual() takes no keyword arguments")
        if (args.size != 1)
            throw TypeError("$qual() takes exactly one argument (${args.size} given)")
    }

    /** METH_NOARGS: `dict.keys() takes no arguments (1 given)`. */
    private fun noArgs(qual: String, args: List<Any?>, kwargs: Map<String, Any?>) {
        if (kwargs.isNotEmpty()) throw TypeError("$qual() takes no keyword arguments")
        if (args.isNotEmpty())
            throw TypeError("$qual() takes no arguments (${args.size} given)")
    }

    /** METH_FASTCALL (unqualified): `insert expected 2 arguments, got 3`. */
    private fun expectRange(
        name: String, min: Int, max: Int, args: List<Any?>,
        kwargs: Map<String, Any?>, qual: String
    ) {
        if (kwargs.isNotEmpty()) throw TypeError("$qual() takes no keyword arguments")
        if (min == max) {
            if (args.size != min)
                throw TypeError("$name expected $min arguments, got ${args.size}")
            return
        }
        if (args.size < min) throw TypeError(
            "$name expected at least $min argument${if (min == 1) "" else "s"}, got ${args.size}"
        )
        if (max >= 0 && args.size > max) throw TypeError(
            "$name expected at most $max arguments, got ${args.size}"
        )
    }

    private fun asIndex(v: Any?): BigInteger = Py.index(v)
        ?: throw TypeError("'${Py.typeName(v)}' object cannot be interpreted as an integer")

    /** `list.index` start/stop use CPython's slice-index conversion error. */
    private fun asSliceIndex(v: Any?): BigInteger = Py.index(v)
        ?: throw TypeError("slice indices must be integers or have an __index__ method")

    /** Materializes any Boa iterable (raising CPython's non-iterable TypeError). */
    private fun iterate(v: Any?): List<Any?> {
        val out = ArrayList<Any?>()
        for (item in Py.iterator(v)) out.add(item)
        return out
    }

    // ── list ────────────────────────────────────────────────────────────────

    @Suppress("UNCHECKED_CAST")
    private fun asList(recv: Any?): MutableList<Any?> = recv as MutableList<Any?>

    private val listMethods: Map<String, Impl> = linkedMapOf(
        "append" to { recv, args, kwargs, _ ->
            exactlyOne("list.append", args, kwargs)
            asList(recv).add(args[0])
            null
        },
        "extend" to { recv, args, kwargs, _ ->
            exactlyOne("list.extend", args, kwargs)
            asList(recv).addAll(iterate(args[0]))
            null
        },
        "insert" to { recv, args, kwargs, _ ->
            expectRange("insert", 2, 2, args, kwargs, "list.insert")
            val list = asList(recv)
            var i = asIndex(args[0]).toInt()
            if (i < 0) i += list.size
            list.add(i.coerceIn(0, list.size), args[1])
            null
        },
        "pop" to { recv, args, kwargs, _ ->
            expectRange("pop", 0, 1, args, kwargs, "list.pop")
            val list = asList(recv)
            if (list.isEmpty()) throw IndexError("pop from empty list")
            var i = if (args.isEmpty()) list.size - 1 else asIndex(args[0]).toInt()
            if (i < 0) i += list.size
            if (i < 0 || i >= list.size) throw IndexError("pop index out of range")
            list.removeAt(i)
        },
        "remove" to { recv, args, kwargs, _ ->
            exactlyOne("list.remove", args, kwargs)
            val list = asList(recv)
            val i = list.indexOfFirst { Py.elemEq(it, args[0]) }
            if (i < 0) throw ValueError("list.remove(x): x not in list")
            list.removeAt(i)
            null
        },
        "index" to { recv, args, kwargs, _ ->
            expectRange("index", 1, 3, args, kwargs, "list.index")
            seqIndex(asList(recv), args) { ValueError("${Py.repr(args[0])} is not in list") }
        },
        "count" to { recv, args, kwargs, _ ->
            exactlyOne("list.count", args, kwargs)
            BigInteger.valueOf(asList(recv).count { Py.elemEq(it, args[0]) }.toLong())
        },
        "sort" to { recv, args, kwargs, call ->
            if (args.isNotEmpty()) throw TypeError("sort() takes no positional arguments")
            for (k in kwargs.keys) if (k != "key" && k != "reverse")
                throw TypeError("'$k' is an invalid keyword argument for sort()")
            sortInPlace(asList(recv), kwargs["key"], Py.truthy(kwargs["reverse"] ?: false), call)
            null
        },
        "reverse" to { recv, args, kwargs, _ ->
            noArgs("list.reverse", args, kwargs)
            asList(recv).reverse()
            null
        },
        "clear" to { recv, args, kwargs, _ ->
            noArgs("list.clear", args, kwargs)
            asList(recv).clear()
            null
        },
        "copy" to { recv, args, kwargs, _ ->
            noArgs("list.copy", args, kwargs)
            ArrayList(asList(recv))
        }
    )

    /** Shared by list.index and tuple.index: value with optional start/stop. */
    private fun seqIndex(
        items: List<Any?>,
        args: List<Any?>,
        miss: () -> BoaError
    ): BigInteger {
        var start = if (args.size >= 2) asSliceIndex(args[1]).toInt() else 0
        var stop = if (args.size >= 3) asSliceIndex(args[2]).toInt() else items.size
        if (start < 0) start = maxOf(0, start + items.size)
        if (stop < 0) stop += items.size
        stop = minOf(stop, items.size)
        for (i in start until maxOf(start, stop)) {
            if (Py.elemEq(items[i], args[0])) return BigInteger.valueOf(i.toLong())
        }
        throw miss()
    }

    /**
     * `list.sort` — CPython's stable sort on `<` only. `key=None` means no
     * key; `reverse=True` swaps operands rather than the result, preserving
     * the order of equal keys (matching `sorted`'s implementation exactly).
     */
    private fun sortInPlace(items: MutableList<Any?>, key: Any?, reverse: Boolean, call: BoaCall) {
        val keys: List<Any?> = if (key == null) ArrayList(items)
        else items.map { call(key, listOf(it)) }
        val order = items.indices.sortedWith(Comparator { a, b ->
            val x = if (reverse) keys[b] else keys[a]
            val y = if (reverse) keys[a] else keys[b]
            when {
                Ops.compare(CmpOp.LT, x, y) -> -1
                Ops.compare(CmpOp.LT, y, x) -> 1
                else -> 0
            }
        })
        val sorted = order.map { items[it] }
        for (i in items.indices) items[i] = sorted[i]
    }

    // ── tuple ───────────────────────────────────────────────────────────────

    private val tupleMethods: Map<String, Impl> = linkedMapOf(
        "index" to { recv, args, kwargs, _ ->
            expectRange("index", 1, 3, args, kwargs, "tuple.index")
            val t = recv as BoaTuple
            seqIndex(t.items, args) { ValueError("tuple.index(x): x not in tuple") }
        },
        "count" to { recv, args, kwargs, _ ->
            exactlyOne("tuple.count", args, kwargs)
            BigInteger.valueOf((recv as BoaTuple).items.count { Py.elemEq(it, args[0]) }.toLong())
        }
    )

    // ── range ───────────────────────────────────────────────────────────────

    /**
     * `range.index` / `range.count` — CPython's only two range methods, both
     * METH_O (no start/stop, unlike their `list` cousins) with the qualified
     * arity message (`range.count() takes exactly one argument (2 given)`),
     * oracle-pinned against CPython 3.12.3.
     *
     * Both use `==` semantics via [Py.exactInt] — the same conversion behind
     * `in range(...)` — so `range(10).index(2.0)` is `2` and non-numbers are
     * simply absent (`count` returns 0) rather than an error. A range never
     * repeats an element, so `count` only ever answers 0 or 1, and a hit's
     * index is exact arithmetic: `(value - start) / step`, which
     * [BoaRange.containsInt] has already guaranteed divides evenly.
     */
    private val rangeMethods: Map<String, Impl> = linkedMapOf(
        "index" to { recv, args, kwargs, _ ->
            exactlyOne("range.index", args, kwargs)
            val r = recv as BoaRange
            val arg = args[0]
            val v = Py.exactInt(arg)
            if (v == null || !r.containsInt(v)) {
                // CPython's two paths: exact ints (and bools) miss on the
                // O(1) fast path, which formats the value; everything else
                // misses in the generic sequence scan, whose message is the
                // sequence machinery's. Both oracle-pinned (3.12.3).
                if (arg is BigInteger || arg is Boolean)
                    throw ValueError("${Py.repr(arg)} is not in range")
                throw ValueError("sequence.index(x): x not in sequence")
            }
            v.subtract(r.start).divide(r.step)
        },
        "count" to { recv, args, kwargs, _ ->
            exactlyOne("range.count", args, kwargs)
            val r = recv as BoaRange
            val v = Py.exactInt(args[0])
            if (v != null && r.containsInt(v)) BigInteger.ONE else BigInteger.ZERO
        }
    )

    // ── dict ────────────────────────────────────────────────────────────────

    private fun view(kind: BoaDictView.Kind): Impl = { recv, args, kwargs, _ ->
        noArgs("dict.${kind.name.lowercase()}", args, kwargs)
        BoaDictView(kind, recv as BoaDict)
    }

    private val dictMethods: Map<String, Impl> = linkedMapOf(
        "keys" to view(BoaDictView.Kind.KEYS),
        "values" to view(BoaDictView.Kind.VALUES),
        "items" to view(BoaDictView.Kind.ITEMS),
        "get" to { recv, args, kwargs, _ ->
            expectRange("get", 1, 2, args, kwargs, "dict.get")
            val d = recv as BoaDict
            if (d.contains(args[0])) d.getOrNull(args[0])
            else if (args.size == 2) args[1] else null
        },
        "pop" to { recv, args, kwargs, _ ->
            expectRange("pop", 1, 2, args, kwargs, "dict.pop")
            val d = recv as BoaDict
            if (d.contains(args[0])) {
                val v = d.getOrNull(args[0])
                d.delItem(args[0])
                v
            } else if (args.size == 2) args[1]
            else throw KeyError(args[0])
        },
        "popitem" to { recv, args, kwargs, _ ->
            noArgs("dict.popitem", args, kwargs)
            val (k, v) = (recv as BoaDict).popLastEntry()
                ?: throw KeyError("popitem(): dictionary is empty")
            BoaTuple(listOf(k, v))
        },
        "setdefault" to { recv, args, kwargs, _ ->
            expectRange("setdefault", 1, 2, args, kwargs, "dict.setdefault")
            val d = recv as BoaDict
            if (!d.contains(args[0])) d.setItem(args[0], if (args.size == 2) args[1] else null)
            d.getOrNull(args[0])
        },
        "update" to { recv, args, kwargs, _ ->
            if (args.size > 1)
                throw TypeError("update expected at most 1 argument, got ${args.size}")
            val d = recv as BoaDict
            if (args.isNotEmpty()) dictMergeFrom(d, args[0])
            for ((k, v) in kwargs) d.setItem(k, v)
            null
        },
        "clear" to { recv, args, kwargs, _ ->
            noArgs("dict.clear", args, kwargs)
            (recv as BoaDict).clear()
            null
        },
        "copy" to { recv, args, kwargs, _ ->
            noArgs("dict.copy", args, kwargs)
            val out = BoaDict()
            for ((k, v) in (recv as BoaDict).entries()) out.setItem(k, v)
            out
        }
    )

    /**
     * dict.update's positional source: a mapping or an iterable of pairs.
     * Internal rather than private since it is also the engine behind
     * `dict |=` (`Interpreter.augmented`), so the operator and the method
     * can never drift — PEP 584 defines `|=` as accepting exactly what
     * `update` accepts.
     */
    internal fun dictMergeFrom(d: BoaDict, source: Any?) {
        when (source) {
            is BoaDict -> for ((k, v) in source.entries()) d.setItem(k, v)
            is BoaDictView -> for (e in source.elements()) mergePair(d, e, 0)
            else -> {
                mappingEntries(source)?.let { entries -> for ((k, v) in entries) d.setItem(k, v); return }
                var i = 0
                for (elem in Py.iterator(source)) mergePair(d, elem, i++)
            }
        }
    }

    /**
     * The entries of a mapping that is not a dict, read as CPython's
     * `PyDict_Merge` reads one: an instance whose class has `keys` (a
     * `collections.abc.Mapping` subclass, `UserDict`, `ChainMap`), by its
     * `keys()` and `__getitem__`. Null when [source] is no such mapping.
     */
    internal fun mappingEntries(source: Any?): List<Pair<Any?, Any?>>? {
        if (source !is BoaInstance || source.cls.lookupOwner("keys") == null) return null
        val call = source.cls.call ?: return null
        val keys = call(getAttr(source, "keys"), emptyList())
        val out = ArrayList<Pair<Any?, Any?>>()
        for (k in Py.iterator(keys)) out.add(k to Ops.getItem(source, k))
        return out
    }

    /**
     * The dict method [name] bound to [d], or null: what a dict subclass
     * written in Kotlin (`Counter`, `OrderedDict`) inherits from `dict`.
     */
    internal fun dictMethod(d: BoaDict, name: String): BoaBoundMethod? =
        dictMethods[name]?.let { BoaBoundMethod(name, Py.typeName(d), d, it) }

    private fun mergePair(d: BoaDict, elem: Any?, i: Int) {
        val pair = try {
            iterate(elem)
        } catch (e: TypeError) {
            throw TypeError("cannot convert dictionary update sequence element #$i to a sequence")
        }
        if (pair.size != 2) throw ValueError(
            "dictionary update sequence element #$i has length ${pair.size}; 2 is required"
        )
        d.setItem(pair[0], pair[1])
    }

    // ── set ─────────────────────────────────────────────────────────────────

    private fun setAlgebra(
        name: String,
        atLeastOne: Boolean,
        op: (BoaSet, List<BoaSet>) -> BoaSet
    ): Impl = { recv, args, kwargs, _ ->
        if (kwargs.isNotEmpty()) throw TypeError("set.$name() takes no keyword arguments")
        if (atLeastOne && args.isEmpty())
            throw TypeError("set.$name() takes exactly one argument (0 given)")
        val others = args.map { arg ->
            if (arg is BoaSet) arg else {
                val s = BoaSet()
                for (item in iterate(arg)) s.add(item)
                s
            }
        }
        op(recv as BoaSet, others)
    }

    private val setMethods: Map<String, Impl> = linkedMapOf(
        "add" to { recv, args, kwargs, _ ->
            exactlyOne("set.add", args, kwargs)
            (recv as BoaSet).add(args[0])
            null
        },
        "remove" to { recv, args, kwargs, _ ->
            exactlyOne("set.remove", args, kwargs)
            if (!(recv as BoaSet).removeItem(args[0])) throw KeyError(args[0])
            null
        },
        "discard" to { recv, args, kwargs, _ ->
            exactlyOne("set.discard", args, kwargs)
            (recv as BoaSet).removeItem(args[0])
            null
        },
        "pop" to { recv, args, kwargs, _ ->
            noArgs("set.pop", args, kwargs)
            val s = recv as BoaSet
            if (s.size == 0) throw KeyError("pop from an empty set")
            s.popFirst()
        },
        "clear" to { recv, args, kwargs, _ ->
            noArgs("set.clear", args, kwargs)
            (recv as BoaSet).clear()
            null
        },
        "copy" to { recv, args, kwargs, _ ->
            noArgs("set.copy", args, kwargs)
            val s = recv as BoaSet
            if (s.frozen) s else s.copy()
        },
        "isdisjoint" to { recv, args, kwargs, _ ->
            exactlyOne("set.isdisjoint", args, kwargs)
            val s = recv as BoaSet
            iterate(args[0]).none { s.contains(it) }
        },
        "intersection_update" to { recv, args, kwargs, _ ->
            if (kwargs.isNotEmpty()) throw TypeError("set.intersection_update() takes no keyword arguments")
            val s = recv as BoaSet
            var keep = s.items()
            for (arg in args) { val other = BoaSet().also { o -> iterate(arg).forEach(o::add) }; keep = keep.filter { other.contains(it) } }
            s.clear(); keep.forEach(s::add)
            null
        },
        "difference_update" to { recv, args, kwargs, _ ->
            if (kwargs.isNotEmpty()) throw TypeError("set.difference_update() takes no keyword arguments")
            val s = recv as BoaSet
            for (arg in args) for (item in iterate(arg).toList()) s.removeItem(item)
            null
        },
        "symmetric_difference_update" to { recv, args, kwargs, _ ->
            exactlyOne("set.symmetric_difference_update", args, kwargs)
            val s = recv as BoaSet
            for (item in iterate(args[0]).toList().distinctBy { PyKeyLike(it) }) if (!s.removeItem(item)) s.add(item)
            null
        },
        "update" to { recv, args, kwargs, _ ->
            if (kwargs.isNotEmpty()) throw TypeError("set.update() takes no keyword arguments")
            val s = recv as BoaSet
            for (arg in args) for (item in iterate(arg)) s.add(item)
            null
        },
        "union" to setAlgebra("union", false) { s, others ->
            others.fold(s.copyBoa()) { acc, o -> acc.also { a -> o.items().forEach(a::add) } }
        },
        "intersection" to setAlgebra("intersection", false) { s, others ->
            others.fold(s.copyBoa()) { acc, o -> acc.intersection(o) }
        },
        "difference" to setAlgebra("difference", false) { s, others ->
            others.fold(s.copyBoa()) { acc, o -> acc.difference(o) }
        },
        "symmetric_difference" to { recv, args, kwargs, _ ->
            exactlyOne("set.symmetric_difference", args, kwargs)
            val other = BoaSet()
            for (item in iterate(args[0])) other.add(item)
            (recv as BoaSet).symmetricDifference(other)
        },
        "issubset" to { recv, args, kwargs, _ ->
            exactlyOne("set.issubset", args, kwargs)
            val other = BoaSet()
            for (item in iterate(args[0])) other.add(item)
            (recv as BoaSet).isSubsetOf(other)
        },
        "issuperset" to { recv, args, kwargs, _ ->
            exactlyOne("set.issuperset", args, kwargs)
            val other = BoaSet()
            for (item in iterate(args[0])) other.add(item)
            other.isSubsetOf(recv as BoaSet)
        }
    )

    private fun BoaSet.copyBoa(): BoaSet = copy()

    /** The mutating set methods, which a frozenset does not have. */
    private val SET_MUTATORS = setOf(
        "add", "remove", "discard", "pop", "clear", "update",
        "intersection_update", "difference_update", "symmetric_difference_update"
    )
    private val frozensetMethods: Map<String, Impl> by lazy { setMethods.filterKeys { it !in SET_MUTATORS } }

    /** Python equality for de-duplicating a plain list. */
    private class PyKeyLike(val v: Any?) {
        override fun equals(other: Any?): Boolean = other is PyKeyLike && Py.eq(v, other.v)
        override fun hashCode(): Int = Py.hash(v)
    }

    // ── dispatch ────────────────────────────────────────────────────────────

    // ── str ─────────────────────────────────────────────────────────────────

    private fun asStr(recv: Any?): String = recv as String

    /**
     * The find family's arity (`count`, `find`, `index`, `rfind`, `rindex`,
     * `startswith`, `endswith`), in CPython's wording for it:
     * `find() takes at least 1 argument (0 given)`.
     */
    private fun findArity(name: String, args: List<Any?>, kwargs: Map<String, Any?>) {
        if (kwargs.isNotEmpty()) throw TypeError("str.$name() takes no keyword arguments")
        if (args.isEmpty()) throw TypeError("$name() takes at least 1 argument (0 given)")
        if (args.size > 3) throw TypeError("$name() takes at most 3 arguments (${args.size} given)")
    }

    /**
     * CPython's `_PyArg_CheckPositional` for positional-only str methods:
     * `center expected at least 1 argument, got 0`,
     * `strip expected at most 1 argument, got 2`.
     */
    private fun positional(name: String, min: Int, max: Int, args: List<Any?>, kwargs: Map<String, Any?>) {
        if (kwargs.isNotEmpty()) throw TypeError("str.$name() takes no keyword arguments")
        if (args.size < min) throw TypeError(
            "$name expected ${if (min == max) "" else "at least "}$min argument${if (min == 1) "" else "s"}, got ${args.size}"
        )
        if (args.size > max) throw TypeError(
            "$name expected ${if (min == max) "" else "at most "}$max argument${if (max == 1) "" else "s"}, got ${args.size}"
        )
    }

    /**
     * Argument Clinic's first check for a method with keyword parameters:
     * more arguments in all than it has parameters is
     * `split() takes at most 2 arguments (3 given)`, keywords counted.
     */
    private fun clinicCount(name: String, max: Int, args: List<Any?>, kwargs: Map<String, Any?>) {
        val n = args.size + kwargs.size
        if (n > max) throw TypeError("$name() takes at most $max argument${if (max == 1) "" else "s"} ($n given)")
    }

    private fun requireStr(v: Any?, message: String): String =
        v as? String ?: throw TypeError("$message, not ${Py.typeName(v)}")

    /**
     * An Argument Clinic str check, `removeprefix() argument must be str,
     * not int`, which names None as `None` rather than `NoneType`.
     */
    private fun clinicStr(v: Any?, what: String): String =
        v as? String ?: throw TypeError("$what must be str, not ${if (v == null) "None" else Py.typeName(v)}")

    /**
     * A width or size argument as an Int (`Py_ssize_t` in CPython): a
     * non-int is CPython's TypeError, beyond 64 bits its OverflowError, and
     * a size no JVM string can reach a MemoryError.
     */
    private fun ssize(v: Any?): Int {
        val n = asIndex(v)
        if (n.bitLength() > 63) throw OverflowError("Python int too large to convert to C ssize_t")
        return when {
            n > BigInteger.valueOf(Int.MAX_VALUE.toLong()) -> throw BoaRaise(Exceptions.create(Exceptions.MEMORY_ERROR, emptyList()))
            n < BigInteger.valueOf(Int.MIN_VALUE.toLong()) -> Int.MIN_VALUE
            else -> n.toInt()
        }
    }

    /** The fill argument of `center`, `ljust` and `rjust`: exactly one code point. */
    private fun fillChar(args: List<Any?>): Int {
        if (args.size < 2) return ' '.code
        val f = args[1] as? String
            ?: throw TypeError("The fill character must be a unicode character, not ${Py.typeName(args[1])}")
        if (Str.len(f) != 1) throw TypeError("The fill character must be exactly one character long")
        return f.codePointAt(0)
    }

    /**
     * `center`, `ljust` and `rjust`: [s] padded with [fill] to [width] code
     * points, aligned as [how] says (`<`, `>` or `^`). CPython's centering
     * puts the odd pad on the left when both the padding and the width are
     * odd.
     */
    private fun pad(s: String, width: Int, fill: Int, how: Char): String {
        val len = Str.len(s)
        if (width <= len) return s
        val total = width - len
        val left = when (how) {
            '<' -> 0
            '>' -> total
            else -> total / 2 + (total and width and 1)
        }
        return Str.fill(fill, left) + s + Str.fill(fill, total - left)
    }

    /**
     * Resolves the optional `start` / `end` arguments the search methods share,
     * beginning at [from] — in *code points* ([Str], `BoaStrings-design.md`).
     * Negative values count from the end, both are clamped into range, and an
     * end before start collapses to an empty span, matching CPython's slice
     * semantics.
     *
     * The third element is false when a positive `start` overshot the string:
     * CPython treats that as no-match-possible even for the empty substring
     * (`"abc".find("", 4)` is -1, `"abc".count("", 4)` is 0,
     * `"abc".startswith("", 4)` is False), which clamped bounds alone cannot
     * express — after clamping, start 4 and start 3 look identical.
     */
    private fun cpBounds(s: String, args: List<Any?>, from: Int): Triple<Int, Int, Boolean> {
        val len = Str.len(s)
        var start = if (args.size > from && args[from] != null)
            asSliceIndex(args[from]).toInt() else 0
        var end = if (args.size > from + 1 && args[from + 1] != null)
            asSliceIndex(args[from + 1]).toInt() else len
        val inRange = start <= len
        if (start < 0) start += len
        if (end < 0) end += len
        start = start.coerceIn(0, len)
        end = end.coerceIn(0, len)
        if (end < start) end = start
        return Triple(start, end, inRange)
    }

    /**
     * Non-overlapping occurrences of [sub] within `s[start, end)` — bounds and
     * result in code points, matches boundary-safe via [Str.indexOf].
     */
    private fun countIn(s: String, sub: String, start: Int, end: Int): Int {
        if (sub.isEmpty()) return end - start + 1
        val subLen = Str.len(sub)
        var n = 0
        var i = start
        while (true) {
            val j = Str.indexOf(s, sub, i, end)
            if (j < 0) break
            n++
            i = j + subLen
        }
        return n
    }

    /**
     * The last occurrence of [sub] within `s[start, end)`, as a code-point
     * index, or -1: `rfind` and `rindex`. An empty [sub] matches at [end].
     */
    private fun lastIndexIn(s: String, sub: String, start: Int, end: Int): Int {
        if (sub.isEmpty()) return end
        var found = -1
        var i = start
        while (true) {
            val j = Str.indexOf(s, sub, i, end)
            if (j < 0) return found
            found = j
            i = j + 1
        }
    }

    /**
     * A string predicate as CPython writes them: false for the empty string,
     * else true when every code point satisfies [pred].
     */
    private inline fun allCodePoints(s: String, pred: (Int) -> Boolean): Boolean {
        if (s.isEmpty()) return false
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (!pred(cp)) return false
            i += Character.charCount(cp)
        }
        return true
    }

    /**
     * `strip`/`lstrip`/`rstrip`: whitespace ([Str.isSpace]) when [chars] is
     * null, else membership per *code point*, so `"😁".strip("😀")` doesn't
     * shear the high surrogate the two emoji share the way a char-set trim
     * would.
     */
    private fun cpStrip(s: String, chars: String?, left: Boolean, right: Boolean): String {
        val set = chars?.let { Str.codePoints(it).toHashSet() }
        val cps = Str.codePoints(s)
        fun strips(c: String) = if (set == null) Str.isSpace(c.codePointAt(0)) else c in set
        var a = 0
        var b = cps.size
        if (left) while (a < b && strips(cps[a])) a++
        if (right) while (b > a && strips(cps[b - 1])) b--
        return Str.sub(s, a, b)
    }

    /** `strip`, `lstrip` and `rstrip`, which differ only in the ends they trim. */
    private fun stripMethod(name: String, left: Boolean, right: Boolean): Impl = { recv, args, kwargs, _ ->
        positional(name, 0, 1, args, kwargs)
        val chars = args.getOrNull(0)
        if (chars != null && chars !is String) throw TypeError("$name arg must be None or str")
        cpStrip(asStr(recv), chars as String?, left, right)
    }

    /** `startswith` / `endswith` accept one str or a tuple of them. */
    private fun affixCandidates(v: Any?, method: String): List<String> = when (v) {
        is String -> listOf(v)
        is BoaTuple -> v.items.map {
            it as? String ?: throw TypeError(
                "tuple for $method must only contain str, not ${Py.typeName(it)}"
            )
        }
        else -> throw TypeError(
            "$method first arg must be str or a tuple of str, not ${Py.typeName(v)}"
        )
    }

    /**
     * `split` and `rsplit` (keywords `sep` and `maxsplit`, as in CPython).
     * With no separator, runs of whitespace separate and the ends produce no
     * empty fields, so `''.split()` is `[]` where `''.split(',')` is `['']`;
     * `maxsplit` counts the splits made, from the left or the right.
     */
    private fun splitMethod(name: String, fromRight: Boolean): Impl = { recv, args, kwargs, _ ->
        clinicCount(name, 2, args, kwargs)
        val p = Args(name, listOf("sep", "maxsplit"), 0, args, kwargs)
        val s = asStr(recv)
        val sep = p["sep"]
        val maxsplit = if (p.has("maxsplit")) asIndex(p["maxsplit"]).let {
            if (it.bitLength() > 31) (if (it.signum() < 0) -1 else Int.MAX_VALUE) else it.toInt()
        } else -1
        val cps = Str.codePoints(s)
        val out = ArrayList<Any?>()
        if (sep == null) {
            fun space(k: Int) = Str.isSpace(cps[k].codePointAt(0))
            fun join(a: Int, b: Int) = cps.subList(a, b).joinToString("")
            var splits = 0
            if (!fromRight) {
                var i = 0
                while (i < cps.size) {
                    while (i < cps.size && space(i)) i++
                    if (i >= cps.size) break
                    // The rest, leading whitespace skipped and trailing kept, as in CPython.
                    if (maxsplit >= 0 && splits >= maxsplit) {
                        out.add(join(i, cps.size))
                        break
                    }
                    val start = i
                    while (i < cps.size && !space(i)) i++
                    out.add(join(start, i))
                    splits++
                }
            } else {
                var i = cps.size
                while (i > 0) {
                    while (i > 0 && space(i - 1)) i--
                    if (i <= 0) break
                    if (maxsplit >= 0 && splits >= maxsplit) {
                        out.add(join(0, i))
                        break
                    }
                    val end = i
                    while (i > 0 && !space(i - 1)) i--
                    out.add(join(i, end))
                    splits++
                }
                out.reverse()
            }
        } else {
            val d = requireStr(sep, "must be str or None")
            if (d.isEmpty()) throw ValueError("empty separator")
            val dLen = Str.len(d)
            val sLen = Str.len(s)
            var splits = 0
            if (!fromRight) {
                var i = 0
                while (maxsplit < 0 || splits < maxsplit) {
                    val j = Str.indexOf(s, d, i, sLen)
                    if (j < 0) break
                    out.add(Str.sub(s, i, j))
                    i = j + dLen
                    splits++
                }
                out.add(Str.sub(s, i, sLen))
            } else {
                var end = sLen
                while (maxsplit < 0 || splits < maxsplit) {
                    val j = lastIndexIn(s, d, 0, end)
                    if (j < 0) break
                    out.add(Str.sub(s, j + dLen, end))
                    end = j
                    splits++
                }
                out.add(Str.sub(s, 0, end))
                out.reverse()
            }
        }
        out
    }

    /** `partition` and `rpartition`: a 3-tuple around the first or last [sep]. */
    private fun partitionMethod(name: String, fromRight: Boolean): Impl = { recv, args, kwargs, _ ->
        exactlyOne("str.$name", args, kwargs)
        val s = asStr(recv)
        val sep = requireStr(args[0], "must be str")
        if (sep.isEmpty()) throw ValueError("empty separator")
        val len = Str.len(s)
        val j = if (fromRight) lastIndexIn(s, sep, 0, len) else Str.indexOf(s, sep, 0, len)
        when {
            j >= 0 -> BoaTuple(listOf(Str.sub(s, 0, j), sep, Str.sub(s, j + Str.len(sep), len)))
            fromRight -> BoaTuple(listOf("", "", s))
            else -> BoaTuple(listOf(s, "", ""))
        }
    }

    /** `find`, `index`, `rfind` and `rindex`. */
    private fun findMethod(name: String, fromRight: Boolean, raises: Boolean): Impl = { recv, args, kwargs, _ ->
        findArity(name, args, kwargs)
        val s = asStr(recv)
        val sub = requireStr(args[0], "must be str")
        val (start, end, inRange) = cpBounds(s, args, 1)
        val idx = when {
            !inRange -> -1
            fromRight -> lastIndexIn(s, sub, start, end)
            else -> Str.indexOf(s, sub, start, end)
        }
        if (idx < 0 && raises) throw ValueError("substring not found")
        BigInteger.valueOf(idx.toLong())
    }

    /** A predicate method: no arguments, [test] on the whole string. */
    private fun predicate(name: String, test: (String) -> Boolean): Impl = { recv, args, kwargs, _ ->
        noArgs("str.$name", args, kwargs)
        test(asStr(recv))
    }

    /** A case method: no arguments, [map] on the whole string. */
    private fun caseMethod(name: String, map: (String) -> String): Impl = { recv, args, kwargs, _ ->
        noArgs("str.$name", args, kwargs)
        map(asStr(recv))
    }

    /**
     * `str.islower` / `str.isupper`: no code point of the other case (or
     * titlecase), and at least one of this case.
     */
    private fun caseCheck(s: String, lower: Boolean): Boolean {
        var cased = false
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val mine = if (lower) Character.isLowerCase(cp) else Character.isUpperCase(cp)
            val other = if (lower) Character.isUpperCase(cp) else Character.isLowerCase(cp)
            if (other || Character.isTitleCase(cp)) return false
            if (mine) cased = true
            i += Character.charCount(cp)
        }
        return cased
    }

    /**
     * `str.istitle`: every uppercase or titlecase code point follows an
     * uncased one, every lowercase one follows a cased one, and there is at
     * least one cased code point.
     */
    private fun isTitle(s: String): Boolean {
        var cased = false
        var previousCased = false
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (Character.isUpperCase(cp) || Character.isTitleCase(cp)) {
                if (previousCased) return false
                previousCased = true
                cased = true
            } else if (Character.isLowerCase(cp)) {
                if (!previousCased) return false
                previousCased = true
                cased = true
            } else previousCased = false
            i += Character.charCount(cp)
        }
        return cased
    }

    /** `str.isidentifier`: `_` or ID_Start, then ID_Continue (see [Str.isIdentifierStart]). */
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

    /**
     * `str.translate(table)`: each code point is looked up as `table[ord(c)]`;
     * a missing entry (KeyError or IndexError) keeps it, None drops it, a str
     * replaces it and an int is a code point.
     */
    private fun translate(s: String, table: Any?): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            val mapped = try {
                Ops.getItem(table, BigInteger.valueOf(cp.toLong()))
            } catch (e: KeyError) {
                sb.appendCodePoint(cp); continue
            } catch (e: IndexError) {
                sb.appendCodePoint(cp); continue
            }
            when (mapped) {
                null -> {}
                is String -> sb.append(mapped)
                is Boolean, is BigInteger -> {
                    val n = Py.asBigInt(mapped)!!
                    if (n.signum() < 0 || n > BigInteger.valueOf(0x10FFFF))
                        throw ValueError("character mapping must be in range(0x110000)")
                    sb.appendCodePoint(n.toInt())
                }
                else -> throw TypeError("character mapping must return integer, None or str")
            }
        }
        return sb.toString()
    }

    /**
     * `str.maketrans(x[, y[, z]])`, a static method: reached as
     * `str.maketrans` and `''.maketrans` alike ([getAttr]), the receiver
     * ignored. One argument is a dict whose one-character str keys become
     * code points; two equal-length strs map code point to code point; a
     * third str lists code points to delete.
     */
    private val MAKETRANS: Impl = { _, args, kwargs, _ ->
        positional("maketrans", 1, 3, args, kwargs)
        if (args.size > 1 && args[1] !is String) throw TypeError("maketrans() argument 2 must be str, not ${Py.typeName(args[1])}")
        if (args.size > 2 && args[2] !is String) throw TypeError("maketrans() argument 3 must be str, not ${Py.typeName(args[2])}")
        val out = BoaDict()
        if (args.size == 1) {
            val d = args[0] as? BoaDict
                ?: throw TypeError("if you give only one argument to maketrans it must be a dict")
            for ((k, v) in d.entries()) when (k) {
                is String -> {
                    if (Str.len(k) != 1) throw ValueError("string keys in translate table must be of length 1")
                    out.setItem(BigInteger.valueOf(k.codePointAt(0).toLong()), v)
                }
                is Boolean, is BigInteger -> out.setItem(k, v)
                else -> throw TypeError("keys in translate table must be strings or integers")
            }
        } else {
            val x = args[0] as? String
                ?: throw TypeError("first maketrans argument must be a string if there is a second argument")
            val xs = Str.cpArray(x)
            val ys = Str.cpArray(args[1] as String)
            if (xs.size != ys.size) throw ValueError("the first two maketrans arguments must have equal length")
            for (k in xs.indices) out.setItem(BigInteger.valueOf(xs[k].toLong()), BigInteger.valueOf(ys[k].toLong()))
            if (args.size > 2) for (cp in Str.cpArray(args[2] as String)) out.setItem(BigInteger.valueOf(cp.toLong()), null)
        }
        out
    }

    /** `str.maketrans` as CPython shows it: a method of the `str` type object. */
    private fun maketrans(): BoaBoundMethod = BoaBoundMethod("maketrans", "type", Builtins.STR, MAKETRANS)

    /**
     * String methods: all of CPython 3.12's public `str` methods, with its
     * results per *code point* ([Str]: lengths, widths, offsets and fill
     * characters count code points, so astral characters pad and split
     * whole) and its error messages, arity wording included (CPython mixes
     * `find() takes at least 1 argument (0 given)`, `center expected at
     * least 1 argument, got 0` and `str.zfill() takes exactly one argument
     * (0 given)`, method by method).
     *
     * Keyword arguments are taken where CPython takes them (`split`,
     * `rsplit`, `splitlines`, `expandtabs`, `encode`, `format`) and refused
     * elsewhere with CPython's `str.x() takes no keyword arguments`.
     * Unicode properties are Java's, which agree with CPython 3.12's; see
     * [Str] for the one documented deviation (`isidentifier` on 24 rare code
     * points).
     */
    private val strMethods: Map<String, Impl> = linkedMapOf(

        // ── encoding ────────────────────────────────────────────────────
        "encode" to { recv, args, kwargs, _ ->
            val p = Args("encode", listOf("encoding", "errors"), 0, args, kwargs,
                mapOf("encoding" to "utf-8", "errors" to "strict"))
            BoaBytes(Codecs.encode(asStr(recv), p.str("encoding") ?: "utf-8", p.str("errors") ?: "strict"))
        },

        // ── case ────────────────────────────────────────────────────────
        "upper" to caseMethod("upper", Str::upper),
        "lower" to caseMethod("lower", Str::lower),
        "casefold" to caseMethod("casefold", Str::casefold),
        "swapcase" to caseMethod("swapcase", Str::swapcase),
        "capitalize" to caseMethod("capitalize", Str::capitalize),
        "title" to caseMethod("title", Str::title),

        // ── trimming and affixes ────────────────────────────────────────
        "strip" to stripMethod("strip", left = true, right = true),
        "lstrip" to stripMethod("lstrip", left = true, right = false),
        "rstrip" to stripMethod("rstrip", left = false, right = true),
        "removeprefix" to { recv, args, kwargs, _ ->
            exactlyOne("str.removeprefix", args, kwargs)
            val s = asStr(recv)
            val p = clinicStr(args[0], "removeprefix() argument")
            if (p.isNotEmpty() && Str.len(s) >= Str.len(p) && Str.sub(s, 0, Str.len(p)) == p)
                Str.sub(s, Str.len(p), Str.len(s)) else s
        },
        "removesuffix" to { recv, args, kwargs, _ ->
            exactlyOne("str.removesuffix", args, kwargs)
            val s = asStr(recv)
            val p = clinicStr(args[0], "removesuffix() argument")
            val len = Str.len(s)
            val pLen = Str.len(p)
            if (p.isNotEmpty() && len >= pLen && Str.sub(s, len - pLen, len) == p) Str.sub(s, 0, len - pLen) else s
        },

        // ── splitting and joining ───────────────────────────────────────
        "split" to splitMethod("split", fromRight = false),
        "rsplit" to splitMethod("rsplit", fromRight = true),
        "splitlines" to { recv, args, kwargs, _ ->
            clinicCount("splitlines", 1, args, kwargs)
            val keepEnds = Py.truthy(Args("splitlines", listOf("keepends"), 0, args, kwargs)["keepends"] ?: false)
            // Every line boundary CPython knows, with \r\n as one.
            val s = asStr(recv)
            val out = ArrayList<Any?>()
            var i = 0
            var lineStart = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                if (Str.isLineBreak(cp)) {
                    val breakLen = if (cp == 0x0D && i + 1 < s.length && s[i + 1] == '\n') 2 else 1
                    out.add(if (keepEnds) s.substring(lineStart, i + breakLen) else s.substring(lineStart, i))
                    i += breakLen
                    lineStart = i
                } else i += Character.charCount(cp)
            }
            // A trailing line break produces no final empty line.
            if (lineStart < s.length) out.add(s.substring(lineStart))
            out
        },
        "partition" to partitionMethod("partition", fromRight = false),
        "rpartition" to partitionMethod("rpartition", fromRight = true),
        "join" to { recv, args, kwargs, _ ->
            exactlyOne("str.join", args, kwargs)
            val sep = asStr(recv)
            val items = iterate(args[0])
            val sb = StringBuilder()
            for ((i, item0) in items.withIndex()) {
                // A str subclass (a StrEnum member) joins as its text.
                val item = BuiltinBases.unwrap(item0)
                if (item !is String) throw TypeError(
                    "sequence item $i: expected str instance, ${Py.typeName(item0)} found"
                )
                if (i > 0) sb.append(sep)
                sb.append(item)
            }
            sb.toString()
        },

        // ── searching and replacing ─────────────────────────────────────
        "replace" to { recv, args, kwargs, _ ->
            positional("replace", 2, 3, args, kwargs)
            val s = asStr(recv)
            val old = clinicStr(args[0], "replace() argument 1")
            val new = clinicStr(args[1], "replace() argument 2")
            val count = if (args.size > 2) asIndex(args[2]).let {
                if (it.bitLength() > 31) (if (it.signum() < 0) -1 else Int.MAX_VALUE) else it.toInt()
            } else -1

            // One code-point loop for both the counted and uncounted
            // forms (negative count means replace all, as in CPython). An
            // empty pattern matches before every code point and at the end:
            // "a😀b".replace("", "-") is "-a-😀-b-",
            // never a split surrogate pair.
            val sLen = Str.len(s)
            val sb = StringBuilder()
            var done = 0
            if (old.isEmpty()) {
                var i = 0
                while (i < sLen) {
                    if (count < 0 || done < count) { sb.append(new); done++ }
                    sb.append(Str.at(s, i))
                    i++
                }
                if (count < 0 || done < count) sb.append(new)
                sb.toString()
            } else {
                val oldLen = Str.len(old)
                var i = 0
                while (count < 0 || done < count) {
                    val j = Str.indexOf(s, old, i, sLen)
                    if (j < 0) break
                    sb.append(Str.sub(s, i, j)).append(new)
                    i = j + oldLen
                    done++
                }
                sb.append(Str.sub(s, i, sLen))
                sb.toString()
            }
        },
        "find" to findMethod("find", fromRight = false, raises = false),
        "index" to findMethod("index", fromRight = false, raises = true),
        "rfind" to findMethod("rfind", fromRight = true, raises = false),
        "rindex" to findMethod("rindex", fromRight = true, raises = true),
        "count" to { recv, args, kwargs, _ ->
            findArity("count", args, kwargs)
            val s = asStr(recv)
            val sub = requireStr(args[0], "must be str")
            val (start, end, inRange) = cpBounds(s, args, 1)
            BigInteger.valueOf((if (!inRange) 0 else countIn(s, sub, start, end)).toLong())
        },
        "startswith" to { recv, args, kwargs, _ ->
            findArity("startswith", args, kwargs)
            val s = asStr(recv)
            val candidates = affixCandidates(args[0], "startswith")
            val (start, end, inRange) = cpBounds(s, args, 1)
            // Str.sub equality, not char startsWith: a candidate ending in a
            // lone high surrogate must not "match" the first half of a pair.
            inRange && candidates.any { p ->
                val pLen = Str.len(p)
                start + pLen <= end && Str.sub(s, start, start + pLen) == p
            }
        },
        "endswith" to { recv, args, kwargs, _ ->
            findArity("endswith", args, kwargs)
            val s = asStr(recv)
            val candidates = affixCandidates(args[0], "endswith")
            val (start, end, inRange) = cpBounds(s, args, 1)
            inRange && candidates.any { p ->
                val pLen = Str.len(p)
                end - pLen >= start && Str.sub(s, end - pLen, end) == p
            }
        },
        "translate" to { recv, args, kwargs, _ ->
            exactlyOne("str.translate", args, kwargs)
            translate(asStr(recv), args[0])
        },
        "maketrans" to MAKETRANS,

        // ── predicates ──────────────────────────────────────────────────
        // False for the empty string, except isascii and isprintable.
        "isalpha" to predicate("isalpha") { s -> allCodePoints(s, Str::isAlpha) },
        "isalnum" to predicate("isalnum") { s -> allCodePoints(s, Str::isAlnum) },
        "isdecimal" to predicate("isdecimal") { s -> allCodePoints(s, Str::isDecimal) },
        "isdigit" to predicate("isdigit") { s -> allCodePoints(s, Str::isDigit) },
        "isnumeric" to predicate("isnumeric") { s -> allCodePoints(s, Str::isNumeric) },
        "isspace" to predicate("isspace") { s -> allCodePoints(s, Str::isSpace) },
        "isascii" to predicate("isascii") { s -> s.all { it.code < 0x80 } },
        "isprintable" to predicate("isprintable") { s -> s.isEmpty() || allCodePoints(s, Py::printable) },
        "isidentifier" to predicate("isidentifier", ::isIdentifier),
        "islower" to predicate("islower") { s -> caseCheck(s, lower = true) },
        "isupper" to predicate("isupper") { s -> caseCheck(s, lower = false) },
        "istitle" to predicate("istitle", ::isTitle),

        // ── padding and tabs ────────────────────────────────────────────
        "center" to { recv, args, kwargs, _ ->
            positional("center", 1, 2, args, kwargs)
            pad(asStr(recv), ssize(args[0]), fillChar(args), '^')
        },
        "ljust" to { recv, args, kwargs, _ ->
            positional("ljust", 1, 2, args, kwargs)
            pad(asStr(recv), ssize(args[0]), fillChar(args), '<')
        },
        "rjust" to { recv, args, kwargs, _ ->
            positional("rjust", 1, 2, args, kwargs)
            pad(asStr(recv), ssize(args[0]), fillChar(args), '>')
        },
        "zfill" to { recv, args, kwargs, _ ->
            exactlyOne("str.zfill", args, kwargs)
            val s = asStr(recv)
            val width = ssize(args[0])
            val len = Str.len(s)
            if (len >= width) s
            else {
                // A leading sign stays in front of the padding: "-7".zfill(4)
                // is "-007", not "00-7". Width is measured in code points.
                val sign = if (s.isNotEmpty() && (s[0] == '+' || s[0] == '-')) s.substring(0, 1) else ""
                sign + "0".repeat(width - len) + s.substring(sign.length)
            }
        },
        "expandtabs" to { recv, args, kwargs, _ ->
            clinicCount("expandtabs", 1, args, kwargs)
            val p = Args("expandtabs", listOf("tabsize"), 0, args, kwargs)
            val tabsize = if (p.has("tabsize")) ssize(p["tabsize"]) else 8
            // Columns count code points; only \n and \r start a new line.
            val s = asStr(recv)
            val sb = StringBuilder(s.length)
            var column = 0
            var i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                i += Character.charCount(cp)
                if (cp == '\t'.code) {
                    if (tabsize > 0) {
                        val n = tabsize - column % tabsize
                        for (k in 0 until n) sb.append(' ')
                        column += n
                    }
                } else {
                    sb.appendCodePoint(cp)
                    column++
                    if (cp == '\n'.code || cp == '\r'.code) column = 0
                }
            }
            sb.toString()
        },

        // ── formatting ──────────────────────────────────────────────────
        "format" to { recv, args, kwargs, _ -> StrFormat.format(asStr(recv), args, kwargs) },
        "format_map" to { recv, args, kwargs, _ ->
            exactlyOne("str.format_map", args, kwargs)
            StrFormat.formatMap(asStr(recv), args[0])
        }
    )

    /** The method names a builtin value answers to, for `dir()`. */
    fun publicNames(receiver: Any?): List<String> = tableFor(receiver)?.keys?.toList() ?: emptyList()

    /** The method table for a receiver, or null when its type has none (yet). */
    private fun tableFor(receiver: Any?): Map<String, Impl>? = when (receiver) {
        is BoaTuple -> tupleMethods
        is MutableList<*> -> listMethods
        is BoaDict -> dictMethods
        is BoaSet -> if (receiver.frozen) frozensetMethods else setMethods
        is String -> strMethods
        is BoaRange -> rangeMethods
        is io.kixi.uom.Quantity<*> -> quantityMethods
        is io.kixi.Measure -> measureMethods
        is Boolean, is BigInteger -> NumberMethods.INT
        is Double -> NumberMethods.FLOAT
        is BoaIterator -> iteratorMethods
        else -> null
    }

    /** A builtin iterator's own protocol: `it.__next__()` (heapq.merge binds it), `it.__iter__()`. */
    private val iteratorMethods: Map<String, Impl> = linkedMapOf(
        "__next__" to { recv, args, kwargs, _ ->
            noArgs("__next__", args, kwargs)
            val it = recv as BoaIterator
            if (it.hasNext()) it.next() else throw StopIteration()
        },
        "__iter__" to { recv, args, kwargs, _ -> noArgs("__iter__", args, kwargs); recv }
    )

    /** The method table of a builtin type's instances, for `str.upper` and its like. */
    private fun tableForType(t: BoaType): Map<String, Impl>? = when (t) {
        Builtins.STR -> strMethods
        Builtins.LIST -> listMethods
        Builtins.DICT -> dictMethods
        Builtins.SET -> setMethods
        Builtins.FROZENSET -> frozensetMethods
        Builtins.TUPLE -> tupleMethods
        Builtins.RANGE -> rangeMethods
        Builtins.INT, Builtins.BOOL -> NumberMethods.INT
        Builtins.FLOAT -> NumberMethods.FLOAT
        else -> null
    }

    /** `dict.fromkeys(iterable, value=None)`. */
    private val DICT_FROMKEYS = BoaCallable("fromkeys", 1, 2) { args ->
        val d = BoaDict()
        val value = if (args.size > 1) args[1] else null
        for (k in iterate(args[0])) d.setItem(k, value)
        d
    }

    /**
     * An attribute of a builtin type other than its name: a class method
     * (`dict.fromkeys`, `int.from_bytes`, `float.fromhex`), or a method read
     * from the type (`str.upper`), a [MethodDescriptor] that takes the
     * instance first. Null when the type has no such attribute.
     */
    private fun typeAttribute(t: BoaType, name: String): Any? {
        NumberMethods.classMethod(t, name)?.let { return it }
        if (t === Builtins.DICT && name == "fromkeys") return DICT_FROMKEYS
        val impl = tableForType(t)?.get(name)
            ?: builtinDunders[name]?.takeIf { typeHasDunder(t, name) }
            ?: return null
        // One descriptor per type and name, so `type(x).__repr__ is dict.__repr__` holds (pprint's dispatch).
        return descriptors.computeIfAbsent(Pair(t, name)) { MethodDescriptor(t, name, impl) }
    }

    private val descriptors = java.util.concurrent.ConcurrentHashMap<Pair<BoaType, String>, MethodDescriptor>()

    /** [dunderApplies] for a type rather than a value: the container protocol on container types, the rest on every type. */
    private fun typeHasDunder(t: BoaType, name: String): Boolean {
        val container = t === Builtins.STR || t === Builtins.LIST || t === Builtins.TUPLE || t === Builtins.DICT ||
                t === Builtins.SET || t === Builtins.FROZENSET || t === Builtins.RANGE || t === Builtins.BYTES
        val mutable = t === Builtins.LIST || t === Builtins.DICT
        return when (name) {
            "__contains__", "__len__", "__iter__" -> container
            "__getitem__" -> container && t !== Builtins.SET && t !== Builtins.FROZENSET
            "__setitem__", "__delitem__" -> mutable
            else -> true
        }
    }

    /**
     * `q.to("mm")` / `m.to("°F")`: conversion with the target in a value, for
     * when it is held in a variable (`q as mm` takes a symbol). The data
     * attributes (`value`, `unit`, ...) are answered in [getAttr].
     */
    private fun unitTo(qual: String): Impl = { recv, args, kwargs, _ ->
        exactlyOne(qual, args, kwargs)
        val target = args[0] as? String
            ?: throw TypeError("$qual() argument must be str, not '${Py.typeName(args[0])}'")
        Quantities.convert(recv, target)
    }

    private val quantityMethods: Map<String, Impl> = linkedMapOf("to" to unitTo("Quantity.to"))

    private val measureMethods: Map<String, Impl> = linkedMapOf("to" to unitTo("Measure.to"))

    /**
     * Resolves `target.name`: instance and class receivers resolve through
     * the object model first; `range` data attributes come back as values;
     * everything else known is a fresh [BoaBoundMethod]. Misses raise
     * CPython's message (the 3.12 "Did you mean" suggestion is a traceback
     * *display* feature, absent from `str(e)`, so Boa correctly omits it).
     *
     * ## Instances and classes
     *
     * [ClassMachinery] reads them as CPython's `object.__getattribute__` and
     * `type.__getattribute__` do: the class's own `__getattribute__`, data
     * descriptors (a property, an object with `__set__`), the instance dict,
     * the class MRO (a function binds into a [BoaMethod] carrying its
     * *defining* class, so an inherited method reports `<bound method
     * Animal.speak of <Dog object ...>>`), then `__getattr__`. A class reads
     * the type's own attributes (`__name__`, `__mro__`, ...), its MRO (a
     * function comes back **unbound**, as in Python 3), then its
     * metaclass's attributes; misses use CPython's type-object shape:
     * `type object 'Person' has no attribute 'x'`.
     *
     * A built-in type (`int`, `str`, `float`, `type`) answers its special
     * methods (`int.__new__`, `type.__call__`) from the class standing for
     * it among a class's bases ([BuiltinBases]).
     *
     * ## Bound methods
     *
     * A [BoaMethod] delegates the read to its [BoaMethod.func], exactly as
     * CPython's method objects do, so `alice.greet.foo` raises `'function'
     * object has no attribute 'foo'` — CPython's message, byte-for-byte.
     * `__func__` and `__self__` are the only names a method answers for
     * itself; they wait on function attributes generally (`__name__`,
     * `__qualname__`, `__doc__`), which no receiver supports yet.
     */
    fun getAttr(receiver: Any?, name: String, pos: Int = -1): Any? {
        // The class's `__getattribute__`, descriptors and `__getattr__` (ClassMachinery).
        if (receiver is BoaInstance) return ClassMachinery.getInstanceAttr(receiver, name)
        if (receiver is BoaClass) return ClassMachinery.getClassAttr(receiver, name)
        if (receiver is BoaType && receiver !is PyObject) {
            // `int.__new__`, `type.__call__`, `str.__str__`: the methods of the
            // class standing for the type among a class's bases.
            BuiltinBases.classFor(receiver)?.let { base ->
                if (name == "__dict__") return BoaMappingProxy(base)
                // A tuple base's own methods take only its instances: `tuple.count` is the type's.
                if (base.dict.containsKey(name) && base.dict[name] !is NativeMethod) return when (val v = base.dict[name]) {
                    is BoaStaticMethod -> v.func
                    is BoaClassMethod -> v.bind(base)
                    else -> v
                }
            }
            when (name) {
                "__mro__" -> return BoaTuple(
                    if (receiver === Builtins.BOOL) listOf(receiver, Builtins.INT, BoaClass.OBJECT)
                    else listOf(receiver, BoaClass.OBJECT)
                )
                "__bases__" -> return BoaTuple(listOf(if (receiver === Builtins.BOOL) Builtins.INT else BoaClass.OBJECT))
                "__qualname__" -> if (receiver !is BoaTypeForm) return receiver.name
                "__module__" -> if (receiver !is BoaTypeForm) return "builtins"
            }
        }
        if (receiver is BoaType && name == "__name__") return receiver.name
        if (receiver === Builtins.BYTES && name == "fromhex") return BoaBytes.FROMHEX
        // A static method: `str.maketrans` and `''.maketrans` are the same.
        if ((receiver === Builtins.STR || receiver is String) && name == "maketrans") return maketrans()
        if (receiver is BoaType && receiver !is BoaClass) typeAttribute(receiver, name)?.let { return it }
        if (receiver === BoaPath.PATH_TYPE || receiver === BoaPath.POSIX_TYPE || receiver === BoaPath.WINDOWS_TYPE) {
            val a = BoaPath.classAttribute(name)
            if (a !== PyObject.NO_ATTR) return a
        }
        if (receiver is io.kixi.boa.BoaHostObject) return receiver.attribute(name)
        if (receiver is PyObject) {
            val a = receiver.attr(name)
            if (a !== PyObject.NO_ATTR) return a
            if (name == "__class__") return receiver.pyType
            throw AttributeError("'${receiver.pyType.name}' object has no attribute '$name'")
        }
        if (receiver is BoaModule) {
            // A crate's internal names (`_helper`) are its files' alone.
            if (receiver.isInternal(name)) throw AttributeError(
                "module '${receiver.name}' has no attribute '$name' visible outside it: it is internal to the crate"
            )
            if (receiver.attrs.containsKey(name)) return receiver.attrs[name]
            if (name == "__name__") return receiver.name
            throw AttributeError("module '${receiver.name}' has no attribute '$name'")
        }
        // `super().name`: the MRO of the receiver's class, from just after
        // the class `super` was called in, bound to the receiver.
        if (receiver is BoaSuper) {
            val mro = receiver.startClass.mro
            for (i in mro.indexOf(receiver.thisClass) + 1 until mro.size) {
                val cls = mro[i]
                if (cls.dict.containsKey(name)) {
                    val v = cls.dict[name]
                    val obj = receiver.obj
                    return when {
                        obj is BoaInstance && v is BoaProperty -> v.get(obj, name)
                        obj is BoaInstance -> bindTo(v, obj, cls)
                        // `super()` in a metaclass's method: `self` is a class, an instance of the metaclass.
                        obj is BoaClass && obj !== receiver.startClass -> ClassMachinery.bindToClass(v, obj, cls)
                        v is BoaStaticMethod -> v.func
                        v is BoaClassMethod && obj is BoaClass -> v.bind(obj)
                        else -> v
                    }
                }
            }
            throw AttributeError("'super' object has no attribute '$name'")
        }
        // A bound method proxies attribute *reads* to the function it wraps,
        // which is what makes `alice.greet.__name__` work in CPython and what
        // makes a miss report `'function' object has no attribute 'x'` rather
        // than naming the method. Delegating rather than duplicating means the
        // two can never disagree. When function attributes land, `__func__`
        // and `__self__` — the only names the method answers for itself — get
        // intercepted above this line. No recursion risk: [BoaFunction] has no
        // method table, so the delegate resolves or raises immediately.
        if (receiver is BoaMethod) return getAttr(receiver.func, name, pos)
        if (receiver is BoaFunction) return functionAttr(receiver, name)
        builtinCallableAttr(receiver, name).let { if (it !== PyObject.NO_ATTR) return it }
        NumberMethods.dataAttribute(receiver, name).let { if (it !== PyObject.NO_ATTR) return it }
        if (receiver is BoaRange) {
            when (name) {
                "start" -> return receiver.start
                "stop" -> return receiver.stop
                "step" -> return receiver.step
            }
        }
        if (Quantities.isUnitValue(receiver)) {
            val a = Quantities.attribute(receiver!!, name)
            if (a !== Quantities.NO_ATTRIBUTE) return a
        }
        // A type bag value's members (`seq.gc`, `seq.slice(1, 4)`).
        if (Bags.isValue(receiver)) {
            val m = Bags.member(receiver!!, name)
            if (m !== Bags.NO_MEMBER) return m
        }
        val impl = tableFor(receiver)?.get(name)
            ?: builtinDunders[name]?.takeIf { dunderApplies(receiver, name) }
            ?: if (name == "__class__") return Builtins.typeOf(receiver)
            else throw AttributeError(
                "'${Py.typeName(receiver)}' object has no attribute '$name'"
            )
        // A str method takes a str subclass (a StrEnum member) as the text it holds.
        if (receiver is String) return BoaBoundMethod(name, "str", receiver) { r, a, k, c ->
            impl(r, a.map { BuiltinBases.unwrap(it) }, k, c)
        }
        return BoaBoundMethod(name, Py.typeName(receiver), receiver, impl)
    }

    /** True when [receiver]'s type has the special method [name] in CPython: containers have the container protocol, every value the rest. */
    private fun dunderApplies(receiver: Any?, name: String): Boolean {
        val container = receiver is String || receiver is List<*> || receiver is BoaDict || receiver is BoaSet ||
                receiver is BoaRange || receiver is BoaBytes || receiver is BoaDictView
        val mutable = (receiver is MutableList<*> && receiver !is BoaTuple) || receiver is BoaDict
        return when (name) {
            "__contains__", "__len__", "__iter__" -> container
            "__getitem__" -> container && receiver !is BoaSet && receiver !is BoaDictView
            "__setitem__", "__delitem__" -> mutable
            else -> true
        }
    }

    /**
     * A builtin value's special methods read as attributes (`isjunk =
     * junk.__contains__`, `d.__getitem__`, `x.__eq__(y)`), each the
     * operation it names, as CPython's slot wrappers are.
     */
    private val builtinDunders: Map<String, Impl> = linkedMapOf(
        "__contains__" to { r, a, k, _ -> exactlyOne("__contains__", a, k); Ops.contains(r, a[0]) },
        "__getitem__" to { r, a, k, _ -> exactlyOne("__getitem__", a, k); Ops.getItem(r, a[0]) },
        "__setitem__" to { r, a, k, _ ->
            if (k.isNotEmpty() || a.size != 2) throw TypeError("expected 2 arguments, got ${a.size}")
            Ops.setItem(r, a[0], a[1]); null
        },
        "__delitem__" to { r, a, k, _ -> exactlyOne("__delitem__", a, k); Ops.delItem(r, a[0]); null },
        "__len__" to { r, a, k, call -> noArgs("__len__", a, k); call(Builtins.python["len"], listOf(r)) },
        "__iter__" to { r, a, k, call -> noArgs("__iter__", a, k); call(Builtins.python["iter"], listOf(r)) },
        "__repr__" to { r, a, k, _ -> noArgs("__repr__", a, k); Py.repr(r) },
        "__str__" to { r, a, k, _ -> noArgs("__str__", a, k); Py.str(r) },
        "__hash__" to { r, a, k, call -> noArgs("__hash__", a, k); call(Builtins.python["hash"], listOf(r)) },
        "__eq__" to { r, a, k, _ -> exactlyOne("__eq__", a, k); Py.eq(r, a[0]) },
        "__ne__" to { r, a, k, _ -> exactlyOne("__ne__", a, k); !Py.eq(r, a[0]) }
    )

    /**
     * A function's attributes: `__name__`, `__qualname__`, `__doc__`,
     * `__module__`, `__defaults__`, `__dict__`, and whatever a script set on
     * it, CPython's message for anything else.
     */
    private fun functionAttr(f: BoaFunction, name: String): Any? {
        if (f.attributes.contains(name)) return f.attributes.getOrNull(name)
        return when (name) {
            "__name__" -> f.name
            "__qualname__" -> f.qualname
            "__doc__" -> f.doc
            "__module__" -> f.closure.moduleVar("__name__") ?: "__main__"
            "__dict__" -> f.attributes
            "__annotations__" -> f.annotations ?: BoaDict().also { f.annotations = it }
            "__defaults__" -> {
                val values = f.def.params.filter { it.kind == ParamKind.POSITIONAL && f.defaults.containsKey(it.name) }
                    .map { f.defaults[it.name] }
                if (values.isEmpty()) null else BoaTuple(values)
            }
            else -> throw AttributeError("'function' object has no attribute '$name'")
        }
    }

    /**
     * A class attribute [v] read through an instance: a user function binds
     * into a [BoaMethod] reporting [owner]; a builtin function stored in a
     * built-in class (`BaseException.__init__`, `int.__add__`) binds as a
     * method descriptor, so `e.__init__('x')` and `super().__init__('x')`
     * pass the receiver; `object`'s and `type`'s own methods bind
     * ([BoaNative]); anything else is the value itself.
     */
    /** A builtin function's or bound builtin method's `__name__`, `__qualname__`, `__self__`, `__doc__`; NO_ATTR otherwise. */
    private fun builtinCallableAttr(v: Any?, name: String): Any? = when (v) {
        is BoaCallable -> when (name) {
            "__name__", "__qualname__" -> v.name
            "__self__" -> null
            "__doc__" -> null
            "__module__" -> "builtins"
            else -> PyObject.NO_ATTR
        }
        is BoaBoundMethod -> when (name) {
            "__name__" -> v.name
            "__qualname__" -> "${v.typeName}.${v.name}"
            "__self__" -> v.receiver
            "__doc__" -> null
            else -> PyObject.NO_ATTR
        }
        else -> PyObject.NO_ATTR
    }

    internal fun bindTo(v: Any?, receiver: BoaInstance, owner: BoaClass): Any? = when {
        v is BoaFunction -> BoaMethod(v, receiver, owner)
        v is BoaStaticMethod -> v.func
        v is BoaClassMethod -> v.bind(receiver.cls)
        v is BoaNative -> v.bind(receiver)
        v is PyInstanceBinding -> v.bindTo(receiver, receiver.cls.call ?: return v)
        v is BoaCallable && (Exceptions.isBuiltin(owner) || owner === BoaClass.OBJECT || owner.isBuiltinBase ||
                SpecialMethods.isObjectMethod(v)) ->
            BoaBoundMethod(v.name, receiver.cls.name, receiver) { r, args, kwargs, call ->
                v(listOf(r) + args, kwargs, call)
            }
        else -> v
    }

    /**
     * Attribute assignment: `obj.x = v`, `Person.limit = v`, and the
     * `setattr()` builtin.
     *
     * An instance write goes through the class's `__setattr__` when a script
     * defines one, else `object.__setattr__` ([ClassMachinery]): a data
     * descriptor's `__set__` (a property's setter), else the instance dict,
     * shadowing a class attribute rather than mutating it, exactly Python.
     * A class write goes through its metaclass's `__setattr__`, else lands
     * in the class dict, visible to every instance whose MRO includes it.
     * Everything else falls through to [builtinAttrError]'s builtin-receiver
     * errors, unchanged.
     *
     * The built-in classes (`object`, `type`, the exceptions, the built-in
     * bases; [ClassMachinery.isShared]) are guarded: they are JVM-wide
     * singletons shared by every interpreter, so a write to one would leak
     * state across scripts, across *runs* in an embedding host. CPython
     * forbids the same thing for its own reason (they are immutable types),
     * with the message used here, which CPython also uses for deletes
     * (oracle-pinned, 3.12.3).
     */
    fun setAttr(receiver: Any?, name: String, value: Any?) {
        when (receiver) {
            is BoaInstance -> ClassMachinery.setInstanceAttr(receiver, name, value)
            is BoaClass -> {
                if (ClassMachinery.isShared(receiver)) throw TypeError(
                    "cannot set '$name' attribute of immutable type '${receiver.name}'"
                )
                ClassMachinery.setClassAttr(receiver, name, value)
            }
            is BoaModule -> receiver.attrs[name] = value
            is BoaFunction -> when (name) {
                "__name__", "__qualname__" -> {
                    val s = value as? String ?: throw TypeError("$name must be set to a string object")
                    if (name == "__name__") receiver.name = s else receiver.qualname = s
                }
                "__dict__" -> {
                    val d = value as? BoaDict
                        ?: throw TypeError("__dict__ must be set to a dictionary, not a '${Py.typeName(value)}'")
                    receiver.attributes.clear()
                    for ((k, v) in d.entries()) receiver.attributes.setItem(k, v)
                }
                else -> receiver.attributes.setItem(name, value)
            }
            is PyObject -> if (!receiver.pySetAttr(name, value)) builtinAttrError(receiver, name)
            else -> builtinAttrError(receiver, name)
        }
    }

    /**
     * Attribute deletion: `del obj.x` and the `delattr()` builtin.
     *
     * `containsKey` before `remove`, because `remove`'s null return cannot
     * distinguish a missing key from a stored `None`.
     *
     * An instance's class's `__delattr__` decides when a script defines one,
     * else `object.__delattr__` ([ClassMachinery]): a data descriptor's
     * `__delete__` (a property's deleter), else the instance dict; deleting
     * an inherited attribute through an instance raises, as in CPython. A
     * class's metaclass's `__delattr__` decides for it. Builtin receivers fall through to [builtinAttrError], whose
     * messages CPython reuses for deletion byte-for-byte (`del [].append` →
     * `is read-only`, `del r.start` → `readonly attribute`).
     */
    fun delAttr(receiver: Any?, name: String) {
        when (receiver) {
            is BoaInstance -> ClassMachinery.delInstanceAttr(receiver, name)
            is BoaClass -> {
                if (ClassMachinery.isShared(receiver)) throw TypeError(
                    // CPython's wording for deletes too (one setattro slot), pinned 3.12.3.
                    "cannot set '$name' attribute of immutable type '${receiver.name}'"
                )
                ClassMachinery.delClassAttr(receiver, name)
            }
            is BoaModule -> {
                if (!receiver.attrs.containsKey(name)) throw AttributeError(
                    "module '${receiver.name}' has no attribute '$name'"
                )
                receiver.attrs.remove(name)
            }
            is BoaFunction -> {
                if (!receiver.attributes.contains(name)) throw AttributeError(
                    "'function' object has no attribute '$name'"
                )
                receiver.attributes.delItem(name)
            }
            else -> builtinAttrError(receiver, name)
        }
    }

    /**
     * Assignment/deletion on a receiver with no writable namespace — always an
     * error: known method names are read-only, unknown names don't exist. The
     * shared fallthrough for [setAttr] and [delAttr]; CPython reuses these
     * messages for deletion byte-for-byte.
     *
     * Named for the builtin receivers that dominate it, but a [BoaMethod]
     * lands here too — `alice.greet.x = 1` gives CPython's exact `'method'
     * object has no attribute 'x'`, since `Py.typeName` names it `method`.
     * Note the asymmetry is CPython's, not Boa's: reads proxy to the function
     * (see [getAttr]) while writes report the method.
     */
    private fun builtinAttrError(receiver: Any?, name: String): Nothing {
        // range's start/stop/step are getset descriptors — CPython's message
        // for those is the bare "readonly attribute", unlike method slots.
        if (receiver is BoaRange && name in RANGE_ATTRS)
            throw AttributeError("readonly attribute")
        val typeName = Py.typeName(receiver)
        if (tableFor(receiver)?.containsKey(name) == true || Quantities.isDataAttribute(receiver, name) ||
            (Bags.isValue(receiver) && io.kixi.types.TypeBags.member(receiver!!, name) != null))
            throw AttributeError("'$typeName' object attribute '$name' is read-only")
        throw AttributeError("'$typeName' object has no attribute '$name'")
    }

    private val RANGE_ATTRS = setOf("start", "stop", "step")
}