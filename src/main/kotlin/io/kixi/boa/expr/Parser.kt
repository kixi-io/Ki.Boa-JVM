package io.kixi.boa.expr

/**
 * Recursive-descent parser for Boa statements and expressions.
 *
 * Statement grammar (one physical line):
 * ```
 * line       := stmt (';' stmt)* [';'] EOF
 * stmt       := annassign | assign | augassign | exprstmt
 * annassign  := NAME ':' ternary ['=' testlist]
 * assign     := target ('=' target)* '=' testlist        // targets: NAME | subscript
 * augassign  := target AUGOP testlist
 * exprstmt   := testlist
 * testlist   := ternary (',' ternary)* [',']             // 2+ items → tuple
 * ```
 *
 * Expression grammar (precedence low → high), matching Python 3:
 * ```
 * ternary    := or ('if' or 'else' ternary)?
 * or         := and ('or' and)*
 * and        := not ('and' not)*
 * not        := 'not' not | comparison
 * comparison := bitor (compop bitor)*                    // chained
 * compop     := '==' '!=' '<' '<=' '>' '>=' | 'in' | 'not' 'in' | 'is' ['not']
 * bitor      := bitxor ('|' bitxor)*
 * bitxor     := bitand ('^' bitand)*
 * bitand     := shift ('&' shift)*
 * shift      := add (('<<' | '>>') add)*
 * add        := mul (('+' | '-') mul)*
 * mul        := unary (('*' | '/' | '//' | '%') unary)*
 * unary      := ('+' | '-' | '~') unary | power
 * power      := postfix ('**' unary)?                    // right-assoc; RHS is unary
 * postfix    := atom (call | subscript)*
 * atom       := INT | FLOAT | STRING | NAME | True | False | None
 *             | '(' [testlist] ')' | '[' [items] ']' | '{' [dict_or_set] '}'
 * ```
 *
 * The `power`/`unary` split reproduces Python's subtle rule that `**` binds
 * tighter than a unary minus on its **left** but looser than one on its
 * **right**: `-3 ** 2 == -9` while `2 ** -3 == 0.125`.
 */
class Parser(private val tokens: List<Token>) {

    private var pos = 0

    companion object {
        /** Convenience: lex + parse a source string into a single expression AST. */
        fun parse(src: String): Node = Parser(Lexer(src).tokenize()).parseExpr()

        /** Lex + parse one physical line into a list of statements. */
        fun parseLine(src: String): List<Stmt> = Parser(Lexer(src).tokenize()).parseStatements()

        private val AUG_OPS = mapOf(
            TokenType.PLUSEQ to TokenType.PLUS,
            TokenType.MINUSEQ to TokenType.MINUS,
            TokenType.STAREQ to TokenType.STAR,
            TokenType.SLASHEQ to TokenType.SLASH,
            TokenType.DSLASHEQ to TokenType.DSLASH,
            TokenType.PERCENTEQ to TokenType.PERCENT,
            TokenType.DSTAREQ to TokenType.DSTAR,
            TokenType.PIPEEQ to TokenType.PIPE,
            TokenType.CARETEQ to TokenType.CARET,
            TokenType.AMPEQ to TokenType.AMP,
            TokenType.LSHIFTEQ to TokenType.LSHIFT,
            TokenType.RSHIFTEQ to TokenType.RSHIFT
        )

        private val MUL_OPS = setOf(
            TokenType.STAR, TokenType.SLASH, TokenType.DSLASH, TokenType.PERCENT
        )
    }

    // ── statements ──────────────────────────────────────────────────────────

    fun parseStatements(): List<Stmt> {
        val out = ArrayList<Stmt>()
        while (peek().type != TokenType.EOF) {
            out.add(statement())
            if (peek().type == TokenType.SEMI) {
                next()
            } else {
                break
            }
        }
        expect(TokenType.EOF)
        return out
    }

    private fun statement(): Stmt {
        val first = testlist()
        val t = peek()
        return when {
            t.type == TokenType.ASSIGN -> {
                val targets = ArrayList<Node>()
                var value = first
                while (peek().type == TokenType.ASSIGN) {
                    next()
                    targets.add(asTarget(value))
                    value = testlist()
                }
                Assign(targets, value)
            }
            t.type == TokenType.COLON -> {
                val target = first as? Name
                    ?: throw SyntaxError("only simple names can have type annotations", t.pos)
                next()
                val annotation = ternary()
                val value = if (peek().type == TokenType.ASSIGN) {
                    next()
                    testlist()
                } else null
                AnnAssign(target, annotation, value)
            }
            AUG_OPS.containsKey(t.type) -> {
                next()
                AugAssign(asTarget(first), AUG_OPS[t.type]!!, testlist(), t.pos)
            }
            else -> ExprStmt(first)
        }
    }

