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
 * C5 — a real deviation, not an oversight), and the `__getattr__` /
 * `__setattr__` hooks (C6).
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

    private fun asIndex(v: Any?): BigInteger = Py.asBigInt(v)
        ?: throw TypeError("'${Py.typeName(v)}' object cannot be interpreted as an integer")

    /** `list.index` start/stop use CPython's slice-index conversion error. */
    private fun asSliceIndex(v: Any?): BigInteger = Py.asBigInt(v)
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
            val i = list.indexOfFirst { Py.eq(it, args[0]) }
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
            BigInteger.valueOf(asList(recv).count { Py.eq(it, args[0]) }.toLong())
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
            if (Py.eq(items[i], args[0])) return BigInteger.valueOf(i.toLong())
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
            BigInteger.valueOf((recv as BoaTuple).items.count { Py.eq(it, args[0]) }.toLong())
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
                var i = 0
                for (elem in Py.iterator(source)) mergePair(d, elem, i++)
            }
        }
    }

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

    /** The method table for a receiver, or null when its type has none (yet). */
    // ── str ─────────────────────────────────────────────────────────────────

    private fun asStr(recv: Any?): String = recv as String

    /**
     * CPython's arity shape for str methods with optional arguments:
     * `str.replace() takes at least 2 arguments (1 given)` /
     * `str.strip() takes at most 1 argument (2 given)`.
     */
    private fun strArity(
        qual: String, min: Int, max: Int,
        args: List<Any?>, kwargs: Map<String, Any?>
    ) {
        if (kwargs.isNotEmpty()) throw TypeError("$qual() takes no keyword arguments")
        if (args.size < min) throw TypeError(
            "$qual() takes at least $min argument${if (min == 1) "" else "s"} (${args.size} given)"
        )
        if (args.size > max) throw TypeError(
            "$qual() takes at most $max argument${if (max == 1) "" else "s"} (${args.size} given)"
        )
    }

    private fun requireStr(v: Any?, message: String): String =
        v as? String ?: throw TypeError("$message, not ${Py.typeName(v)}")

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

    /** True when every code point of [s] satisfies [pred]. */
    private inline fun allCodePoints(s: String, pred: (Int) -> Boolean): Boolean {
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (!pred(cp)) return false
            i += Character.charCount(cp)
        }
        return true
    }

    /**
     * `strip`/`lstrip`/`rstrip` with an explicit chars argument — membership
     * per *code point*, so `"😁".strip("😀")` doesn't shear the high
     * surrogate the two emoji share the way a char-set trim would.
     */
    private fun cpStrip(s: String, chars: String, left: Boolean, right: Boolean): String {
        val set = Str.codePoints(chars).toHashSet()
        val cps = Str.codePoints(s)
        var a = 0
        var b = cps.size
        if (left) while (a < b && cps[a] in set) a++
        if (right) while (b > a && cps[b - 1] in set) b--
        return Str.sub(s, a, b)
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
     * String methods.
     *
     * Kotlin's string API disagrees with Python's on nearly every one of these,
     * so almost nothing delegates directly: `split` with no separator collapses
     * whitespace runs and drops the outer empties, `strip(chars)` removes any
     * character in a set rather than a prefix, `join` takes the separator as
     * its receiver, and the search methods return Boa ints (`BigInteger`), not
     * Kotlin `Int`.
     *
     * Deferred, and raising `has no attribute` meanwhile: `format` (a
     * formatting mini-language, and f-strings are absent too), `encode` (needs
     * a bytes type), and the `is*` predicates beyond the three below.
     *
     * Keyword arguments are rejected throughout. CPython accepts them for a
     * few of these (`split(sep=..., maxsplit=...)`); positional-only is the
     * documented deviation.
     */
    private val strMethods: Map<String, Impl> = linkedMapOf(

        // ── encoding ────────────────────────────────────────────────────
        "encode" to { recv, args, kwargs, _ ->
            val p = Args("encode", listOf("encoding", "errors"), 0, args, kwargs,
                mapOf("encoding" to "utf-8", "errors" to "strict"))
            BoaBytes(Codecs.encode(asStr(recv), p.str("encoding") ?: "utf-8", p.str("errors") ?: "strict"))
        },

        // ── case ────────────────────────────────────────────────────────
        "upper" to { recv, args, kwargs, _ ->
            noArgs("str.upper", args, kwargs)
            asStr(recv).uppercase()
        },
        "lower" to { recv, args, kwargs, _ ->
            noArgs("str.lower", args, kwargs)
            asStr(recv).lowercase()
        },
        "capitalize" to { recv, args, kwargs, _ ->
            noArgs("str.capitalize", args, kwargs)
            val s = asStr(recv)
            if (s.isEmpty()) s
            else {
                // First *code point* titlecased (CPython 3.8+: 'ǆon' →
                // 'ǅon', not 'Ǆon'), remainder lowercased. Char-wise
                // uppercasing broke both the titlecase rule and astral
                // cased letters ('𐐨bc' → '𐐀bc').
                val first = s.codePointAt(0)
                String(Character.toChars(Character.toTitleCase(first))) +
                        s.substring(Character.charCount(first)).lowercase()
            }
        },
        "title" to { recv, args, kwargs, _ ->
            noArgs("str.title", args, kwargs)
            // A character is title-cased when the one before it is not a
            // letter, which is CPython's rule using "cased" characters —
            // walked per code point so astral cased letters case correctly.
            val sb = StringBuilder()
            var prevIsLetter = false
            val s = asStr(recv)
            var i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                sb.appendCodePoint(
                    if (prevIsLetter) Character.toLowerCase(cp) else Character.toTitleCase(cp)
                )
                prevIsLetter = Character.isLetter(cp)
                i += Character.charCount(cp)
            }
            sb.toString()
        },

        // ── trimming ────────────────────────────────────────────────────
        "strip" to { recv, args, kwargs, _ ->
            strArity("str.strip", 0, 1, args, kwargs)
            val s = asStr(recv)
            val chars = args.getOrNull(0)
            if (chars == null) s.trim()
            else {
                val set = requireStr(chars, "strip arg must be None or str")
                cpStrip(s, set, left = true, right = true)
            }
        },
        "lstrip" to { recv, args, kwargs, _ ->
            strArity("str.lstrip", 0, 1, args, kwargs)
            val s = asStr(recv)
            val chars = args.getOrNull(0)
            if (chars == null) s.trimStart()
            else {
                val set = requireStr(chars, "lstrip arg must be None or str")
                cpStrip(s, set, left = true, right = false)
            }
        },
        "rstrip" to { recv, args, kwargs, _ ->
            strArity("str.rstrip", 0, 1, args, kwargs)
            val s = asStr(recv)
            val chars = args.getOrNull(0)
            if (chars == null) s.trimEnd()
            else {
                val set = requireStr(chars, "rstrip arg must be None or str")
                cpStrip(s, set, left = false, right = true)
            }
        },

        // ── splitting and joining ───────────────────────────────────────
        "split" to { recv, args, kwargs, _ ->
            strArity("str.split", 0, 2, args, kwargs)
            val s = asStr(recv)
            val sep = args.getOrNull(0)
            val maxsplit = if (args.size > 1) asIndex(args[1]).toInt() else -1
            val out = ArrayList<Any?>()

            if (sep == null) {
                // Whitespace mode: runs of whitespace are one separator, and
                // leading and trailing whitespace produce no empty fields. So
                // "".split() is [] where "".split(" ") is [""].
                var i = 0
                var splits = 0
                while (i < s.length) {
                    while (i < s.length && s[i].isWhitespace()) i++
                    if (i >= s.length) break
                    if (maxsplit >= 0 && splits >= maxsplit) {
                        out.add(s.substring(i))
                        break
                    }
                    val start = i
                    while (i < s.length && !s[i].isWhitespace()) i++
                    out.add(s.substring(start, i))
                    splits++
                }
            } else {
                val d = requireStr(sep, "must be str or None")
                if (d.isEmpty()) throw ValueError("empty separator")
                // Str.indexOf rather than Kotlin split: separators found at
                // code-point boundaries only, and maxsplit counts splits
                // performed, per CPython.
                val dLen = Str.len(d)
                val sLen = Str.len(s)
                var i = 0
                var splits = 0
                while (maxsplit < 0 || splits < maxsplit) {
                    val j = Str.indexOf(s, d, i, sLen)
                    if (j < 0) break
                    out.add(Str.sub(s, i, j))
                    i = j + dLen
                    splits++
                }
                out.add(Str.sub(s, i, sLen))
            }
            out
        },
        "splitlines" to { recv, args, kwargs, _ ->
            strArity("str.splitlines", 0, 1, args, kwargs)
            val s = asStr(recv)
            val keepEnds = args.getOrNull(0)?.let { Py.truthy(it) } ?: false
            val out = ArrayList<Any?>()
            var i = 0
            var lineStart = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\n' || c == '\r') {
                    val breakLen = if (c == '\r' && i + 1 < s.length && s[i + 1] == '\n') 2 else 1
                    out.add(
                        if (keepEnds) s.substring(lineStart, i + breakLen)
                        else s.substring(lineStart, i)
                    )
                    i += breakLen
                    lineStart = i
                } else i++
            }
            // A trailing line break produces no final empty line.
            if (lineStart < s.length) out.add(s.substring(lineStart))
            out
        },
        "join" to { recv, args, kwargs, _ ->
            exactlyOne("str.join", args, kwargs)
            val sep = asStr(recv)
            val items = iterate(args[0])
            val sb = StringBuilder()
            for ((i, item) in items.withIndex()) {
                if (item !is String) throw TypeError(
                    "sequence item $i: expected str instance, ${Py.typeName(item)} found"
                )
                if (i > 0) sb.append(sep)
                sb.append(item)
            }
            sb.toString()
        },

        // ── searching and replacing ─────────────────────────────────────
        "replace" to { recv, args, kwargs, _ ->
            strArity("str.replace", 2, 3, args, kwargs)
            val s = asStr(recv)
            val old = requireStr(args[0], "replace() argument 1 must be str")
            val new = requireStr(args[1], "replace() argument 2 must be str")
            val count = if (args.size > 2) asIndex(args[2]).toInt() else -1

            // One code-point loop for both the counted and uncounted
            // forms (negative count means replace all, as in CPython). An
            // empty pattern matches before every code point and at the end:
            // "a\uD83D\uDE00b".replace("", "-") is "-a-\uD83D\uDE00-b-",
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
        "find" to { recv, args, kwargs, _ ->
            strArity("str.find", 1, 3, args, kwargs)
            val s = asStr(recv)
            val sub = requireStr(args[0], "must be str")
            val (start, end, inRange) = cpBounds(s, args, 1)
            val idx = if (!inRange) -1 else Str.indexOf(s, sub, start, end)
            BigInteger.valueOf(idx.toLong())
        },
        "index" to { recv, args, kwargs, _ ->
            strArity("str.index", 1, 3, args, kwargs)
            val s = asStr(recv)
            val sub = requireStr(args[0], "must be str")
            val (start, end, inRange) = cpBounds(s, args, 1)
            val idx = if (!inRange) -1 else Str.indexOf(s, sub, start, end)
            if (idx < 0) throw ValueError("substring not found")
            BigInteger.valueOf(idx.toLong())
        },
        "count" to { recv, args, kwargs, _ ->
            strArity("str.count", 1, 3, args, kwargs)
            val s = asStr(recv)
            val sub = requireStr(args[0], "must be str")
            val (start, end, inRange) = cpBounds(s, args, 1)
            BigInteger.valueOf((if (!inRange) 0 else countIn(s, sub, start, end)).toLong())
        },
        "startswith" to { recv, args, kwargs, _ ->
            strArity("str.startswith", 1, 3, args, kwargs)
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
            strArity("str.endswith", 1, 3, args, kwargs)
            val s = asStr(recv)
            val candidates = affixCandidates(args[0], "endswith")
            val (start, end, inRange) = cpBounds(s, args, 1)
            inRange && candidates.any { p ->
                val pLen = Str.len(p)
                end - pLen >= start && Str.sub(s, end - pLen, end) == p
            }
        },

        // ── predicates ──────────────────────────────────────────────────
        // All three are false for the empty string, matching CPython.
        "isdigit" to { recv, args, kwargs, _ ->
            noArgs("str.isdigit", args, kwargs)
            val s = asStr(recv)
            s.isNotEmpty() && allCodePoints(s) { Character.isDigit(it) }
        },
        "isalpha" to { recv, args, kwargs, _ ->
            noArgs("str.isalpha", args, kwargs)
            val s = asStr(recv)
            s.isNotEmpty() && allCodePoints(s) { Character.isLetter(it) }
        },
        "isspace" to { recv, args, kwargs, _ ->
            noArgs("str.isspace", args, kwargs)
            val s = asStr(recv)
            s.isNotEmpty() && s.all { it.isWhitespace() }
        },

        // ── padding ─────────────────────────────────────────────────────
        "zfill" to { recv, args, kwargs, _ ->
            exactlyOne("str.zfill", args, kwargs)
            val s = asStr(recv)
            val width = asIndex(args[0]).toInt()
            val len = Str.len(s)
            if (len >= width) s
            else {
                // A leading sign stays in front of the padding: "-7".zfill(4)
                // is "-007", not "00-7". Width is measured in code points.
                val sign = if (s.isNotEmpty() && (s[0] == '+' || s[0] == '-')) s.substring(0, 1) else ""
                sign + "0".repeat(width - len) + s.substring(sign.length)
            }
        }
    )

    /** The method names a builtin value answers to, for `dir()`. */
    fun publicNames(receiver: Any?): List<String> = tableFor(receiver)?.keys?.toList() ?: emptyList()

    private fun tableFor(receiver: Any?): Map<String, Impl>? = when (receiver) {
        is BoaTuple -> tupleMethods
        is MutableList<*> -> listMethods
        is BoaDict -> dictMethods
        is BoaSet -> if (receiver.frozen) frozensetMethods else setMethods
        is String -> strMethods
        is BoaRange -> rangeMethods
        is io.kixi.uom.Quantity<*> -> quantityMethods
        is io.kixi.Measure -> measureMethods
        else -> null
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
     * ## Instances
     *
     * The instance dict wins, then the class MRO. A [BoaFunction] found on
     * the class binds into a [BoaMethod] carrying its *defining* class from
     * [BoaClass.lookupOwner], so an inherited method reports
     * `<bound method Animal.speak of <Dog object ...>>`. A function stored
     * in the *instance* dict is returned unbound — CPython binds through the
     * descriptor protocol, which instance dicts do not participate in.
     *
     * Both branches resolve via `lookupOwner` + a direct dict read rather
     * than [BoaClass.lookup], which cannot tell a legitimately-`None` class
     * attribute from a miss.
     *
     * Error messages name the class through [BoaInstance.cls]`.name`. Since
     * the `Py.typeName` polish landed the two agree exactly — `typeName` now
     * returns that same plain class name — but the direct read stays, because
     * it says at the call site which name is meant rather than depending on a
     * dispatch arm elsewhere.
     *
     * ## Bound methods
     *
     * A [BoaMethod] delegates the read to its [BoaMethod.func], exactly as
     * CPython's method objects do, so `alice.greet.foo` raises `'function'
     * object has no attribute 'foo'` — CPython's message, byte-for-byte.
     * `__func__` and `__self__` are the only names a method answers for
     * itself; they wait on function attributes generally (`__name__`,
     * `__qualname__`, `__doc__`), which no receiver supports yet.
     *
     * ## Classes
     *
     * `Person.greet` resolves across the MRO and comes back **unbound** — a
     * plain [BoaFunction] — which is what Python 3 gives. Misses use
     * CPython's type-object shape: `type object 'Person' has no attribute 'x'`.
     */
    fun getAttr(receiver: Any?, name: String, pos: Int = -1): Any? {
        if (receiver is BoaInstance) {
            val owner = receiver.cls.lookupOwner(name)
            // A property is a data descriptor: it wins over the instance dict.
            if (owner != null) (owner.dict[name] as? BoaProperty)?.let { return it.get(receiver, name) }
            if (receiver.dict.containsKey(name)) return receiver.dict[name]
            if (owner != null) return bindTo(owner.dict[name], receiver, owner)
            throw AttributeError(
                "'${receiver.cls.name}' object has no attribute '$name'"
            )
        }
        if (receiver is BoaClass) {
            // `__name__` is a property of the type itself (a data descriptor
            // in CPython), so a class attribute of that name never shadows it.
            if (name == "__name__") return receiver.name
            val owner = receiver.lookupOwner(name)
            if (owner != null) return when (val v = owner.dict[name]) {
                is BoaStaticMethod -> v.func
                is BoaClassMethod -> v.bind(receiver)
                else -> v
            }
            throw AttributeError(
                "type object '${receiver.name}' has no attribute '$name'"
            )
        }
        if (receiver is BoaType && name == "__name__") return receiver.name
        if (receiver === Builtins.BYTES && name == "fromhex") return BoaBytes.FROMHEX
        if (receiver === BoaPath.PATH_TYPE || receiver === BoaPath.POSIX_TYPE || receiver === BoaPath.WINDOWS_TYPE) {
            val a = BoaPath.classAttribute(name)
            if (a !== PyObject.NO_ATTR) return a
        }
        if (receiver is io.kixi.boa.BoaHostObject) return receiver.attribute(name)
        if (receiver is PyObject) {
            val a = receiver.attr(name)
            if (a !== PyObject.NO_ATTR) return a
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
            ?: throw AttributeError(
                "'${Py.typeName(receiver)}' object has no attribute '$name'"
            )
        return BoaBoundMethod(name, Py.typeName(receiver), receiver, impl)
    }

    /**
     * A class attribute [v] read through an instance: a user function binds
     * into a [BoaMethod] reporting [owner]; a builtin function stored in a
     * built-in class (`BaseException.__init__`) binds as a method
     * descriptor, so `e.__init__('x')` and `super().__init__('x')` pass the
     * receiver; anything else is the value itself.
     */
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

    private fun bindTo(v: Any?, receiver: BoaInstance, owner: BoaClass): Any? = when {
        v is BoaFunction -> BoaMethod(v, receiver, owner)
        v is BoaStaticMethod -> v.func
        v is BoaClassMethod -> v.bind(receiver.cls)
        v is PyInstanceBinding -> v.bindTo(receiver, receiver.cls.call ?: return v)
        v is BoaCallable && (Exceptions.isBuiltin(owner) || owner === BoaClass.OBJECT) ->
            BoaBoundMethod(v.name, receiver.cls.name, receiver) { r, args, kwargs, call ->
                v(listOf(r) + args, kwargs, call)
            }
        else -> v
    }

    /**
     * Attribute assignment: `obj.x = v`, `Person.limit = v`, and the
     * `setattr()` builtin.
     *
     * Instance writes always land in the instance dict, never on the class —
     * shadowing a class attribute rather than mutating it, exactly Python.
     * Class writes land in the class dict and are visible to every instance
     * whose MRO includes it. Everything else falls through to
     * [builtinAttrError]'s builtin-receiver errors, unchanged.
     *
     * [BoaClass.OBJECT] is guarded: it is a JVM-wide singleton shared by
     * every interpreter, so a write to it would leak state across scripts —
     * across *runs* in an embedding host. CPython forbids the same thing for
     * its own reason (`object` is an immutable type), with the message used
     * here, which CPython also uses for deletes (oracle-pinned, 3.12.3). The
     * built-in exception classes are shared singletons too, and guarded the
     * same way.
     */
    fun setAttr(receiver: Any?, name: String, value: Any?) {
        when (receiver) {
            is BoaInstance -> {
                val prop = receiver.cls.lookup(name) as? BoaProperty
                if (prop != null) prop.set(receiver, name, value) else receiver.dict[name] = value
            }
            is BoaClass -> {
                if (receiver === BoaClass.OBJECT || Exceptions.isBuiltin(receiver)) throw TypeError(
                    "cannot set '$name' attribute of immutable type '${receiver.name}'"
                )
                receiver.dict[name] = value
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
     * Attribute deletion — reachable only through the `delattr()` builtin,
     * since Boa has no `del` statement (a separate, unrelated gap).
     *
     * `containsKey` before `remove`, because `remove`'s null return cannot
     * distinguish a missing key from a stored `None`.
     *
     * Deleting an inherited attribute through an instance raises, as in
     * CPython — the instance dict is the only thing instance-level deletion
     * may touch. Builtin receivers fall through to [builtinAttrError], whose
     * messages CPython reuses for deletion byte-for-byte (`del [].append` →
     * `is read-only`, `del r.start` → `readonly attribute`).
     */
    fun delAttr(receiver: Any?, name: String) {
        when (receiver) {
            is BoaInstance -> {
                (receiver.cls.lookup(name) as? BoaProperty)?.let { return it.delete(receiver, name) }
                if (!receiver.dict.containsKey(name)) throw AttributeError(
                    "'${receiver.cls.name}' object has no attribute '$name'"
                )
                receiver.dict.remove(name)
            }
            is BoaClass -> {
                if (receiver === BoaClass.OBJECT || Exceptions.isBuiltin(receiver)) throw TypeError(
                    // CPython's wording for deletes too (one setattro slot), pinned 3.12.3.
                    "cannot set '$name' attribute of immutable type '${receiver.name}'"
                )
                if (!receiver.dict.containsKey(name)) throw AttributeError(
                    "type object '${receiver.name}' has no attribute '$name'"
                )
                receiver.dict.remove(name)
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