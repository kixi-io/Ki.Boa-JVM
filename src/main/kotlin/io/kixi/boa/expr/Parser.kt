package io.kixi.boa.expr

/**
 * Recursive-descent parser for Boa's basic numeric expressions.
 *
 * Grammar (precedence low → high), matching Python 3:
 *
 * ```
 * expr    := add
 * add     := mul  (('+' | '-') mul)*
 * mul     := unary (('*' | '/' | '//' | '%') unary)*
 * unary   := ('+' | '-') unary | power
 * power   := atom ('**' unary)?          // right-associative; right side is a
 *                                        //   unary expression so `2 ** -3` works
 * atom    := INT | FLOAT | '(' expr ')'
 * ```
 *
 * The `power`/`unary` split reproduces Python's subtle rule that `**` binds
 * tighter than a unary minus on its **left** but looser than one on its
 * **right**: `-3 ** 2 == -9` (parses as `-(3 ** 2)`) while `2 ** -3 == 0.125`.
 */
class Parser(private val tokens: List<Token>) {

    private var pos = 0

    companion object {
        /** Convenience: lex + parse a source string into an AST. */
        fun parse(src: String): Node = Parser(Lexer(src).tokenize()).parseExpr()
    }

    fun parseExpr(): Node {
        val node = add()
        expect(TokenType.EOF)
        return node
    }

    private fun add(): Node {
        var node = mul()
        while (peek().type == TokenType.PLUS || peek().type == TokenType.MINUS) {
            val op = next().type
            node = BinOp(op, node, mul())
        }
        return node
    }

    private fun mul(): Node {
        var node = unary()
        while (peek().type in MUL_OPS) {
            val op = next().type
            node = BinOp(op, node, unary())
        }
        return node
    }

    private fun unary(): Node {
        val t = peek().type
        return if (t == TokenType.PLUS || t == TokenType.MINUS) {
            next()
            UnaryOp(t, unary())
        } else {
            power()
        }
    }

    private fun power(): Node {
        val base = atom()
        return if (peek().type == TokenType.DSTAR) {
            next()
            // right operand is a `unary` → allows `2 ** -3` and right-associativity
            BinOp(TokenType.DSTAR, base, unary())
        } else {
            base
        }
    }

    private fun atom(): Node {
        val tok = peek()
        return when (tok.type) {
            TokenType.INT, TokenType.FLOAT -> {
                next()
                NumberLit(tok.value!!)
            }
            TokenType.LPAREN -> {
                next()
                val inner = add()
                expect(TokenType.RPAREN)
                inner
            }
            TokenType.EOF -> throw SyntaxError("unexpected EOF while parsing", tok.pos)
            else -> throw SyntaxError("invalid syntax", tok.pos)
        }
    }

    // ── token helpers ───────────────────────────────────────────────────────

    private fun peek(): Token = tokens[pos]

    private fun next(): Token = tokens[pos++]

    private fun expect(type: TokenType): Token {
        val tok = peek()
        if (tok.type != type) throw SyntaxError("invalid syntax", tok.pos)
        return next()
    }

    private val MUL_OPS = setOf(
        TokenType.STAR, TokenType.SLASH, TokenType.DSLASH, TokenType.PERCENT
    )
}
