package io.kixi.boa

import io.kixi.boa.expr.BoaError
import java.io.File
import kotlin.system.exitProcess

/**
 * Command-line entry point for `boa` — the non-interactive runner.
 *
 * The fat runtime JAR's manifest `Main-Class` is `io.kixi.boa.Run` (see the
 * `runtimeJar` task), and the `boa` launcher script points here. It executes
 * a program one line at a time in a single persistent [Interpreter], echoing
 * each expression statement's value using Python `repr` formatting.
 *
 * Usage:
 * ```
 *   boa FILE          Run FILE (a .boa file), one statement line at a time
 *   boa -c "CODE"     Run a single line (may hold `;`-separated statements)
 *   boa               Read lines from stdin
 *   boa -v            Print version
 *   boa -h            Show help
 * ```
 * Lines may contain `#` comments (handled by the lexer, so `#` inside string
 * literals is safe) and a `# boa: ...` capability pragma — see [Capabilities].
 */
object Run {
    @JvmStatic
    fun main(args: Array<String>) {
        when {
            args.isEmpty() ->
                runLines(generateSequence(::readLine))

            args[0] == "-c" -> {
                if (args.size < 2) fail("boa: option -c requires an argument")
                if (!execAndPrint(Interpreter(), args[1])) exitProcess(1)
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
        val interp = Interpreter()
        var hadError = false
        for (chunk in Input.fileChunks(lines.toList())) {
            if (!execAndPrint(interp, chunk)) hadError = true
        }
        if (hadError) exitProcess(1)
    }

    /** Returns true on success, false if an error was reported. */
    private fun execAndPrint(interp: Interpreter, src: String): Boolean = try {
        interp.exec(src, ::println)
        true
    } catch (e: BoaError) {
        System.err.println(e.render())
        false
    } catch (e: Exception) {
        System.err.println("Error: ${e.message}")
        false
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
              boa FILE          Run FILE (a .boa file), one statement line at a time
              boa -c "CODE"     Run a single line (';'-separated statements allowed)
              boa               Read lines from stdin
              boa -v            Print version
              boa -h            Show this help

            Supported: if/elif/else, while and for loops (with else clauses),
            break/continue/pass, range(); the Boa 'when' statement/expression;
            variables with optional (enforced) type
            annotations; the core Python types None/bool/int/float/str/list/tuple/
            dict/set and Ki's Dec; the full operator set; indexing and slicing;
            builtins like len, type, print.
            Constrain a file to the plain Python subset with '# boa: python'.
            Launch the REPL with 'boar'.
            """.trimIndent()
        )
    }
}
