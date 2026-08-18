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
    val BANNER: String = "Boa $VERSION — Python-syntax scripting for the Ki universe."
}
