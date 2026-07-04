package io.kixi.boa

/**
 * Shared helper for Boa language tests.
 *
 * Executes [src] as a full program (chunked exactly like the file runner) in
 * a fresh Interpreter, capturing REPL echoes and `say` output interleaved in
 * execution order, joined with newlines — so tests read like a transcript:
 *
 * ```kotlin
 * runBoa("say 42") shouldBe "42"
 * ```
 */
internal fun runBoa(src: String): String {
    val interp = Interpreter()
    val out = ArrayList<String>()
    interp.sayOut = { out.add(it) }
    for (chunk in Input.fileChunks(src.split("\n"))) {
        interp.exec(chunk) { out.add(it) }
    }
    return out.joinToString("\n")
}
