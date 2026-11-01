package io.kixi.boa.expr

/**
 * Code-point string semantics for Boa — the string counterpart of [Num].
 *
 * Python 3's `str` is a sequence of Unicode *code points*; Kotlin's `String`
 * is a sequence of UTF-16 *chars*, which disagree whenever a supplementary
 * character (emoji, CJK Extension B, ...) occupies a surrogate pair. Boa
 * keeps Kotlin `String` as storage and defines every user-visible index,
 * length, and iteration step in code points, matching CPython exactly — the
 * decision, trade-offs, and performance plan are recorded in
 * `BoaStrings-design.md`.
 *
 * Every function here is *phase 1* of that plan: a per-operation [isFlat]
 * classification chooses between the char fast path (no conversion at all —
 * the overwhelmingly common case) and a surrogate-aware slow path. Phase 2
 * (the optimization milestone) caches the classification; nothing in this
 * API changes when it does.
 *
 * All public indices and lengths are code-point values. The only char-space
 * crossings are [charOffset] and [cpOffset], the conversion seam for callers
 * that must talk to char-based Java APIs (the regex engine, `Interop`).
 * Callers pass indices already normalized/clamped to `0..len(s)` — this
 * kernel converts and retrieves, it does not re-validate.
 */
object Str {

    /**
     * True when char indices and code-point indices coincide — no surrogate
     * *pair* anywhere in [s]. A lone (unpaired) surrogate is one char *and*
     * one code point, so it keeps a string flat; only supplementary
     * characters break the correspondence. This is the exact test, not a
     * conservative scan-for-surrogates: `codePointCount` is a single pass
     * the JIT handles well, and phase 2 caches its answer.
     */
    fun isFlat(s: String): Boolean = s.codePointCount(0, s.length) == s.length

    /** Python `len(s)` — the number of code points. */
    fun len(s: String): Int = s.codePointCount(0, s.length)

    /**
     * The code point at code-point index [i], as the 1-code-point string
     * Python indexing yields. [i] must already be normalized to `0..len-1`.
     */
    fun at(s: String, i: Int): String {
        if (isFlat(s)) return s[i].toString()
        val off = s.offsetByCodePoints(0, i)
        return String(Character.toChars(s.codePointAt(off)))
    }

    /**
     * `s[start:end]` with code-point bounds. Bounds must already be clamped
     * to `0 <= start <= end <= len(s)`.
     */
    fun sub(s: String, start: Int, end: Int): String {
        if (isFlat(s)) return s.substring(start, end)
        val a = s.offsetByCodePoints(0, start)
        val b = s.offsetByCodePoints(a, end - start)
        return s.substring(a, b)
    }

    /**
     * The string's code points, each as a 1-code-point string — the shape
     * Python iteration and `reversed(str)` produce. Materialized eagerly;
     * callers that stream (Py.iterator) call `.iterator()` on the result,
     * which is the same cost profile the previous char-wise `map` had.
     */
    fun codePoints(s: String): List<String> {
        if (isFlat(s)) return s.map { it.toString() }
        val out = ArrayList<String>(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            out.add(String(Character.toChars(cp)))
            i += Character.charCount(cp)
        }
        return out
    }

    /** Code-point index → char offset. [i] must be in `0..len(s)`. */
    fun charOffset(s: String, i: Int): Int =
        if (isFlat(s)) i else s.offsetByCodePoints(0, i)

    /** Char offset → code-point index. [off] must lie on a code-point boundary. */
    fun cpOffset(s: String, off: Int): Int =
        if (isFlat(s)) off else s.codePointCount(0, off)

    /**
     * First occurrence of [sub] within `s[start:end]` (code-point bounds,
     * already clamped), returned as a code-point index into [s], or -1 —
     * the primitive behind `str.find` / `str.index` / `in`.
     *
     * The search itself is Java's intrinsified char `indexOf`, with one
     * correctness screen on top: a char-level hit is a real match only when
     * neither of its edges splits a surrogate pair. That matters once
     * `chr()` can mint lone surrogates (legal in Python): the lone low
     * surrogate `chr(0xDC00)` must *not* be found inside `"😀"`, whose low
     * surrogate char is identical but is half of a different code point.
     * An invalid hit resumes the search one char later.
     *
     * An empty [sub] matches at [start], as in CPython (`"abc".find("") == 0`).
     */
    fun indexOf(s: String, sub: String, start: Int, end: Int): Int {
        if (sub.isEmpty()) return if (start <= end) start else -1
        val from = charOffset(s, start)
        val to = charOffset(s, end)
        var k = s.indexOf(sub, from)
        while (k >= 0 && k + sub.length <= to) {
            if (boundary(s, k) && boundary(s, k + sub.length)) return cpOffset(s, k)
            k = s.indexOf(sub, k + 1)
        }
        return -1
    }

