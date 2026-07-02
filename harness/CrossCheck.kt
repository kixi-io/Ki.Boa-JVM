import io.kixi.boa.Input
import io.kixi.boa.Interpreter
import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.SyntaxError
import java.io.File

/**
 * Runs cases through Boa with REPL echo semantics, mirroring oracle.py.
 *
 * Two formats:
 *  - legacy: cases separated by blank lines, one statement per line
 *  - REPL:   cases separated by '#===' lines; lines are fed like an
 *            interactive session (blocks end at a blank line)
 */
fun main(args: Array<String>) {
    val content = File(args[0]).readText()
    if (content.startsWith("#===") || content.contains("\n#===")) runRepl(content)
    else runLegacy(content)
}

private fun runRepl(content: String) {
    val cases = content.split("#===").map { it.trim('\n') }.filter { it.isNotBlank() }
    for ((i, case) in cases.withIndex()) {
        println("=== case $i ===")
        val interp = Interpreter()
        val buffer = Input.Buffer()
        for (line in case.split("\n") + listOf("")) { // trailing blank flushes a block
            if (buffer.isEmpty && line.isBlank()) continue
            if (!buffer.push(line)) continue
            runChunk(interp, buffer.take())
        }
    }
}

private fun runLegacy(content: String) {
    val cases = content.split("\n\n").map { it.trim('\n') }.filter { it.isNotBlank() }
    for ((i, case) in cases.withIndex()) {
        println("=== case $i ===")
        val interp = Interpreter()
        for (line in case.split("\n")) {
            if (line.isBlank()) continue
            runChunk(interp, line)
        }
    }
}

private fun runChunk(interp: Interpreter, src: String) {
    try {
        interp.exec(src) { println(it) }
    } catch (e: SyntaxError) {
        println("${e.kind}: <syntax>")   // covers IndentationError too
    } catch (e: BoaError) {
        println(e.render())
    } catch (e: Exception) {
        println("InternalError: ${e.javaClass.simpleName}: ${e.message}")
    }
}
