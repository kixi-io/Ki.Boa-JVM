package io.kixi.boa.expr

import java.math.BigInteger
import java.util.regex.Matcher

/**
 * The text a pattern searches: a str, or bytes read as Latin-1 (one char
 * per byte). Python positions are code points; Java's are UTF-16 chars, so
 * a str with characters outside the BMP (emoji) converts between the two.
 */
internal class ReSubject private constructor(val original: Any?, val text: String, private val bytes: ByteArray?) {
    private val flat = bytes != null || Str.isFlat(text)

    /** `len(string)`. */
    val length: Int = if (flat) text.length else text.codePointCount(0, text.length)

    private val cpToChar: IntArray by lazy {
        val a = IntArray(length + 1)
        var ch = 0
        for (cp in 0 until length) { a[cp] = ch; ch += Character.charCount(text.codePointAt(ch)) }
        a[length] = text.length
        a
    }

    private val charToCp: IntArray by lazy {
        val a = IntArray(text.length + 1)
        for (cp in 0..length) a[cpToChar[cp]] = cp
        a
    }

    /** The UTF-16 index of code point [cp]. */
    fun charIndex(cp: Int): Int = if (flat) cp else cpToChar[cp]

    /** The code point index of UTF-16 index [ch], which lies between code points. */
    fun cpIndex(ch: Int): Int = if (flat) ch else charToCp[ch]

    /** `string[start:end]` in code points: a str, or bytes for a bytes subject. */
    fun slice(start: Int, end: Int): Any? =
        if (bytes != null) BoaBytes(bytes.copyOfRange(start, end)) else text.substring(charIndex(start), charIndex(end))

    companion object {
        /** [value] as the subject of a str ([istext]) or bytes pattern, with CPython's TypeErrors. */
        fun of(value: Any?, istext: Boolean): ReSubject = when {
            value is String && istext -> ReSubject(value, value, null)
            value is BoaBytes && !istext -> ReSubject(value, String(value.data, Charsets.ISO_8859_1), value.data)
            value is String -> throw TypeError("cannot use a bytes pattern on a string-like object")
            value is BoaBytes -> throw TypeError("cannot use a string pattern on a bytes-like object")
            else -> throw TypeError("expected string or bytes-like object, got '${Py.typeName(value)}'")
        }
    }
}

/**
 * A compiled regular expression, `re.Pattern`: [source] and [flags] as
 * given (UNICODE added for str patterns, inline flags included), the group
 * count and names, and the Java program that runs it. Immutable, so one
 * compiled pattern is shared by every interpreter (`re.compile` caches).
 */
