package io.kixi.boa

import io.kixi.boa.expr.SyntaxError

/**
 * A Boa language extension that can be switched off to constrain code to the
 * plain Python subset (needed for interop with regular Python tooling).
 */
enum class BoaFeature(val id: String) {
    /** Ki types (`Dec`, and future additions) available as builtin names. */
    KI_TYPES("ki_types"),

    /**
     * Runtime enforcement of variable type annotations: `x: int = 5` binds a
     * constraint checked on every later assignment to `x`. With this feature
     * off, annotations are evaluated and discarded, exactly like CPython.
     */
    TYPE_ENFORCEMENT("type_enforcement"),

    /**
     * Boa syntax extensions beyond Python — currently the `when`
     * statement/expression and the range literals `..` / `..<`. `when` is a
     * *soft* keyword (like Python's own `match`), so it remains a legal
     * identifier in every mode; with this feature off the constructs are
     * simply never recognized, and `when x:` or `1..5` fail with the same
     * `SyntaxError: invalid syntax` CPython would give.
     */
    KI_SYNTAX("ki_syntax");

    companion object {
        fun forId(id: String): BoaFeature? = entries.firstOrNull { it.id == id }
    }
}

/**
 * The set of Boa extensions enabled for a scope (a file, a REPL session, or —
 * once Boa has classes — an individual class).
 *
 * The scope selects its capabilities with a pragma comment, which is inert in
 * regular Python:
 *
 * ```python
 * # boa: python                     ← strict Python subset (all extensions off)
 * # boa: full                       ← everything on (the default)
 * # boa: ki_types                   ← only the listed features
 * # boa: full -type_enforcement     ← full minus the listed features
 * ```
 *
 * The pragma may appear anywhere a statement could (typically line 1 of a
 * file); it applies from that point on.
 */
class Capabilities private constructor(private val features: Set<BoaFeature>) {

    fun has(feature: BoaFeature): Boolean = features.contains(feature)

    /** True when no Boa extensions are enabled — i.e. the strict Python subset. */
    val isPythonSubset: Boolean get() = features.isEmpty()

    override fun toString(): String =
        if (features.isEmpty()) "python"
        else if (features.size == BoaFeature.entries.size) "full"
        else features.joinToString(",") { it.id }

    companion object {
        /** Strict Python subset: all Boa extensions off. */
        val PYTHON = Capabilities(emptySet())

        /** All Boa extensions on (the default). */
        val FULL = Capabilities(BoaFeature.entries.toSet())

        fun of(vararg features: BoaFeature) = Capabilities(features.toSet())

        private val PRAGMA = Regex("""^\s*#\s*boa\s*:\s*(.+?)\s*$""")

        /**
         * Parses a `# boa: ...` pragma line. Returns null if [line] is not a
         * pragma; raises [SyntaxError] for a malformed one.
         */
        fun parsePragma(line: String): Capabilities? {
            val m = PRAGMA.find(line) ?: return null
            val spec = m.groupValues[1]
            var features: MutableSet<BoaFeature>? = null
            for (word in spec.split(Regex("""[\s,]+"""))) {
                if (word.isEmpty()) continue
                when {
                    word == "python" -> features = HashSet()
                    word == "full" -> features = BoaFeature.entries.toMutableSet()
                    word.startsWith("-") -> {
                        val f = BoaFeature.forId(word.substring(1))
                            ?: throw SyntaxError("unknown Boa feature '${word.substring(1)}'")
                        (features ?: BoaFeature.entries.toMutableSet().also { features = it }).remove(f)
                    }
                    else -> {
                        val f = BoaFeature.forId(word)
                            ?: throw SyntaxError("unknown Boa capability mode or feature '$word'")
                        (features ?: HashSet<BoaFeature>().also { features = it }).add(f)
                    }
                }
            }
            return Capabilities(features ?: emptySet())
        }
    }
}
