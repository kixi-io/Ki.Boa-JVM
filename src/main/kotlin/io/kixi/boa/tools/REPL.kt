@file:JvmName("REPL")

package io.kixi.boa.tools

import io.kixi.boa.Boa
import io.kixi.boa.Input
import io.kixi.boa.Interpreter
import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.BoaInstance
import io.kixi.boa.expr.BoaRaise
import io.kixi.boa.expr.BoaTuple
import io.kixi.boa.expr.Exceptions
import io.kixi.boa.expr.Py
import org.jline.reader.EndOfFileException
import org.jline.reader.LineReader
import org.jline.reader.LineReaderBuilder
import org.jline.reader.UserInterruptException
import org.jline.reader.impl.DefaultParser
import org.jline.terminal.Terminal
import org.jline.terminal.TerminalBuilder
import java.io.File
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.system.exitProcess

/**
 * The Boa interactive REPL and script runner.
 *
 * Compiled entry point: `io.kixi.boa.tools.REPL` (via `@file:JvmName`) — this
 * is what the `boar` launcher and the `replJar` / `./gradlew repl` tasks
 * invoke, mirroring KS's `ksr` workflow.
 *
 * With a file argument (`boar.sh script.boa a b`), the script is executed with
 * `sys.argv` set to the script and its arguments, and the process exits with
 * its `SystemExit` status — see [runFile]. With no arguments, the interactive REPL
 * starts, with two loops chosen by what JLine reports about the console:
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
fun main(args: Array<String>) {
    if (args.isNotEmpty()) exitProcess(runFile(args, "boar"))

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

/**
 * Executes a `.boa` script and returns the process exit code.
 *
 * Runs like CPython running a file, not like the REPL: bare expression
 * values are **not** echoed — the echoes [Interpreter.exec] produces are
 * discarded — so the only output is what the script emits through `say` and
 * `print`. A `# boa: python` script therefore prints byte-identically under
 * `boa`, `boar` and `python3`, which is the interop contract. [command] is
 * the launcher's name, for its error messages.
 *
 * The file is split with [Input.locatedChunks] — the same chunking the REPL
 * and cross-check harness use, with each chunk carrying its 1-based start
 * line. An uncaught [BoaError] prints CPython's traceback to stderr
 * ([BoaError.renderTraceback]: the frames it passed through, with their
 * lines, then the error) and the process exits 1.
 *
 * Exit codes follow CPython's convention: 0 on success, 1 for an uncaught
 * error in the script, 2 when the file can't be opened or the command line
 * is malformed. Exactly one script argument is accepted — Boa has no
 * `sys.argv` yet, so trailing arguments would be silently lost rather than
 * visible to the script; rejecting them is the honest behavior until
 * argument passing lands.
 */
internal fun runFile(args: Array<String>, command: String): Int {
    val path = args[0]
    val file = File(path)
    if (!file.isFile) {
        System.err.println("$command: can't open file '$path': No such file or directory")
        return 2
    }

    val interp = Interpreter()
    interp.argv = args.toList()                // sys.argv: the script, then its arguments
    interp.scriptPath = file.toPath()
    return runProgram(interp) { it.execProgram(file.readText()) } // echoes discarded: a file runs silently
}

/** Runs [program] in [interp], reporting an uncaught error on stderr, and returns the exit code. */
internal fun runProgram(interp: Interpreter, program: (Interpreter) -> Unit): Int {
    try {
        program(interp)
    } catch (e: BoaRaise) {
        if (e.instance.cls.isSubclassOf(Exceptions.SYSTEM_EXIT)) return exitStatus(e.instance)
        System.err.println(e.renderTraceback())
        return 1
    } catch (e: BoaError) {
        System.err.println(e.renderTraceback())
        return 1
    } catch (e: ArithmeticException) {
        System.err.println("ArithmeticError: ${e.message}")
        return 1
    } catch (e: Exception) {
        System.err.println("Error: ${e.message}")
        return 1
    }
    return 0
}

/**
 * The process status for an uncaught `SystemExit`, as CPython's: no code is
 * 0, an int is itself, anything else is printed to stderr and is 1.
 */
private fun exitStatus(e: BoaInstance): Int {
    val code = if (e.dict.containsKey("code")) e.dict["code"]
    else (e.dict["args"] as? BoaTuple)?.items?.let { if (it.size == 1) it[0] else if (it.isEmpty()) null else BoaTuple(it) }
    return when (code) {
        null -> 0
        is Boolean -> if (code) 1 else 0
        is java.math.BigInteger -> code.toInt()
        else -> { System.err.println(Py.str(code)); 1 }
    }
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
    } catch (e: BoaRaise) {
        // `exit(3)`, `sys.exit()`: end the session, as CPython's REPL does.
        if (e.instance.cls.isSubclassOf(Exceptions.SYSTEM_EXIT)) return false
        println(style.error(e.render()))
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