internal class RePattern(
    val source: Any?,
    val istext: Boolean,
    val flags: Int,
    val groups: Int,
    val groupindex: Map<String, Int>,
    val program: ReProgram
) : PyObject {

    override val pyType: BoaType get() = TYPE

    /** CPython's `re.compile('...', re.IGNORECASE)`: the pattern's repr cut at 200 characters, then the flags. */
    override fun pyRepr(): String {
        val sb = StringBuilder("re.compile(").append(ReModule.truncate(Py.repr(source), 200))
        var f = flags
        if (istext && f and (ReFlags.LOCALE or ReFlags.UNICODE or ReFlags.ASCII) == ReFlags.UNICODE) f = f and ReFlags.UNICODE.inv()
        if (f != 0) {
            sb.append(", ")
            var first = true
            for ((name, bit) in FLAG_NAMES) if (f and bit != 0) {
                if (!first) sb.append('|')
                sb.append(name); first = false
                f = f and bit.inv()
            }
            if (f != 0) { if (!first) sb.append('|'); sb.append("0x").append(Integer.toHexString(f)) }
        }
        return sb.append(')').toString()
    }

    override fun pyEq(other: Any?): Boolean =
        other is RePattern && other.flags == flags && other.istext == istext && Py.eq(other.source, source)

    override fun pyHash(): Int = Py.hash(source) * 31 + flags

    override fun attr(name: String): Any? = when (name) {
        "pattern" -> source
        "flags" -> BigInteger.valueOf(flags.toLong())
        "groups" -> BigInteger.valueOf(groups.toLong())
        "groupindex" -> BoaDict().also { d -> for ((k, v) in groupindex) d.setItem(k, BigInteger.valueOf(v.toLong())) }
        "match", "fullmatch", "search" -> method(name) { a, kw ->
            val p = Args(name, listOf("string", "pos", "endpos"), 1, a, kw)
            val mode = when (name) { "match" -> Mode.MATCH; "fullmatch" -> Mode.FULL; else -> Mode.SEARCH }
            Scan(ReSubject.of(p["string"], istext), p["pos"], p["endpos"]).first(mode)
        }
        "findall" -> method(name) { a, kw ->
            val p = Args(name, listOf("string", "pos", "endpos"), 1, a, kw)
            findall(Scan(ReSubject.of(p["string"], istext), p["pos"], p["endpos"]))
        }
        "finditer" -> method(name) { a, kw ->
            val p = Args(name, listOf("string", "pos", "endpos"), 1, a, kw)
            finditer(Scan(ReSubject.of(p["string"], istext), p["pos"], p["endpos"]))
        }
        "sub", "subn" -> BoaBoundMethod(name, TYPE.name, this) { _, a, kw, call ->
            val p = Args(name, listOf("repl", "string", "count"), 2, a, kw)
            val (text, n) = subn(p["repl"], p["string"], p["count"], call)
            if (name == "sub") text else BoaTuple(listOf(text, BigInteger.valueOf(n.toLong())))
        }
        "split" -> method(name) { a, kw ->
            val p = Args(name, listOf("string", "maxsplit"), 1, a, kw)
            split(p["string"], p["maxsplit"])
        }
        "__copy__" -> method(name) { a, kw -> Args(name, emptyList(), 0, a, kw); this }
        "__deepcopy__" -> method(name) { a, kw -> Args(name, listOf("memo"), 1, a, kw); this }
        else -> PyObject.NO_ATTR
    }

    // ── searching ───────────────────────────────────────────────────────────

    /** How a search is anchored: `match` at the start, `fullmatch` over the whole range, `search` anywhere. */
    enum class Mode { MATCH, FULL, SEARCH }

    /**
     * One string searched between `pos` and `endpos` (clamped as CPython
     * clamps them), possibly many times: the iteration behind `findall`,
     * `sub` and `split`. The text is cut at `endpos`, as CPython treats
     * it ("as if the string is endpos characters long"), while
     * look-behinds, `\b` and `^` still see what lies before `pos`.
     */
    inner class Scan(val subject: ReSubject, posArg: Any?, endposArg: Any?) {
        val pos: Int = clamp(posArg, 0)
        val endpos: Int = clamp(endposArg, subject.length)
        private val end = maxOf(pos, endpos)
        private val endChar = subject.charIndex(end)
        private val input: CharSequence = if (endChar == subject.text.length) subject.text else subject.text.substring(0, endChar)
        private var plain: Matcher? = null
        private var advancing: Matcher? = null

        /** `pos` or `endpos` as CPython clamps it: within the string, [default] for None. */
        private fun clamp(v: Any?, default: Int): Int {
            if (v == null) return default
            val i = Py.asBigInt(v) ?: throw TypeError("'${Py.typeName(v)}' object cannot be interpreted as an integer")
            return when {
                i.signum() < 0 -> 0
                i > BigInteger.valueOf(subject.length.toLong()) -> subject.length
                else -> i.toInt()
            }
        }

        /** The first match from `pos`. */
        fun first(mode: Mode): ReMatch? = next(pos, mode, false)

        /**
         * The next match at or after [from] (a code-point index). With
         * [mustAdvance], an empty match at [from] does not count: CPython's
         * rule after an empty match.
         *
         * A pattern without groups is searched by Java's own loop. One with
         * groups is tried at each start in turn, each time on a fresh
         * matcher state: Java's search loop keeps what a failed attempt
         * captured inside a look-around, so a later match could report (and
         * a backreference could read) a group CPython has unset.
         */
        fun next(from: Int, mode: Mode, mustAdvance: Boolean): ReMatch? {
            if (from > end) return null
            if (mode != Mode.SEARCH) return attempt(from, mode, mustAdvance)
            if (groups == 0) return attempt(from, Mode.SEARCH, mustAdvance)
            var p = from
            while (p <= end) {
                attempt(p, Mode.MATCH, mustAdvance && p == from)?.let { return it }
                p++
            }
            return null
        }

        /** One run of the Java matcher from [from], anchored there unless [mode] searches. */
        private fun attempt(from: Int, mode: Mode, mustAdvance: Boolean): ReMatch? {
            val m = if (mustAdvance) advancing ?: program.advancing.matcher(input).also { advancing = it }
            else plain ?: program.pattern.matcher(input).also { plain = it }
            m.region(subject.charIndex(from), endChar)
            m.useTransparentBounds(true)
            m.useAnchoringBounds(false)
            val found = try {
                when (mode) {
                    Mode.MATCH -> m.lookingAt()
                    Mode.FULL -> m.matches()
                    Mode.SEARCH -> m.find()
                }
            } catch (e: StackOverflowError) {
                throw RecursionError("maximum recursion depth exceeded while matching a regular expression (java.util.regex)")
            }
            if (!found) return null
            val spans = IntArray(2 * (groups + 1))
            for (g in 0..groups) {
                val j = program.javaGroup[g]
                val s = m.start(j)
                if (s < 0 || program.negated[g]) { spans[2 * g] = -1; spans[2 * g + 1] = -1 }
                else { spans[2 * g] = subject.cpIndex(s); spans[2 * g + 1] = subject.cpIndex(m.end(j)) }
            }
            return ReMatch(this@RePattern, subject, pos, endpos, spans)
        }

        /** Every match from `pos`, as CPython's scanner finds them. */
        fun all(): Sequence<ReMatch> = sequence {
            var at = pos
            var mustAdvance = false
            while (true) {
                val m = next(at, Mode.SEARCH, mustAdvance) ?: break
                yield(m)
                mustAdvance = m.end(0) == m.start(0)
                at = m.end(0)
            }
        }
    }

    /** `findall`: the matches, the one group, or tuples of the groups (`''` for one that did not match). */
    private fun findall(scan: Scan): MutableList<Any?> {
        val out = ArrayList<Any?>()
        for (m in scan.all()) {
            out.add(
                when (groups) {
                    0 -> m.groupValue(0, null)
                    1 -> m.groupValue(1, empty())
                    else -> BoaTuple((1..groups).map { m.groupValue(it, empty()) })
                }
            )
        }
        return out
    }

    /** `finditer`: the matches, lazily. */
    private fun finditer(scan: Scan): BoaIterator = BoaIterator("callable_iterator", scan.all().iterator())

    /** The empty str or bytes, what an unmatched group gives in `findall` and templates. */
    fun empty(): Any = if (istext) "" else BoaBytes.EMPTY

    /** `count` and `maxsplit`: an int, where 0 means no limit and a negative number allows none. */
    private fun limit(v: Any?): BigInteger = when (v) {
        null -> BigInteger.ZERO
        else -> Py.asBigInt(v) ?: throw TypeError("'${Py.typeName(v)}' object cannot be interpreted as an integer")
    }

    /** True while [n] replacements or splits are within [limit]. */
    private fun within(n: Int, limit: BigInteger): Boolean =
        limit.signum() == 0 || BigInteger.valueOf(n.toLong()) < limit

    /**
     * `sub`/`subn`: the new text and the number of replacements. [repl] is a
     * template (`\1`, `\g<name>`) or a function of the match; its results are
     * joined as CPython joins them, so a wrong type reports its place
     * (`sequence item 1: expected str instance, int found`).
     */
    fun subn(repl: Any?, string: Any?, countArg: Any?, call: BoaCall): Pair<Any?, Int> {
        val callable = (Builtins.python["callable"] as BoaCallable)(listOf(repl)) == true
        val template = if (callable) null else ReModule.template(this, repl)
        val subject = ReSubject.of(string, istext)
        val count = limit(countArg)
        val scan = Scan(subject, null, null)
        val parts = ArrayList<Any?>()
        var last = 0
        var n = 0
        var at = 0
        var mustAdvance = false
        while (within(n, count)) {
            val m = scan.next(at, Mode.SEARCH, mustAdvance) ?: break
            val b = m.start(0)
            val e = m.end(0)
            if (last < b) parts.add(subject.slice(last, b))
            val item = if (template != null) template.expand(m) else call(repl, listOf(m))
            if (item != null) parts.add(item)
            n++
            mustAdvance = e == b
            last = e
            at = e
        }
        if (n == 0) return subject.original to 0
        if (last < subject.length) parts.add(subject.slice(last, subject.length))
        return join(parts) to n
    }

    /** Joins replacement pieces: all str for a str pattern, all bytes for a bytes one. */
    private fun join(parts: List<Any?>): Any {
        if (istext) {
            val sb = StringBuilder()
            for ((i, p) in parts.withIndex()) {
                sb.append(p as? String ?: throw TypeError("sequence item $i: expected str instance, ${Py.typeName(p)} found"))
            }
            return sb.toString()
        }
        val out = java.io.ByteArrayOutputStream()
        for ((i, p) in parts.withIndex()) {
            out.write((p as? BoaBytes ?: throw TypeError("sequence item $i: expected a bytes-like object, ${Py.typeName(p)} found")).data)
        }
        return BoaBytes(out.toByteArray())
    }

    /** `split`: the pieces between matches, each match's groups between them. */
    fun split(string: Any?, maxsplitArg: Any?): MutableList<Any?> {
        val subject = ReSubject.of(string, istext)
        val maxsplit = limit(maxsplitArg)
        val scan = Scan(subject, null, null)
        val out = ArrayList<Any?>()
        var last = 0
        var n = 0
        var at = 0
        var mustAdvance = false
        while (within(n, maxsplit)) {
            val m = scan.next(at, Mode.SEARCH, mustAdvance) ?: break
            out.add(subject.slice(last, m.start(0)))
            for (g in 1..groups) out.add(m.groupValue(g, null))
            n++
            mustAdvance = m.end(0) == m.start(0)
            last = m.end(0)
            at = last
        }
        out.add(subject.slice(last, subject.length))
        return out
    }

    companion object {
        val TYPE = BoaType("Pattern", { it is RePattern })

        /** The flag names a pattern's repr lists, in CPython's order. */
        private val FLAG_NAMES = listOf(
            "re.IGNORECASE" to ReFlags.IGNORECASE, "re.LOCALE" to ReFlags.LOCALE,
            "re.MULTILINE" to ReFlags.MULTILINE, "re.DOTALL" to ReFlags.DOTALL,
            "re.UNICODE" to ReFlags.UNICODE, "re.VERBOSE" to ReFlags.VERBOSE,
            "re.DEBUG" to ReFlags.DEBUG, "re.ASCII" to ReFlags.ASCII
        )
    }
}

