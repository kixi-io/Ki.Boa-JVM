package io.kixi.boa.expr

import java.math.BigInteger

/**
 * The flag bits of Python's `re` (CPython's `re._constants`), the limits its
 * parser checks against, and the code points whose case partners Java's
 * case-insensitive matching does not find.
 */
internal object ReFlags {
    const val TEMPLATE = 1
    const val IGNORECASE = 2
    const val LOCALE = 4
    const val MULTILINE = 8
    const val DOTALL = 16
    const val UNICODE = 32
    const val VERBOSE = 64
    const val DEBUG = 128
    const val ASCII = 256
    const val TYPE_FLAGS = ASCII or LOCALE or UNICODE
    const val GLOBAL_FLAGS = DEBUG or TEMPLATE

    /** `_sre.MAXREPEAT`: the repeat bound that means "no upper bound". */
    const val MAXREPEAT = 4294967295L

    /** `_sre.MAXGROUPS` on a 64-bit build. */
    const val MAXGROUPS = 1073741823

    /** `re._compiler.MAXCODE`: the longest look-behind CPython accepts. */
    const val MAXCODE = 4294967295L

    /** The inline flag letters, as `(?aiLmsux)` spells them. */
    val LETTERS: Map<Char, Int> = mapOf(
        'i' to IGNORECASE, 'L' to LOCALE, 'm' to MULTILINE, 's' to DOTALL,
        'x' to VERBOSE, 'a' to ASCII, 't' to TEMPLATE, 'u' to UNICODE
    )

    /**
     * Case partners CPython's IGNORECASE matches (its `re._casefix` table
     * and simple case mappings) and Java's `UNICODE_CASE` does not, found by
     * comparing the two engines over every code point: `ß` matches `ẞ`,
     * and the Greek and ligature pairs below match each other.
     */
    val CASE_EXTRAS: Map<Int, IntArray> = mapOf(
        0xDF to intArrayOf(0x1E9E),
        0x390 to intArrayOf(0x1FD3), 0x1FD3 to intArrayOf(0x390),
        0x3B0 to intArrayOf(0x1FE3), 0x1FE3 to intArrayOf(0x3B0),
        0xFB05 to intArrayOf(0xFB06), 0xFB06 to intArrayOf(0xFB05)
    )
}

/**
 * A compile error in a pattern or a replacement template: CPython's
 * `re.error` before it is raised. [pos] is the code-point index CPython
 * reports, null when it reports none (`look-behind requires fixed-width
 * pattern`); [source] is the text the position counts in.
 */
internal class RePatternError(val msg: String, val source: Any?, val pos: Int?) : RuntimeException(msg)

/** The kinds of zero-width assertion `^`, `$`, `\A`, `\Z`, `\b` and `\B` parse to. */
internal enum class ReAt { BEGINNING, BEGINNING_STRING, END, END_STRING, BOUNDARY, NON_BOUNDARY }

/** The classes `\d`, `\D`, `\s`, `\S`, `\w` and `\W` parse to. */
internal enum class ReCategory { DIGIT, NOT_DIGIT, SPACE, NOT_SPACE, WORD, NOT_WORD }

/** Greedy (`*`), lazy (`*?`) and possessive (`*+`) repetition. */
internal enum class ReRepeat { MAX, MIN, POSSESSIVE }

/** One member of a character set (`[a-z\d]`): CPython's set sublanguage. */
internal sealed class ReSetItem {
    /** The leading `^` of a negated set. */
    object Negate : ReSetItem()
    /** One code point. */
    class Lit(val cp: Int) : ReSetItem()
    /** The code points from [lo] to [hi], both included. */
    class Range(val lo: Int, val hi: Int) : ReSetItem()
    /** A class such as `\d` inside the set. */
    class Category(val cat: ReCategory) : ReSetItem()
}

/**
 * A parsed pattern element, one per opcode of CPython's parser
 * (`LITERAL`, `IN`, `BRANCH`, `SUBPATTERN`, `MAX_REPEAT`, ...), so the
 * parser can be checked against `re/_parser.py` line by line.
 */
internal sealed class ReNode {
    /** One code point (`a`, `\n`, `\x41`). */
    class Literal(val cp: Int) : ReNode()
    /** Any code point but one (`[^a]`). */
    class NotLiteral(val cp: Int) : ReNode()
    /** `.`: any code point but `\n`, or any at all with DOTALL. */
    object AnyChar : ReNode()
    /** A character set (`[a-z\d]`), or a class such as `\w` on its own. */
    class In(val items: List<ReSetItem>) : ReNode()
    /** Alternatives, `a|b|c`, tried in order. */
    class Branch(val alternatives: List<ReSeq>) : ReNode()

    /** A group: capturing when [gid] is set; [addFlags] and [delFlags] are a `(?i-s:...)` group's. */
    class Group(val gid: Int?, val addFlags: Int, val delFlags: Int, val body: ReSeq) : ReNode()
    /** [body] repeated [min] to [max] times; [max] is [ReFlags.MAXREPEAT] for no bound. */
    class Repeat(val kind: ReRepeat, val min: Long, val max: Long, val body: ReSeq) : ReNode()
    /** A zero-width assertion: `^`, `$`, `\A`, `\Z`, `\b` or `\B`. */
    class At(val kind: ReAt) : ReNode()
    /** A backreference, `\1` or `(?P=name)`. */
    class GroupRef(val gid: Int) : ReNode()

