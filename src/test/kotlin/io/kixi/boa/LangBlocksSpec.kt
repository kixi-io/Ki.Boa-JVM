package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.SyntaxError
import io.kixi.lang.EmbeddedLanguage
import io.kixi.lang.EmbeddedLanguages
import io.kixi.lang.EmbeddedSource
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith

/**
 * `lang Name { ... }` blocks in Boa, as KS has them (`docs/BoaRevDB-design.md`):
 * the language scans and reads its own block, Boa evaluates the
 * interpolations and passes their values, never their text. KD is always
 * there (Ki.KD); KQ comes with RevDB, so this spec registers a small
 * language that echoes what it was given.
 */
class LangBlocksSpec : FunSpec({

    /** Answers the block's text and the values, as Kotlin saw them. */
    val echo = object : EmbeddedLanguage {
        override val name = "Echo"
        override fun evaluate(source: EmbeddedSource, values: Map<String, Any?>): Any? =
            "${source.text.trim()} | " + values.entries.joinToString { "${it.key}=${it.value} (${it.value?.javaClass?.simpleName})" }
    }
    EmbeddedLanguages.register(echo)

    fun run(src: String): List<String> = Interpreter().execProgram(src)

    test("a KD block is a tag, with no quotes around it") {
        run("t = lang KD { compound name=\"aspirin\" mw=180.16Da }\nt['name'], t['mw']") shouldBe listOf("('aspirin', 180.16Da)")
    }

    test("interpolations are evaluated in the script and passed as values, by key") {
        run("n = 5\nlang Echo { from w in wells where w.n > \$n and w.x < \${n * 2} }") shouldBe
                listOf("'from w in wells where w.n > \$n and w.x < \${n * 2} | n=5 (Long), n * 2=10 (Long)'")
        run("wells = 96\nlang KD { plate count=\$wells }['count']") shouldBe listOf("96")
    }

    test("a block spans lines, and its comments and strings are its own, not Python's") {
        val src = """
            q = lang Echo {
                // the plate's wells: a '#' here is not a Python comment
                from w in wells   /* and } in a comment is text */
                where w.label == "A'1}"
            }
            q.startswith('// the plate')
        """.trimIndent()
        run(src) shouldBe listOf("True")
        Input.isComplete("q = lang Echo {\n  // it's open") shouldBe false
        Input.isComplete("q = lang Echo {\n  // it's open\n}") shouldBe true
    }

    test("lang stays an ordinary name; an unknown language is a SyntaxError") {
        run("lang = 'en'\nlang") shouldBe listOf("'en'")
        shouldThrow<SyntaxError> { run("lang Nope { x }") }.detail shouldStartWith "no embedded language named 'Nope'"
    }

    test("Python mode has no lang blocks; an error in a block names the language") {
        shouldThrow<SyntaxError> { run("# boa: python\nlang KD { a }") }.detail shouldBe "invalid syntax"
        shouldThrow<BoaError> { run("lang KD { a = = }") }.kind shouldBe "KDError"
        shouldThrow<SyntaxError> { run("lang Echo { \${1 +} }") }.detail shouldContain "invalid syntax"
    }
})