/**
 * A successful match, `re.Match`: the spans of every group in code points
 * (-1 for a group that did not take part), the string searched, and the
 * `pos` / `endpos` the search ran between.
 */
internal class ReMatch(
    val pattern: RePattern,
    val subject: ReSubject,
    val pos: Int,
    val endpos: Int,
    private val spans: IntArray
) : PyObject {

    override val pyType: BoaType get() = TYPE

    /** Where group [g] starts, or -1. */
    fun start(g: Int): Int = spans[2 * g]
    /** Where group [g] ends, or -1. */
    fun end(g: Int): Int = spans[2 * g + 1]

    /** Group [g]'s text, or [default] when it did not take part. */
    fun groupValue(g: Int, default: Any?): Any? = if (start(g) < 0) default else subject.slice(start(g), end(g))

    /**
     * `lastindex`: the group that closed last, which Java does not record.
     * Of two groups that matched, an enclosing group closes after the groups
     * inside it; otherwise the one that started later closes later (in a
     * sequence and across repeats, and also for a group inside a look-ahead,
     * whose end can lie beyond the groups that follow it), and of two that
     * started at the same place, the later group in the pattern.
     */
    val lastindex: Int? by lazy {
        var best = -1
        for (g in 1..pattern.groups) {
            if (start(g) < 0) continue
            if (best < 0 || closesAfter(g, best)) best = g
        }
        if (best < 0) null else best
    }

    /** Whether group [g] (later in the pattern than [h]) closed after [h]. */
    private fun closesAfter(g: Int, h: Int): Boolean = when {
        isInside(h, g) -> true
        isInside(g, h) -> false
        else -> start(g) >= start(h)
    }

    /** True when group [g] lies inside group [outer] in the pattern. */
    private fun isInside(g: Int, outer: Int): Boolean {
        var p = pattern.program.parentGroup[g]
        while (p != 0) { if (p == outer) return true; p = pattern.program.parentGroup[p] }
        return false
    }

    /** CPython's `<re.Match object; span=(0, 3), match='abc'>`, the matched text's repr cut at 50 characters. */
    override fun pyRepr(): String =
        "<re.Match object; span=(${start(0)}, ${end(0)}), match=${ReModule.truncate(Py.repr(groupValue(0, null)), 50)}>"

    override fun pyBool(): Boolean = true

    /** A group given by number or name; CPython's `IndexError: no such group` otherwise. */
    fun index(g: Any?): Int {
        val i = when (g) {
            is String -> pattern.groupindex[g]?.toLong()
            is Boolean, is BigInteger -> Py.asBigInt(g)!!.let { if (it.bitLength() < 32) it.toLong() else -1L }
            else -> null
        }
        if (i == null || i < 0 || i > pattern.groups) throw IndexError("no such group")
        return i.toInt()
    }

    override fun pyGetItem(index: Any?): Any? = groupValue(index(index), null)

    /** Group [g]'s `(start, end)`. */
    private fun span(g: Int): BoaTuple = BoaTuple(listOf(BigInteger.valueOf(start(g).toLong()), BigInteger.valueOf(end(g).toLong())))

    override fun attr(name: String): Any? = when (name) {
        "string" -> subject.original
        "re" -> pattern
        "pos" -> BigInteger.valueOf(pos.toLong())
        "endpos" -> BigInteger.valueOf(endpos.toLong())
        "lastindex" -> lastindex?.let { BigInteger.valueOf(it.toLong()) }
        "lastgroup" -> lastindex?.let { li -> pattern.groupindex.entries.firstOrNull { it.value == li }?.key }
        "regs" -> BoaTuple((0..pattern.groups).map { span(it) })
        "group" -> method(name) { a, kw ->
            if (kw.isNotEmpty()) throw TypeError("Match.group() takes no keyword arguments")
            when (a.size) {
                0 -> groupValue(0, null)
                1 -> groupValue(index(a[0]), null)
                else -> BoaTuple(a.map { groupValue(index(it), null) })
            }
        }
        "groups" -> method(name) { a, kw ->
            val p = Args("groups", listOf("default"), 0, a, kw)
            BoaTuple((1..pattern.groups).map { groupValue(it, p["default"]) })
        }
        "groupdict" -> method(name) { a, kw ->
            val p = Args("groupdict", listOf("default"), 0, a, kw)
            BoaDict().also { d -> for ((k, g) in pattern.groupindex) d.setItem(k, groupValue(g, p["default"])) }
        }
        "start", "end", "span" -> method(name) { a, kw ->
            if (kw.isNotEmpty()) throw TypeError("Match.$name() takes no keyword arguments")
            if (a.size > 1) throw TypeError("$name expected at most 1 argument, got ${a.size}")
            val g = if (a.isEmpty()) 0 else index(a[0])
            when (name) {
                "start" -> BigInteger.valueOf(start(g).toLong())
                "end" -> BigInteger.valueOf(end(g).toLong())
                else -> span(g)
            }
        }
        "expand" -> method(name) { a, kw ->
            val p = Args("expand", listOf("template"), 1, a, kw)
            ReModule.template(pattern, p["template"]).expand(this)
        }
        "__copy__" -> method(name) { a, kw -> Args(name, emptyList(), 0, a, kw); this }
        "__deepcopy__" -> method(name) { a, kw -> Args(name, listOf("memo"), 1, a, kw); this }
        else -> PyObject.NO_ATTR
    }

    companion object {
        val TYPE = BoaType("Match", { it is ReMatch })
    }
}

