@file:JvmName("REPL")

package io.kixi.boa.tools

import io.kixi.boa.Boa
import io.kixi.boa.Interpreter
import io.kixi.boa.expr.BoaError
import org.jline.reader.EndOfFileException
import org.jline.reader.LineReader
import org.jline.reader.LineReaderBuilder
import org.jline.reader.UserInterruptException
import org.jline.terminal.TerminalBuilder

/**
 * The Boa interactive REPL.
 *
 * Compiled entry point: `io.kixi.boa.tools.REPL` (via `@file:JvmName`) — this
 * is what the `boar` launcher and the `replJar` / `./gradlew repl` tasks
 * invoke, mirroring KS's `ksr` workflow.
 *
 * Multi-line editing is provided by JLine driven by [BoaParser]: an unfinished
 * chunk (open block, open brackets, trailing `\`) keeps the whole block in one
 * editable buffer under `... ` continuation prompts. Arrow keys move across
 * lines of the block, earlier lines can be fixed in place before running, a
 * block is recalled from history as a single unit, and multi-line paste works.
 * A compound statement ends with a blank line, exactly as before.
 *
 * The session holds one persistent [Interpreter], so variables survive across
 * chunks and a `# boa: python` pragma constrains later chunks to the Python
 * subset (`# boa: full` restores the default).
 */
fun main() {
    val terminal = TerminalBuilder.builder()
        .system(true)
        .dumb(true) // don't crash when there's no real TTY (e.g. piped input)
        .build()

    val style = ReplStyle(terminal)

    val reader = LineReaderBuilder.builder()
        .terminal(terminal)
        .parser(BoaParser())
        // Continuation prompt for the 2nd+ lines of a block.
        .variable(LineReader.SECONDARY_PROMPT_PATTERN, "... ")
        // Don't treat '!' as a history designator — Boa needs `!=` verbatim.
        .option(LineReader.Option.DISABLE_EVENT_EXPANSION, true)
        .build()

    println(style.banner(Boa.BANNER))
    println(style.banner("Multi-line blocks welcome — end a block with a blank line."))
    println(style.banner("Type 'exit' or Ctrl-D to quit."))

    val interp = Interpreter()

    while (true) {
        // BoaParser guarantees this is a complete chunk (possibly multi-line).
        val chunk = try {
            reader.readLine(">>> ")
        } catch (e: UserInterruptException) { // Ctrl-C: discard the buffer, keep going
            continue
        } catch (e: EndOfFileException) {      // Ctrl-D: quit
            break
        }

        val input = chunk.trim()
        if (input.isEmpty()) continue
        if (input in setOf("exit", "quit", "exit()", "quit()", ":q")) break
        if (input == ":mode") {
            println("# boa: ${interp.capabilities}")
            continue
        }

        try {
            interp.exec(chunk, ::println)
        } catch (e: BoaError) {
            println(style.error(e.render()))
        } catch (e: ArithmeticException) {
            println(style.error("ArithmeticError: ${e.message}"))
        } catch (e: Exception) {
            println(style.error("Error: ${e.message}"))
        }
    }

    terminal.close()
}