    /** `(?(id)yes|no)`. */
    class GroupRefExists(val gid: Int, val yes: ReSeq, val no: ReSeq?) : ReNode()
    /** A look-ahead or look-behind, `(?=...)`, `(?!...)`, `(?<=...)`, `(?<!...)`. */
    class Assert(val behind: Boolean, val negated: Boolean, val body: ReSeq) : ReNode()
    /** An atomic group, `(?>...)`. */
    class Atomic(val body: ReSeq) : ReNode()

    /** True for the single-character opcodes CPython's width calculation counts as one. */
    val isUnit: Boolean get() = this is Literal || this is NotLiteral || this === AnyChar || this is In
}

/** A sequence of pattern elements (CPython's `SubPattern`), with its width computed once. */
internal class ReSeq(private val state: ReParserState, val nodes: MutableList<ReNode> = ArrayList()) {
    private var width: LongArray? = null

    /** The shortest and longest text this sequence can match, in code points, saturating. */
    fun width(): LongArray {
        width?.let { return it }
        var lo = 0L
        var hi = 0L
        for (node in nodes) {
            when (node) {
                is ReNode.Branch -> {
                    var i = Long.MAX_VALUE
                    var j = 0L
                    for (alt in node.alternatives) {
                        val w = alt.width()
                        i = minOf(i, w[0]); j = maxOf(j, w[1])
                    }
                    lo = add(lo, i); hi = add(hi, j)
                }
                is ReNode.Atomic -> node.body.width().let { lo = add(lo, it[0]); hi = add(hi, it[1]) }
                is ReNode.Group -> node.body.width().let { lo = add(lo, it[0]); hi = add(hi, it[1]) }
                is ReNode.Repeat -> {
                    val w = node.body.width()
                    lo = add(lo, mul(w[0], node.min))
                    hi = if (node.max == ReFlags.MAXREPEAT && w[1] != 0L) Long.MAX_VALUE else add(hi, mul(w[1], node.max))
                }
                is ReNode.GroupRef -> state.groupwidths[node.gid]!!.let { lo = add(lo, it[0]); hi = add(hi, it[1]) }
                is ReNode.GroupRefExists -> {
                    val y = node.yes.width()
                    var i = y[0]
                    var j = y[1]
                    if (node.no != null) {
                        val n = node.no.width()
                        i = minOf(i, n[0]); j = maxOf(j, n[1])
                    } else i = 0
                    lo = add(lo, i); hi = add(hi, j)
                }
                else -> if (node.isUnit) { lo = add(lo, 1); hi = add(hi, 1) }
            }
        }
        return longArrayOf(lo, hi).also { width = it }
    }

    /** [a] + [b], at most `Long.MAX_VALUE` (CPython caps widths at MAXWIDTH). */
    private fun add(a: Long, b: Long): Long = if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b
    /** [a] * [b], at most `Long.MAX_VALUE`. */
    private fun mul(a: Long, b: Long): Long = if (a != 0L && b > Long.MAX_VALUE / a) Long.MAX_VALUE else a * b
}

/** What CPython's parser `State` tracks: flags, groups, their names and widths. */
internal class ReParserState {
    var flags = 0
    val groupdict = LinkedHashMap<String, Int>()
    val groupwidths = arrayListOf<LongArray?>(null)
    var lookbehindgroups: Int? = null
    val grouprefpos = LinkedHashMap<Int, Int>()

    /** The number of groups so far, group 0 included. */
    val groups: Int get() = groupwidths.size

    /** Opens a capturing group (named [name] when given) and returns its number. */
    fun opengroup(name: String?): Int {
        val gid = groups
        groupwidths.add(null)
        if (groups > ReFlags.MAXGROUPS) throw RePatternError("too many groups", null, null)
        if (name != null) {
            groupdict[name]?.let { ogid ->
                throw RePatternError("redefinition of group name ${Py.repr(name)} as group $gid; was group $ogid", null, null)
            }
            groupdict[name] = gid
        }
        return gid
    }

    /** Closes group [gid], recording the width of its contents [p]. */
    fun closegroup(gid: Int, p: ReSeq) { groupwidths[gid] = p.width() }

    /** True when group [gid] exists and is closed, so a backreference may use it. */
    fun checkgroup(gid: Int): Boolean = gid < groups && groupwidths[gid] != null

    /** Inside a look-behind, refuses a reference to an open group or one defined in that look-behind. */
    fun checklookbehindgroup(gid: Int, source: ReTokenizer) {
        val lb = lookbehindgroups ?: return
        if (!checkgroup(gid)) throw source.error("cannot refer to an open group")
        if (gid >= lb) throw source.error("cannot refer to group defined in the same lookbehind subpattern")
    }
}

/**
 * CPython's `Tokenizer` over a pattern's code points: a token is one code
 * point, or a backslash and the code point after it. Positions are code
 * point indexes, as CPython reports them. A bytes pattern is read as
 * Latin-1, one code point per byte.
 */
internal class ReTokenizer(private val cps: IntArray, val istext: Boolean, private val source: Any?) {
    private var index = 0

