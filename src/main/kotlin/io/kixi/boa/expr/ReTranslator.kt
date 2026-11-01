package io.kixi.boa.expr

import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/**
 * A Python pattern compiled for `java.util.regex`.
 *
 * @property pattern the pattern itself.
 * @property advancing the same pattern refusing an empty match where the
 *   search starts: what CPython's scanner uses after an empty match
 *   (`must_advance`), so `re.findall('|a', 'a')` is `['', 'a', '']`.
 * @property javaGroup each Python group's number in [pattern], which has
 *   hidden groups of its own for conditionals (group 0 is 0).
 * @property parentGroup each Python group's nearest enclosing group, 0 at
 *   the top level: how [ReMatch] tells which group closed last.
 * @property negated true for each group inside a negative look-around
 *   (`(?!(a))`), which never holds a value once the match succeeds: CPython
 *   restores the groups when the assertion succeeds, while Java keeps what
 *   the failed inner match captured.
 */
internal class ReProgram(
    val pattern: Pattern,
    val advancing: Pattern,
    val javaGroup: IntArray,
    val parentGroup: IntArray,
    val negated: BooleanArray
)

/**
 * Writes a parsed Python pattern ([ReParser]) as a `java.util.regex`
 * pattern with the same meaning. Python's syntax is never handed to Java:
 * every element is written out explicitly, so the two engines' differences
 * in defaults cannot leak through.
 *
 * - Python's `\w`, `\d`, `\s` for str patterns are `[\p{L}\p{N}_]`,
 *   `\p{Nd}` and CPython's whitespace list (checked equal over every code
 *   point); with `re.ASCII`, and for bytes patterns, the ASCII sets.
 * - `.` excludes only `\n`; `^`, `$`, `\A`, `\Z`, `\b` and `\B` are
 *   lookarounds with Python's definitions (`$` before a final `\n`, `^`
 *   in MULTILINE after any `\n` including a last one, `\b` by Python's
 *   `\w`, neither `\b` nor `\B` matching in an empty string).
 * - Named groups become numbered groups (Java's group names cannot hold
 *   `_`), and backreferences use the numbers.
 * - `(?(1)yes|no)`, which Java lacks, tests an empty hidden group placed
 *   at the end of group 1: a backreference to it matches only when group 1
 *   has matched.
 * - IGNORECASE is Java's case-insensitive mode (Unicode case unless ASCII),
 *   plus the few case partners only CPython knows ([ReFlags.CASE_EXTRAS]).
 * - Look-behinds must have a fixed width, as CPython's compiler requires.
 */
internal object ReTranslator {

    private const val ANY = "[\\x{0}-\\x{10FFFF}]"

    /**
     * A comment naming a character outside the BMP, which every str pattern
     * ends with. `java.util.regex` works by code point only where the
     * pattern's text holds such a character: its search loop steps over
     * surrogate pairs when the pattern has one anywhere, and each
     * look-behind steps back by code point when one follows it in the
     * pattern. Without this, a search could start inside an emoji,
     * `(?<=😀)z` would test half of the emoji, and `\b` would not see the
     * letter `𝐀`. Python positions are always code points. The comment
     * matches nothing.
     */
    private val CODE_POINT_MODE = "(?x:# " + String(Character.toChars(0x10FFFF)) + "\n)"

    private const val UNI_WORD = "\\p{L}\\p{N}_"
    private const val UNI_DIGIT = "\\p{Nd}"
    private const val UNI_SPACE =
        "\\x{9}-\\x{d}\\x{1c}-\\x{20}\\x{85}\\x{a0}\\x{1680}\\x{2000}-\\x{200a}\\x{2028}\\x{2029}\\x{202f}\\x{205f}\\x{3000}"
    private const val ASCII_WORD = "a-zA-Z0-9_"
    private const val ASCII_DIGIT = "0-9"
    private const val ASCII_SPACE = "\\x{9}-\\x{d}\\x{20}"

