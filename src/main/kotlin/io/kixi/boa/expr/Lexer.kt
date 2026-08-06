package io.kixi.boa.expr

import java.math.BigInteger

/**
 * Tokenizer for Boa's statement & expression grammar.
 *
 * Recognizes:
 *  - Python 3 number literals — decimal integers, floats (with `.`, exponents
 *    and `_` digit separators), and `0x` / `0o` / `0b` based integers.
 *    Integer literals parse to [BigInteger] (arbitrary precision); floats to [Double].
 *  - String literals in single or double quotes with Python escape sequences.
 *  - Identifiers and the Python keywords (`True`, `and`, `if`, `lambda`,
 *    `def`, `return`, ... — see [KEYWORDS]).
 *  - Operators `+ - * / // % ** | ^ & ~ << >> == != < <= > >= =` and the
 *    augmented assignment forms, attribute access `.`, the Boa range
 *    operators `..` and `..<`, plus `( ) [ ] { } : , ;`.
 *  - `#` comments (ignored to end of line).
 *
 * Note: digit-separator (`_`) placement is validated leniently — underscores are
 * simply stripped before parsing rather than requiring strict digit-to-digit
 * placement as CPython does.
 */
class Lexer(private val src: String) {

    private var i = 0
    private val n = src.length

    // Layout state for multi-line source
    private val indents = ArrayList<Int>().apply { add(0) }
    private var bracketDepth = 0
    private var atLineStart = true
    private var lineHadContent = false

    /**
     * At the start of a physical line (outside brackets): measures indentation,
     * skips blank and comment-only lines entirely, and emits INDENT/DEDENT
     * tokens against the indent stack. Tabs advance to the next multiple of 8,
     * like CPython.
     */
    private fun handleIndentation(out: ArrayList<Token>) {
        while (true) {
            val lineStart = i
            var width = 0
            while (i < n && (src[i] == ' ' || src[i] == '\t')) {
                width = if (src[i] == '\t') (width / 8 + 1) * 8 else width + 1
                i++
            }
            // Blank or comment-only lines have no layout significance.
            if (i >= n) return
            if (src[i] == '\r') { i++; if (i < n && src[i] == '\n') i++; continue }
            if (src[i] == '\n') { i++; continue }
            if (src[i] == '#') {
                while (i < n && src[i] != '\n') i++
                continue
            }

            val current = indents.last()
            when {
                width > current -> {
                    indents.add(width)
                    out.add(Token(TokenType.INDENT, src.substring(lineStart, i), lineStart))
                }
                width < current -> {
                    while (indents.last() > width) {
                        indents.removeAt(indents.size - 1)
                        out.add(Token(TokenType.DEDENT, "", lineStart))
                    }
                    if (indents.last() != width) {
                        throw IndentationError(
                            "unindent does not match any outer indentation level", lineStart
                        )
                    }
                }
            }
            return
        }
    }

    /** Skips spaces, tabs, carriage returns and comments — but not newlines. */
    private fun skipInlineTrivia() {
        while (i < n) {
            val c = src[i]
            if (c == ' ' || c == '\t' || c == '\r') {
                i++
            } else if (c == '#') {
                while (i < n && src[i] != '\n') i++
            } else {
                return
            }
        }
    }

    /** Peeks [offset] chars ahead, treating a CR before LF as transparent. */
    private fun peekPastCr(offset: Int): Char {
        var j = i + offset
        if (j < n && src[j] == '\r') j++
        return if (j < n) src[j] else '\u0000'
    }

    companion object {
        private val KEYWORDS = mapOf(
            "True" to TokenType.TRUE, "False" to TokenType.FALSE, "None" to TokenType.NONE,
            "and" to TokenType.AND, "or" to TokenType.OR, "not" to TokenType.NOT,
            "in" to TokenType.IN, "is" to TokenType.IS,
            "if" to TokenType.IF, "else" to TokenType.ELSE, "elif" to TokenType.ELIF,
            "while" to TokenType.WHILE, "for" to TokenType.FOR,
            "break" to TokenType.BREAK, "continue" to TokenType.CONTINUE,
            "pass" to TokenType.PASS,
            "def" to TokenType.DEF, "class" to TokenType.CLASS,
            "return" to TokenType.RETURN,
            "global" to TokenType.GLOBAL, "nonlocal" to TokenType.NONLOCAL,
            "lambda" to TokenType.LAMBDA
        )
    }

