import io.kixi.boa.Interpreter
import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.SyntaxError
import java.io.File

/** Runs cases.txt through Boa with REPL echo semantics, mirroring oracle.py. */
fun main(args: Array<String>) {
    val content = File(args[0]).readText()
    val cases = content.split("\n\n").map { it.trim('\n') }.filter { it.isNotBlank() }
    for ((i, case) in cases.withIndex()) {
        println("=== case $i ===")
        val interp = Interpreter()
        for (line in case.split("\n")) {
            if (line.isBlank()) continue
            try {
                for (echo in interp.exec(line)) println(echo)
            } catch (e: SyntaxError) {
                println("SyntaxError: <syntax>")
            } catch (e: BoaError) {
                println(e.render())
            } catch (e: Exception) {
                println("InternalError: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }
}