    /** The current token, or null at the end of the pattern. */
    var next: String? = null
        private set
    private var nextLen = 0

    init { advance() }

    /** Reads the next token into [next]. */
    private fun advance() {
        var i = index
        if (i >= cps.size) { next = null; nextLen = 0; return }
        val sb = StringBuilder().appendCodePoint(cps[i])
        var n = 1
        if (cps[i] == '\\'.code) {
            i++
            if (i >= cps.size) throw RePatternError("bad escape (end of pattern)", source, cps.size - 1)
            sb.appendCodePoint(cps[i])
            n = 2
        }
        index = i + 1
        next = sb.toString()
        nextLen = n
    }

    /** Consumes the current token when it is [c]. */
    fun match(c: String): Boolean {
        if (c == next) { advance(); return true }
        return false
    }

    /** The current token, consumed; null at the end. */
    fun get(): String? = next.also { advance() }

    /** Up to [n] tokens, while each is one of the characters in [charset]. */
    fun getwhile(n: Int, charset: String): String {
        val sb = StringBuilder()
        for (k in 0 until n) {
            val c = next
            if (c == null || c.length != 1 || c[0] !in charset) break
            sb.append(c)
            advance()
        }
        return sb.toString()
    }

    /** The text up to [terminator] (consumed), with CPython's errors for a missing or empty [name]. */
    fun getuntil(terminator: String, name: String): String {
        val sb = StringBuilder()
        while (true) {
            val c = next
            advance()
            if (c == null) {
                if (sb.isEmpty()) throw error("missing $name")
                throw error("missing $terminator, unterminated name", sb.codePointCount(0, sb.length))
            }
            if (c == terminator) {
                if (sb.isEmpty()) throw error("missing $name", 1)
                break
            }
            sb.append(c)
        }
        return sb.toString()
    }

    /** The position of the current token, in code points. */
    fun tell(): Int = index - nextLen

    /** Moves back (or on) to position [i]. */
    fun seek(i: Int) { index = i; advance() }

    /** A parse error [offset] code points before the current token. */
    fun error(msg: String, offset: Int = 0): RePatternError =
        RePatternError(if (istext) msg else asciiBackslashReplace(msg), source, tell() - offset)

    /** Refuses a group name that is not an identifier (or not ASCII in a bytes pattern). */
    fun checkgroupname(name: String, offset: Int) {
        val n = name.codePointCount(0, name.length)
        if (!(istext || name.all { it.code < 128 })) throw error("bad character in group name ${Py.ascii(name)}", n + offset)
        if (!ReParser.isIdentifier(name)) throw error("bad character in group name ${Py.repr(name)}", n + offset)
    }

    /** A message for a bytes pattern: non-ASCII characters as `\xNN`, as CPython writes them. */
    private fun asciiBackslashReplace(s: String): String {
        val sb = StringBuilder()
        for (ch in s) if (ch.code < 128) sb.append(ch) else sb.append("\\x%02x".format(ch.code))
        return sb.toString()
    }
}

/**
 * Python's regular expression syntax, read as CPython 3.12's `re._parser`
 * reads it: the same grammar, the same checks in the same order, and the
 * same messages and positions for `re.error`. The result is a tree that
 * [ReTranslator] writes out as a `java.util.regex` pattern. CPython's
 * parse-time rewrites (common branch prefixes, branches as sets) change
 * nothing a match can see, so they are left out.
 */
internal object ReParser {

    private const val SPECIAL_CHARS = ".\\[{()*+?^$|"
    private const val REPEAT_CHARS = "*+?{"
    private const val DIGITS = "0123456789"
    private const val OCTDIGITS = "01234567"
    private const val HEXDIGITS = "0123456789abcdefABCDEF"
    private const val WHITESPACE = " \t\n\r\u000b\u000c"

    private val ESCAPES: Map<String, Int> = mapOf(
        "\\a" to 7, "\\b" to 8, "\\f" to 12, "\\n" to 10,
        "\\r" to 13, "\\t" to 9, "\\v" to 11, "\\\\" to 92
    )

    private val CATEGORIES: Map<String, ReNode> = mapOf(
        "\\A" to ReNode.At(ReAt.BEGINNING_STRING),
        "\\b" to ReNode.At(ReAt.BOUNDARY),
        "\\B" to ReNode.At(ReAt.NON_BOUNDARY),
        "\\d" to ReNode.In(listOf(ReSetItem.Category(ReCategory.DIGIT))),
        "\\D" to ReNode.In(listOf(ReSetItem.Category(ReCategory.NOT_DIGIT))),
        "\\s" to ReNode.In(listOf(ReSetItem.Category(ReCategory.SPACE))),
        "\\S" to ReNode.In(listOf(ReSetItem.Category(ReCategory.NOT_SPACE))),
        "\\w" to ReNode.In(listOf(ReSetItem.Category(ReCategory.WORD))),
        "\\W" to ReNode.In(listOf(ReSetItem.Category(ReCategory.NOT_WORD))),
        "\\Z" to ReNode.At(ReAt.END_STRING)
    )