/**
 * Python's `re` module (CPython 3.12): `compile`, `match`, `fullmatch`,
 * `search`, `findall`, `finditer`, `sub`, `subn`, `split`, `escape`,
 * `purge`, the flags, `re.error`, and the `Pattern` and `Match` types,
 * for str and bytes patterns.
 *
 * A pattern is parsed by [ReParser], a port of CPython's own parser, so
 * what CPython rejects is rejected with its message and position; it is
 * then written as a `java.util.regex` pattern by [ReTranslator] and run by
 * Java's engine. Positions are code points, as in CPython, also in
 * strings holding emoji. Iteration follows CPython's scanner: after an
 * empty match the next match may not be empty at the same place, so
 * `re.sub('x*', '-', 'abxd')` is `'-a-b--d-'`.
 */
internal object ReModule {

    /** `re.error`: what a bad pattern or template raises, with `msg`, `pattern`, `pos`, `lineno` and `colno`. */
    val ERROR: BoaClass = Exceptions.moduleClass(
        BoaClass(
            "error", listOf(Exceptions.EXCEPTION),
            linkedMapOf<String, Any?>(
                "__init__" to BoaCallable("__init__", 2, 4) { a ->
                    initError(a[0] as BoaInstance, a[1], a.getOrNull(2), a.getOrNull(3))
                    null
                }
            ),
            module = "re"
        )
    )

