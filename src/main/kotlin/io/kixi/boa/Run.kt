package io.kixi.boa

import io.kixi.boa.tools.runFile
import io.kixi.boa.tools.runProgram
import kotlin.system.exitProcess

/**
 * Command-line entry point for `boa`, the non-interactive script runner. The
 * `boa` launchers and the runtime JAR's manifest name this class.
 *
 * Usage:
 * ```
 *   boa FILE [ARG...]          Run FILE, with sys.argv set to FILE and the ARGs
 *   boa -c "CODE" [ARG...]     Run CODE, printing each expression's value
 *   boa                        Run a program read from stdin
 *   boa -v                     Print the version
 *   boa -h                     Show help
 * ```
 * A file runs as it does under `boar FILE` (see [runFile]): as in Python, only
 * what the script prints is shown. `-c` also shows the values of expressions,
 * as the REPL does, so it works as a calculator.
 */
object Run {
    @JvmStatic
    fun main(args: Array<String>) {
        exitProcess(run(args))
    }

    /** Runs the command line [args] and returns the process exit code. */
    internal fun run(args: Array<String>): Int {
        val first = args.firstOrNull()
        return when {
            first == null -> {
                val src = System.`in`.bufferedReader().readText()
                runProgram(Interpreter().apply { argv = listOf("") }) { it.execProgram(src) }
            }

            first == "-c" -> {
                if (args.size < 2) return usageError("option -c requires an argument")
                val interp = Interpreter().apply { argv = listOf("-c") + args.drop(2) }
                runProgram(interp) { it.exec(it.compile(args[1]), ::println) }
            }

            first == "-v" || first == "--version" -> {
                println("Boa ${Boa.VERSION}")
                0
            }

            first == "-h" || first == "--help" -> {
                println(HELP)
                0
            }

            first.startsWith("-") -> usageError("unknown option $first (try boa -h)")

            else -> runFile(args, "boa")
        }
    }

    private fun usageError(message: String): Int {
        System.err.println("boa: $message")
        return 2
    }

    private val HELP = """
        ${Boa.BANNER}

        Usage:
          boa FILE [ARG...]          Run FILE, with sys.argv set to FILE and the ARGs
          boa -c "CODE" [ARG...]     Run CODE, printing each expression's value
          boa                        Run a program read from stdin
          boa -v                     Print the version
          boa -h                     Show this help

        Start the REPL with 'boar'.
    """.trimIndent()
}