    /** True for an ASCII letter, the escapes CPython reserves. */
    private fun isAsciiLetter(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z'

    /** Python's `str.isidentifier()`. */
    fun isIdentifier(s: String): Boolean {
        if (s.isEmpty()) return false
        var first = true
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val ok = if (first) cp == '_'.code || Character.isUnicodeIdentifierStart(cp)
            else Character.isUnicodeIdentifierPart(cp) && !Character.isIdentifierIgnorable(cp)
            if (!ok) return false
            first = false
            i += Character.charCount(cp)
        }
        return true
    }

    /** True for a non-empty run of ASCII digits (a group number, not a name). */
    private fun isAsciiDecimal(s: String): Boolean = s.isNotEmpty() && s.all { it in '0'..'9' }

    /** The code point of a one-code-point token. */
    private fun ord(token: String): Int = token.codePointAt(0)

    /** Code points in a token or fragment, Python's `len()`. */
    private fun len(s: String): Int = s.codePointCount(0, s.length)

    /**
     * Parses [pattern] (code points; Latin-1 bytes for a bytes pattern) with
     * the caller's [flags]. Returns the tree and the parser state, whose
     * `flags` hold the inline flags too and CPython's `fix_flags` result.
     */
    fun parse(pattern: IntArray, istext: Boolean, flags: Int, source: Any?): Pair<ReSeq, ReParserState> {
        val tokens = ReTokenizer(pattern, istext, source)
        val state = ReParserState()
        state.flags = flags
        val p = parseSub(tokens, state, flags and ReFlags.VERBOSE != 0, 0)
        state.flags = fixFlags(istext, state.flags)
        if (tokens.next != null) throw tokens.error("unbalanced parenthesis")
        for ((g, pos) in state.grouprefpos) {
            if (g >= state.groups) throw RePatternError("invalid group reference $g", source, pos)
        }
        return p to state
    }

    /** CPython's `fix_flags`: the type flags a str or bytes pattern allows, UNICODE added for str. */
    fun fixFlags(istext: Boolean, flags: Int): Int {
        var f = flags
        if (istext) {
            if (f and ReFlags.LOCALE != 0) throw ValueError("cannot use LOCALE flag with a str pattern")
            if (f and ReFlags.ASCII == 0) f = f or ReFlags.UNICODE
            else if (f and ReFlags.UNICODE != 0) throw ValueError("ASCII and UNICODE flags are incompatible")
        } else {
            if (f and ReFlags.UNICODE != 0) throw ValueError("cannot use UNICODE flag with a bytes pattern")
            if (f and ReFlags.LOCALE != 0 && f and ReFlags.ASCII != 0) throw ValueError("ASCII and LOCALE flags are incompatible")
        }
        return f
    }

    /** A class escape: a literal, or a category (`\d`). */
    private sealed class ClassCode {
        /** A literal code point. */
        class Lit(val cp: Int) : ClassCode()
        /** A class escape such as `\d`. */
        class Cat(val cat: ReCategory) : ClassCode()
    }

    /** The hex, `\u`, `\U` and `\N{...}` escapes, shared by sets and the pattern body; null for other escapes. */
    private fun numericEscape(source: ReTokenizer, escape: String): Int? {
        val c = escape[1]
        when {
            c == 'x' -> {
                val e = escape + source.getwhile(2, HEXDIGITS)
                if (len(e) != 4) throw source.error("incomplete escape $e", len(e))
                return e.substring(2).toInt(16)
            }
            c == 'u' && source.istext -> {
                val e = escape + source.getwhile(4, HEXDIGITS)
                if (len(e) != 6) throw source.error("incomplete escape $e", len(e))
                return e.substring(2).toInt(16)
            }
            c == 'U' && source.istext -> {
                val e = escape + source.getwhile(8, HEXDIGITS)
                if (len(e) != 10) throw source.error("incomplete escape $e", len(e))
                val v = e.substring(2).toLong(16)
                if (v > 0x10FFFF) throw source.error("bad escape $e", len(e))
                return v.toInt()
            }
            c == 'N' && source.istext -> {
                if (!source.match("{")) throw source.error("missing {")
                val charname = source.getuntil("}", "character name")
                return try {
                    Character.codePointOf(charname)
                } catch (e: IllegalArgumentException) {
                    throw source.error("undefined character name ${Py.repr(charname)}", len(charname) + 4)
                }
            }
        }
        return null
    }

    /** CPython's `_class_escape`: an escape inside a character set. */
    private fun classEscape(source: ReTokenizer, escape: String): ClassCode {
        ESCAPES[escape]?.let { return ClassCode.Lit(it) }
        val cat = CATEGORIES[escape]
        if (cat is ReNode.In) return ClassCode.Cat((cat.items[0] as ReSetItem.Category).cat)
        numericEscape(source, escape)?.let { return ClassCode.Lit(it) }
        val c = escape.substring(1)
        if (c.length == 1 && c[0] in OCTDIGITS) {
            val e = escape + source.getwhile(2, OCTDIGITS)
            val v = e.substring(1).toInt(8)
            if (v > 0xFF) throw source.error("octal escape value $e outside of range 0-0o377", len(e))
            return ClassCode.Lit(v)
        }
        if (c.length == 1 && c[0] in DIGITS) throw source.error("bad escape $escape", len(escape))
        if (len(escape) == 2) {
            if (c.length == 1 && isAsciiLetter(c[0])) throw source.error("bad escape $escape", len(escape))
            return ClassCode.Lit(escape.codePointAt(1))
        }
        throw source.error("bad escape $escape", len(escape))
    }

