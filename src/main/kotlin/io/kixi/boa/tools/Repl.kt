package io.kixi.boa.tools

import io.kixi.boa.Boa
import io.kixi.boa.Interpreter
import io.kixi.boa.expr.BoaError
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
 *
 * The session holds one persistent [Interpreter], so variables survive across
 * lines and a `# boa: python` pragma constrains later lines to the Python
 * subset (`# boa: full` restores the default).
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
    println("Enter statements (e.g. x: int = 2 ** 10). Type 'exit' or Ctrl-D to quit.")

    val interp = Interpreter()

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
        if (input == ":mode") {
            println("# boa: ${interp.capabilities}")
            continue
        }

        try {
            for (echo in interp.exec(line)) println(echo)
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