    /** Compiles [tree] (with the final [state]) for a str or bytes pattern. */
    fun translate(tree: ReSeq, state: ReParserState, istext: Boolean): ReProgram {
        val e = Emitter(istext, state)
        e.number(tree, 0)
        e.seq(tree, state.flags)
        val body = e.sb.toString()
        val tail = if (istext) CODE_POINT_MODE else ""
        val flags = state.flags
        var javaFlags = 0
        if (flags and ReFlags.IGNORECASE != 0) {
            javaFlags = javaFlags or Pattern.CASE_INSENSITIVE
            if (e.unicodeCase(flags)) javaFlags = javaFlags or Pattern.UNICODE_CASE
        }
        return try {
            ReProgram(
                Pattern.compile(body + tail, javaFlags),
                Pattern.compile("(?:$body)(?!\\G)$tail", javaFlags),
                e.javaGroup, e.parent, e.negated
            )
        } catch (x: PatternSyntaxException) {
            throw BoaUnsupported("this pattern needs a construct java.util.regex lacks: ${x.description}")
        }
    }

    /** Writes one pattern: numbers its groups, then its elements, tracking the flags in force. */
    private class Emitter(val istext: Boolean, val state: ReParserState) {
        val sb = StringBuilder()
        val javaGroup = IntArray(state.groups)
        val parent = IntArray(state.groups)
        val negated = BooleanArray(state.groups)
        private val hidden = IntArray(state.groups) { -1 }
        private val conditioned = HashSet<Int>()
        private var nextJava = 1

        // ── group numbering ─────────────────────────────────────────────────

        /** Numbers the Java groups in the order their `(` will be written: Python's groups and the hidden ones. */
        fun number(s: ReSeq, enclosing: Int) {
            collectConditions(s)
            assign(s, enclosing, false)
        }

        /** Notes the groups `(?(n)...)` tests, which need a hidden group. */
        private fun collectConditions(s: ReSeq) {
            for (n in s.nodes) {
                if (n is ReNode.GroupRefExists) conditioned.add(n.gid)
                children(n).forEach { collectConditions(it) }
            }
        }

        /** Numbers the groups in [s] in order, with their enclosing group and whether a negative look-around holds them. */
        private fun assign(s: ReSeq, enclosing: Int, inNegative: Boolean) {
            for (n in s.nodes) {
                if (n is ReNode.Group && n.gid != null) {
                    javaGroup[n.gid] = nextJava++
                    parent[n.gid] = enclosing
                    negated[n.gid] = inNegative
                    assign(n.body, n.gid, inNegative)
                    if (n.gid in conditioned) hidden[n.gid] = nextJava++
                } else {
                    val neg = inNegative || (n is ReNode.Assert && n.negated)
                    children(n).forEach { assign(it, enclosing, neg) }
                }
            }
        }

        /** The sequences inside [n]. */
        private fun children(n: ReNode): List<ReSeq> = when (n) {
            is ReNode.Branch -> n.alternatives
            is ReNode.Group -> listOf(n.body)
            is ReNode.Repeat -> listOf(n.body)
            is ReNode.GroupRefExists -> listOfNotNull(n.yes, n.no)
            is ReNode.Assert -> listOf(n.body)
            is ReNode.Atomic -> listOf(n.body)
            else -> emptyList()
        }

        // ── flags ───────────────────────────────────────────────────────────

        /** True when `\w`, `\d`, `\s` and case folding are ASCII-only under flags [f]. */
        private fun ascii(f: Int): Boolean = !istext || f and (ReFlags.ASCII or ReFlags.LOCALE) != 0
        /** True under IGNORECASE. */
        private fun ignoreCase(f: Int): Boolean = f and ReFlags.IGNORECASE != 0
        /** True when case is ignored by Unicode rules (Java's UNICODE_CASE). */
        fun unicodeCase(f: Int): Boolean = ignoreCase(f) && !ascii(f)