    /** CPython's `_escape`: an escape in the pattern body, a backreference included. */
    private fun escape(source: ReTokenizer, escape: String, state: ReParserState): ReNode {
        CATEGORIES[escape]?.let { return it }
        ESCAPES[escape]?.let { return ReNode.Literal(it) }
        numericEscape(source, escape)?.let { return ReNode.Literal(it) }
        val c = escape.substring(1)
        if (c == "0") {
            val e = escape + source.getwhile(2, OCTDIGITS)
            return ReNode.Literal(e.substring(1).toInt(8))
        }
        if (c.length == 1 && c[0] in DIGITS) {
            var e = escape
            val nx = source.next
            if (nx != null && nx.length == 1 && nx[0] in DIGITS) {
                e += source.get()
                val n2 = source.next
                if (e[1] in OCTDIGITS && e[2] in OCTDIGITS && n2 != null && n2.length == 1 && n2[0] in OCTDIGITS) {
                    e += source.get()
                    val v = e.substring(1).toInt(8)
                    if (v > 0xFF) throw source.error("octal escape value $e outside of range 0-0o377", len(e))
                    return ReNode.Literal(v)
                }
            }
            val group = e.substring(1).toInt()
            if (group < state.groups) {
                if (!state.checkgroup(group)) throw source.error("cannot refer to an open group", len(e))
                state.checklookbehindgroup(group, source)
                return ReNode.GroupRef(group)
            }
            throw source.error("invalid group reference $group", len(e) - 1)
        }
        if (len(escape) == 2) {
            if (c.length == 1 && isAsciiLetter(c[0])) throw source.error("bad escape $escape", len(escape))
            return ReNode.Literal(escape.codePointAt(1))
        }
        throw source.error("bad escape $escape", len(escape))
    }

    /** An alternation, `a|b|c`. */
    private fun parseSub(source: ReTokenizer, state: ReParserState, verboseIn: Boolean, nested: Int): ReSeq {
        var verbose = verboseIn
        val items = ArrayList<ReSeq>()
        while (true) {
            items.add(parseSeq(source, state, verbose, nested + 1, nested == 0 && items.isEmpty()))
            if (!source.match("|")) break
            if (nested == 0) verbose = state.flags and ReFlags.VERBOSE != 0
        }
        if (items.size == 1) return items[0]
        return ReSeq(state, arrayListOf(ReNode.Branch(items)))
    }

    /** A sequence of items up to `|`, `)` or the end. */
    private fun parseSeq(source: ReTokenizer, state: ReParserState, verboseIn: Boolean, nested: Int, first: Boolean): ReSeq {
        var verbose = verboseIn
        val sub = ReSeq(state)
        val out = sub.nodes
        while (true) {
            val thisTok = source.next ?: break
            if (thisTok == "|" || thisTok == ")") break
            source.get()
            if (verbose) {
                if (thisTok.length == 1 && thisTok[0] in WHITESPACE) continue
                if (thisTok == "#") {
                    while (true) {
                        val t = source.get()
                        if (t == null || t == "\n") break
                    }
                    continue
                }
            }
            when {
                thisTok[0] == '\\' -> out.add(escape(source, thisTok, state))
                thisTok.length > 1 || thisTok[0] !in SPECIAL_CHARS -> out.add(ReNode.Literal(ord(thisTok)))
                thisTok == "[" -> out.add(parseSet(source))
                thisTok[0] in REPEAT_CHARS -> parseRepeat(source, state, thisTok, out)
                thisTok == "." -> out.add(ReNode.AnyChar)
                thisTok == "(" -> when (val g = parseGroup(source, state, verbose, nested, first, sub)) {
                    is GroupResult.Add -> out.add(g.node)
                    GroupResult.Nothing -> {}
                    // Global flags: the rest of the pattern is read in their verbose mode.
                    GroupResult.GlobalFlags -> verbose = state.flags and ReFlags.VERBOSE != 0
                }
                thisTok == "^" -> out.add(ReNode.At(ReAt.BEGINNING))
                thisTok == "$" -> out.add(ReNode.At(ReAt.END))
                else -> throw IllegalStateException("unsupported special character $thisTok")
            }
        }
        // Non-capturing groups without flags are their contents.
        var i = out.size - 1
        while (i >= 0) {
            val n = out[i]
            if (n is ReNode.Group && n.gid == null && n.addFlags == 0 && n.delFlags == 0) {
                out.removeAt(i)
                out.addAll(i, n.body.nodes)
            }
            i--
        }
        return sub
    }

    /** What a `(` construct contributes to the sequence being parsed. */
    private sealed class GroupResult {
        /** A group, assertion or conditional to add. */
        class Add(val node: ReNode) : GroupResult()

        /** A comment, or a named backreference the construct already added. */
        object Nothing : GroupResult()

        /** `(?i)` and the like: flags for the whole pattern, already applied to the state. */
        object GlobalFlags : GroupResult()
    }