    private fun asTarget(node: Node): Node = when (node) {
        is Name, is Subscript -> node
        is Literal -> throw SyntaxError("cannot assign to literal", -1)
        else -> throw SyntaxError("cannot assign to expression here. Maybe you meant '==' instead of '='?", -1)
    }

    /** `ternary (',' ternary)* [',']` — 2+ items (or a trailing comma) build a tuple. */
    private fun testlist(): Node {
        val first = ternary()
        if (peek().type != TokenType.COMMA) return first
        val items = arrayListOf(first)
        while (peek().type == TokenType.COMMA) {
            next()
            if (!startsExpression(peek().type)) break // trailing comma
            items.add(ternary())
        }
        return TupleLit(items)
    }

    // ── expressions ─────────────────────────────────────────────────────────

    /** Parses a complete expression and requires EOF (public, for `Evaluator.eval`). */
    fun parseExpr(): Node {
        val node = testlist()
        expect(TokenType.EOF)
        return node
    }

    private fun ternary(): Node {
        val body = or()
        if (peek().type != TokenType.IF) return body
        next()
        val cond = or()
        expect(TokenType.ELSE)
        val orElse = ternary()
        return IfExp(cond, body, orElse)
    }

    private fun or(): Node {
        var node = and()
        while (peek().type == TokenType.OR) {
            next()
            node = BoolOp(TokenType.OR, node, and())
        }
        return node
    }

    private fun and(): Node {
        var node = notExpr()
        while (peek().type == TokenType.AND) {
            next()
            node = BoolOp(TokenType.AND, node, notExpr())
        }
        return node
    }

    private fun notExpr(): Node {
        return if (peek().type == TokenType.NOT) {
            next()
            NotOp(notExpr())
        } else {
            comparison()
        }
    }

    private fun comparison(): Node {
        val first = bitor()
        val ops = ArrayList<CmpOp>()
        val comparators = ArrayList<Node>()
        while (true) {
            val op = cmpOpOrNull() ?: break
            ops.add(op)
            comparators.add(bitor())
        }
        return if (ops.isEmpty()) first else Compare(first, ops, comparators)
    }

    private fun cmpOpOrNull(): CmpOp? {
        val t = peek().type
        return when (t) {
            TokenType.EQEQ -> { next(); CmpOp.EQ }
            TokenType.NE -> { next(); CmpOp.NE }
            TokenType.LT -> { next(); CmpOp.LT }
            TokenType.LE -> { next(); CmpOp.LE }
            TokenType.GT -> { next(); CmpOp.GT }
            TokenType.GE -> { next(); CmpOp.GE }
            TokenType.IN -> { next(); CmpOp.IN }
            TokenType.IS -> {
                next()
                if (peek().type == TokenType.NOT) { next(); CmpOp.IS_NOT } else CmpOp.IS
            }
            TokenType.NOT -> {
                // 'not in' — only valid if followed by 'in'
                if (peekAhead(1).type == TokenType.IN) {
                    next(); next()
                    CmpOp.NOT_IN
                } else null
            }
            else -> null
        }
    }

    private fun bitor(): Node {
        var node = bitxor()
        while (peek().type == TokenType.PIPE) {
            val op = next()
            node = BinOp(TokenType.PIPE, node, bitxor(), op.pos)
        }
        return node
    }

    private fun bitxor(): Node {
        var node = bitand()
        while (peek().type == TokenType.CARET) {
            val op = next()
            node = BinOp(TokenType.CARET, node, bitand(), op.pos)
        }
        return node
    }

    private fun bitand(): Node {
        var node = shift()
        while (peek().type == TokenType.AMP) {
            val op = next()
            node = BinOp(TokenType.AMP, node, shift(), op.pos)
        }
        return node
    }

    private fun shift(): Node {
        var node = add()
        while (peek().type == TokenType.LSHIFT || peek().type == TokenType.RSHIFT) {
            val op = next()
            node = BinOp(op.type, node, add(), op.pos)
        }
        return node
    }

    private fun add(): Node {
        var node = mul()
        while (peek().type == TokenType.PLUS || peek().type == TokenType.MINUS) {
            val op = next()
            node = BinOp(op.type, node, mul(), op.pos)
        }
        return node
    }

    private fun mul(): Node {
        var node = unary()
        while (peek().type in MUL_OPS) {
            val op = next()
            node = BinOp(op.type, node, unary(), op.pos)
        }
        return node
    }

    private fun unary(): Node {
        val t = peek().type
        return if (t == TokenType.PLUS || t == TokenType.MINUS || t == TokenType.TILDE) {
            next()
            UnaryOp(t, unary())
        } else {
            power()
        }
    }

    private fun power(): Node {
        val base = postfix()
        return if (peek().type == TokenType.DSTAR) {
            val op = next()
            // right operand is a `unary` → allows `2 ** -3` and right-associativity
            BinOp(TokenType.DSTAR, base, unary(), op.pos)
        } else {
            base
        }
    }

