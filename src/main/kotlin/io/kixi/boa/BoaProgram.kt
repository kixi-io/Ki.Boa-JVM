package io.kixi.boa

import io.kixi.boa.expr.Parser
import io.kixi.boa.expr.Stmt

/**
 * A Boa source parsed once and run any number of times, in any number of
 * interpreters: what a host evaluates repeatedly (a spreadsheet's linked
 * script, replayed into a fresh interpreter for every cell) compiles once
 * instead of re-parsing per run.
 *
 * ```kotlin
 * val program = BoaProgram.compile(source)          // SyntaxError surfaces here
 * repeat(1000) { Interpreter().execProgram(program) }
 * ```
 *
 * The source splits into top-level chunks exactly as [Interpreter.execProgram]
 * splits it ([Input.locatedChunks]); `# boa:` pragmas are applied in order
 * while compiling, so each chunk parses under the capabilities in force at
 * its position. A program runs under the capabilities it was compiled with:
 * executing it sets the interpreter's [Interpreter.capabilities] to
 * [capabilities] first, then replays the pragmas.
 *
 * Unlike [Interpreter.execProgram] with a source string, which parses and
 * runs one chunk at a time, compiling parses the whole source first, so a
 * syntax error anywhere means nothing runs, as with CPython running a file.
 *
 * Immutable and safe to share across interpreters and threads.
 */
class BoaProgram private constructor(
    /** The capabilities in force at the program's start. */
    val capabilities: Capabilities,
    internal val steps: List<Step>
) {

    /** One top-level step: a pragma, or a parsed chunk. */
    internal sealed interface Step

    /** A `# boa:` pragma line: switch to [capabilities]. */
    internal class Pragma(val capabilities: Capabilities) : Step

    /** A parsed top-level chunk, with its 1-based first line in the source. */
    internal class Code(val statements: List<Stmt>, val startLine: Int) : Step

    /** The top-level statements, in order, pragma lines skipped. */
    val statements: List<Stmt> get() = steps.filterIsInstance<Code>().flatMap { it.statements }

    companion object {

        /**
         * Parses [src] under [capabilities] (and the pragmas it contains).
         * Throws the first [io.kixi.boa.expr.SyntaxError] in the source.
         */
        @JvmStatic
        @JvmOverloads
        fun compile(src: String, capabilities: Capabilities = Capabilities.FULL): BoaProgram {
            val steps = ArrayList<Step>()
            var caps = capabilities
            for (chunk in Input.locatedChunks(src.split("\n"))) {
                val lines = chunk.src.lines()
                if (lines.all { it.isBlank() || it.trimStart().startsWith("#") }) {
                    for (line in lines) {
                        Capabilities.parsePragma(line)?.let {
                            caps = it
                            steps.add(Pragma(it))
                        }
                    }
                } else {
                    steps.add(Code(Parser.parseModule(chunk.src, caps.has(BoaFeature.KI_SYNTAX)), chunk.startLine))
                }
            }
            return BoaProgram(capabilities, steps)
        }

        /**
         * [compile] for a file a script imports (a module or a crate file):
         * a syntax error names [where] (`lab/assays/fit.boa`) and the line,
         * since the importing script's own position would point at its
         * `import` line, not at the mistake.
         */
        internal fun compileFile(src: String, capabilities: Capabilities, where: String): BoaProgram {
            val steps = ArrayList<Step>()
            var caps = capabilities
            for (chunk in Input.locatedChunks(src.split("\n"))) {
                val lines = chunk.src.lines()
                if (lines.all { it.isBlank() || it.trimStart().startsWith("#") }) {
                    for (line in lines) Capabilities.parsePragma(line)?.let {
                        caps = it
                        steps.add(Pragma(it))
                    }
                    continue
                }
                val statements = try {
                    Parser.parseModule(chunk.src, caps.has(BoaFeature.KI_SYNTAX))
                } catch (e: io.kixi.boa.expr.SyntaxError) {
                    val line = chunk.startLine +
                            if (e.pos in chunk.src.indices) chunk.src.substring(0, e.pos).count { it == '\n' } else 0
                    val detail = "$where, line $line: ${e.detail}"
                    throw if (e is io.kixi.boa.expr.IndentationError) io.kixi.boa.expr.IndentationError(detail, e.pos)
                    else io.kixi.boa.expr.SyntaxError(detail, e.pos)
                }
                steps.add(Code(statements, chunk.startLine))
            }
            return BoaProgram(capabilities, steps)
        }
    }
}