    /** A character set after its `[`, with CPython's rules for `]`, `-` and ranges. */
    private fun parseSet(source: ReTokenizer): ReNode {
        val here = source.tell() - 1
        val set = ArrayList<ReSetItem>()
        val negate = source.match("^")
        while (true) {
            val thisTok = source.get() ?: throw source.error("unterminated character set", source.tell() - here)
            if (thisTok == "]" && set.isNotEmpty()) break
            val code1: ClassCode =
                if (thisTok[0] == '\\' && thisTok.length > 1) classEscape(source, thisTok)
                else ClassCode.Lit(ord(thisTok))
            if (source.match("-")) {
                val that = source.get() ?: throw source.error("unterminated character set", source.tell() - here)
                if (that == "]") {
                    set.add(code1.item())
                    set.add(ReSetItem.Lit('-'.code))
                    break
                }
                val code2: ClassCode =
                    if (that[0] == '\\' && that.length > 1) classEscape(source, that) else ClassCode.Lit(ord(that))
                if (code1 !is ClassCode.Lit || code2 !is ClassCode.Lit)
                    throw source.error("bad character range $thisTok-$that", len(thisTok) + 1 + len(that))
                if (code2.cp < code1.cp)
                    throw source.error("bad character range $thisTok-$that", len(thisTok) + 1 + len(that))
                set.add(ReSetItem.Range(code1.cp, code2.cp))
            } else {
                set.add(code1.item())
            }
        }
        if (set.size == 1 && set[0] is ReSetItem.Lit) {
            val cp = (set[0] as ReSetItem.Lit).cp
            return if (negate) ReNode.NotLiteral(cp) else ReNode.Literal(cp)
        }
        if (negate) set.add(0, ReSetItem.Negate)
        return ReNode.In(set)
    }

    /** This escape as a set member. */
    private fun ClassCode.item(): ReSetItem = when (this) {
        is ClassCode.Lit -> ReSetItem.Lit(cp)
        is ClassCode.Cat -> ReSetItem.Category(cat)
    }

    /** A repeat of the previous item, or a `{` that turns out to be a literal. */
    private fun parseRepeat(source: ReTokenizer, state: ReParserState, thisTok: String, out: MutableList<ReNode>) {
        val here = source.tell()
        var min: Long
        var max: Long
        when (thisTok) {
            "?" -> { min = 0; max = 1 }
            "*" -> { min = 0; max = ReFlags.MAXREPEAT }
            "+" -> { min = 1; max = ReFlags.MAXREPEAT }
            else -> {
                if (source.next == "}") {
                    out.add(ReNode.Literal(ord(thisTok)))
                    return
                }
                min = 0; max = ReFlags.MAXREPEAT
                val lo = StringBuilder()
                val hi = StringBuilder()
                while (source.next.let { it != null && it.length == 1 && it[0] in DIGITS }) lo.append(source.get())
                if (source.match(",")) {
                    while (source.next.let { it != null && it.length == 1 && it[0] in DIGITS }) hi.append(source.get())
                } else hi.append(lo)
                if (!source.match("}")) {
                    out.add(ReNode.Literal(ord(thisTok)))
                    source.seek(here)
                    return
                }
                if (lo.isNotEmpty()) {
                    min = repeatNumber(lo.toString())
                }
                if (hi.isNotEmpty()) {
                    max = repeatNumber(hi.toString())
                    if (max < min) throw source.error("min repeat greater than max repeat", source.tell() - here)
                }
            }
        }
        val last = out.lastOrNull()
        if (last == null || last is ReNode.At) throw source.error("nothing to repeat", source.tell() - here + len(thisTok))
        if (last is ReNode.Repeat) throw source.error("multiple repeat", source.tell() - here + len(thisTok))
        val body = if (last is ReNode.Group && last.gid == null && last.addFlags == 0 && last.delFlags == 0) last.body
        else ReSeq(state, arrayListOf(last))
        val kind = when {
            source.match("?") -> ReRepeat.MIN
            source.match("+") -> ReRepeat.POSSESSIVE
            else -> ReRepeat.MAX
        }
        out[out.size - 1] = ReNode.Repeat(kind, min, max, body)
    }

    /** A repeat bound, with CPython's OverflowError past MAXREPEAT. */
    private fun repeatNumber(digits: String): Long {
        val v = BigInteger(digits)
        if (v >= BigInteger.valueOf(ReFlags.MAXREPEAT)) throw OverflowError("the repetition number is too large")
        return v.toLong()
    }