    fun tokenize(): List<Token> {
        val out = ArrayList<Token>()
        while (true) {
            if (atLineStart && bracketDepth == 0) {
                handleIndentation(out)
                atLineStart = false
            }
            skipInlineTrivia()
            if (i >= n) break
            val c = src[i]

            // Line structure
            if (c == '\n') {
                i++
                if (bracketDepth == 0) {
                    if (lineHadContent) {
                        out.add(Token(TokenType.NEWLINE, "\n", i - 1))
                        lineHadContent = false
                    }
                    atLineStart = true
                }
                continue
            }
            if (c == '\\' && peekPastCr(1) == '\n') { // explicit line continuation
                i++                                   // the backslash
                if (src[i] == '\r') i++               // optional CR
                i++                                   // the newline — same logical line
                continue
            }

            lineHadContent = true
            when {
                c.isDigit() || (c == '.' && i + 1 < n && src[i + 1].isDigit()) ->
                    out.add(lexNumber())

                (c == 'r' || c == 'R') && (peek(1) == '\'' || peek(1) == '"') ->
                    out.add(lexString(raw = true))

                (c == 'f' || c == 'F') && (peek(1) == '\'' || peek(1) == '"') ->
                    out.add(lexString(fstring = true))

                c == '_' || c.isLetter() -> out.add(lexName())

                c == '\'' || c == '"' -> out.add(lexString())

                else -> {
                    val tok = lexOperator()
                    when (tok.type) {
                        TokenType.LPAREN, TokenType.LBRACKET, TokenType.LBRACE -> bracketDepth++
                        TokenType.RPAREN, TokenType.RBRACKET, TokenType.RBRACE ->
                            if (bracketDepth > 0) bracketDepth--
                        else -> {}
                    }
                    out.add(tok)
                }
            }
        }

        // End of source: close the last logical line and any open blocks.
        if (lineHadContent) out.add(Token(TokenType.NEWLINE, "", i))
        while (indents.size > 1) {
            indents.removeAt(indents.size - 1)
            out.add(Token(TokenType.DEDENT, "", i))
        }
        out.add(Token(TokenType.EOF, "", i))
        return out
    }

    // ── identifiers & keywords ──────────────────────────────────────────────

    private fun lexName(): Token {
        val start = i
        while (i < n && (src[i] == '_' || src[i].isLetterOrDigit())) i++
        val text = src.substring(start, i)
        val kw = KEYWORDS[text]
        return if (kw != null) Token(kw, text, start)
        else Token(TokenType.NAME, text, start, text)
    }

    // ── strings ─────────────────────────────────────────────────────────────