        /** The Java group opening that switches case matching from [outer]'s to [inner]'s, or null when they agree. */
        private fun caseSwitch(outer: Int, inner: Int): String? {
            if (ignoreCase(outer) == ignoreCase(inner) && unicodeCase(outer) == unicodeCase(inner)) return null
            return when {
                unicodeCase(inner) -> "(?iu:"
                ignoreCase(inner) -> "(?i-u:"
                else -> "(?-i:"
            }
        }

        // ── elements ────────────────────────────────────────────────────────

        /** Writes the elements of [s] under flags [f]. */
        fun seq(s: ReSeq, f: Int) { for (n in s.nodes) node(n, f) }

        /** Writes one element under flags [f]. */
        private fun node(n: ReNode, f: Int) {
            when (n) {
                is ReNode.Literal -> {
                    val extras = caseExtras(n.cp, f)
                    if (extras == null) literal(n.cp)
                    else { sb.append('['); literal(n.cp); extras.forEach { literal(it) }; sb.append(']') }
                }
                is ReNode.NotLiteral -> {
                    sb.append("[^"); literal(n.cp); caseExtras(n.cp, f)?.forEach { literal(it) }; sb.append(']')
                }
                ReNode.AnyChar -> sb.append(if (f and ReFlags.DOTALL != 0) ANY else "[^\\n]")
                is ReNode.In -> set(n.items, f)
                is ReNode.Branch ->
                    // One character per alternative (`a|b|[xy]`) is a set, as CPython's parser makes it;
                    // Java then repeats it without recursing once per character.
                    if (n.alternatives.all { singleChar(it) }) {
                        set(n.alternatives.flatMap { alt ->
                            when (val only = alt.nodes[0]) {
                                is ReNode.Literal -> listOf(ReSetItem.Lit(only.cp))
                                else -> (only as ReNode.In).items
                            }
                        }, f)
                    } else {
                        sb.append("(?:")
                        n.alternatives.forEachIndexed { i, alt -> if (i > 0) sb.append('|'); seq(alt, f) }
                        sb.append(')')
                    }
                is ReNode.Group -> {
                    val inner = (f or n.addFlags) and n.delFlags.inv()
                    if (n.gid != null) {
                        sb.append('(')
                        seq(n.body, inner)
                        if (hidden[n.gid] >= 0) sb.append("()")
                        sb.append(')')
                    } else {
                        sb.append(caseSwitch(f, inner) ?: "(?:")
                        seq(n.body, inner)
                        sb.append(')')
                    }
                }
                is ReNode.Repeat -> {
                    sb.append("(?:")
                    seq(n.body, f)
                    sb.append(')')
                    if (n.min > Int.MAX_VALUE) throw BoaUnsupported("a repeat count above ${Int.MAX_VALUE} is not supported")
                    // A bound past Int.MAX_VALUE cannot be reached by any JVM string, so it is no bound at all.
                    if (n.max >= Int.MAX_VALUE.toLong()) sb.append('{').append(n.min).append(",}")
                    else sb.append('{').append(n.min).append(',').append(n.max).append('}')
                    when (n.kind) {
                        ReRepeat.MIN -> sb.append('?')
                        ReRepeat.POSSESSIVE -> sb.append('+')
                        ReRepeat.MAX -> {}
                    }
                }
                is ReNode.At -> at(n.kind, f)
                is ReNode.GroupRef -> sb.append("(?:\\").append(javaGroup[n.gid]).append(')')
                is ReNode.GroupRefExists -> {
                    val h = hidden[n.gid]
                    sb.append("(?:(?=\\").append(h).append(")(?:")
                    seq(n.yes, f)
                    sb.append(")|(?!\\").append(h).append(")(?:")
                    n.no?.let { seq(it, f) }
                    sb.append("))")
                }
                is ReNode.Assert -> {
                    if (n.behind) {
                        val w = n.body.width()
                        if (w[0] > ReFlags.MAXCODE) throw RePatternError("looks too much behind", null, null)
                        if (w[0] != w[1]) throw RePatternError("look-behind requires fixed-width pattern", null, null)
                    }
                    sb.append(
                        when {
                            n.behind && n.negated -> "(?<!"
                            n.behind -> "(?<="
                            n.negated -> "(?!"
                            else -> "(?="
                        }
                    )
                    seq(n.body, f)
                    sb.append(')')
                }
                is ReNode.Atomic -> { sb.append("(?>"); seq(n.body, f); sb.append(')') }
            }
        }

