package io.kixi.boa

/**
 * Line-level source analysis shared by the REPL, the file runner, and the
 * test harness: when is buffered input a complete chunk, and how does a file
 * split into top-level chunks?
 *
 * A "chunk" is one top-level statement (with its indented block, if any), a
 * pragma/comment line, or a `;`-separated simple-statement line — the unit
 * that [Interpreter.exec] consumes.
 */
object Input {

    /** What a quick string/comment-aware scan learned about one physical line. */
    class LineInfo(line: String) {
        /** Net bracket depth change: `(`/`[`/`{` minus `)`/`]`/`}` outside strings. */
        var depthDelta = 0
            private set

        /** True when the line ends with `\` (outside strings/comments). */
        var continuation = false
            private set

        /** True when the last significant char is `:` (outside strings/comments). */
        var endsWithColon = false
            private set

        /** True when the line holds only whitespace or a comment. */
        val isTrivia: Boolean

        /** True for blank/whitespace-only lines. */
        val isBlank: Boolean = line.isBlank()

        /** True when the line's first token is a block-introducing keyword. */
        val startsCompound: Boolean

        /** True when the line's first token is `elif`, `else`, `except` or `finally` (attaches to a prior chunk). */
        val startsContinuationClause: Boolean

        /** True when the line starts at column 0 (no leading whitespace). */
        val isTopLevel: Boolean = line.isNotEmpty() && line[0] != ' ' && line[0] != '\t'

        init {
            val trimmed = line.trimStart()
            isTrivia = trimmed.isEmpty() || trimmed.startsWith("#")
            // `def` and `class` sit here for their *inline* one-liner forms
            // (`def f(): return 1`, `class A: pass`), which don't end with a
            // colon and would otherwise be accepted immediately; with them
            // listed, the REPL prompts until a blank line, like CPython. The
            // ordinary multi-line forms never needed this — a header line
            // ending in `:` sets block mode through [endsWithColon].
            startsCompound = startsWithWord(trimmed, "if") ||
                    startsWithWord(trimmed, "while") || startsWithWord(trimmed, "for") ||
                    startsWithWord(trimmed, "def") || startsWithWord(trimmed, "class") ||
                    startsWithWord(trimmed, "try") || startsWithWord(trimmed, "with")
            // `except` and `finally` attach to a `try` as `elif`/`else` attach to an `if`.
            startsContinuationClause =
                startsWithWord(trimmed, "elif") || startsWithWord(trimmed, "else") ||
                        startsWithWord(trimmed, "except") || startsWithWord(trimmed, "finally")

            var quote = '\u0000'
            var lastSig = '\u0000'
            var i = 0
            scan@ while (i < line.length) {
                val c = line[i]
                if (quote != '\u0000') {
                    if (c == '\\') { i += 2; continue }
                    if (c == quote) quote = '\u0000'
                } else when (c) {
                    '\'', '"' -> { quote = c; lastSig = c }
                    '#' -> break@scan
                    '(', '[', '{' -> { depthDelta++; lastSig = c }
                    ')', ']', '}' -> { depthDelta--; lastSig = c }
                    ' ', '\t', '\r' -> {}
                    else -> lastSig = c
                }
                i++
            }
            if (quote == '\u0000') { // a trailing '\' inside a string is string content
                continuation = lastSig == '\\' && line.trimEnd().endsWith("\\")
                endsWithColon = lastSig == ':'
            }
        }

        private fun startsWithWord(s: String, word: String): Boolean =
            s.startsWith(word) &&
                    (s.length == word.length || !(s[word.length] == '_' || s[word.length].isLetterOrDigit()))
    }

    /**
     * Accumulates interactive input and reports when it forms a complete chunk,
     * mirroring CPython's REPL: bracketed or backslash-continued lines keep
     * going, and a compound statement keeps prompting (`... `) until a blank
     * line — even in its inline form, e.g. `if x: y = 1`.
     */
    class Buffer {
        private val lines = ArrayList<String>()
        private var depth = 0
        private var blockMode = false
        private var continuation = false

        val isEmpty: Boolean get() = lines.isEmpty()

