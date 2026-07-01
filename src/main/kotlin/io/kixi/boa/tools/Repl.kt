package io.kixi.boa.tools

import io.kixi.boa.Boa
import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.Evaluator
import org.jline.reader.EndOfFileException
import org.jline.reader.LineReaderBuilder
import org.jline.reader.UserInterruptException
import org.jline.terminal.TerminalBuilder

/**
 * The Boa interactive REPL.
 *
 * Compiled entry point: `io.kixi.boa.tools.ReplKt` — this is what the `boar`
 * launcher and the `replJar` / `./gradlew repl` tasks invoke, mirroring KS's
 * `ksr` workflow.
 *
 * Uses JLine (same as KS) for line editing, history and arrow-key recall.
 * Prompt is Python's familiar `>>> ` since Boa uses Python syntax.
 */
fun main() {
    val terminal = TerminalBuilder.builder()
        .system(true)
        .dumb(true) // don't crash when there's no real TTY (e.g. piped input)
        .build()

    val reader = LineReaderBuilder.builder()
        .terminal(terminal)
        .build()

    println(Boa.BANNER)
    println("Enter an expression (e.g. 2 ** 10 // 3). Type 'exit' or Ctrl-D to quit.")

    while (true) {
        val line = try {
            reader.readLine(">>> ")
        } catch (e: UserInterruptException) { // Ctrl-C: clear current line, keep going
            continue
        } catch (e: EndOfFileException) {      // Ctrl-D: quit
            break
        }

        val input = line.trim()
        if (input.isEmpty()) continue
        if (input in setOf("exit", "quit", "exit()", "quit()", ":q")) break

        try {
            println(Evaluator.evalToString(input))
        } catch (e: BoaError) {
            println(e.render())
        } catch (e: ArithmeticException) {
            println("ArithmeticError: ${e.message}")
        } catch (e: Exception) {
            println("Error: ${e.message}")
        }
    }

    terminal.close()
}
