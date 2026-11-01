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

    /**
     * Reads a source's physical lines in order and keeps what one line leaves
     * open for the next, as Python's tokenizer does: brackets, a string in
     * triple quotes or continued by a backslash, and f-string replacement
     * fields, which may hold strings and fields of their own and span lines.
     * A string in single quotes that a line leaves open without a backslash
     * is closed there (the lexer reports it).
     *
     * [LineInfo] reads one line through it. Hosts that look at lines one at
     * a time, such as a highlighter, use it to know which lines a literal
     * joins.
     */
    class Scanner {
        private sealed class Frame
        /** Code: the top level, or an f-string field; [depth] counts its open brackets. */
        private class Code(var depth: Int = 0) : Frame()
        /** A string's text; [f] for an f-string, [start] its offset in the lines read. */
        private class Text(val quote: Char, val triple: Boolean, val raw: Boolean, val f: Boolean, val start: Int) : Frame()
        /** A field's format spec inside [text]. */
        private class Spec(val text: Text) : Frame()
        /**
         * The body of a `lang KQ { ... }` block, read by the generic rules of
         * embedded languages (`io.kixi.lang.EmbeddedText`): nested braces,
         * `"..."`, `"""..."""` and backtick strings (which may span lines),
         * `//` and `/* */` comments and `<scheme://...>` URLs, so a `#` or an
         * apostrophe in the block never looks like Python to the REPL.
         */
        private class LangBody(var depth: Int = 0, var quote: String? = null, var comment: Boolean = false) : Frame()

        private val stack = arrayListOf<Frame>(Code())
        private var offset = 0

        /** True while a string or an f-string field is open. */
        val inLiteral: Boolean get() = stack.size > 1

        /** Brackets open at the top level. */
        val depth: Int get() = (stack[0] as Code).depth

        /** Where the outermost open string began (an offset in the lines read, joined by `\n`), or -1. */
        val literalStart: Int get() = (stack.getOrNull(1) as? Text)?.start ?: -1

        internal var lastSignificant = '\u0000'
            private set
        internal var endsWithBackslash = false
            private set

        /** Reads one physical line (without its line break). */
        fun scan(line: String) {
            lastSignificant = '\u0000'
            endsWithBackslash = false
            var textContinued = false
            var i = 0
            val n = line.length
            scan@ while (i < n) {
                val c = line[i]
                when (val frame = stack.last()) {
                    is Code -> {
                        val top = stack.size == 1
                        val prefix = if (c.isLetter() || c == '\'' || c == '"') prefixAt(line, i) else -1
                        when {
                            c == '#' -> break@scan
                            c == ' ' || c == '\t' || c == '\r' || c == '\u000C' -> i++
                            c == '\\' && line.substring(i + 1).isBlank() -> {
                                if (top) endsWithBackslash = true
                                break@scan
                            }
                            prefix >= 0 -> {
                                val p = line.substring(i, i + prefix).lowercase()
                                val q = line[i + prefix]
                                val triple = line.startsWith("$q$q$q", i + prefix)
                                stack.add(Text(q, triple, 'r' in p, 'f' in p, offset + i))
                                i += prefix + if (triple) 3 else 1
                            }
                            c.isLetterOrDigit() || c == '_' -> {
                                val wordStart = i
                                while (i < n && (line[i].isLetterOrDigit() || line[i] == '_')) i++
                                if (top) lastSignificant = line[i - 1]
                                if (i - wordStart == 4 && line.startsWith("lang", wordStart)) {
                                    val open = langOpen(line, i)
                                    if (open >= 0) {
                                        stack.add(LangBody())
                                        i = open + 1
                                    }
                                }
                            }
                            !top && frame.depth == 0 && c == '}' -> { stack.removeAt(stack.size - 1); i++ }
                            !top && frame.depth == 0 && c == ':' -> {
                                stack.removeAt(stack.size - 1)
                                // A field in a spec belongs to the same f-string as the spec.
                                val text = when (val parent = stack.last()) {
                                    is Spec -> parent.text
                                    else -> parent as Text
                                }
                                stack.add(Spec(text))
                                i++
                            }
                            else -> {
                                if (c == '(' || c == '[' || c == '{') frame.depth++
                                else if ((c == ')' || c == ']' || c == '}') && frame.depth > 0) frame.depth--
                                if (top) lastSignificant = c
                                i++
                            }
                        }
                    }
                    is Text -> when {
                        c == frame.quote && (!frame.triple || line.startsWith("${c}${c}${c}", i)) -> {
                            stack.removeAt(stack.size - 1)
                            i += if (frame.triple) 3 else 1
                            if (stack.size == 1) lastSignificant = c
                        }
                        c == '\\' -> when {
                            i + 1 >= n -> { textContinued = true; i++ }
                            frame.f && (line[i + 1] == '{' || line[i + 1] == '}') -> i++
                            frame.f && !frame.raw && line[i + 1] == 'N' && line.getOrNull(i + 2) == '{' -> {
                                val close = line.indexOf('}', i + 3)
                                i = if (close < 0) n else close + 1
                            }
                            else -> i += 2
                        }
                        frame.f && c == '{' -> if (line.getOrNull(i + 1) == '{') i += 2 else { stack.add(Code()); i++ }
                        frame.f && c == '}' -> i += if (line.getOrNull(i + 1) == '}') 2 else 1
                        else -> i++
                    }
                    is LangBody -> i = langStep(frame, line, i)
                    is Spec -> when {
                        c == '{' -> { stack.add(Code()); i++ }
                        c == '}' -> { stack.removeAt(stack.size - 1); i++ }
                        c == frame.text.quote -> { stack.removeAt(stack.size - 1); stack.removeAt(stack.size - 1); i++ }
                        c == '\\' && !frame.text.raw -> i += 2
                        else -> i++
                    }
                }
            }
            // Text in single quotes cannot pass the end of its line without a
            // backslash: the literal is unterminated, an error the lexer reports,
            // and the logical line is over, as CPython's REPL decides (even inside
            // brackets or an f-string field). A field or a format spec may span
            // lines, so they stay open.
            val top = stack.last()
            if (!textContinued && top is Text && !top.triple) {
                stack.clear()
                stack.add(Code())
            }
            offset += n + 1
        }

        /** After the word `lang` (ending at [i]): the position of the `{` of `lang Name {`, or -1. */
        private fun langOpen(line: String, i: Int): Int {
            var k = i
            while (k < line.length && (line[k] == ' ' || line[k] == '\t')) k++
            if (k >= line.length || !(line[k].isLetter() || line[k] == '_')) return -1
            while (k < line.length && (line[k].isLetterOrDigit() || line[k] == '_')) k++
            while (k < line.length && (line[k] == ' ' || line[k] == '\t')) k++
            return if (k < line.length && line[k] == '{') k else -1
        }

        /** One step through a `lang` block's body at [i]; returns where to continue. */
        private fun langStep(f: LangBody, line: String, i: Int): Int {
            val c = line[i]
            val q = f.quote
            return when {
                f.comment -> {
                    val e = line.indexOf("*/", i)
                    if (e < 0) line.length else { f.comment = false; e + 2 }
                }
                q != null -> when {
                    q != "`" && c == '\\' -> i + 2
                    line.startsWith(q, i) -> { f.quote = null; i + q.length }
                    else -> i + 1
                }
                c == '"' -> { f.quote = if (line.startsWith("\"\"\"", i)) "\"\"\"" else "\""; i + f.quote!!.length }
                c == '`' -> { f.quote = "`"; i + 1 }
                c == '/' && line.getOrNull(i + 1) == '/' -> line.length
                c == '/' && line.getOrNull(i + 1) == '*' -> { f.comment = true; i + 2 }
                c == '<' && URL_START.matchesAt(line, i) -> {
                    val e = line.indexOf('>', i)
                    if (e < 0) line.length else e + 1
                }
                c == '{' -> { f.depth++; i + 1 }
                c == '}' -> {
                    if (f.depth == 0) {
                        stack.removeAt(stack.size - 1)
                        if (stack.size == 1) lastSignificant = '}'
                    } else f.depth--
                    i + 1
                }
                else -> i + 1
            }
        }

        /** The prefix length of a string literal starting at [i] (0 for a bare quote), or -1. */
        private fun prefixAt(line: String, i: Int): Int {
            if (line[i] == '\'' || line[i] == '"') return 0
            // A prefix starts a word: in `xr"a"` the `r` is not one.
            if (i > 0 && (line[i - 1].isLetterOrDigit() || line[i - 1] == '_')) return -1
            var k = i
            while (k < line.length && k - i < 2 && line[k].isLetter()) k++
            if (k >= line.length || (line[k] != '\'' && line[k] != '"')) return -1
            return if (line.substring(i, k).lowercase() in PREFIXES) k - i else -1
        }

        private companion object {
            val PREFIXES = setOf("", "r", "u", "b", "br", "rb", "f", "fr", "rf")

            /** A KD URL literal's start, `<https://`, inside a lang block. */
            val URL_START = Regex("<[A-Za-z][A-Za-z0-9+.-]*://")
        }
    }

    /**
     * What a scan learned about one physical line. Read the lines of one
     * source through one [Scanner], in order, so a line inside a
     * triple-quoted string is known as one ([openBefore]).
     */
    class LineInfo(line: String, scanner: Scanner = Scanner()) {
        /** True when the line began inside a string or an f-string field left open above it. */
        val openBefore: Boolean = scanner.inLiteral

        /** True when the line leaves a string or an f-string field open. */
        val openAfter: Boolean

        /** Net change in top-level bracket depth (never below zero overall). */
        val depthDelta: Int

        /** True when the line ends with `\` in code (outside strings and comments). */
        val continuation: Boolean

        /** True when the last significant char is `:` (outside strings/comments). */
        val endsWithColon: Boolean

        /** True when the line holds only whitespace or a comment. */
        val isTrivia: Boolean

        /** True for blank/whitespace-only lines. */
        val isBlank: Boolean = line.isBlank()

        /** True when the line's first token is a block-introducing keyword. */
        val startsCompound: Boolean

        /** True when the line is a decorator (`@property`), which belongs with the `def` or `class` below it. */
        val startsDecorator: Boolean

        /** True when the line's first token is `elif`, `else`, `except` or `finally` (attaches to a prior chunk). */
        val startsContinuationClause: Boolean

        /** True when the line starts at column 0 (no leading whitespace), outside any string. */
        val isTopLevel: Boolean = !openBefore && line.isNotEmpty() && line[0] != ' ' && line[0] != '\t'

        init {
            val trimmed = line.trimStart()
            isTrivia = !openBefore && (trimmed.isEmpty() || trimmed.startsWith("#"))
            // `def` and `class` sit here for their *inline* one-liner forms
            // (`def f(): return 1`, `class A: pass`), which don't end with a
            // colon and would otherwise be accepted immediately; with them
            // listed, the REPL prompts until a blank line, like CPython. The
            // ordinary multi-line forms never needed this — a header line
            // ending in `:` sets block mode through [endsWithColon].
            startsCompound = !openBefore && (startsWithWord(trimmed, "if") ||
                    startsWithWord(trimmed, "while") || startsWithWord(trimmed, "for") ||
                    startsWithWord(trimmed, "def") || startsWithWord(trimmed, "class") ||
                    startsWithWord(trimmed, "try") || startsWithWord(trimmed, "with"))
            startsDecorator = !openBefore && trimmed.startsWith("@")
            // `except` and `finally` attach to a `try` as `elif`/`else` attach to an `if`.
            startsContinuationClause = !openBefore && (
                startsWithWord(trimmed, "elif") || startsWithWord(trimmed, "else") ||
                        startsWithWord(trimmed, "except") || startsWithWord(trimmed, "finally"))

            val depthBefore = scanner.depth
            scanner.scan(line)
            depthDelta = scanner.depth - depthBefore
            openAfter = scanner.inLiteral
            continuation = !openAfter && scanner.endsWithBackslash
            endsWithColon = !openAfter && scanner.lastSignificant == ':'
        }

        private fun startsWithWord(s: String, word: String): Boolean =
            s.startsWith(word) &&
                    (s.length == word.length || !(s[word.length] == '_' || s[word.length].isLetterOrDigit()))
    }

    /**
     * Accumulates interactive input and reports when it forms a complete chunk,
     * mirroring CPython's REPL: bracketed or backslash-continued lines keep
     * going, so does a triple-quoted string or an f-string field left open,
     * and a compound statement keeps prompting (`... `) until a blank line,
     * even in its inline form, e.g. `if x: y = 1`.
     */
    class Buffer {
        private val lines = ArrayList<String>()
        private var scanner = Scanner()
        private var blockMode = false
        private var continuation = false

        val isEmpty: Boolean get() = lines.isEmpty()

        /** Adds a line; returns true when the buffered chunk is complete. */
        fun push(line: String): Boolean {
            if (lines.isEmpty() && line.isBlank()) return true // nothing buffered
            val startedInBrackets = scanner.depth > 0 || scanner.inLiteral
            val info = LineInfo(line, scanner)
            lines.add(line)
            val open = scanner.depth > 0 || scanner.inLiteral
            if (lines.size == 1 && (info.startsCompound || info.startsDecorator)) blockMode = true
            if (!startedInBrackets && !open && info.endsWithColon) blockMode = true
            continuation = info.continuation
            return !open && !continuation && (!blockMode || info.isBlank)
        }

        /** Returns the buffered chunk and resets. */
        fun take(): String {
            val src = lines.joinToString("\n")
            lines.clear()
            scanner = Scanner()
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
        val scanner = Scanner()
        var continuation = false
        // The chunk so far ends with a decorator line, so the next top-level
        // line (another decorator, or the `def` or `class`) belongs to it.
        var decorating = false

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
            val joined = scanner.depth > 0 || scanner.inLiteral || continuation
            val info = LineInfo(line, scanner)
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
                    decorating = info.startsDecorator
                }

                decorating -> {
                    for (t in pendingTrivia) cur.add(t.src)
                    pendingTrivia.clear()
                    cur.add(line)
                    decorating = info.startsDecorator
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
                    decorating = info.startsDecorator
                }
            }
            continuation = info.continuation && !info.isTrivia
        }
        flushCur()
        flushTriviaAsChunks()
        return chunks
    }
}