    /**
     * Lexes a string literal.
     *
     * [raw] handles Python raw strings (`r"..."` / `R'...'`), where escape
     * sequences stay verbatim but a backslash still prevents the following
     * quote from terminating the literal — exactly CPython's rule, so
     * `r"\d+"` is `\d+` and `r"a\"b"` is `a\"b`.
     *
     * [fstring] handles f-strings (`f"..."` / `F'...'`), producing a
     * [TokenType.FSTRING] instead of a [TokenType.STRING]. Scanning is
     * otherwise identical: escapes are processed exactly as in a plain
     * string, so `f"a\nb"` carries a real newline. Braces are **not**
     * touched here. `{`, `}`, `{{` and `}}` all reach the token value
     * unchanged, and the parser splits the template and parses the embedded
     * expressions. That keeps the lexer free of any expression grammar.
     *
     * The two flags are mutually exclusive: combined `rf` / `fr` prefixes
     * are not supported, and lex as a name followed by a string, which is a
     * syntax error in every position.
     */
    private fun lexString(raw: Boolean = false, fstring: Boolean = false): Token {
        val start = i
        if (raw || fstring) i++ // the r/R or f/F prefix
        val quote = src[i]
        i++
        val sb = StringBuilder()
        while (true) {
            if (i >= n || src[i] == '\n')
                throw SyntaxError("unterminated string literal (detected at column ${start + 1})", start)
            val c = src[i]
            when {
                c == quote -> {
                    i++
                    val type = if (fstring) TokenType.FSTRING else TokenType.STRING
                    return Token(type, src.substring(start, i), start, sb.toString())
                }
                c == '\\' && raw -> {
                    sb.append(c)               // keep the backslash verbatim...
                    i++
                    if (i >= n || src[i] == '\n')
                        throw SyntaxError("unterminated string literal (detected at column ${start + 1})", start)
                    sb.append(src[i])          // ...and the char it shields (even a quote)
                    i++
                }
                c == '\\' -> {
                    i++
                    if (i >= n) throw SyntaxError("unterminated string literal (detected at column ${start + 1})", start)
                    sb.append(unescape(start))
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
    }

    /** Handles the character after a backslash; [i] points at it on entry. */
    private fun unescape(strStart: Int): String {
        val c = src[i]
        i++
        return when (c) {
            'n' -> "\n"; 't' -> "\t"; 'r' -> "\r"
            '\\' -> "\\"; '\'' -> "'"; '"' -> "\""
            '0' -> "\u0000"; 'a' -> "\u0007"; 'b' -> "\b"; 'f' -> "\u000C"; 'v' -> "\u000B"
            'x' -> {
                val h = hexDigits(2, strStart)
                h.toInt(16).toChar().toString()
            }
            'u' -> {
                val h = hexDigits(4, strStart)
                h.toInt(16).toChar().toString()
            }
            'U' -> {
                val h = hexDigits(8, strStart)
                String(Character.toChars(h.toInt(16)))
            }
            // Python keeps unknown escapes verbatim (with a warning); Boa keeps them silently.
            else -> "\\" + c
        }
    }

    private fun hexDigits(count: Int, strStart: Int): String {
        if (i + count > n) throw SyntaxError("truncated escape sequence", strStart)
        val h = src.substring(i, i + count)
        if (!h.all { it.isHexDigitChar() }) throw SyntaxError("invalid escape sequence", strStart)
        i += count
        return h
    }

    // ── operators ───────────────────────────────────────────────────────────

    private fun lexOperator(): Token {
        val start = i
        val c = src[i]
        return when (c) {
            '(' -> single(TokenType.LPAREN)
            ')' -> single(TokenType.RPAREN)
            '[' -> single(TokenType.LBRACKET)
            ']' -> single(TokenType.RBRACKET)
            '{' -> single(TokenType.LBRACE)
            '}' -> single(TokenType.RBRACE)
            ':' -> single(TokenType.COLON)
            ',' -> single(TokenType.COMMA)
            ';' -> single(TokenType.SEMI)
            '~' -> single(TokenType.TILDE)

            '.' -> when {
                peek(1) == '.' && peek(2) == '<' -> triple(TokenType.DOTDOTLT)
                peek(1) == '.' -> dbl(TokenType.DOTDOT)
                else -> single(TokenType.DOT)
            }

            '+' -> if (peek(1) == '=') dbl(TokenType.PLUSEQ) else single(TokenType.PLUS)
            '-' -> when {
                peek(1) == '=' -> dbl(TokenType.MINUSEQ)
                peek(1) == '>' -> dbl(TokenType.ARROW)
                else -> single(TokenType.MINUS)
            }
            '%' -> if (peek(1) == '=') dbl(TokenType.PERCENTEQ) else single(TokenType.PERCENT)
            '|' -> if (peek(1) == '=') dbl(TokenType.PIPEEQ) else single(TokenType.PIPE)
            '^' -> if (peek(1) == '=') dbl(TokenType.CARETEQ) else single(TokenType.CARET)
            '&' -> if (peek(1) == '=') dbl(TokenType.AMPEQ) else single(TokenType.AMP)

            '*' -> when {
                peek(1) == '*' && peek(2) == '=' -> triple(TokenType.DSTAREQ)
                peek(1) == '*' -> dbl(TokenType.DSTAR)
                peek(1) == '=' -> dbl(TokenType.STAREQ)
                else -> single(TokenType.STAR)
            }
            '/' -> when {
                peek(1) == '/' && peek(2) == '=' -> triple(TokenType.DSLASHEQ)
                peek(1) == '/' -> dbl(TokenType.DSLASH)
                peek(1) == '=' -> dbl(TokenType.SLASHEQ)
                else -> single(TokenType.SLASH)
            }
            '<' -> when {
                peek(1) == '<' && peek(2) == '=' -> triple(TokenType.LSHIFTEQ)
                peek(1) == '<' -> dbl(TokenType.LSHIFT)
                peek(1) == '=' -> dbl(TokenType.LE)
                else -> single(TokenType.LT)
            }
            '>' -> when {
                peek(1) == '>' && peek(2) == '=' -> triple(TokenType.RSHIFTEQ)
                peek(1) == '>' -> dbl(TokenType.RSHIFT)
                peek(1) == '=' -> dbl(TokenType.GE)
                else -> single(TokenType.GT)
            }
            '=' -> if (peek(1) == '=') dbl(TokenType.EQEQ) else single(TokenType.ASSIGN)
            '!' -> if (peek(1) == '=') dbl(TokenType.NE)
            else throw SyntaxError("invalid syntax", start)

            else -> throw SyntaxError("invalid syntax", start)
        }
    }

    private fun single(t: TokenType): Token {
        val tok = Token(t, src[i].toString(), i)
        i += 1
        return tok
    }

    private fun dbl(t: TokenType): Token {
        val tok = Token(t, src.substring(i, i + 2), i)
        i += 2
        return tok
    }

    private fun triple(t: TokenType): Token {
        val tok = Token(t, src.substring(i, i + 3), i)
        i += 3
        return tok
    }

    // ── numbers ─────────────────────────────────────────────────────────────

    private fun lexNumber(): Token {
        val start = i

        // Based integers: 0x / 0o / 0b
        if (src[i] == '0' && i + 1 < n) {
            when (src[i + 1]) {
                'x', 'X' -> return basedInt(start, 16) { it.isHexDigitChar() }
                'o', 'O' -> return basedInt(start, 8) { it in '0'..'7' }
                'b', 'B' -> return basedInt(start, 2) { it == '0' || it == '1' }
            }
        }

        val sb = StringBuilder()
        var isFloat = false

        // integer part
        while (i < n && (src[i].isDigit() || src[i] == '_')) sb.append(src[i++])

        // fractional part — but `..` after digits is a range operator, not a fraction
        if (i < n && src[i] == '.' && peek(1) != '.') {
            isFloat = true
            sb.append(src[i++]) // '.'
            while (i < n && (src[i].isDigit() || src[i] == '_')) sb.append(src[i++])
        }

        // exponent part
        if (i < n && (src[i] == 'e' || src[i] == 'E')) {
            val save = i
            val eb = StringBuilder().append(src[i++])
            if (i < n && (src[i] == '+' || src[i] == '-')) eb.append(src[i++])
            if (i < n && src[i].isDigit()) {
                while (i < n && (src[i].isDigit() || src[i] == '_')) eb.append(src[i++])
                isFloat = true
                sb.append(eb)
            } else {
                i = save // not an exponent after all
            }
        }

        val text = src.substring(start, i)
        val clean = sb.toString().replace("_", "")
        return if (isFloat) {
            val v = clean.toDoubleOrNull() ?: throw SyntaxError("invalid syntax", start)
            Token(TokenType.FLOAT, text, start, v)
        } else {
            val v = try {
                BigInteger(clean)
            } catch (e: NumberFormatException) {
                throw SyntaxError("invalid syntax", start)
            }
            Token(TokenType.INT, text, start, v)
        }
    }

    private fun basedInt(start: Int, radix: Int, isDigit: (Char) -> Boolean): Token {
        i += 2 // skip prefix (0x / 0o / 0b)
        val sb = StringBuilder()
        while (i < n && (isDigit(src[i]) || src[i] == '_')) {
            if (src[i] != '_') sb.append(src[i])
            i++
        }
        if (sb.isEmpty()) throw SyntaxError("invalid syntax", start)
        val text = src.substring(start, i)
        val v = try {
            BigInteger(sb.toString(), radix)
        } catch (e: NumberFormatException) {
            throw SyntaxError("invalid syntax", start)
        }
        return Token(TokenType.INT, text, start, v)
    }

    private fun peek(offset: Int): Char = if (i + offset < n) src[i + offset] else '\u0000'

    private fun Char.isHexDigitChar(): Boolean =
        this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
}