    /** A `(` construct: a group, an assertion, a conditional, flags or a comment. */
    private fun parseGroup(
        source: ReTokenizer, state: ReParserState, verbose: Boolean, nested: Int, first: Boolean, sub: ReSeq
    ): GroupResult {
        val start = source.tell() - 1
        var capture = true
        var atomic = false
        var name: String? = null
        var addFlags = 0
        var delFlags = 0
        if (source.match("?")) {
            val char = source.get() ?: throw source.error("unexpected end of pattern")
            when {
                char == "P" -> {
                    if (source.match("<")) {
                        name = source.getuntil(">", "group name")
                        source.checkgroupname(name, 1)
                    } else if (source.match("=")) {
                        val ref = source.getuntil(")", "group name")
                        source.checkgroupname(ref, 1)
                        val gid = state.groupdict[ref]
                            ?: throw source.error("unknown group name ${Py.repr(ref)}", len(ref) + 1)
                        if (!state.checkgroup(gid)) throw source.error("cannot refer to an open group", len(ref) + 1)
                        state.checklookbehindgroup(gid, source)
                        sub.nodes.add(ReNode.GroupRef(gid))
                        return GroupResult.Nothing
                    } else {
                        val c = source.get() ?: throw source.error("unexpected end of pattern")
                        throw source.error("unknown extension ?P$c", len(c) + 2)
                    }
                }
                char == ":" -> capture = false
                char == "#" -> {
                    while (true) {
                        if (source.next == null) throw source.error("missing ), unterminated comment", source.tell() - start)
                        if (source.get() == ")") break
                    }
                    return GroupResult.Nothing
                }
                char == "=" || char == "!" || char == "<" -> {
                    var kind = char
                    var behind = false
                    var lookbehindgroups: Int? = null
                    if (kind == "<") {
                        kind = source.get() ?: throw source.error("unexpected end of pattern")
                        if (kind != "=" && kind != "!") throw source.error("unknown extension ?<$kind", len(kind) + 2)
                        behind = true
                        lookbehindgroups = state.lookbehindgroups
                        if (lookbehindgroups == null) state.lookbehindgroups = state.groups
                    }
                    val p = parseSub(source, state, verbose, nested + 1)
                    if (behind && lookbehindgroups == null) state.lookbehindgroups = null
                    if (!source.match(")")) throw source.error("missing ), unterminated subpattern", source.tell() - start)
                    return GroupResult.Add(ReNode.Assert(behind, kind == "!", p))
                }
                char == "(" -> {
                    val condname = source.getuntil(")", "group name")
                    val condgroup: Int
                    if (!isAsciiDecimal(condname)) {
                        source.checkgroupname(condname, 1)
                        condgroup = state.groupdict[condname]
                            ?: throw source.error("unknown group name ${Py.repr(condname)}", len(condname) + 1)
                    } else {
                        val v = BigInteger(condname)
                        if (v.signum() == 0) throw source.error("bad group number", len(condname) + 1)
                        if (v >= BigInteger.valueOf(ReFlags.MAXGROUPS.toLong()))
                            throw source.error("invalid group reference $v", len(condname) + 1)
                        condgroup = v.toInt()
                        if (condgroup !in state.grouprefpos) state.grouprefpos[condgroup] = source.tell() - len(condname) - 1
                    }
                    state.checklookbehindgroup(condgroup, source)
                    val yes = parseSeq(source, state, verbose, nested + 1, false)
                    var no: ReSeq? = null
                    if (source.match("|")) {
                        no = parseSeq(source, state, verbose, nested + 1, false)
                        if (source.next == "|") throw source.error("conditional backref with more than two branches")
                    }
                    if (!source.match(")")) throw source.error("missing ), unterminated subpattern", source.tell() - start)
                    return GroupResult.Add(ReNode.GroupRefExists(condgroup, yes, no))
                }
                char == ">" -> { capture = false; atomic = true }
                (char.length == 1 && char[0] in ReFlags.LETTERS) || char == "-" -> {
                    val flags = parseFlags(source, state, char)
                    if (flags == null) {
                        if (!first || sub.nodes.isNotEmpty())
                            throw source.error("global flags not at the start of the expression", source.tell() - start)
                        return GroupResult.GlobalFlags
                    }
                    addFlags = flags.first
                    delFlags = flags.second
                    capture = false
                }
                else -> throw source.error("unknown extension ?$char", len(char) + 1)
            }
        }
        val group: Int? = if (capture) {
            try {
                state.opengroup(name)
            } catch (e: RePatternError) {
                throw source.error(e.msg, len(name ?: "") + 1)
            }
        } else null
        val subVerbose = (verbose || addFlags and ReFlags.VERBOSE != 0) && delFlags and ReFlags.VERBOSE == 0
        val p = parseSub(source, state, subVerbose, nested + 1)
        if (!source.match(")")) throw source.error("missing ), unterminated subpattern", source.tell() - start)
        if (group != null) state.closegroup(group, p)
        return GroupResult.Add(if (atomic) ReNode.Atomic(p) else ReNode.Group(group, addFlags, delFlags, p))
    }

