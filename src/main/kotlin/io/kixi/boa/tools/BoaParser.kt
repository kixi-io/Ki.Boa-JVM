package io.kixi.boa.tools

import io.kixi.boa.Input
import org.jline.reader.CompletingParsedLine
import org.jline.reader.EOFError
import org.jline.reader.ParsedLine
import org.jline.reader.Parser

/**
 * JLine [Parser] that turns the REPL into a true multi-line editor.
 *
 * When the user presses Enter, JLine asks this parser whether the buffer is a
 * complete chunk. Throwing [EOFError] answers "not yet": JLine inserts a
 * newline and keeps the *entire block* in one editable buffer — arrow keys
 * move across lines, earlier lines of the block can be edited in place, the
 * whole block is recalled from history as a unit, and bracketed paste of
 * multi-line code works.
 *
 * Completeness is decided by [Input.isComplete], the same logic the file
 * runner and harness use: open brackets and trailing `\` continue the line,
 * and a compound statement (anything that opens a block with `:`) continues
 * until a blank line — identical to the previous `Input.Buffer` REPL loop.
 */
class BoaParser : Parser {

    override fun parse(line: String, cursor: Int, context: Parser.ParseContext): ParsedLine {
        if (context == Parser.ParseContext.ACCEPT_LINE && !Input.isComplete(line)) {
            // -1/-1: no specific error position — we just need more input.
            throw EOFError(-1, -1, "incomplete input", "block")
        }
        return BoaParsedLine(line, cursor)
    }

    /**
     * Minimal [CompletingParsedLine]. Boa doesn't use JLine's word-level
     * completion yet, so the word accessors return empty values and escaping
     * is identity; `line`/`cursor` are what the reader needs to hand the
     * finished chunk back. (Implementing the Completing variant rather than
     * plain ParsedLine keeps JLine from logging a startup warning.)
     */
    private class BoaParsedLine(
        private val line: String,
        private val cursor: Int
    ) : CompletingParsedLine {
        override fun word(): String = ""
        override fun wordCursor(): Int = 0
        override fun wordIndex(): Int = 0
        override fun words(): List<String> = emptyList()
        override fun line(): String = line
        override fun cursor(): Int = cursor
        override fun escape(candidate: CharSequence, complete: Boolean): CharSequence = candidate
        override fun rawWordCursor(): Int = 0
        override fun rawWordLength(): Int = 0
    }
}