    private fun postfix(): Node {
        var node = atom()
        while (true) {
            val t = peek()
            node = when (t.type) {
                TokenType.LPAREN -> {
                    next()
                    val args = ArrayList<Node>()
                    if (peek().type != TokenType.RPAREN) {
                        args.add(ternary())
                        while (peek().type == TokenType.COMMA) {
                            next()
                            if (peek().type == TokenType.RPAREN) break
                            args.add(ternary())
                        }
                    }
                    expect(TokenType.RPAREN)
                    Call(node, args, t.pos)
                }
                TokenType.LBRACKET -> {
                    next()
                    val index = subscriptIndex(t.pos)
                    expect(TokenType.RBRACKET)
                    Subscript(node, index, t.pos)
                }
                else -> return node
            }
        }
    }

    /** Parses `expr`, `lo:hi`, `lo:hi:step` (all parts optional) inside `[ ]`. */
    private fun subscriptIndex(pos: Int): Node {
        var lower: Node? = null
        if (peek().type != TokenType.COLON) {
            lower = ternary()
            if (peek().type != TokenType.COLON) return lower
        }
        expect(TokenType.COLON)
        var upper: Node? = null
        if (peek().type != TokenType.COLON && peek().type != TokenType.RBRACKET) upper = ternary()
        var step: Node? = null
        if (peek().type == TokenType.COLON) {
            next()
            if (peek().type != TokenType.RBRACKET) step = ternary()
        }
        return SliceNode(lower, upper, step)
    }

    private fun atom(): Node {
        val tok = peek()
        return when (tok.type) {
            TokenType.INT, TokenType.FLOAT, TokenType.STRING -> {
                next()
                Literal(tok.value)
            }
            TokenType.TRUE -> { next(); Literal(true) }
            TokenType.FALSE -> { next(); Literal(false) }
            TokenType.NONE -> { next(); Literal(null) }
            TokenType.NAME -> {
                next()
                Name(tok.value as String, tok.pos)
            }
            TokenType.LPAREN -> {
                next()
                if (peek().type == TokenType.RPAREN) {
                    next()
                    return TupleLit(emptyList())
                }
                val inner = testlist()
                expect(TokenType.RPAREN)
                inner
            }
            TokenType.LBRACKET -> {
                next()
                val items = itemList(TokenType.RBRACKET)
                expect(TokenType.RBRACKET)
                ListLit(items)
            }
            TokenType.LBRACE -> {
                next()
                braceDisplay()
            }
            TokenType.EOF -> throw SyntaxError("unexpected EOF while parsing", tok.pos)
            else -> throw SyntaxError("invalid syntax", tok.pos)
        }
    }

    /** `{}` (dict), `{a, b}` (set) or `{k: v, ...}` (dict). Opening brace consumed. */
    private fun braceDisplay(): Node {
        if (peek().type == TokenType.RBRACE) {
            next()
            return DictLit(emptyList(), emptyList())
        }
        val first = ternary()
        return if (peek().type == TokenType.COLON) {
            next()
            val keys = arrayListOf(first)
            val values = arrayListOf(ternary())
            while (peek().type == TokenType.COMMA) {
                next()
                if (peek().type == TokenType.RBRACE) break
                keys.add(ternary())
                expect(TokenType.COLON)
                values.add(ternary())
            }
            expect(TokenType.RBRACE)
            DictLit(keys, values)
        } else {
            val items = arrayListOf(first)
            while (peek().type == TokenType.COMMA) {
                next()
                if (peek().type == TokenType.RBRACE) break
                items.add(ternary())
            }
            expect(TokenType.RBRACE)
            SetLit(items)
        }
    }

    private fun itemList(closer: TokenType): List<Node> {
        val items = ArrayList<Node>()
        if (peek().type == closer) return items
        items.add(ternary())
        while (peek().type == TokenType.COMMA) {
            next()
            if (peek().type == closer) break
            items.add(ternary())
        }
        return items
    }

    private fun startsExpression(t: TokenType): Boolean = when (t) {
        TokenType.INT, TokenType.FLOAT, TokenType.STRING, TokenType.NAME,
        TokenType.TRUE, TokenType.FALSE, TokenType.NONE, TokenType.NOT,
        TokenType.PLUS, TokenType.MINUS, TokenType.TILDE,
        TokenType.LPAREN, TokenType.LBRACKET, TokenType.LBRACE -> true
        else -> false
    }

    // ── token helpers ───────────────────────────────────────────────────────

    private fun peek(): Token = tokens[pos]

    private fun peekAhead(offset: Int): Token =
        if (pos + offset < tokens.size) tokens[pos + offset] else tokens[tokens.size - 1]

    private fun next(): Token = tokens[pos++]

    private fun expect(type: TokenType): Token {
        val tok = peek()
        if (tok.type != type) throw SyntaxError("invalid syntax", tok.pos)
        return next()
    }
}
