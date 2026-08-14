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
}