        /** Adds a line; returns true when the buffered chunk is complete. */
        fun push(line: String): Boolean {
            if (lines.isEmpty() && line.isBlank()) return true // nothing buffered
            val info = LineInfo(line)
            lines.add(line)
            val startedInBrackets = depth > 0
            depth = maxOf(0, depth + info.depthDelta)
            if (lines.size == 1 && info.startsCompound) blockMode = true
            if (!startedInBrackets && depth == 0 && info.endsWithColon) blockMode = true
            continuation = info.continuation
            return depth == 0 && !continuation && (!blockMode || info.isBlank)
        }

        /** Returns the buffered chunk and resets. */
        fun take(): String {
            val src = lines.joinToString("\n")
            lines.clear()
            depth = 0
            blockMode = false
            continuation = false
            return src
        }
    }

    /**
     * True when [src] (one or more newline-separated lines) forms a complete
     * chunk. This is the readiness test behind the REPL's multi-line editor:
     * JLine keeps extending the editable buffer until this returns true.
     *
     * Semantics are exactly [Buffer]'s — a fresh Buffer is replayed over the
     * lines, so open brackets and trailing `\` continue, and a compound
     * statement continues until a blank line.
     */
    fun isComplete(src: String): Boolean {
        val buffer = Buffer()
        var complete = true
        for (line in src.split("\n")) complete = buffer.push(line)
        return complete
    }

    /**
     * One top-level chunk of a source file, carrying where it began.
     *
     * @property src       The chunk's source, newline-joined, exactly as
     *                     [fileChunks] has always produced it.
     * @property startLine 1-based line number of the chunk's first line in
     *                     the original file — 1-based because its consumers
     *                     are error displays (`File "person.boa", line 7`),
     *                     which follow CPython's convention. An error's
     *                     absolute line is `startLine` plus the error's line
     *                     *within* the chunk, which the front end derives
     *                     from the error offset and the chunk source.
     */
    data class LocatedChunk(val src: String, val startLine: Int)

    /**
     * Splits a full source file into top-level chunks. Comment-only lines at
     * column 0 become their own chunks when they sit *between* top-level
     * statements (so `# boa:` pragmas apply there), but stay inside a block
     * when the block continues after them — comments never terminate a suite.
     *
     * The string-only convenience over [locatedChunks]. Callers that report
     * errors against the original file should consume [locatedChunks]
     * directly for the start lines.
     */
    fun fileChunks(lines: List<String>): List<String> =
        locatedChunks(lines).map { it.src }

    /**
     * [fileChunks] with locations: the same chunks in the same order, each
     * carrying its 1-based [LocatedChunk.startLine]. The chunking algorithm
     * is identical — this is the original implementation with line tracking
     * threaded through, and [fileChunks] delegates here.
     */
    fun locatedChunks(lines: List<String>): List<LocatedChunk> {
        val chunks = ArrayList<LocatedChunk>()
        val cur = ArrayList<String>()
        var curStart = 0
        val pendingTrivia = ArrayList<LocatedChunk>()
        var depth = 0
        var continuation = false

        fun flushCur() {
            if (cur.isNotEmpty()) {
                chunks.add(LocatedChunk(cur.joinToString("\n"), curStart))
                cur.clear()
            }
        }

        fun flushTriviaAsChunks() {
            for (t in pendingTrivia) if (!t.src.isBlank()) chunks.add(t)
            pendingTrivia.clear()
        }

        for ((i, line) in lines.withIndex()) {
            val lineNo = i + 1
            val info = LineInfo(line)
            val joined = depth > 0 || continuation
            when {
                joined -> cur.add(line)

                info.isTrivia ->
                    if (cur.isEmpty()) {
                        if (!line.isBlank()) chunks.add(LocatedChunk(line, lineNo))
                    } else pendingTrivia.add(LocatedChunk(line, lineNo))

                cur.isEmpty() -> {
                    flushTriviaAsChunks()
                    curStart = lineNo
                    cur.add(line)
                }

                !info.isTopLevel || info.startsContinuationClause -> {
                    // Still inside the current chunk's block.
                    for (t in pendingTrivia) cur.add(t.src)
                    pendingTrivia.clear()
                    cur.add(line)
                }

                else -> {
                    // A new top-level statement begins.
                    flushCur()
                    flushTriviaAsChunks()
                    curStart = lineNo
                    cur.add(line)
                }
            }
            depth = maxOf(0, depth + if (joined || !info.isTrivia) info.depthDelta else 0)
            continuation = info.continuation && !info.isTrivia
        }
        flushCur()
        flushTriviaAsChunks()
        return chunks
    }
}