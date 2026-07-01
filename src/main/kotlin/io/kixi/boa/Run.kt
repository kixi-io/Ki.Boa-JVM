package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.Evaluator
import java.io.File
import kotlin.system.exitProcess

/**
 * Command-line entry point for `boa` — the non-interactive runner.
 *
 * The fat runtime JAR's manifest `Main-Class` is `io.kixi.boa.Run` (see the
 * `runtimeJar` task), and the `boa` launcher script points here. It evaluates
 * one expression per line and prints each result using Python `repr` formatting.
 *
 * Usage:
 * ```
 *   boa FILE          Evaluate each line of FILE (a .boa file)
 *   boa -c "EXPR"     Evaluate a single expression
 *   boa               Read expressions from stdin, one per line
 *   boa -v            Print version
 *   boa -h            Show help
 * ```
 * Lines may contain `#` comments and blank lines, which are ignored.
 */
object Run {
    @JvmStatic
    fun main(args: Array<String>) {
        when {
            args.isEmpty() ->
                runLines(generateSequence(::readLine))

            args[0] == "-c" -> {
                if (args.size < 2) fail("boa: option -c requires an argument")
                evalAndPrint(args[1])
            }

            args[0] == "-v" || args[0] == "--version" ->
                println("Boa ${Boa.VERSION}")

            args[0] == "-h" || args[0] == "--help" ->
                printUsage()

            else -> {
                val f = File(args[0])
                if (!f.exists()) fail("boa: can't open file '${args[0]}': no such file")
                runLines(f.readLines().asSequence())
            }
        }
    }

    private fun runLines(lines: Sequence<String>) {
        var hadError = false
        for (raw in lines) {
            val line = stripComment(raw).trim()
            if (line.isEmpty()) continue
            if (!evalAndPrint(line)) hadError = true
        }
        if (hadError) exitProcess(1)
    }

    /** Returns true on success, false if an error was reported. */
    private fun evalAndPrint(src: String): Boolean = try {
        println(Evaluator.evalToString(src))
        true
    } catch (e: BoaError) {
        System.err.println(e.render())
        false
    } catch (e: Exception) {
        System.err.println("Error: ${e.message}")
        false
    }

    private fun stripComment(line: String): String {
        val hash = line.indexOf('#')
        return if (hash >= 0) line.substring(0, hash) else line
    }

    private fun fail(msg: String): Nothing {
        System.err.println(msg)
        exitProcess(2)
    }

    private fun printUsage() {
        println(
            """
            ${Boa.BANNER}

            Usage:
              boa FILE          Evaluate each line of FILE (a .boa file)
              boa -c "EXPR"     Evaluate a single expression
              boa               Read expressions from stdin, one per line
              boa -v            Print version
              boa -h            Show this help

            Supported: + - * / // % ** and parentheses, over Python int/float literals
            (decimal, 0x/0o/0b, underscores, exponents). Launch the REPL with 'boar'.
            """.trimIndent()
        )
    }
}
