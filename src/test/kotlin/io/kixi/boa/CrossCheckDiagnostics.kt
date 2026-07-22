package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.SyntaxError
import io.kotest.core.spec.style.FunSpec
import java.io.File

/**
 * Diagnostic tool: runs every CPython cross-check suite through Boa and
 * writes the *actual* output to `build/crosscheck-actual/`, one file per
 * suite. When a cross-check test in a spec fails, diff Boa's actual output
 * against the CPython-generated expected file to see exactly where the two
 * diverge:
 *
 * ```
 * ./gradlew cleanTest test
 * diff src/test/resources/crosscheck/hof_expected.txt build/crosscheck-actual/hof_actual.txt
 * ```
 *
 * Unlike the spec replays, this catches *any* exception — a non-Boa error
 * (a Kotlin crash) is written into the output marked with `!!!`, pointing
 * at the exact case and statement that broke.
 */
class CrossCheckDiagnostics : FunSpec({

    val suites = listOf(
        "lambda_cases.txt",
        "lambda_random_cases.txt",
        "hof_cases.txt",
        "hof_random_cases.txt",
        "attr_cases.txt",
        "attr_random_cases.txt"
    )

    fun load(name: String): String =
        javaClass.getResourceAsStream("/crosscheck/$name")!!.bufferedReader().readText()

    /** REPL-format replay, mirroring the spec replays and harness/oracle.py. */
    fun boaReplOutput(casesText: String): String {
        val sb = StringBuilder()
        val cases = casesText.split("#===").map { it.trim('\n') }.filter { it.isNotBlank() }
        for ((i, case) in cases.withIndex()) {
            sb.append("=== case $i ===\n")
            val interp = Interpreter()
            val buffer = Input.Buffer()
            for (line in case.split("\n") + listOf("")) {
                if (buffer.isEmpty && line.isBlank()) continue
                if (!buffer.push(line)) continue
                val original = System.out
                val bytes = java.io.ByteArrayOutputStream()
                System.setOut(java.io.PrintStream(bytes, true, Charsets.UTF_8))
                try {
                    interp.exec(buffer.take()) { echo -> println(echo) }
                } catch (e: SyntaxError) {
                    sb.append(bytes.toString(Charsets.UTF_8))
                    sb.append("${e.kind}: <syntax>\n")
                    continue
                } catch (e: BoaError) {
                    sb.append(bytes.toString(Charsets.UTF_8))
                    sb.append(e.render()).append("\n")
                    continue
                } catch (e: Throwable) {
                    sb.append(bytes.toString(Charsets.UTF_8))
                    sb.append("!!! ${e.javaClass.simpleName}: ${e.message}\n")
                    continue
                } finally {
                    System.setOut(original)
                }
                sb.append(bytes.toString(Charsets.UTF_8))
            }
        }
        return sb.toString()
    }

    test("write Boa's actual cross-check output to build/crosscheck-actual/") {
        val dir = File("build/crosscheck-actual")
        dir.mkdirs()
        for (suite in suites) {
            val out = suite.removeSuffix("_cases.txt") + "_actual.txt"
            File(dir, out).writeText(boaReplOutput(load(suite)))
        }
    }
})