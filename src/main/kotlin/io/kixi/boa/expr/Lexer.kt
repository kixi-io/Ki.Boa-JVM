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
 *  - String, bytes and f-string literals as Python 3.12 reads them: every
 *    prefix, single and triple quotes, the escapes, and f-string fields
 *    lexed as code (PEP 701).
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
class Lexer(
    private val src: String,
    /**
     * Whether brackets must pair up, as in a whole program: a closing bracket
     * with no opening one, a mismatched pair or one never closed is CPython's
     * SyntaxError. Off, they are counted only for line joining, so a
     * highlighter can lex one line of a bracketed expression on its own.
     */
    private val checkBrackets: Boolean = false,
    /** The source's first line in its file, for messages that name another line. */
    private val firstLine: Int = 1
) {

    private var i = 0
    private val n = src.length

    // Layout state for multi-line source
    private val indents = ArrayList<Int>().apply { add(0) }
    private var bracketDepth = 0

    /** The brackets open now, innermost last: what a closing one must match. */
    private val openBrackets = ArrayList<Token>()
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
            "yield" to TokenType.YIELD, "del" to TokenType.DEL,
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

        /** Python 3.12's string prefixes, lowercased (`ur` is not one). */
        private val STRING_PREFIXES = setOf("", "r", "u", "b", "br", "rb", "f", "fr", "rf")

        /** Each opening bracket's closing one. */
        private val CLOSERS = mapOf(
            TokenType.LPAREN to TokenType.RPAREN,
            TokenType.LBRACKET to TokenType.RBRACKET,
            TokenType.LBRACE to TokenType.RBRACE
        )

        /** CPython 3.12 accepts 149 nested f-strings and refuses the 150th. */
        private const val MAX_FSTRING_NESTING = 149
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
            val tok = lexToken(out)
            when (tok.type) {
                TokenType.LPAREN, TokenType.LBRACKET, TokenType.LBRACE -> {
                    bracketDepth++
                    openBrackets.add(tok)
                }
                TokenType.RPAREN, TokenType.RBRACKET, TokenType.RBRACE -> if (!checkBrackets) {
                    if (bracketDepth > 0) bracketDepth--
                } else {
                    val open = openBrackets.removeLastOrNull()
                        ?: throw SyntaxError("unmatched '${tok.text}'", tok.pos)
                    if (CLOSERS[open.type] != tok.type) {
                        val openLine = firstLine + src.substring(0, open.pos).count { it == '\n' }
                        val closeLine = firstLine + src.substring(0, tok.pos).count { it == '\n' }
                        throw SyntaxError(
                            "closing parenthesis '${tok.text}' does not match opening parenthesis '${open.text}'" +
                                    if (openLine != closeLine) " on line $openLine" else "", tok.pos
                        )
                    }
                    bracketDepth--
                }
                else -> {}
            }
            out.add(tok)
        }
        if (checkBrackets) openBrackets.lastOrNull()?.let { throw SyntaxError("'${it.text}' was never closed", it.pos) }

        // End of source: close the last logical line and any open blocks.
        if (lineHadContent) out.add(Token(TokenType.NEWLINE, "", i))
        while (indents.size > 1) {
            indents.removeAt(indents.size - 1)
            out.add(Token(TokenType.DEDENT, "", i))
        }
        out.add(Token(TokenType.EOF, "", i))
        return out
    }

    /**
     * The token at [i], which is not layout or trivia. [prev] is the tokens
     * before it on this line or in this replacement field: a unit symbol
     * follows `as`, and a type bag literal stands where an operand can.
     */
    private fun lexToken(prev: List<Token>): Token {
        if (prev.lastOrNull()?.type == TokenType.AS) lexUnitSymbol()?.let { return it }
        val c = src[i]
        return when {
            c.isDigit() || (c == '.' && i + 1 < n && src[i + 1].isDigit()) -> lexNumber()
            c in CURRENCY_PREFIXES && (peek(1).isDigit() || (peek(1) == '.' && peek(2).isDigit())) -> lexCurrency()
            stringPrefixAt(i) >= 0 -> lexStringLiteral()
            c == '_' || c.isLetter() -> lexName()
            c == '.' && bagLiteralAhead(prev) -> lexBagLiteral()
            else -> lexOperator()
        }
    }

    // ── identifiers & keywords ──────────────────────────────────────────────

    private fun lexName(): Token {
        val start = i
        while (i < n && (src[i] == '_' || src[i].isLetterOrDigit())) i++
        val text = src.substring(start, i)
        if (text == "lang") langBlock(start)?.let { return it }
        val kw = KEYWORDS[text]
        return if (kw != null) Token(kw, text, start)
        else Token(TokenType.NAME, text, start, text)
    }

    // ── embedded languages ──────────────────────────────────────────────────

    /**
     * At `lang` ([start]; [i] just after it): a `lang Name { ... }` block, as
     * KS writes one (`lang KQ { from c in compounds select c.name }`), when
     * the name and an opening brace follow on the same line. The language
     * (`io.kixi.lang.EmbeddedLanguages`) scans the block itself, so KQ's own
     * strings and comments decide where it ends and which `$name` and
     * `${expression}` are interpolations. Python never writes `lang Name {`,
     * so `lang` stays an ordinary name everywhere else. Null when this is
     * not a block.
     */
    private fun langBlock(start: Int): Token? {
        var k = i
        while (k < n && (src[k] == ' ' || src[k] == '\t')) k++
        if (k >= n || !(src[k].isLetter() || src[k] == '_')) return null
        val nameStart = k
        while (k < n && (src[k].isLetterOrDigit() || src[k] == '_')) k++
        val name = src.substring(nameStart, k)
        while (k < n && (src[k] == ' ' || src[k] == '\t')) k++
        if (k >= n || src[k] != '{') return null
        val language = io.kixi.lang.EmbeddedLanguages.find(name)
            ?: throw SyntaxError("no embedded language named '$name' (lang blocks: ${io.kixi.lang.EmbeddedLanguages.names().joinToString()})", nameStart)
        val block = try {
            language.scan(src, k + 1)
        } catch (e: io.kixi.lang.EmbeddedLanguageException) {
            throw SyntaxError("lang $name: ${e.reason}", if (e.offset >= 0) e.offset else k)
        }
        i = block.end + 1
        return Token(
            TokenType.LANG_BLOCK, src.substring(start, i), start,
            LangBlockText(language, src.substring(k + 1, block.end), k + 1, block.interpolations)
        )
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
    //
    // Python 3.12's string literals: every prefix (`r`, `u`, `b`, `br`, `rb`,
    // `f`, `fr`, `rf`, in either case), single and triple quotes, and the
    // escapes of `str` and `bytes`. Triple-quoted literals span lines; a
    // backslash at the end of a line continues any literal.
    //
    // An f-string's replacement fields are lexed here as code, as CPython
    // 3.12 does (PEP 701): a field may hold any expression, the f-string's
    // own quote, backslashes and other f-strings included, and may span
    // lines. The parser receives text and fields ([FStringTemplate]).

    /**
     * The length of the string prefix at [at] when a quote follows it (0
     * for a bare quote), or -1 when no string literal starts at [at].
     */
    private fun stringPrefixAt(at: Int): Int {
        var k = at
        while (k < n && k - at < 2 && src[k].isLetter()) k++
        if (k >= n || (src[k] != '\'' && src[k] != '"')) return -1
        return if (src.substring(at, k).lowercase() in STRING_PREFIXES) k - at else -1
    }

    /** A string, bytes or f-string literal, prefix included. */
    private fun lexStringLiteral(): Token {
        val start = i
        val prefixLength = stringPrefixAt(i)
        val prefix = src.substring(i, i + prefixLength).lowercase()
        i += prefixLength
        val q = src[i]
        val triple = peek(1) == q && peek(2) == q
        i += if (triple) 3 else 1
        val raw = 'r' in prefix
        return when {
            'b' in prefix -> lexBytesBody(start, q, triple, raw)
            'f' in prefix -> lexFString(start, q, triple, raw)
            else -> {
                val value = lexStrBody(start, q, triple, raw)
                Token(TokenType.STRING, src.substring(start, i), start, value)
            }
        }
    }

    /** Whether the closing quote (three of them when [triple]) is at [i]. */
    private fun atClose(q: Char, triple: Boolean): Boolean =
        i < n && src[i] == q && (!triple || (peek(1) == q && peek(2) == q))

    private fun unterminated(start: Int, triple: Boolean, kind: String = "string"): Nothing =
        throw SyntaxError("unterminated ${if (triple) "triple-quoted " else ""}$kind literal", start)

    /** A line break inside a literal, `\r\n` or `\r` read as `\n` (as Python reads source). */
    private fun newline(sb: StringBuilder) {
        if (src[i] == '\r') {
            i++
            if (i < n && src[i] == '\n') i++
        } else i++
        sb.append('\n')
    }

    /** A `str` literal's content after its opening quote; [i] ends past the closing one. */
    private fun lexStrBody(start: Int, q: Char, triple: Boolean, raw: Boolean): String {
        val contentStart = i
        val sb = StringBuilder()
        while (true) {
            if (i >= n) unterminated(start, triple)
            val c = src[i]
            when {
                atClose(q, triple) -> {
                    i += if (triple) 3 else 1
                    return sb.toString()
                }
                c == '\n' || c == '\r' -> {
                    if (!triple) unterminated(start, false)
                    newline(sb)
                }
                c == '\\' && raw -> rawBackslash(sb, start, triple, fString = false)
                c == '\\' -> escape(sb, start, triple, contentStart, fString = false)
                else -> { sb.append(c); i++ }
            }
        }
    }

    /**
     * A backslash in a raw literal: it stays, with the character after it,
     * which it keeps from ending the literal (`r"a\"b"` is `a\"b`), a line
     * break included. In an f-string a brace after it is still a brace.
     */
    private fun rawBackslash(sb: StringBuilder, start: Int, triple: Boolean, fString: Boolean) {
        sb.append('\\')
        i++
        if (i >= n) unterminated(start, triple, if (fString) "f-string" else "string")
        val c = src[i]
        when {
            c == '\n' || c == '\r' -> newline(sb)
            fString && (c == '{' || c == '}') -> {}
            else -> { sb.append(c); i++ }
        }
    }

    /**
     * An escape in a `str` literal or an f-string's text, [i] at the
     * backslash: CPython's set, with its errors. An unknown escape keeps
     * its backslash, as CPython does (it also warns). In an f-string `\{`
     * is a backslash and then a field, as in CPython.
     */
    private fun escape(sb: StringBuilder, start: Int, triple: Boolean, contentStart: Int, fString: Boolean) {
        val bs = i
        i++
        if (i >= n) unterminated(start, triple, if (fString) "f-string" else "string")
        when (val c = src[i]) {
            '\n' -> i++                                   // a backslash-newline continues the literal
            '\r' -> { i++; if (i < n && src[i] == '\n') i++ }
            'n' -> { sb.append('\n'); i++ }
            't' -> { sb.append('\t'); i++ }
            'r' -> { sb.append('\r'); i++ }
            '\\' -> { sb.append('\\'); i++ }
            '\'' -> { sb.append('\''); i++ }
            '"' -> { sb.append('"'); i++ }
            'a' -> { sb.append('\u0007'); i++ }
            'b' -> { sb.append('\b'); i++ }
            'f' -> { sb.append('\u000C'); i++ }
            'v' -> { sb.append('\u000B'); i++ }
            in '0'..'7' -> {
                var v = 0
                var k = 0
                while (k < 3 && i < n && src[i] in '0'..'7') { v = v * 8 + (src[i] - '0'); i++; k++ }
                sb.appendCodePoint(v)
            }
            'x' -> sb.appendCodePoint(hexEscape(2, bs, contentStart, start, "truncated \\xXX escape"))
            'u' -> sb.append(hexEscape(4, bs, contentStart, start, "truncated \\uXXXX escape").toChar())
            'U' -> {
                val cp = hexEscape(8, bs, contentStart, start, "truncated \\UXXXXXXXX escape")
                if (cp > Character.MAX_CODE_POINT) unicodeError(bs - contentStart, i - 1 - contentStart, "illegal Unicode character", start)
                sb.appendCodePoint(cp)
            }
            'N' -> {
                i++
                val close = if (i < n && src[i] == '{') src.indexOf('}', i) else -1
                if (close < 0 || src.substring(i, close).contains('\n'))
                    unicodeError(bs - contentStart, i - 1 - contentStart, "malformed \\N character escape", start)
                val cp = try {
                    Character.codePointOf(src.substring(i + 1, close))
                } catch (e: IllegalArgumentException) {
                    unicodeError(bs - contentStart, close - contentStart, "unknown Unicode character name", start)
                }
                sb.appendCodePoint(cp)
                i = close + 1
            }
            '{', '}' -> if (fString) sb.append('\\') else { sb.append('\\').append(c); i++ }
            else -> { sb.append('\\').append(c); i++ }
        }
    }

    /** The [count] hex digits after `\x`, `\u` or `\U` ([i] at the letter); fewer is CPython's error. */
    private fun hexEscape(count: Int, bs: Int, contentStart: Int, start: Int, truncated: String): Int {
        i++
        val from = i
        while (i < n && i - from < count && src[i].isHexDigitChar()) i++
        if (i - from < count) unicodeError(bs - contentStart, i - 1 - contentStart, truncated, start)
        return src.substring(from, i).toLong(16).let { if (it > Int.MAX_VALUE) Int.MAX_VALUE else it.toInt() }
    }

    private fun unicodeError(from: Int, to: Int, message: String, start: Int): Nothing =
        throw SyntaxError("(unicode error) 'unicodeescape' codec can't decode bytes in position $from-$to: $message", start)

    /**
     * A bytes literal's content (`b'...'`, `rb"""..."""`) after its opening
     * quote, as CPython reads it: ASCII characters only, the escapes bytes
     * have (`\xhh`, octal `\ooo`, `\n` and the other single letters), and no
     * `\u`, `\U` or `\N`, which stay as written.
     */
    private fun lexBytesBody(start: Int, q: Char, triple: Boolean, raw: Boolean): Token {
        val contentStart = i
        val out = java.io.ByteArrayOutputStream()
        fun ascii(c: Char) {
            if (c.code >= 0x80) throw SyntaxError("bytes can only contain ASCII literal characters", start)
        }
        fun lineBreak() {
            if (src[i] == '\r') { i++; if (i < n && src[i] == '\n') i++ } else i++
            out.write(10)
        }
        while (true) {
            if (i >= n) unterminated(start, triple)
            val c = src[i]
            when {
                atClose(q, triple) -> {
                    i += if (triple) 3 else 1
                    return Token(TokenType.BYTES, src.substring(start, i), start, out.toByteArray())
                }
                c == '\n' || c == '\r' -> {
                    if (!triple) unterminated(start, false)
                    lineBreak()
                }
                c == '\\' && raw -> {
                    out.write('\\'.code); i++
                    if (i >= n) unterminated(start, triple)
                    if (src[i] == '\n' || src[i] == '\r') lineBreak()
                    else { ascii(src[i]); out.write(src[i].code); i++ }
                }
                c == '\\' -> {
                    val bs = i
                    i++
                    if (i >= n) unterminated(start, triple)
                    val e = src[i]
                    i++
                    when (e) {
                        'n' -> out.write(10); 't' -> out.write(9); 'r' -> out.write(13)
                        '\\' -> out.write(92); '\'' -> out.write(39); '"' -> out.write(34)
                        'a' -> out.write(7); 'b' -> out.write(8); 'f' -> out.write(12); 'v' -> out.write(11)
                        '\n' -> {} // a backslash-newline continues the literal
                        '\r' -> { if (i < n && src[i] == '\n') i++ }
                        'x' -> {
                            if (i + 2 > n || !src[i].isHexDigitChar() || !src[i + 1].isHexDigitChar())
                                throw SyntaxError("(value error) invalid \\x escape at position ${bs - contentStart}", start)
                            out.write(src.substring(i, i + 2).toInt(16)); i += 2
                        }
                        in '0'..'7' -> {
                            var v = e - '0'
                            var k = 0
                            while (k < 2 && i < n && src[i] in '0'..'7') { v = v * 8 + (src[i] - '0'); i++; k++ }
                            out.write(v and 0xFF)
                        }
                        else -> { ascii(e); out.write(92); out.write(e.code) }
                    }
                }
                else -> { ascii(c); out.write(c.code); i++ }
            }
        }
    }

    // ── f-strings ───────────────────────────────────────────────────────────

    /** How many f-strings enclose [i]; CPython refuses a 150th. */
    private var fStringDepth = 0

    /** An f-string, [i] past its opening quote(s). */
    private fun lexFString(start: Int, q: Char, triple: Boolean, raw: Boolean): Token {
        if (fStringDepth >= MAX_FSTRING_NESTING) throw SyntaxError("too many nested f-strings", start)
        fStringDepth++
        try {
            val parts = fParts(start, q, triple, raw, specLevel = 0, inSpec = false)
            i += if (triple) 3 else 1
            return Token(TokenType.FSTRING, src.substring(start, i), start, FStringTemplate(parts))
        } finally {
            fStringDepth--
        }
    }

    /**
     * The text and fields of an f-string, or of a field's format spec when
     * [inSpec]. Stops at the closing quote(s), which the caller consumes, or
     * in a spec at the `}` that ends it. In a spec every `{` opens a nested
     * field, as in CPython (`{{` is not an escaped brace there).
     */
    private fun fParts(start: Int, q: Char, triple: Boolean, raw: Boolean, specLevel: Int, inSpec: Boolean): List<FStringPart> {
        val parts = ArrayList<FStringPart>()
        val text = StringBuilder()
        fun flush() {
            if (text.isNotEmpty()) { parts.add(FStringText(text.toString())); text.setLength(0) }
        }
        val contentStart = i
        while (true) {
            if (i >= n) unterminated(start, triple, "f-string")
            val c = src[i]
            when {
                atClose(q, triple) -> {
                    if (inSpec) throw SyntaxError("f-string: expecting '}', or format specs", i)
                    flush()
                    return parts
                }
                c == '\n' || c == '\r' -> {
                    if (!triple) {
                        // In single quotes a line break ends a format spec; only the field's `}` may follow (CPython 3.12).
                        if (inSpec) { flush(); return parts }
                        unterminated(start, false, "f-string")
                    }
                    newline(text)
                }
                c == '\\' && raw -> rawBackslash(text, start, triple, fString = true)
                c == '\\' -> escape(text, start, triple, contentStart, fString = true)
                c == '{' ->
                    if (!inSpec && peek(1) == '{') { text.append('{'); i += 2 }
                    else { flush(); parts.add(field(start, q, triple, raw, specLevel)) }
                c == '}' -> when {
                    inSpec -> { flush(); return parts }
                    peek(1) == '}' -> { text.append('}'); i += 2 }
                    else -> throw SyntaxError("f-string: single '}' is not allowed", i)
                }
                else -> { text.append(c); i++ }
            }
        }
    }

    /** One `{…}` field, [i] at its `{`; [i] ends past its `}`. */
    private fun field(start: Int, q: Char, triple: Boolean, raw: Boolean, specLevel: Int): FStringField {
        val open = i
        i++
        val exprStart = i
        val tokens = fieldTokens(open)
        val stop = src[i]
        if (tokens.isEmpty()) throw SyntaxError("f-string: valid expression required before '$stop'", i)
        if (stop == ':' && tokens[0].type == TokenType.LAMBDA)
            throw SyntaxError("f-string: lambda expressions are not allowed without parentheses", tokens[0].pos)

        // `{x=}`: the expression's own source, the `=` and the space after it, echoed.
        var debugText: String? = null
        if (stop == '=') {
            i++
            skipFieldSpace()
            debugText = src.substring(exprStart, i)
            if (i < n && src[i] != '!' && src[i] != ':' && src[i] != '}')
                throw SyntaxError("f-string: expecting '!', or ':', or '}'", i)
        }

        var conversion: Char? = null
        if (i < n && src[i] == '!') {
            i++
            if (i >= n || src[i] == q) throw SyntaxError("f-string: expecting '}'", i)
            if (src[i] == '}' || src[i] == ':') throw SyntaxError("f-string: missing conversion character", i)
            if (!(src[i].isLetterOrDigit() || src[i] == '_'))
                throw SyntaxError("f-string: conversion type must come right after the exclamanation mark", i)
            val from = i
            while (i < n && (src[i].isLetterOrDigit() || src[i] == '_')) i++
            val name = src.substring(from, i)
            if (name != "s" && name != "r" && name != "a")
                throw SyntaxError("f-string: invalid conversion character '$name': expected 's', 'r', or 'a'", from)
            conversion = name[0]
            skipFieldSpace()
            if (i < n && src[i] != ':' && src[i] != '}') throw SyntaxError("f-string: expecting ':' or '}'", i)
        }

        var spec: List<FStringPart>? = null
        if (i < n && src[i] == ':') {
            if (specLevel >= 2) throw SyntaxError("f-string: expressions nested too deeply", i)
            i++
            spec = fParts(start, q, triple, raw, specLevel + 1, inSpec = true)
            if (i < n && (src[i] == '\n' || src[i] == '\r')) {
                skipFieldSpace()
                if (i >= n || src[i] != '}') throw SyntaxError("f-string: expecting '}', or format specs", i)
            }
        }

        if (i >= n || src[i] != '}') throw SyntaxError("f-string: expecting '}'", open)
        val close = i
        i++
        return FStringField(tokens + Token(TokenType.EOF, "", close), debugText, conversion, spec, open, close)
    }

    /**
     * A field's expression as tokens, up to the `}`, `!`, `:` or `=` that
     * ends it outside brackets ([i] ends there). Inside a field a line
     * break is space and `#` starts a comment, as in CPython 3.12.
     */
    private fun fieldTokens(open: Int): List<Token> {
        val tokens = ArrayList<Token>()
        var depth = 0
        while (true) {
            skipFieldSpace()
            if (i >= n) throw SyntaxError("f-string: expecting '}'", open)
            val c = src[i]
            if (depth == 0 && (c == '}' || c == ':' ||
                        (c == '!' && peek(1) != '=') || (c == '=' && peek(1) != '='))
            ) return tokens
            val tok = try {
                lexToken(tokens)
            } catch (e: SyntaxError) {
                // The f-string's own closing quote read as the start of a string.
                if (e.detail.startsWith("unterminated")) throw SyntaxError("f-string: expecting '}'", open) else throw e
            }
            when (tok.type) {
                TokenType.LPAREN, TokenType.LBRACKET, TokenType.LBRACE -> depth++
                TokenType.RPAREN, TokenType.RBRACKET, TokenType.RBRACE -> {
                    if (depth == 0) throw SyntaxError("f-string: unmatched '${tok.text}'", tok.pos)
                    depth--
                }
                else -> {}
            }
            tokens.add(tok)
        }
    }

    /** Space inside a field: blanks, line breaks, `#` comments and backslash continuations. */
    private fun skipFieldSpace() {
        while (i < n) {
            when (src[i]) {
                ' ', '\t', '\r', '\n', '\u000C' -> i++
                '#' -> while (i < n && src[i] != '\n') i++
                '\\' -> {
                    if (peekPastCr(1) != '\n') return
                    i++
                    if (src[i] == '\r') i++
                    i++
                }
                else -> return
            }
        }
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
            ':' -> if (peek(1) == '=') dbl(TokenType.COLONEQ) else single(TokenType.COLON)
            ',' -> single(TokenType.COMMA)
            ';' -> single(TokenType.SEMI)
            '~' -> single(TokenType.TILDE)
            '±' -> single(TokenType.PLUSMINUS)
            '⚭' -> single(TokenType.COMBINE)   // ⚭

            '.' -> when {
                peek(1) == '.' && peek(2) == '.' -> triple(TokenType.ELLIPSIS)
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
            '@' -> if (peek(1) == '=') dbl(TokenType.ATEQ) else single(TokenType.AT)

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
        (unitAt(i) ?: literAt(i))?.let { (unit, end) ->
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

        // fractional part — but `..` after digits is a range operator, not a fraction,
        // and `.L` is the liter (`1.L`)
        if (i < n && src[i] == '.' && peek(1) != '.' && literAt(i) == null) {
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
        val (unit, unitEnd) = unitAt(end) ?: literAt(end) ?: return null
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
     * The liter written in ASCII after a number, `1.L`, `2.5.L`, as in KS and KD:
     * `L` after a number is a Long's suffix in Ki, so the liter puts a dot before
     * the `L`. The unit `ℓ` and where it ends, or null. An identifier character
     * after the `L` makes it something else.
     */
    private fun literAt(from: Int): Pair<KiUnit, Int>? {
        if (from + 1 >= n || src[from] != '.' || src[from + 1] != 'L') return null
        val after = if (from + 2 < n) src[from + 2] else ' '
        if (after.isLetterOrDigit() || after == '_') return null
        val liter = Quantities.unitOrNull("ℓ") ?: return null
        return liter to from + 2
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