    /** CPython's `re.error.__init__(msg, pattern=None, pos=None)`: the message gains the position, and the line and column in a pattern of several lines. */
    private fun initError(e: BoaInstance, msg: Any?, pattern: Any?, pos: Any?) {
        e.dict["msg"] = msg
        e.dict["pattern"] = pattern
        e.dict["pos"] = pos
        var text: Any? = msg
        if (pattern != null && pos != null) {
            val p = (Py.asBigInt(pos) ?: throw TypeError("%d format: a real number is required, not ${Py.typeName(pos)}")).toInt()
            val (before, hasNewline) = when (pattern) {
                is String -> Str.sub(pattern, 0, p.coerceIn(0, Str.len(pattern))) to pattern.contains('\n')
                is BoaBytes -> String(pattern.data, 0, p.coerceIn(0, pattern.size), Charsets.ISO_8859_1) to pattern.data.contains(10)
                else -> throw AttributeError("'${Py.typeName(pattern)}' object has no attribute 'count'")
            }
            val lineno = before.count { it == '\n' } + 1
            val colno = p - (before.lastIndexOf('\n').let { if (it < 0) -1 else Str.cpOffset(before, it) })
            e.dict["lineno"] = BigInteger.valueOf(lineno.toLong())
            e.dict["colno"] = BigInteger.valueOf(colno.toLong())
            text = "${Py.str(msg)} at position $p" + if (hasNewline) " (line $lineno, column $colno)" else ""
        } else {
            e.dict["lineno"] = null
            e.dict["colno"] = null
        }
        e.dict["args"] = BoaTuple(listOf(text))
    }

