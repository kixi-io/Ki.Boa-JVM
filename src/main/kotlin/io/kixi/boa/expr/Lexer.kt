package io.kixi.boa.expr

import java.math.BigInteger

/**
 * Tokenizer for Boa's basic numeric expression grammar.
 *
 * Recognizes Python 3 number literals — decimal integers, floats (with `.`,
 * exponents and `_` digit separators), and `0x` / `0o` / `0b` based integers —
 * plus the arithmetic operators `+ - * / // % **` and parentheses.
 *
 * Integer literals are parsed to [BigInteger] (Python ints are arbitrary
 * precision); float literals to [Double].
 *
 * Note: digit-separator (`_`) placement is validated leniently — underscores are
 * simply stripped before parsing rather than requiring strict digit-to-digit
 * placement as CPython does.
 */
class Lexer(private val src: String) {

    private var i = 0
    private val n = src.length

    fun tokenize(): List<Token> {
        val out = ArrayList<Token>()
        while (true) {
            skipWhitespace()
            if (i >= n) {
                out.add(Token(TokenType.EOF, "", i))
                return out
            }
            val c = src[i]
            when {
                c.isDigit() || (c == '.' && i + 1 < n && src[i + 1].isDigit()) ->
                    out.add(lexNumber())

                else -> out.add(lexOperator())
            }
        }
    }

    private fun skipWhitespace() {
        while (i < n && (src[i] == ' ' || src[i] == '\t' || src[i] == '\r' || src[i] == '\n'))
            i++
    }

    private fun lexOperator(): Token {
        val start = i
        val c = src[i]
        return when (c) {
            '+' -> single(TokenType.PLUS)
            '-' -> single(TokenType.MINUS)
            '%' -> single(TokenType.PERCENT)
            '(' -> single(TokenType.LPAREN)
            ')' -> single(TokenType.RPAREN)
            '*' -> if (peek(1) == '*') dbl(TokenType.DSTAR) else single(TokenType.STAR)
            '/' -> if (peek(1) == '/') dbl(TokenType.DSLASH) else single(TokenType.SLASH)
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

    private fun lexNumber(): Token {
        val start = i

        // Based integers: 0x / 0o / 0b
        if (src[i] == '0' && i + 1 < n) {
            when (src[i + 1]) {
                'x', 'X' -> return basedInt(start, 16) { it.isHexDigit() }
                'o', 'O' -> return basedInt(start, 8) { it in '0'..'7' }
                'b', 'B' -> return basedInt(start, 2) { it == '0' || it == '1' }
            }
        }

        val sb = StringBuilder()
        var isFloat = false

        // integer part
        while (i < n && (src[i].isDigit() || src[i] == '_')) sb.append(src[i++])

        // fractional part
        if (i < n && src[i] == '.') {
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

    private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
}
