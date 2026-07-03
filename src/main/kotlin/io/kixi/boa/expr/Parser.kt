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
 * comparison := range (compop range)*                    // chained
 * compop     := '==' '!=' '<' '<=' '>' '>=' | 'in' | 'not' 'in' | 'is' ['not']
 * range      := bitor (('..' | '..<') bitor)?           // Boa ext; non-assoc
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
class Parser(
    private val tokens: List<Token>,
    /** Recognize Boa syntax extensions — `when`, `..`/`..<` (the KI_SYNTAX capability). */
    private val kiSyntax: Boolean = true
) {

    private var pos = 0

    companion object {
        /** Convenience: lex + parse a source string into a single expression AST. */
        fun parse(src: String): Node = Parser(Lexer(src).tokenize()).parseExpr()

        /** Lex + parse a source chunk (one or more lines) into statements. */
        fun parseModule(src: String, kiSyntax: Boolean = true): List<Stmt> =
            Parser(Lexer(src).tokenize(), kiSyntax).parseStatements()

        /** Backward-compatible alias for [parseModule]. */
        fun parseLine(src: String): List<Stmt> = parseModule(src)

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

        private val EXPR_START = setOf(
        TokenType.NAME, TokenType.INT, TokenType.FLOAT, TokenType.STRING,
        TokenType.TRUE, TokenType.FALSE, TokenType.NONE,
        TokenType.LPAREN, TokenType.LBRACKET, TokenType.LBRACE,
        TokenType.MINUS, TokenType.PLUS, TokenType.TILDE, TokenType.NOT
    )

    private val MUL_OPS = setOf(
            TokenType.STAR, TokenType.SLASH, TokenType.DSLASH, TokenType.PERCENT
        )
    }

    // ── statements ──────────────────────────────────────────────────────────

    /** How deep inside loop bodies we are — validates `break`/`continue`. */
    private var loopDepth = 0

    fun parseStatements(): List<Stmt> {
        val out = ArrayList<Stmt>()
        skipNewlines()
        while (peek().type != TokenType.EOF) {
            if (peek().type == TokenType.INDENT)
                throw IndentationError("unexpected indent", peek().pos)
            out.addAll(statementFull())
            skipNewlines()
        }
        expect(TokenType.EOF)
        return out
    }

    private fun skipNewlines() {
        while (peek().type == TokenType.NEWLINE) next()
    }

    /** A full statement: compound (`if`/`while`/`for`/`when`) or a simple-statement line. */
    private fun statementFull(): List<Stmt> = when {
        peek().type == TokenType.IF -> listOf(ifStmt())
        peek().type == TokenType.WHILE -> listOf(whileStmt())
        peek().type == TokenType.FOR -> listOf(forStmt())
        atWhenKeyword() -> listOf(whenStmt())
        else -> simpleLine()
    }

    /** `small_stmt (';' small_stmt)* [';'] NEWLINE` */
    private fun simpleLine(): List<Stmt> {
        val out = ArrayList<Stmt>()
        while (true) {
            out.add(statement())
            if (peek().type == TokenType.SEMI) {
                next()
                if (peek().type == TokenType.NEWLINE || peek().type == TokenType.EOF) break
            } else break
        }
        endOfLine()
        return out
    }

    private fun endOfLine() {
        if (rhsBlockClosed) {
            // The statement ended with a when-expression block, which consumed
            // its own NEWLINE and DEDENT; whatever follows is the next
            // statement (or a closing DEDENT / EOF). Nothing to consume.
            rhsBlockClosed = false
            return
        }
        when (peek().type) {
            TokenType.NEWLINE -> next()
            TokenType.EOF -> {}
            else -> throw SyntaxError("invalid syntax", peek().pos)
        }
    }

    // ── when (Boa extension) ────────────────────────────────────────────────

    /**
     * `when` is a *soft* keyword, like Python's `match`: it only introduces a
     * when-construct if what follows completes a when header — a subject
     * expression (or nothing, for the subjectless form) and then `:` at end of
     * line. Everything else (`when = 5`, `when + 1`, `when: int = 5`,
     * `when(x)` as a call) parses as the ordinary identifier `when`.
     */
    private fun atWhenKeyword(): Boolean {
        if (!kiSyntax) return false
        val t = peek()
        if (t.type != TokenType.NAME || t.value != "when") return false
        val nxt = tokens[pos + 1].type
        // Subjectless form: `when:` NEWLINE
        if (nxt == TokenType.COLON) return tokens[pos + 2].type == TokenType.NEWLINE
        // Subject form: `when <expr>:` NEWLINE — speculative parse
        if (nxt !in EXPR_START) return false
        val save = pos
        return try {
            next() // 'when'
            ternary()
            val hit = peek().type == TokenType.COLON &&
                tokens[pos + 1].type == TokenType.NEWLINE
            pos = save
            hit
        } catch (e: SyntaxError) {
            pos = save
            false
        }
    }

    /** Parses the when header + branch block. Statement form. */
    private fun whenStmt(): Stmt {
        val parts = whenParts(isExpression = false)
        return WhenStmt(parts.subject, parts.branches, parts.orElse)
    }

    /** Parses a when-expression (RHS position); enforces expression rules. */
    private fun whenExpr(): Node {
        val parts = whenParts(isExpression = true)
        return WhenExpr(parts.subject, parts.branches, parts.orElse!!)
    }

    private class WhenParts(
        val subject: Node?,
        val branches: List<WhenBranch>,
        val orElse: List<Stmt>?
    )

    private fun whenParts(isExpression: Boolean): WhenParts {
        val kw = next() // 'when'
        val subject = if (peek().type == TokenType.COLON) null else ternary()
        expect(TokenType.COLON)
        if (peek().type != TokenType.NEWLINE) throw SyntaxError("invalid syntax", peek().pos)
        next()
        if (peek().type != TokenType.INDENT)
            throw IndentationError("expected an indented block after 'when' statement", kw.pos)
        next()

        val branches = ArrayList<WhenBranch>()
        var orElse: List<Stmt>? = null
        while (peek().type != TokenType.DEDENT && peek().type != TokenType.EOF) {
            if (peek().type == TokenType.ELSE) {
                if (orElse != null) throw SyntaxError(
                    "duplicate 'else' branch in 'when'", peek().pos
                )
                next()
                orElse = suite("'else' clause")
            } else {
                if (orElse != null) throw SyntaxError(
                    "'else' must be the last branch of 'when'", peek().pos
                )
                branches.add(whenBranch(subject != null))
            }
            skipNewlines()
        }
        expect(TokenType.DEDENT)

        if (branches.isEmpty() && orElse == null)
            throw IndentationError("expected an indented block after 'when' statement", kw.pos)

        if (isExpression) {
            if (orElse == null) throw SyntaxError(
                "'when' expression requires an 'else' branch", kw.pos
            )
            return WhenParts(
                subject,
                branches.map { WhenBranch(it.matchers, exprBody(it.body)) },
                exprBody(orElse)
            )
        }
        return WhenParts(subject, branches, orElse)
    }

    /**
     * Normalizes a when-expression branch body: it must end with an
     * expression statement, whose value is the branch's result. A trailing
     * nested `when` statement is rewritten into a when-*expression*
     * (recursively normalized), so `when` composes with itself like Kotlin's.
     */
    private fun exprBody(body: List<Stmt>): List<Stmt> {
        val last = body.lastOrNull()
        if (last is ExprStmt) return body
        if (last is WhenStmt) {
            if (last.orElse == null) throw SyntaxError(
                "'when' expression requires an 'else' branch"
            )
            val nested = WhenExpr(
                last.subject,
                last.branches.map { WhenBranch(it.matchers, exprBody(it.body)) },
                exprBody(last.orElse)
            )
            return body.subList(0, body.size - 1) + ExprStmt(nested)
        }
        throw SyntaxError("'when' expression branch must end with an expression")
    }

    /** `matcher (',' matcher)* ':' suite` */
    private fun whenBranch(hasSubject: Boolean): WhenBranch {
        val matchers = ArrayList<WhenMatcher>()
        while (true) {
            matchers.add(whenMatcher(hasSubject))
            if (peek().type == TokenType.COMMA) next() else break
        }
        val body = suite("'when' branch")
        return WhenBranch(matchers, body)
    }

    private fun whenMatcher(hasSubject: Boolean): WhenMatcher {
        val t = peek()
        val kind = when {
            t.type == TokenType.IN -> { next(); MatcherKind.IN }
            t.type == TokenType.NOT && tokens[pos + 1].type == TokenType.IN -> {
                next(); next(); MatcherKind.NOT_IN
            }
            t.type == TokenType.IS -> {
                next()
                if (peek().type == TokenType.NOT) { next(); MatcherKind.IS_NOT }
                else MatcherKind.IS
            }
            else -> MatcherKind.EQ
        }
        if (kind != MatcherKind.EQ && !hasSubject) throw SyntaxError(
            "'${if (kind == MatcherKind.IN || kind == MatcherKind.NOT_IN) "in" else "is"}' " +
                "matcher requires a 'when' subject", t.pos
        )
        return WhenMatcher(kind, ternary())
    }

    // ── compound statements ─────────────────────────────────────────────────

    private fun ifStmt(): Stmt {
        next() // 'if' / 'elif'
        val condition = ternary()
        val body = suite("'if' statement")
        val orElse: List<Stmt> = when (peek().type) {
            TokenType.ELIF -> listOf(ifStmt())
            TokenType.ELSE -> {
                next()
                suite("'else' clause")
            }
            else -> emptyList()
        }
        return If(condition, body, orElse)
    }

    private fun whileStmt(): Stmt {
        next() // 'while'
        val condition = ternary()
        loopDepth++
        val body = suite("'while' statement")
        loopDepth--
        val orElse = elseClauseOrEmpty()
        return While(condition, body, orElse)
    }

    private fun forStmt(): Stmt {
        next() // 'for'
        val t = peek()
        if (t.type != TokenType.NAME) throw SyntaxError("invalid syntax", t.pos)
        next()
        if (peek().type == TokenType.COMMA)
            throw SyntaxError(
                "Boa does not yet support tuple targets in 'for' (planned)", peek().pos
            )
        val target = Name(t.value as String, t.pos)
        expect(TokenType.IN)
        val iterable = testlist()
        loopDepth++
        val body = suite("'for' statement")
        loopDepth--
        val orElse = elseClauseOrEmpty()
        return For(target, iterable, body, orElse)
    }

    /** The optional `else:` clause of a loop. `break`/`continue` are not legal in it. */
    private fun elseClauseOrEmpty(): List<Stmt> =
        if (peek().type == TokenType.ELSE) {
            next()
            suite("'else' clause")
        } else emptyList()

    /**
     * A suite: `':' simple_line` (inline) or `':' NEWLINE INDENT statement+ DEDENT`.
     * Nested compound statements are not allowed in the inline form, per Python.
     */
    private fun suite(owner: String): List<Stmt> {
        expect(TokenType.COLON)
        if (peek().type != TokenType.NEWLINE) {
            // Inline suite: simple statements only.
            val t = peek().type
            if (t == TokenType.IF || t == TokenType.WHILE || t == TokenType.FOR)
                throw SyntaxError("invalid syntax", peek().pos)
            return simpleLine()
        }
        next() // NEWLINE
        if (peek().type != TokenType.INDENT)
            throw IndentationError("expected an indented block after $owner", peek().pos)
        next() // INDENT
        val out = ArrayList<Stmt>()
        while (peek().type != TokenType.DEDENT && peek().type != TokenType.EOF) {
            out.addAll(statementFull())
            skipNewlines()
        }
        expect(TokenType.DEDENT)
        return out
    }

    private fun statement(): Stmt {
        // Loop-control simple statements
        when (peek().type) {
            TokenType.PASS -> {
                val t = next()
                return PassStmt(t.pos)
            }
            TokenType.BREAK -> {
                val t = next()
                if (loopDepth == 0) throw SyntaxError("'break' outside loop", t.pos)
                return BreakStmt(t.pos)
            }
            TokenType.CONTINUE -> {
                val t = next()
                if (loopDepth == 0) throw SyntaxError("'continue' not properly in loop", t.pos)
                return ContinueStmt(t.pos)
            }
            else -> {}
        }
        val first = testlist()
        val t = peek()
        return when {
            t.type == TokenType.ASSIGN -> {
                val targets = ArrayList<Node>()
                var value = first
                while (peek().type == TokenType.ASSIGN) {
                    next()
                    targets.add(asTarget(value))
                    value = assignRhs()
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
                    assignRhs()
                } else null
                AnnAssign(target, annotation, value)
            }
            AUG_OPS.containsKey(t.type) -> {
                next()
                AugAssign(asTarget(first), AUG_OPS[t.type]!!, assignRhs(), t.pos)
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
        if (peek().type == TokenType.NEWLINE) next()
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
        val first = rangeExpr()
        val ops = ArrayList<CmpOp>()
        val comparators = ArrayList<Node>()
        while (true) {
            val op = cmpOpOrNull() ?: break
            ops.add(op)
            comparators.add(rangeExpr())
        }
        return if (ops.isEmpty()) first else Compare(first, ops, comparators)
    }

    /**
     * Range literal `a..b` (inclusive) / `a..<b` (exclusive end) — a Boa
     * extension gated by KI_SYNTAX, evaluating to a Python `range`. Sits
     * between comparison and bitwise-or, so `x in 1..n+1` and
     * `1..n | 4` (= `1..(n|4)`) parse naturally. Non-associative:
     * `1..2..3` is a SyntaxError. Without KI_SYNTAX the operator is
     * rejected exactly like CPython (`1..5` → `SyntaxError: invalid syntax`).
     */
    private fun rangeExpr(): Node {
        val left = bitor()
        val t = peek()
        if (t.type != TokenType.DOTDOT && t.type != TokenType.DOTDOTLT) return left
        if (!kiSyntax) throw SyntaxError("invalid syntax", t.pos)
        next()
        val node = BinOp(t.type, left, bitor(), t.pos)
        val trail = peek()
        if (trail.type == TokenType.DOTDOT || trail.type == TokenType.DOTDOTLT)
            throw SyntaxError("invalid syntax", trail.pos)  // non-associative
        return node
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

    /**
     * Set when a statement's RHS was a when-expression block: the block's
     * DEDENT already terminated the logical line, so [endOfLine] must not
     * demand a NEWLINE (the next token is the next statement, a closing
     * DEDENT, or EOF).
     */
    private var rhsBlockClosed = false

    /** An assignment RHS: a when-expression (Boa extension) or a testlist. */
    private fun assignRhs(): Node =
        if (atWhenKeyword()) {
            val e = whenExpr()
            rhsBlockClosed = true
            e
        } else testlist()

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