    /** A parse error as the `re.error` a script catches. */
    fun error(err: RePatternError): BoaRaise {
        val e = Exceptions.create(ERROR, emptyList())
        initError(e, err.msg, if (err.pos != null) err.source else null, err.pos?.let { BigInteger.valueOf(it.toLong()) })
        return BoaRaise(e)
    }

    /** [s] cut to its first [n] code points, as CPython's `%.<n>R` cuts a repr. */
    fun truncate(s: String, n: Int): String = if (Str.len(s) <= n) s else Str.sub(s, 0, n)

    // ── compiling ───────────────────────────────────────────────────────────

    /** What a compiled pattern is cached by. */
    private data class Key(val istext: Boolean, val text: String, val flags: Int)

    /** Compiled patterns, shared by every interpreter (a pattern is immutable), as CPython's `re._cache`. */
    private val cache = object : LinkedHashMap<Key, RePattern>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, RePattern>?): Boolean = size > 512
    }

    /** CPython's `re._compile`: a compiled pattern as it is, or [pattern] compiled with [flagsArg]. */
    fun compile(pattern: Any?, flagsArg: Any?): RePattern {
        if (pattern is RePattern) {
            if (flagsArg != null && Py.truthy(flagsArg)) throw ValueError("cannot process flags argument with a compiled pattern")
            return pattern
        }
        val (istext, text) = when (pattern) {
            is String -> true to pattern
            is BoaBytes -> false to String(pattern.data, Charsets.ISO_8859_1)
            else -> throw TypeError("first argument must be string or compiled pattern")
        }
        val flags = when (flagsArg) {
            null -> 0
            else -> (Py.asBigInt(flagsArg)
                ?: throw TypeError("unsupported operand type(s) for &: '${Py.typeName(flagsArg)}' and 'RegexFlag'")).toInt()
        }
        val key = Key(istext, text, flags)
        synchronized(cache) { cache[key]?.let { return it } }
        val (tree, state) = try {
            ReParser.parse(text.codePoints().toArray(), istext, flags, pattern)
        } catch (e: RePatternError) {
            throw error(e)
        }
        val program = try {
            ReTranslator.translate(tree, state, istext)
        } catch (e: RePatternError) {
            throw error(e)
        }
        val compiled = RePattern(pattern, istext, state.flags, state.groups - 1, LinkedHashMap(state.groupdict), program)
        synchronized(cache) { cache[key] = compiled }
        return compiled
    }

    /**
     * A replacement template parsed against its pattern: literal text and
     * group references. [istext] is the template's own type, which is what
     * expanding gives; a bytes template for a str pattern (or the reverse)
     * parses, as in CPython, and its pieces then fail in the join.
     */
    class Template(private val parts: List<ReParser.TemplatePart>, private val istext: Boolean) {
        /** The replacement for [m]: an unmatched group gives the empty string. */
        fun expand(m: ReMatch): Any {
            val sb = StringBuilder()
            for (part in parts) when (part) {
                is ReParser.TemplatePart.Text -> sb.append(part.text)
                is ReParser.TemplatePart.Group -> when (val v = m.groupValue(part.index, null)) {
                    is String -> sb.append(v)
                    is BoaBytes -> sb.append(String(v.data, Charsets.ISO_8859_1))
                }
            }
            return if (istext) sb.toString() else BoaBytes(sb.toString().toByteArray(Charsets.ISO_8859_1))
        }
    }

    /** [repl] parsed as a template for [pattern], as CPython parses it: a str, or bytes read as Latin-1. */
    fun template(pattern: RePattern, repl: Any?): Template {
        val (istext, text) = when (repl) {
            is String -> true to repl
            is BoaBytes -> false to String(repl.data, Charsets.ISO_8859_1)
            else -> throw TypeError("decoding to str: need a bytes-like object, ${Py.typeName(repl)} found")
        }
        val parts = try {
            ReParser.parseTemplate(text.codePoints().toArray(), istext, repl, pattern.groups, pattern.groupindex)
        } catch (e: RePatternError) {
            throw error(e)
        }
        return Template(parts, istext)
    }

    // ── the module ──────────────────────────────────────────────────────────

    private val SPECIAL = "()[]{}?*+-|^\$\\.&~# \t\n\r\u000b\u000c"

    /** `re.escape`: every character special in a pattern behind a backslash. */
    private fun escape(v: Any?): Any = when (v) {
        is String -> buildString { for (ch in v) { if (ch in SPECIAL) append('\\'); append(ch) } }
        is BoaBytes -> {
            val out = java.io.ByteArrayOutputStream()
            for (b in v.data) { if ((b.toInt() and 0xFF).toChar() in SPECIAL) out.write('\\'.code); out.write(b.toInt()) }
            BoaBytes(out.toByteArray())
        }
        else -> throw TypeError("decoding to str: need a bytes-like object, ${Py.typeName(v)} found")
    }

    /** `re.match`, `re.fullmatch` or `re.search`. */
    private fun searchFn(name: String, mode: RePattern.Mode) = name to pyFunction(name) { a, kw, _ ->
        val p = PyFunctionArgs(name, listOf("pattern", "string", "flags"), 2, a, kw)
        val pat = compile(p["pattern"], p["flags"])
        pat.Scan(ReSubject.of(p["string"], pat.istext), null, null).first(mode)
    }

    /** The module's namespace, what `import re` binds. */
    fun attributes(): Map<String, Any?> = linkedMapOf(
        "compile" to pyFunction("compile") { a, kw, _ ->
            val p = PyFunctionArgs("compile", listOf("pattern", "flags"), 1, a, kw)
            compile(p["pattern"], p["flags"])
        },
        searchFn("match", RePattern.Mode.MATCH),
        searchFn("fullmatch", RePattern.Mode.FULL),
        searchFn("search", RePattern.Mode.SEARCH),
        "sub" to pyFunction("sub") { a, kw, call ->
            val p = PyFunctionArgs("sub", listOf("pattern", "repl", "string", "count", "flags"), 3, a, kw)
            compile(p["pattern"], p["flags"]).subn(p["repl"], p["string"], p["count"], call).first
        },
        "subn" to pyFunction("subn") { a, kw, call ->
            val p = PyFunctionArgs("subn", listOf("pattern", "repl", "string", "count", "flags"), 3, a, kw)
            val (text, n) = compile(p["pattern"], p["flags"]).subn(p["repl"], p["string"], p["count"], call)
            BoaTuple(listOf(text, BigInteger.valueOf(n.toLong())))
        },
        "split" to pyFunction("split") { a, kw, _ ->
            val p = PyFunctionArgs("split", listOf("pattern", "string", "maxsplit", "flags"), 2, a, kw)
            compile(p["pattern"], p["flags"]).split(p["string"], p["maxsplit"])
        },
        "findall" to pyFunction("findall") { a, kw, _ ->
            val p = PyFunctionArgs("findall", listOf("pattern", "string", "flags"), 2, a, kw)
            val pat = compile(p["pattern"], p["flags"])
            (pat.attr("findall") as BoaBoundMethod)(listOf(p["string"]), emptyMap(), NO_CALL)
        },
        "finditer" to pyFunction("finditer") { a, kw, _ ->
            val p = PyFunctionArgs("finditer", listOf("pattern", "string", "flags"), 2, a, kw)
            val pat = compile(p["pattern"], p["flags"])
            (pat.attr("finditer") as BoaBoundMethod)(listOf(p["string"]), emptyMap(), NO_CALL)
        },
        "escape" to pyFunction("escape") { a, kw, _ ->
            escape(PyFunctionArgs("escape", listOf("pattern"), 1, a, kw)["pattern"])
        },
        "purge" to pyFunction("purge") { a, kw, _ ->
            PyFunctionArgs("purge", emptyList(), 0, a, kw)
            synchronized(cache) { cache.clear() }
            null
        },
        "error" to ERROR,
        "Pattern" to RePattern.TYPE,
        "Match" to ReMatch.TYPE,
        "NOFLAG" to BigInteger.ZERO,
        "ASCII" to flag(ReFlags.ASCII), "A" to flag(ReFlags.ASCII),
        "IGNORECASE" to flag(ReFlags.IGNORECASE), "I" to flag(ReFlags.IGNORECASE),
        "LOCALE" to flag(ReFlags.LOCALE), "L" to flag(ReFlags.LOCALE),
        "UNICODE" to flag(ReFlags.UNICODE), "U" to flag(ReFlags.UNICODE),
        "MULTILINE" to flag(ReFlags.MULTILINE), "M" to flag(ReFlags.MULTILINE),
        "DOTALL" to flag(ReFlags.DOTALL), "S" to flag(ReFlags.DOTALL),
        "VERBOSE" to flag(ReFlags.VERBOSE), "X" to flag(ReFlags.VERBOSE),
        "TEMPLATE" to flag(ReFlags.TEMPLATE), "T" to flag(ReFlags.TEMPLATE),
        "DEBUG" to flag(ReFlags.DEBUG),
    )

    /** A flag as the int it is in Boa. */
    private fun flag(bit: Int): BigInteger = BigInteger.valueOf(bit.toLong())
}
