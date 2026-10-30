package io.kixi.boa

/**
 * Top-level metadata for the Boa language runtime.
 *
 * Boa is the Python-syntax member of the Ki language family, sitting alongside
 * KD (Ki Data) and KS (Ki Script). This object is the single place to read the
 * running version, which is injected at build time into `boa-version.txt`
 * (see the `processResources` task in build.gradle.kts).
 */
object Boa {

    /** The Boa runtime version (e.g. "0.1.0"), or "dev" if run without resources. */
    val VERSION: String =
        Boa::class.java.getResourceAsStream("/boa-version.txt")
            ?.bufferedReader()
            ?.use { it.readText().trim() }
            ?.takeIf { it.isNotEmpty() }
            ?: "dev"

    /** Short banner shown by the REPL. */
    val BANNER: String = "Boa $VERSION — Python-syntax scripting for the Ki universe"

    /**
     * Boa's hard keywords: never usable as names, in any mode. These are the
     * Python 3 keywords Boa implements (`as` included); a host validating
     * names (a spreadsheet's defined names) reads this instead of mirroring
     * the lexer.
     */
    @JvmField
    val KEYWORDS: Set<String> = io.kixi.boa.expr.Lexer.KEYWORD_NAMES.toSortedSet()

    /**
     * Boa's soft keywords (Ki syntax): keywords only where Boa's grammar
     * expects them, legal names everywhere else and in every mode, as
     * Python's own `match` is (`when = 5` is valid Boa).
     */
    @JvmField
    val SOFT_KEYWORDS: Set<String> = sortedSetOf("matches", "say", "when")
}
