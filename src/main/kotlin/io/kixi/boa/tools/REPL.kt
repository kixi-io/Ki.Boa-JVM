@file:JvmName("REPL")

package io.kixi.boa.tools

import io.kixi.boa.Boa
import io.kixi.boa.Input
import io.kixi.boa.Interpreter
import io.kixi.boa.expr.BoaError
import org.jline.reader.EndOfFileException
import org.jline.reader.LineReader
import org.jline.reader.LineReaderBuilder
import org.jline.reader.UserInterruptException
import org.jline.reader.impl.DefaultParser
import org.jline.terminal.Terminal
import org.jline.terminal.TerminalBuilder
import java.util.logging.Level
import java.util.logging.Logger

/**
 * The Boa interactive REPL.
 *
 * Compiled entry point: `io.kixi.boa.tools.REPL` (via `@file:JvmName`) — this
 * is what the `boar` launcher and the `replJar` / `./gradlew repl` tasks
 * invoke, mirroring KS's `ksr` workflow.
 *
 * Two loops, chosen by what JLine reports about the console:
 *
 *  - **Real terminal** (Terminal.app, iTerm, IntelliJ's Terminal tab): the
 *    full JLine editor driven by [BoaParser]. An unfinished chunk (open
 *    block, open brackets, trailing `\`) keeps the whole block in one
 *    editable buffer under `... ` continuation prompts — arrow keys move
 *    across lines, earlier lines can be fixed in place, a block is recalled
 *    from history as a unit, and multi-line paste works.
 *
 *  - **Dumb console** (IntelliJ's Run panel, piped input): whole-block
 *    editing needs cursor addressing JLine can't do there, so the REPL uses
 *    the KS Repl's proven mechanics instead — JLine reads *one line per
 *    call* (which degrades gracefully on any console), and Boa's own loop
 *    assembles blocks with the same [Input.Buffer] the file runner and
 *    cross-check harness use. ANSI colors are kept when the console supports
 *    them (IntelliJ's Run panel is `dumb-color`), and dropped on a truly
 *    dumb terminal — [ReplStyle] handles both automatically.
 *
 * Either way, a compound statement ends with a blank line, and the session
 * holds one persistent [Interpreter]: variables survive across chunks, and a
 * `# boa: python` pragma constrains later chunks to the Python subset
 * (`# boa: full` restores the default).
 */
fun main() {
    // JLine still works in dumb mode — it just can't do full-block editing.
    // Silence its "creating a dumb terminal" warning, as the KS REPL does.
    Logger.getLogger("org.jline").level = Level.OFF

    val terminal = TerminalBuilder.builder()
        .system(true)
        .dumb(true) // don't crash when there's no real TTY (e.g. piped input)
        .build()

    val style = ReplStyle(terminal)

    println(style.banner(Boa.BANNER))
    println(style.banner("Multi-line blocks welcome — end a block with a blank line."))
    println(style.banner("Type 'exit' or Ctrl-D to quit."))

    val interp = Interpreter()

    val dumb = terminal.type == Terminal.TYPE_DUMB || terminal.type == Terminal.TYPE_DUMB_COLOR
    if (dumb) lineLoop(interp, style, terminal) else jlineLoop(interp, style, terminal)

    terminal.close()
}

private val EXIT_WORDS = setOf("exit", "quit", "exit()", "quit()", ":q")

/**
 * Handles one complete chunk: REPL commands, then execution with Python-style
 * error rendering. Returns false when the session should end.
 */
private fun handleChunk(interp: Interpreter, style: ReplStyle, chunk: String): Boolean {
    val input = chunk.trim()
    if (input.isEmpty()) return true
    if (input in EXIT_WORDS) return false
    if (input == ":mode") {
        println("# boa: ${interp.capabilities}")
        return true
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
    return true
}

/** The full-featured loop: JLine multi-line editing on a real terminal. */
private fun jlineLoop(interp: Interpreter, style: ReplStyle, terminal: Terminal) {
    val reader = LineReaderBuilder.builder()
        .terminal(terminal)
        .parser(BoaParser())
        // Continuation prompt for the 2nd+ lines of a block.
        .variable(LineReader.SECONDARY_PROMPT_PATTERN, "... ")
        // Don't treat '!' as a history designator — Boa needs `!=` verbatim.
        .option(LineReader.Option.DISABLE_EVENT_EXPANSION, true)
        .build()

    while (true) {
        // BoaParser guarantees this is a complete chunk (possibly multi-line).
        val chunk = try {
            reader.readLine(">>> ")
        } catch (e: UserInterruptException) { // Ctrl-C: discard the buffer, keep going
            continue
        } catch (e: EndOfFileException) {      // Ctrl-D: quit
            break
        }
        if (!handleChunk(interp, style, chunk)) break
    }
}

/**
 * The step-down loop for dumb consoles — the KS Repl's proven mechanics:
 * JLine reads one line per [LineReader.readLine] call (no whole-block
 * redraws, so any console copes), and Boa's own loop assembles blocks with
 * [Input.Buffer] — the same chunking the file runner uses, so behavior
 * matches a `.boa` script exactly.
 */
private fun lineLoop(interp: Interpreter, style: ReplStyle, terminal: Terminal) {
    // KS's DefaultParser configuration: JLine's default parser treats `\`
    // as its own escape character and eats one backslash before Boa ever
    // sees the line — breaking string escapes and `\` continuation. Boa's
    // lexer owns all escape processing, so JLine must pass input verbatim.
    val reader = LineReaderBuilder.builder()
        .terminal(terminal)
        .parser(DefaultParser().apply { escapeChars = charArrayOf() })
        .option(LineReader.Option.DISABLE_EVENT_EXPANSION, true)
        .build()

    val buffer = Input.Buffer()
    while (true) {
        val line = try {
            reader.readLine(if (buffer.isEmpty) ">>> " else "... ")
        } catch (e: UserInterruptException) { // Ctrl-C: discard the block, keep going
            buffer.take()
            continue
        } catch (e: EndOfFileException) {      // Ctrl-D / end of pipe: quit
            break
        }
        if (buffer.isEmpty && line.isBlank()) continue
        if (!buffer.push(line)) continue     // block still open — keep reading
        if (!handleChunk(interp, style, buffer.take())) break
    }
}