        /** True for an alternative that is one literal or one set that is not negated. */
        private fun singleChar(alt: ReSeq): Boolean {
            val only = alt.nodes.singleOrNull() ?: return false
            return only is ReNode.Literal || (only is ReNode.In && only.items.firstOrNull() !== ReSetItem.Negate)
        }

        /** The case partners of [cp] that CPython matches under IGNORECASE and Java does not. */
        private fun caseExtras(cp: Int, f: Int): IntArray? =
            if (unicodeCase(f)) ReFlags.CASE_EXTRAS[cp] else null

        /** A code point as pattern text: ASCII letters and digits as they are, anything else as `\x{...}`. */
        private fun literal(cp: Int) {
            if (cp in 'a'.code..'z'.code || cp in 'A'.code..'Z'.code || cp in '0'.code..'9'.code) sb.append(cp.toChar())
            else sb.append("\\x{").append(Integer.toHexString(cp)).append('}')
        }

        /** Writes a character set, negated when it starts with [ReSetItem.Negate]. */
        private fun set(items: List<ReSetItem>, f: Int) {
            sb.append('[')
            if (items.firstOrNull() === ReSetItem.Negate) sb.append('^')
            for (item in items) {
                when (item) {
                    ReSetItem.Negate -> {}
                    is ReSetItem.Lit -> { literal(item.cp); caseExtras(item.cp, f)?.forEach { literal(it) } }
                    is ReSetItem.Range -> {
                        literal(item.lo); sb.append('-'); literal(item.hi)
                        if (unicodeCase(f)) for ((k, partners) in ReFlags.CASE_EXTRAS)
                            if (k in item.lo..item.hi) partners.forEach { literal(it) }
                    }
                    is ReSetItem.Category -> category(item.cat, f)
                }
            }
            sb.append(']')
        }

        /** A category as the inside of a character set. */
        private fun category(cat: ReCategory, f: Int) {
            val a = ascii(f)
            when (cat) {
                ReCategory.DIGIT -> sb.append(if (a) ASCII_DIGIT else UNI_DIGIT)
                ReCategory.NOT_DIGIT -> sb.append("[^").append(if (a) ASCII_DIGIT else UNI_DIGIT).append(']')
                ReCategory.SPACE -> sb.append(if (a) ASCII_SPACE else UNI_SPACE)
                ReCategory.NOT_SPACE -> sb.append("[^").append(if (a) ASCII_SPACE else UNI_SPACE).append(']')
                ReCategory.WORD -> sb.append(if (a) ASCII_WORD else UNI_WORD)
                ReCategory.NOT_WORD -> sb.append("[^").append(if (a) ASCII_WORD else UNI_WORD).append(']')
            }
        }

        /** Writes an anchor or word boundary with Python's definition. */
        private fun at(kind: ReAt, f: Int) {
            val multiline = f and ReFlags.MULTILINE != 0
            val w = "[" + (if (ascii(f)) ASCII_WORD else UNI_WORD) + "]"
            sb.append(
                when (kind) {
                    ReAt.BEGINNING -> if (multiline) "(?<![^\\n])" else "\\A"
                    ReAt.BEGINNING_STRING -> "\\A"
                    ReAt.END -> if (multiline) "(?=\\n|\\z)" else "(?=\\n?\\z)"
                    ReAt.END_STRING -> "\\z"
                    ReAt.BOUNDARY -> "(?:(?<=$w)(?!$w)|(?<!$w)(?=$w))"
                    ReAt.NON_BOUNDARY -> "(?:(?<=$w)(?=$w)|(?<!$w)(?!$w)(?:(?<=$ANY)|(?=$ANY)))"
                }
            )
        }
    }
}
