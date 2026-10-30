package io.kixi.boa.expr

import io.kixi.uom.Quantity
import java.math.BigDecimal
import java.math.BigInteger
import io.kixi.uom.Unit as KiUnit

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
            "lambda" to TokenType.LAMBDA,
            "try" to TokenType.TRY, "except" to TokenType.EXCEPT, "finally" to TokenType.FINALLY,
            "raise" to TokenType.RAISE, "with" to TokenType.WITH, "assert" to TokenType.ASSERT,
            "import" to TokenType.IMPORT, "from" to TokenType.FROM,
            // A hard keyword in Python 3 (`as = 5` is a SyntaxError there too);
            // Boa's unit conversion (`q as cm`) under KI_SYNTAX.
            "as" to TokenType.AS
        )

        /** Every hard keyword, for [io.kixi.boa.Boa.KEYWORDS]. */
        internal val KEYWORD_NAMES: Set<String> get() = KEYWORDS.keys

        /** Currency prefixes Boa reads (`$8.02`); see [Quantities.READABLE_PREFIXES]. */
        private const val CURRENCY_PREFIXES = Quantities.READABLE_PREFIXES

        /** Characters a unit symbol may contain that an identifier may not (`°C`, `m²`). */
        private const val UNIT_ONLY_CHARS = "°²³"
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
            if (out.lastOrNull()?.type == TokenType.AS) {
                val unit = lexUnitSymbol()
                if (unit != null) {
                    out.add(unit)
                    continue
                }
            }
            when {
                c.isDigit() || (c == '.' && i + 1 < n && src[i + 1].isDigit()) ->
                    out.add(lexNumber())

                c in CURRENCY_PREFIXES &&
                        (peek(1).isDigit() || (peek(1) == '.' && peek(2).isDigit())) ->
                    out.add(lexCurrency())

                (c == 'b' || c == 'B') && (peek(1) == '\'' || peek(1) == '"') ->
                    out.add(lexBytes(prefix = 1, raw = false))

                ((c == 'r' || c == 'R') && (peek(1) == 'b' || peek(1) == 'B') ||
                        (c == 'b' || c == 'B') && (peek(1) == 'r' || peek(1) == 'R')) &&
                        (peek(2) == '\'' || peek(2) == '"') ->
                    out.add(lexBytes(prefix = 2, raw = true))

                (c == 'r' || c == 'R') && (peek(1) == '\'' || peek(1) == '"') ->
                    out.add(lexString(raw = true))

                (c == 'f' || c == 'F') && (peek(1) == '\'' || peek(1) == '"') ->
                    out.add(lexString(fstring = true))

                c == '_' || c.isLetter() -> out.add(lexName())

                c == '\'' || c == '"' -> out.add(lexString())

                c == '.' && bagLiteralAhead(out) -> out.add(lexBagLiteral())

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

    // ── type bag literals ───────────────────────────────────────────────────

    /**
     * At a `.`: whether a type bag literal starts here (`.dna("ATG")`, as KS
     * and KD read it): a lowercase letter, letters, then `(`, in operand
     * position. After an operand the same text is attribute access
     * (`x.dna(...)`, `x .dna(...)`), and in operand position CPython rejects
     * it, so Python code never means anything else by it.
     */
    private fun bagLiteralAhead(out: List<Token>): Boolean {
        if (!peek(1).isLowerCase()) return false
        var k = i + 1
        while (k < n && src[k].isLetter()) k++
        if (k >= n || src[k] != '(') return false
        return when (out.lastOrNull()?.type) {
            TokenType.NAME, TokenType.RPAREN, TokenType.RBRACKET, TokenType.RBRACE,
            TokenType.INT, TokenType.FLOAT, TokenType.STRING, TokenType.FSTRING, TokenType.BYTES,
            TokenType.QUANTITY, TokenType.UNIT, TokenType.BAG_LITERAL,
            TokenType.TRUE, TokenType.FALSE, TokenType.NONE,
            TokenType.FROM, TokenType.IMPORT -> false
            else -> true
        }
    }

    /**
     * Scans `.name(…)` to its matching `)`, skipping strings, on one line, as
     * KS does. The token's value is the whole literal; its bag reads it when
     * the expression is evaluated.
     */
    private fun lexBagLiteral(): Token {
        val start = i
        i++ // '.'
        while (src[i].isLetter()) i++
        val name = src.substring(start + 1, i)
        i++ // '('
        var depth = 1
        while (depth > 0) {
            if (i >= n || src[i] == '\n')
                throw SyntaxError("the .$name literal must close on its line (missing ')')", start)
            when (val c = src[i++]) {
                '(' -> depth++
                ')' -> depth--
                '"', '\'', '`' -> {
                    while (true) {
                        if (i >= n || src[i] == '\n')
                            throw SyntaxError("a string in the .$name literal must close on its line", start)
                        val q = src[i++]
                        if (q == '\\' && c != '`') {
                            if (i < n && src[i] != '\n') i++
                            continue
                        }
                        if (q == c) break
                    }
                }
                else -> {}
            }
        }
        val text = src.substring(start, i)
        return Token(TokenType.BAG_LITERAL, text, start, text)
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

    /**
     * A bytes literal, `b'...'` or raw `rb'...'` / `br'...'`, as CPython
     * reads it: ASCII characters only, the escapes bytes have (`\xhh`,
     * octal `\ooo`, `\n` and the other single letters), and no `\u`,
     * `\U` or `\N`, which stay as written.
     */
    private fun lexBytes(prefix: Int, raw: Boolean): Token {
        val start = i
        i += prefix
        val quote = src[i]
        i++
        val out = java.io.ByteArrayOutputStream()
        fun unterminated(): Nothing = throw SyntaxError("unterminated string literal (detected at column ${start + 1})", start)
        while (true) {
            if (i >= n || src[i] == '\n') unterminated()
            val c = src[i]
            if (c.code >= 0x80) throw SyntaxError("bytes can only contain ASCII literal characters", start)
            when {
                c == quote -> {
                    i++
                    return Token(TokenType.BYTES, src.substring(start, i), start, out.toByteArray())
                }
                c == '\\' && raw -> {
                    out.write('\\'.code); i++
                    if (i >= n || src[i] == '\n') unterminated()
                    if (src[i].code >= 0x80) throw SyntaxError("bytes can only contain ASCII literal characters", start)
                    out.write(src[i].code); i++
                }
                c == '\\' -> {
                    i++
                    if (i >= n) unterminated()
                    val e = src[i]
                    i++
                    when (e) {
                        'n' -> out.write(10); 't' -> out.write(9); 'r' -> out.write(13)
                        '\\' -> out.write(92); '\'' -> out.write(39); '"' -> out.write(34)
                        'a' -> out.write(7); 'b' -> out.write(8); 'f' -> out.write(12); 'v' -> out.write(11)
                        '\n' -> {} // a backslash-newline continues the literal
                        'x' -> {
                            if (i + 2 > n || !src[i].isHexDigitChar() || !src[i + 1].isHexDigitChar())
                                throw SyntaxError("(value error) invalid \\x escape at position ${i - start - prefix - 3}", start)
                            out.write(src.substring(i, i + 2).toInt(16)); i += 2
                        }
                        in '0'..'7' -> {
                            var v = e - '0'
                            var k = 0
                            while (k < 2 && i < n && src[i] in '0'..'7') { v = v * 8 + (src[i] - '0'); i++; k++ }
                            out.write(v and 0xFF)
                        }
                        else -> {
                            if (e.code >= 0x80) throw SyntaxError("bytes can only contain ASCII literal characters", start)
                            out.write(92); out.write(e.code)
                        }
                    }
                }
                else -> { out.write(c.code); i++ }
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
            '±' -> single(TokenType.PLUSMINUS)
            '⚭' -> single(TokenType.COMBINE)   // ⚭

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

        // Based integers: 0x / 0o / 0b (never carry a unit)
        if (src[i] == '0' && i + 1 < n) {
            when (src[i + 1]) {
                'x', 'X' -> return basedInt(start, 16) { it.isHexDigitChar() }
                'o', 'O' -> return basedInt(start, 8) { it in '0'..'7' }
                'b', 'B' -> return basedInt(start, 2) { it == '0' || it == '1' }
            }
        }

        val (clean, isFloat) = scanDecimal(start)

        // A unit right after the digits makes a quantity literal (23cm, 5.5e-7m,
        // and KS's 5.5e(8)km / 5.5en7m forms). Lexed in every mode; the parser
        // rejects it outside KI_SYNTAX, where CPython rejects it too.
        kiExponentQuantity(start, clean)?.let { return it }
        unitAt(i)?.let { (unit, end) ->
            val amount = amountOf(clean, isFloat, start)
            i = end
            return Token(TokenType.QUANTITY, src.substring(start, i), start, Quantity(amount, unit))
        }

        val text = src.substring(start, i)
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

    /**
     * Scans a decimal number from [i] (integer part, fraction, Python
     * exponent) and returns its text without `_` separators, and whether it is
     * a float. Leaves [i] after the number.
     */
    private fun scanDecimal(start: Int): Pair<String, Boolean> {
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

        if (sb.isEmpty()) throw SyntaxError("invalid syntax", start)
        return sb.toString().replace("_", "") to isFloat
    }

    /**
     * A quantity's amount from its number text: always an exact Dec, integer
     * literals included, as in KS (Ki.Core's `Quantity.parse` default). So a
     * literal means the same in Boa, KS, KD and RevDB.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun amountOf(clean: String, isFloat: Boolean, start: Int): Number = try {
        BigDecimal(clean)
    } catch (e: NumberFormatException) {
        throw SyntaxError("invalid syntax", start)
    }

    /**
     * KS's exponent forms, which exist only on quantities: `5.5e(8)km`,
     * `5.5e(-7)m`, `5.5en7m` (negative) and `5.5ep8km` (positive). [i] is
     * just past the mantissa; when no such form followed by a unit is here,
     * nothing is consumed and the result is null.
     */
    private fun kiExponentQuantity(start: Int, mantissa: String): Token? {
        if (i >= n || (src[i] != 'e' && src[i] != 'E')) return null
        var j = i + 1
        var negative = false
        val digitsStart: Int
        when {
            j < n && src[j] == '(' -> {
                j++
                if (j < n && (src[j] == '+' || src[j] == '-')) { negative = src[j] == '-'; j++ }
                digitsStart = j
                while (j < n && src[j].isDigit()) j++
                if (j == digitsStart || j >= n || src[j] != ')') return null
                val exp = src.substring(digitsStart, j)
                j++ // ')'
                return kiExponentToken(start, mantissa, exp, negative, j)
            }
            j < n && (src[j] == 'n' || src[j] == 'p') -> {
                negative = src[j] == 'n'
                j++
                digitsStart = j
                while (j < n && src[j].isDigit()) j++
                if (j == digitsStart) return null
                return kiExponentToken(start, mantissa, src.substring(digitsStart, j), negative, j)
            }
            else -> return null
        }
    }

    private fun kiExponentToken(start: Int, mantissa: String, exp: String, negative: Boolean, end: Int): Token? {
        val (unit, unitEnd) = unitAt(end) ?: return null
        val e = exp.toIntOrNull() ?: throw SyntaxError("invalid syntax", start)
        val amount = BigDecimal(mantissa).scaleByPowerOfTen(if (negative) -e else e)
        i = unitEnd
        return Token(TokenType.QUANTITY, src.substring(start, i), start, Quantity(amount, unit))
    }

    /**
     * The unit symbol starting at [from] and where it ends, or null. The
     * symbol is the whole run of letters, digits, `°`, `²` and `³` (`kgpm³`,
     * `m2`), and must name a Ki unit. A Python keyword is never a unit, so
     * `1if x else 2` and `1in xs` lex as CPython lexes them; neither is `j`
     * or `J`, Python's complex suffix.
     */
    private fun unitAt(from: Int): Pair<KiUnit, Int>? {
        if (from >= n) return null
        val c = src[from]
        if (!(c.isLetter() || c == '°')) return null
        var j = from + 1
        while (j < n && (src[j].isLetterOrDigit() || src[j] == '_' || src[j] in UNIT_ONLY_CHARS)) j++
        val run = src.substring(from, j)
        if (run in KEYWORDS || run == "j" || run == "J" || '_' in run) return null
        val unit = Quantities.unitOrNull(run) ?: return null
        return unit to j
    }

    /**
     * A currency literal with a prefix symbol: `$8.02`, `€50.25`, `¥10000`.
     * [i] is at the symbol, which is followed by a digit (or `.digit`).
     */
    private fun lexCurrency(): Token {
        val start = i
        val currency = Quantities.currencyForPrefix(src[i]) ?: throw SyntaxError("invalid syntax", start)
        i++
        val (clean, isFloat) = scanDecimal(start)
        val amount = amountOf(clean, isFloat, start)
        return Token(TokenType.QUANTITY, src.substring(start, i), start, Quantity(amount, currency))
    }

    /**
     * After `as`, a unit symbol that is not an identifier (`°C`, `m²`,
     * `kgpm³`) as one [TokenType.UNIT] token. An identifier-shaped symbol
     * (`cm`, `m2`) is left to lex as a NAME, so `as` keeps Python's meaning
     * in `import x as y` and `with f() as y`.
     */
    private fun lexUnitSymbol(): Token? {
        val start = i
        val c = src[i]
        if (!(c.isLetter() || c == '°')) return null
        var j = i + 1
        while (j < n && (src[j].isLetterOrDigit() || src[j] in UNIT_ONLY_CHARS)) j++
        val run = src.substring(start, j)
        if (run.none { it in UNIT_ONLY_CHARS }) return null
        i = j
        return Token(TokenType.UNIT, run, start, run)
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