    /** `(?aiLmsux)`, `(?aiLmsux-imsx:...)`: null for global flags (already applied), else the scoped pair. */
    private fun parseFlags(source: ReTokenizer, state: ReParserState, firstChar: String): Pair<Int, Int>? {
        var char: String? = firstChar
        var addFlags = 0
        var delFlags = 0
        /** The flag letter [c] stands for, or null. */
        fun flagOf(c: String?): Int? = if (c != null && c.length == 1) ReFlags.LETTERS[c[0]] else null
        /** Python's `str.isalpha()` for one token. */
        fun isAlpha(c: String): Boolean = Character.isLetter(c.codePointAt(0))
        if (char != "-") {
            while (true) {
                val flag = flagOf(char)!!
                if (source.istext) {
                    if (char == "L") throw source.error("bad inline flags: cannot use 'L' flag with a str pattern")
                } else {
                    if (char == "u") throw source.error("bad inline flags: cannot use 'u' flag with a bytes pattern")
                }
                addFlags = addFlags or flag
                if (flag and ReFlags.TYPE_FLAGS != 0 && addFlags and ReFlags.TYPE_FLAGS != flag)
                    throw source.error("bad inline flags: flags 'a', 'u' and 'L' are incompatible")
                char = source.get() ?: throw source.error("missing -, : or )")
                if (char == ")" || char == "-" || char == ":") break
                if (flagOf(char) == null) {
                    throw source.error(if (isAlpha(char)) "unknown flag" else "missing -, : or )", len(char))
                }
            }
        }
        if (char == ")") {
            state.flags = state.flags or addFlags
            return null
        }
        if (addFlags and ReFlags.GLOBAL_FLAGS != 0) throw source.error("bad inline flags: cannot turn on global flag", 1)
        if (char == "-") {
            char = source.get() ?: throw source.error("missing flag")
            if (flagOf(char) == null) throw source.error(if (isAlpha(char)) "unknown flag" else "missing flag", len(char))
            while (true) {
                val flag = flagOf(char)!!
                if (flag and ReFlags.TYPE_FLAGS != 0) throw source.error("bad inline flags: cannot turn off flags 'a', 'u' and 'L'")
                delFlags = delFlags or flag
                char = source.get() ?: throw source.error("missing :")
                if (char == ":") break
                if (flagOf(char) == null) throw source.error(if (isAlpha(char)) "unknown flag" else "missing :", len(char))
            }
        }
        if (delFlags and ReFlags.GLOBAL_FLAGS != 0) throw source.error("bad inline flags: cannot turn off global flag", 1)
        if (addFlags and delFlags != 0) throw source.error("bad inline flags: flag turned on and off", 1)
        return addFlags to delFlags
    }

    // ── replacement templates ───────────────────────────────────────────────

    /** A piece of a parsed replacement: literal text, or a group's text. */
    sealed class TemplatePart {
        /** Literal text. */
        class Text(val text: String) : TemplatePart()
        /** The text of group [index]. */
        class Group(val index: Int) : TemplatePart()
    }

    /**
     * CPython's `parse_template`: [template] (code points; Latin-1 for
     * bytes) as literal text and group references, for a pattern with
     * [groups] groups and the names in [groupindex].
     */
    fun parseTemplate(template: IntArray, istext: Boolean, source: Any?, groups: Int, groupindex: Map<String, Int>): List<TemplatePart> {
        val s = ReTokenizer(template, istext, source)
        val result = ArrayList<TemplatePart>()
        val literal = StringBuilder()
        /** Ends the current run of literal text. */
        fun addliteral() {
            if (literal.isNotEmpty()) result.add(TemplatePart.Text(literal.toString()))
            literal.setLength(0)
        }
        /** Adds a reference to group [index], refusing one the pattern lacks. */
        fun addgroup(index: Int, pos: Int) {
            if (index > groups) throw s.error("invalid group reference $index", pos)
            addliteral()
            result.add(TemplatePart.Group(index))
        }
        while (true) {
            var thisTok = s.get() ?: break
            if (thisTok[0] == '\\' && thisTok.length > 1) {
                val c = thisTok[1]
                when {
                    c == 'g' -> {
                        if (!s.match("<")) throw s.error("missing <")
                        val name = s.getuntil(">", "group name")
                        val index: Int
                        if (!isAsciiDecimal(name)) {
                            s.checkgroupname(name, 1)
                            index = groupindex[name] ?: throw IndexError("unknown group name ${Py.repr(name)}")
                        } else {
                            val v = BigInteger(name)
                            if (v >= BigInteger.valueOf(ReFlags.MAXGROUPS.toLong()))
                                throw s.error("invalid group reference $v", len(name) + 1)
                            index = v.toInt()
                        }
                        addgroup(index, len(name) + 1)
                    }
                    c == '0' -> {
                        if (s.next.let { it != null && it.length == 1 && it[0] in OCTDIGITS }) {
                            thisTok += s.get()
                            if (s.next.let { it != null && it.length == 1 && it[0] in OCTDIGITS }) thisTok += s.get()
                        }
                        literal.appendCodePoint(thisTok.substring(1).toInt(8) and 0xFF)
                    }
                    c in DIGITS -> {
                        var isoctal = false
                        if (s.next.let { it != null && it.length == 1 && it[0] in DIGITS }) {
                            thisTok += s.get()
                            if (c in OCTDIGITS && thisTok[2] in OCTDIGITS &&
                                s.next.let { it != null && it.length == 1 && it[0] in OCTDIGITS }) {
                                thisTok += s.get()
                                isoctal = true
                                val v = thisTok.substring(1).toInt(8)
                                if (v > 0xFF) throw s.error("octal escape value $thisTok outside of range 0-0o377", len(thisTok))
                                literal.appendCodePoint(v)
                            }
                        }
                        if (!isoctal) addgroup(thisTok.substring(1).toInt(), len(thisTok) - 1)
                    }
                    else -> {
                        val e = ESCAPES[thisTok]
                        if (e != null) literal.appendCodePoint(e)
                        else {
                            if (isAsciiLetter(c)) throw s.error("bad escape $thisTok", len(thisTok))
                            literal.append(thisTok)
                        }
                    }
                }
            } else literal.append(thisTok)
        }
        addliteral()
        return result
    }
}