    /**
     * Lexicographic comparison in *code-point* order — negative/zero/positive
     * like `compareTo`, but matching Python. Java's `String.compareTo` orders
     * by UTF-16 char, which disagrees with code-point order exactly when a
     * char in `U+E000..U+FFFF` meets a surrogate pair: CPython says
     * `"\uffff" < "😀"` (0xFFFF < 0x1F600), Java's char order says the
     * opposite (0xFFFF > 0xD83D). Flat strings — where every char *is* its
     * code point, lone surrogates included — keep the intrinsified
     * `compareTo`.
     */
    fun compare(a: String, b: String): Int {
        if (isFlat(a) && isFlat(b)) return a.compareTo(b)
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a.codePointAt(i)
            val cb = b.codePointAt(j)
            if (ca != cb) return ca - cb
            i += Character.charCount(ca)
            j += Character.charCount(cb)
        }
        return (a.length - i) - (b.length - j)
    }

    /** True when char offset [k] does not fall between the halves of a surrogate pair. */
    private fun boundary(s: String, k: Int): Boolean =
        k <= 0 || k >= s.length ||
                !(Character.isHighSurrogate(s[k - 1]) && Character.isLowSurrogate(s[k]))

    /** [s]'s code points as an array: the form the formatting engines walk. */
    fun cpArray(s: String): IntArray = s.codePoints().toArray()

    /** The one-code-point string for [cp]. */
    fun chr(cp: Int): String = String(Character.toChars(cp))

    /** [count] copies of the code point [cp]. */
    fun fill(cp: Int, count: Int): String = if (count <= 0) "" else chr(cp).repeat(count)

    // ── character classes, as CPython 3.12 defines them ─────────────────────
    //
    // Java 21 and CPython 3.12 both use Unicode 15.0, and Java's
    // `Character` properties agree with CPython's for every code point
    // these predicates read (checked across all 0x110000 code points),
    // with two exceptions kept small on purpose:
    //
    // - `isdigit` and `isnumeric` need CPython's Numeric_Type, which Java
    //   does not expose: the superscripts, circled digits and the like
    //   ([DIGIT_RANGES], 20 ranges) and the CJK ideographs that Unihan gives
    //   a numeric value ([CJK_NUMERALS]: 一, 三, 万, 億, ...).
    // - `isidentifier` uses Java's ID_Start / ID_Continue where CPython uses
    //   XID_Start / XID_Continue. They differ on 24 rare code points (U+037A,
    //   U+0E33, U+0EB3, U+2E2F, U+309B, U+309C, U+FC5E..U+FC63, U+FDFA,
    //   U+FDFB, the six even code points U+FE70..U+FE7E, U+FF9E, U+FF9F),
    //   which Boa accepts and CPython does not. A documented deviation.

    /**
     * CPython's whitespace (`str.isspace`, `split()`, `strip()`): bidi class
     * WS, B or S, or category Zs. Wider than Java's `isWhitespace`: it takes
     * U+0085 and the no-break spaces too.
     */
    fun isSpace(cp: Int): Boolean =
        if (cp < 0x80) cp == 0x20 || cp in 0x09..0x0D || cp in 0x1C..0x1F
        else cp == 0x85 || cp == 0x2028 || cp == 0x2029 ||
                Character.getType(cp).toByte() == Character.SPACE_SEPARATOR

    /** The line boundaries `str.splitlines` splits on (`\r\n` is handled by the caller). */
    fun isLineBreak(cp: Int): Boolean =
        cp == 0x0A || cp == 0x0D || cp == 0x0B || cp == 0x0C || cp in 0x1C..0x1E ||
                cp == 0x85 || cp == 0x2028 || cp == 0x2029

    /** Unicode's Cased property: Uppercase, Lowercase or a titlecase letter. */
    fun isCased(cp: Int): Boolean =
        Character.isUpperCase(cp) || Character.isLowerCase(cp) || Character.isTitleCase(cp)

    /**
     * Unicode's Case_Ignorable property: marks, format characters, modifier
     * letters and symbols, and the Word_Break MidLetter, MidNumLet and
     * Single_Quote characters ([CASE_IGNORABLE_PUNCT]).
     */
    fun isCaseIgnorable(cp: Int): Boolean = when (Character.getType(cp).toByte()) {
        Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.FORMAT,
        Character.MODIFIER_LETTER, Character.MODIFIER_SYMBOL -> true
        else -> cp in CASE_IGNORABLE_PUNCT
    }

    /** `str.isdecimal` for one code point: general category Nd. */
    fun isDecimal(cp: Int): Boolean = Character.getType(cp).toByte() == Character.DECIMAL_DIGIT_NUMBER

    /** `str.isdigit` for one code point: Numeric_Type Decimal or Digit. */
    fun isDigit(cp: Int): Boolean {
        if (isDecimal(cp)) return true
        var k = 0
        while (k < DIGIT_RANGES.size) {
            if (cp >= DIGIT_RANGES[k] && cp <= DIGIT_RANGES[k + 1]) return true
            k += 2
        }
        return false
    }

    /** `str.isnumeric` for one code point: any Numeric_Type. */
    fun isNumeric(cp: Int): Boolean {
        if (isDigit(cp)) return true
        val t = Character.getType(cp).toByte()
        return t == Character.LETTER_NUMBER || t == Character.OTHER_NUMBER || CJK_NUMERALS.contains(cp)
    }

    /** `str.isalpha` for one code point: the letter categories Lu, Ll, Lt, Lm, Lo. */
    fun isAlpha(cp: Int): Boolean = Character.isLetter(cp)

    /** `str.isalnum` for one code point, CPython's `isalpha or isdecimal or isdigit or isnumeric`. */
    fun isAlnum(cp: Int): Boolean = isAlpha(cp) || isNumeric(cp)

    /** The first code point of an identifier: `_` or ID_Start (see the note above on XID). */
    fun isIdentifierStart(cp: Int): Boolean = cp == '_'.code || Character.isUnicodeIdentifierStart(cp)

    /** Any later code point of an identifier: ID_Continue (see the note above on XID). */
    fun isIdentifierPart(cp: Int): Boolean =
        cp == '_'.code || (Character.isUnicodeIdentifierPart(cp) && !Character.isIdentifierIgnorable(cp))

    // ── case mappings, full (SpecialCasing) as in CPython ───────────────────

    /**
     * `str.upper`: Java's root-locale uppercasing applies the same full
     * mappings per code point (`'ß'` to `'SS'`) and has no context rules.
     */
    fun upper(s: String): String = s.uppercase()

    /** `str.lower`, with CPython's final-sigma rule and `'İ'` to `'i̇'`. */
    fun lower(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            appendLower(sb, s, i, cp)
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    /** `str.casefold`: full case folding, per code point ([appendFolded]). */
    fun casefold(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            appendFolded(sb, cp)
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    /** `str.swapcase`: uppercase code points lowered (final sigma included), lowercase ones uppered. */
    fun swapcase(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            when {
                Character.isUpperCase(cp) -> appendLower(sb, s, i, cp)
                Character.isLowerCase(cp) -> sb.append(chr(cp).uppercase())
                else -> sb.appendCodePoint(cp)
            }
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    /**
     * `str.title`: a code point after a cased one is lowered, any other is
     * titlecased. "Cased", not "letter": `'中a'.title()` is `'中A'`, and
     * `"they're"` becomes `"They'Re"`, exactly as CPython has it.
     */
    fun title(s: String): String {
        val sb = StringBuilder(s.length)
        var previousCased = false
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (previousCased) appendLower(sb, s, i, cp) else appendTitle(sb, cp)
            previousCased = isCased(cp)
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    /** `str.capitalize`: the first code point titlecased (CPython 3.8+), the rest lowered. */
    fun capitalize(s: String): String {
        if (s.isEmpty()) return s
        val sb = StringBuilder(s.length)
        val first = s.codePointAt(0)
        appendTitle(sb, first)
        var i = Character.charCount(first)
        while (i < s.length) {
            val cp = s.codePointAt(i)
            appendLower(sb, s, i, cp)
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    /** The full lowercase of [cp] at char offset [i] of [s]: `Σ` reads its context. */
    private fun appendLower(sb: StringBuilder, s: String, i: Int, cp: Int) {
        when (cp) {
            0x3A3 -> sb.appendCodePoint(if (finalSigma(s, i)) 0x3C2 else 0x3C3)
            0x130 -> sb.append("i̇")
            else -> sb.appendCodePoint(Character.toLowerCase(cp))
        }
    }

    /**
     * CPython's Final_Sigma test for the `Σ` at char offset [i]: a cased
     * code point before it and none after it, case-ignorable ones skipped.
     */
    private fun finalSigma(s: String, i: Int): Boolean {
        var j = i
        var before = -1
        while (j > 0) {
            val c = s.codePointBefore(j)
            j -= Character.charCount(c)
            if (!isCaseIgnorable(c)) { before = c; break }
        }
        if (before < 0 || !isCased(before)) return false
        j = i + 1
        while (j < s.length) {
            val c = s.codePointAt(j)
            if (!isCaseIgnorable(c)) return !isCased(c)
            j += Character.charCount(c)
        }
        return true
    }

    /**
     * The full titlecase of [cp]. Java gives the simple mapping; where that
     * leaves a lowercase letter alone but its full uppercase is several
     * code points (`ß`, `ﬁ`), the titlecase is that uppercase's first code
     * point and the rest lowered (`Ss`, `Fi`). [TITLE_SPECIAL] holds the ten
     * SpecialCasing entries that rule does not produce.
     */
    private fun appendTitle(sb: StringBuilder, cp: Int) {
        TITLE_SPECIAL[cp]?.let { sb.append(it); return }
        val t = Character.toTitleCase(cp)
        if (t == cp && !Character.isTitleCase(cp)) {
            val u = chr(cp).uppercase()
            if (u.codePointCount(0, u.length) > 1) {
                val first = u.codePointAt(0)
                sb.appendCodePoint(first)
                var k = Character.charCount(first)
                while (k < u.length) {
                    val c = u.codePointAt(k)
                    sb.appendCodePoint(Character.toLowerCase(c))
                    k += Character.charCount(c)
                }
                return
            }
        }
        sb.appendCodePoint(t)
    }

    /**
     * The full case folding of [cp]: its full uppercase, lowered code point
     * by code point (`ß` to `ss`, `ς` to `σ`), except where CaseFolding.txt
     * says otherwise: `İ` folds to `i̇`, `ı` stays, `ẞ` folds to `ss`, and
     * Cherokee folds to its uppercase letters. Exact for Unicode 15.0.
     */
    private fun appendFolded(sb: StringBuilder, cp: Int) {
        when {
            cp == 0x130 -> sb.append("i̇")
            cp == 0x131 -> sb.appendCodePoint(cp)
            cp == 0x1E9E -> sb.append("ss")
            cp in 0x13A0..0x13FD || cp in 0xAB70..0xABBF -> sb.appendCodePoint(Character.toUpperCase(cp))
            else -> {
                val u = chr(cp).uppercase()
                var k = 0
                while (k < u.length) {
                    val c = u.codePointAt(k)
                    sb.appendCodePoint(Character.toLowerCase(c))
                    k += Character.charCount(c)
                }
            }
        }
    }

    /** Word_Break MidLetter, MidNumLet and Single_Quote: the punctuation in Case_Ignorable. */
    private val CASE_IGNORABLE_PUNCT = setOf(
        0x27, 0x2E, 0x3A, 0xB7, 0x387, 0x55F, 0x5F4, 0x2018, 0x2019, 0x2024, 0x2027,
        0xFE13, 0xFE52, 0xFE55, 0xFF07, 0xFF0E, 0xFF1A
    )

    /** Numeric_Type Digit code points outside category Nd, as inclusive ranges. */
    private val DIGIT_RANGES = intArrayOf(
        0xB2, 0xB3, 0xB9, 0xB9, 0x1369, 0x1371, 0x19DA, 0x19DA, 0x2070, 0x2070,
        0x2074, 0x2079, 0x2080, 0x2089, 0x2460, 0x2468, 0x2474, 0x247C, 0x2488, 0x2490,
        0x24EA, 0x24EA, 0x24F5, 0x24FD, 0x24FF, 0x24FF, 0x2776, 0x277E, 0x2780, 0x2788,
        0x278A, 0x2792, 0x10A40, 0x10A43, 0x10E60, 0x10E68, 0x11052, 0x1105A, 0x1F100, 0x1F10A
    )

    /** CJK ideographs with a Unihan numeric value, which CPython counts as numeric. */
    private val CJK_NUMERALS: Set<Int> = (
        "㐅㒃㠪㭍一七万三九二五亖亿什仟仨伍佰億兆兩八六十千卄卅卌叁参參叄四壱壹幺廾廿弌弍弎弐拾捌柒漆玖百肆萬貮貳贰阡陆陌陸零" +
                "參拾兩零六陸什" +
                "𠀁𠁤𠃢𠄡𠤪𠦃𠦌𠦜" +
                "𠫪𠫽𠬙𢎐𢦘𣬛𦉭廾"
            ).codePoints().toArray().toHashSet()

    /** SpecialCasing titlecase entries that [appendTitle]'s rule does not derive. */
    private val TITLE_SPECIAL: Map<Int, String> = mapOf(
        0x149 to "ʼN",
        0x1FB2 to "Ὰͅ", 0x1FB4 to "Άͅ", 0x1FB7 to "ᾼ͂",
        0x1FC2 to "Ὴͅ", 0x1FC4 to "Ήͅ", 0x1FC7 to "ῌ͂",
        0x1FF2 to "Ὼͅ", 0x1FF4 to "Ώͅ", 0x1FF7 to "ῼ͂"
    )
}