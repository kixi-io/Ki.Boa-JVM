package io.kixi.boa.expr

/**
 * Recursive-descent parser for Boa statements and expressions.
 *
 * Statement grammar (one physical line):
 * ```
 * line       := stmt (';' stmt)* [';'] EOF
 * stmt       := annassign | assign | augassign | exprstmt
 * annassign  := NAME ':' annotation ['=' testlist]
 * annotation := range [constraint]                       // KI_SYNTAX; else ternary
 * constraint := ('in' | 'not' 'in' | 'matches' | compop) range   // → TypeRule
 * assign     := target ('=' target)* '=' testlist        // targets: NAME | subscript
 * augassign  := target AUGOP testlist
 * exprstmt   := testlist
 * testlist   := ternary (',' ternary)* [',']             // 2+ items → tuple
 * ```
 *
 * Expression grammar (precedence low → high), matching Python 3:
 * ```
 * ternary    := lambdef | or ('if' or 'else' ternary)?
 * lambdef    := 'lambda' [params] ':' ternary
 * or         := and ('or' and)*
 * and        := not ('and' not)*
 * not        := 'not' not | comparison
 * comparison := as (compop as)*                          // chained
 * compop     := '==' '!=' '<' '<=' '>' '>=' | 'in' | 'not' 'in' | 'is' ['not']
 * as         := range ('as' UNIT_SYMBOL)*               // Boa ext (units)
 * range      := bitor (('..' | '..<') bitor)?           // Boa ext; non-assoc
 * bitor      := bitxor ('|' bitxor)*
 * bitxor     := bitand ('^' bitand)*
 * bitand     := shift ('&' shift)*
 * shift      := add (('<<' | '>>') add)*
 * add        := mul (('+' | '-') mul)*
 * mul        := pm (('*' | '/' | '//' | '%' | '⚭') pm)*  // '⚭': Boa ext
 * pm         := unary ('±' unary)?                       // Boa ext; non-assoc
 * unary      := ('+' | '-' | '~') unary | power
 * power      := postfix ('**' unary)?                    // right-assoc; RHS is unary
 * postfix    := atom (call | subscript | '.' NAME)*
 * atom       := INT | FLOAT | strings | QUANTITY | BAG_LITERAL | NAME | True | False | None
 * strings    := (STRING | FSTRING | BYTES)+      adjacent literals, joined
 *             | '(' [testlist] ')' | '[' [items] ']' | '{' [dict_or_set] '}'
 * ```
 *
 * Every Boa extension above is a SyntaxError in CPython, and each is
 * rejected here without KI_SYNTAX (see `docs/BoaUnits-design.md`).
 *
 * The `power`/`unary` split reproduces Python's subtle rule that `**` binds
 * tighter than a unary minus on its **left** but looser than one on its
 * **right**: `-3 ** 2 == -9` while `2 ** -3 == 0.125`.
 */
class Parser(
    private val tokens: List<Token>,
    /** Recognize Boa syntax extensions — `when`, `..`/`..<` (the KI_SYNTAX capability). */
    private val kiSyntax: Boolean = true,
    /**
     * The offsets of the source's newlines, ascending, so each statement can
     * be given its [Stmt.line]; null leaves every line 0.
     */
    private val newlines: IntArray? = null,
    /** The source's first line in its file (a chunk of a larger file starts later). */
    private val firstLine: Int = 1
) {

    private var pos = 0

    companion object {
        /**
         * Boa's message for a `yield` where a generator cannot pause: inside
         * a larger expression (`print((yield x))`, `f(yield)`, `x + (yield)`),
         * or as the value of `return`, an augmented or annotated assignment.
         * CPython accepts these; Boa takes a `yield` as a statement or as an
         * assignment's whole value, which covers what generators are written
         * with (documented deviation).
         */
        private const val YIELD_HERE =
            "Boa takes 'yield' as a statement or as the whole value of an assignment (got = yield x), not inside an expression"

        /** Convenience: lex + parse a source string into a single expression AST. */
        fun parse(src: String): Node = Parser(Lexer(src).tokenize()).parseExpr()

        /**
         * Lex + parse a source chunk (one or more lines) into statements,
         * each with its [Stmt.line], counted from [firstLine], the chunk's
         * first line in its file.
         */
        fun parseModule(src: String, kiSyntax: Boolean = true, firstLine: Int = 1): List<Stmt> =
            Parser(Lexer(src, checkBrackets = true, firstLine = firstLine).tokenize(), kiSyntax, newlineOffsets(src), firstLine).parseStatements()

        private fun newlineOffsets(src: String): IntArray {
            var n = 0
            for (c in src) if (c == '\n') n++
            val out = IntArray(n)
            var k = 0
            for (i in src.indices) if (src[i] == '\n') out[k++] = i
            return out
        }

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
            TokenType.RSHIFTEQ to TokenType.RSHIFT,
            TokenType.ATEQ to TokenType.AT
        )

        private val SAY_OPTIONS = setOf("color", "bold", "italic")

        private val EXPR_START = setOf(
            TokenType.NAME, TokenType.INT, TokenType.FLOAT, TokenType.STRING,
            TokenType.FSTRING, TokenType.QUANTITY, TokenType.BAG_LITERAL, TokenType.BYTES,
            TokenType.TRUE, TokenType.FALSE, TokenType.NONE, TokenType.ELLIPSIS,
            TokenType.LPAREN, TokenType.LBRACKET, TokenType.LBRACE,
            TokenType.MINUS, TokenType.PLUS, TokenType.TILDE, TokenType.NOT,
            TokenType.LAMBDA, TokenType.LANG_BLOCK
        )

        private val MUL_OPS = setOf(
            TokenType.STAR, TokenType.SLASH, TokenType.DSLASH, TokenType.PERCENT, TokenType.AT
        )
    }

    // ── statements ──────────────────────────────────────────────────────────

    /** How deep inside loop bodies we are — validates `break`/`continue`. */
    private var loopDepth = 0

    /** How deep inside function bodies we are — validates `return`/`nonlocal`. */
    private var funcDepth = 0

    /** Set when the function body being parsed holds a `yield`, which makes it a generator. */
    private var yieldSeen = false

    /** Above 0 inside a when expression's branches, where a `yield` cannot pause. */
    private var whenExprDepth = 0

    /**
     * Every name an assignment expression (`n := ...`) has bound, in order,
     * since the scope being parsed began. A `def` or `lambda` takes the names
     * logged in its body as its locals and drops them from the log; a
     * comprehension leaves them for the scope around it, which is where
     * PEP 572 binds them, and declares them in its hidden function.
     */
    private val walrusLog = ArrayList<String>()

    /** True directly in a class body, where a comprehension may not hold `:=` (CPython). */
    private var inClassBody = false

    fun parseStatements(): List<Stmt> {
        val out = ArrayList<Stmt>()
        skipNewlines()
        while (peek().type != TokenType.EOF) {
            if (peek().type == TokenType.INDENT)
                throw IndentationError("unexpected indent", peek().pos)
            out.addAll(statementFull())
            walrusLog.clear()
            skipNewlines()
        }
        expect(TokenType.EOF)
        return out
    }

    private fun skipNewlines() {
        while (peek().type == TokenType.NEWLINE) next()
    }

    /** The 1-based line of the source offset [pos] (0 without line information). */
    private fun lineAt(pos: Int): Int {
        val nl = newlines ?: return 0
        var lo = 0
        var hi = nl.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (nl[mid] < pos) lo = mid + 1 else hi = mid
        }
        return firstLine + lo
    }

    /** A full statement, each statement given the line it starts on. */
    private fun statementFull(): List<Stmt> {
        val line = lineAt(peek().pos)
        val out = statementKinds()
        for (s in out) if (s.line == 0) s.line = line
        return out
    }

    /** A full statement: compound (`if`/`while`/`for`/`try`/`with`/`when`/`match`/`def`/`class`) or a simple-statement line. */
    private fun statementKinds(): List<Stmt> = when {
        peek().type == TokenType.AT -> listOf(decorated())
        peek().type == TokenType.DEF -> listOf(funcDef())
        peek().type == TokenType.CLASS -> listOf(classDef())
        peek().type == TokenType.IF -> listOf(ifStmt())
        peek().type == TokenType.WHILE -> listOf(whileStmt())
        peek().type == TokenType.FOR -> listOf(forStmt())
        peek().type == TokenType.TRY -> listOf(tryStmt())
        peek().type == TokenType.WITH -> listOf(withStmt())
        atWhenKeyword() -> listOf(whenStmt())
        atMatchKeyword() -> listOf(matchStmt())
        else -> simpleLine()
    }

    /**
     * `@decorator NEWLINE` lines, then the `def` or `class` they decorate.
     * A decorator is any expression (PEP 614): `@property`,
     * `@lru_cache(maxsize=32)`, `@plates.register`. CPython's
     * `invalid syntax` when anything else follows them.
     */
    private fun decorated(): Stmt {
        val pos = peek().pos
        val decorators = ArrayList<Node>()
        while (peek().type == TokenType.AT) {
            next()
            decorators.add(noBareStar(ternary()))
            if (peek().type != TokenType.NEWLINE) throw SyntaxError("invalid syntax", peek().pos)
            next()
            skipNewlines()
        }
        val definition = when (peek().type) {
            TokenType.DEF -> funcDef()
            TokenType.CLASS -> classDef()
            else -> throw SyntaxError("invalid syntax", peek().pos)
        }
        return Decorated(decorators, definition, pos)
    }

    // ── try / with / raise / import / assert ────────────────────────────────

    /**
     * Whether `as` after an expression is unit conversion (Boa) here. False
     * in the headers of `with` and `except`, where `as` binds a name
     * (Python's meaning wins); true again inside brackets and calls, so
     * `with open(p, (q as mm))` still converts.
     */
    private var unitAs = true

    private inline fun <T> withUnitAs(value: Boolean, block: () -> T): T {
        val saved = unitAs
        unitAs = value
        try {
            return block()
        } finally {
            unitAs = saved
        }
    }

    /** `try: … (except …: …)* [else: …] [finally: …]` — CPython's rules and messages. */
    private fun tryStmt(): Stmt {
        val t = next() // 'try'
        val body = suite("'try' statement")
        val handlers = ArrayList<ExceptHandler>()
        while (peek().type == TokenType.EXCEPT) {
            val e = next()
            if (handlers.isNotEmpty() && handlers.last().type == null)
                throw SyntaxError("default 'except:' must be last", e.pos)
            var type: Node? = null
            var name: String? = null
            if (peek().type != TokenType.COLON) {
                type = withUnitAs(false) { ternary() }
                if (peek().type == TokenType.COMMA)
                    throw SyntaxError("multiple exception types must be parenthesized", peek().pos)
                if (peek().type == TokenType.AS) {
                    next()
                    name = expect(TokenType.NAME).value as String
                }
            }
            handlers.add(ExceptHandler(type, name, suite("'except' statement"), e.pos))
        }
        val orElse = if (handlers.isNotEmpty() && peek().type == TokenType.ELSE) {
            next()
            suite("'else' clause")
        } else emptyList()
        val finalBody = if (peek().type == TokenType.FINALLY) {
            next()
            suite("'finally' clause")
        } else emptyList()
        if (handlers.isEmpty() && finalBody.isEmpty())
            throw SyntaxError("expected 'except' or 'finally' block", peek().pos)
        return Try(body, handlers, orElse, finalBody, t.pos)
    }

    /**
     * `with item, item: …` and Python 3.10's parenthesized item list
     * `with (a as x, b as y): …`, told apart from a parenthesized expression
     * (`with (a) as x:`) by what follows the matching `)`: a `:`.
     */
    private fun withStmt(): Stmt {
        val t = next() // 'with'
        val items = ArrayList<WithItem>()
        if (peek().type == TokenType.LPAREN && closingParenThenColon()) {
            next() // '('
            while (true) {
                items.add(withItem())
                if (peek().type != TokenType.COMMA) break
                next()
                if (peek().type == TokenType.RPAREN) break
            }
            expect(TokenType.RPAREN)
        } else {
            items.add(withItem())
            while (peek().type == TokenType.COMMA) {
                next()
                items.add(withItem())
            }
        }
        return With(items, suite("'with' statement"), t.pos)
    }

    private fun withItem(): WithItem {
        val context = withUnitAs(false) { ternary() }
        val target = if (peek().type == TokenType.AS) {
            next()
            asTarget(postfix())
        } else null
        return WithItem(context, target)
    }

    /** At a `(`: whether its matching `)` is directly followed by `:`. */
    private fun closingParenThenColon(): Boolean {
        var depth = 0
        var i = pos
        while (i < tokens.size) {
            when (tokens[i].type) {
                TokenType.LPAREN, TokenType.LBRACKET, TokenType.LBRACE -> depth++
                TokenType.RPAREN, TokenType.RBRACKET, TokenType.RBRACE -> {
                    depth--
                    if (depth == 0) return i + 1 < tokens.size && tokens[i + 1].type == TokenType.COLON
                }
                TokenType.NEWLINE, TokenType.EOF -> return false
                else -> {}
            }
            i++
        }
        return false
    }

    /** `raise`, `raise exc`, `raise exc from cause`. */
    private fun raiseStmt(): Stmt {
        val t = next() // 'raise'
        if (peek().type !in EXPR_START) return Raise(null, null, t.pos)
        val exc = ternary()
        val cause = if (peek().type == TokenType.FROM) {
            next()
            ternary()
        } else null
        return Raise(exc, cause, t.pos)
    }

    /** A dotted module name: `math`, `ki.bio`. */
    private fun dottedName(): String {
        val sb = StringBuilder(expect(TokenType.NAME).value as String)
        while (peek().type == TokenType.DOT) {
            next()
            sb.append('.').append(expect(TokenType.NAME).value as String)
        }
        return sb.toString()
    }

    /**
     * True at the soft keyword [word] (`crate`, `use`) in KI_SYNTAX: the
     * word followed by a name, as in `crate lab.assays` or `use lab.assays.x`.
     * Two names in a row are never valid Python, so the word stays an
     * ordinary identifier everywhere else (`use = 5`, `crate(x)`, `use.x`),
     * and with KI_SYNTAX off it is always one.
     */
    private fun atDottedKeyword(word: String): Boolean {
        if (!kiSyntax) return false
        val t = peek()
        return t.type == TokenType.NAME && t.value == word && tokens[pos + 1].type == TokenType.NAME
    }

    /**
     * True at a relative `use` (KI_SYNTAX): `use` followed by `./` or `../`.
     * Neither is valid code today (`use . /x`, `use .. /x`), so this takes
     * nothing away; note that `use ..x`, without the slash, stays what it
     * always was, a range from a variable `use` to `x`.
     */
    private fun atUsePath(): Boolean {
        if (!kiSyntax) return false
        val t = peek()
        if (t.type != TokenType.NAME || t.value != "use") return false
        val dots = tokens[pos + 1].type
        return (dots == TokenType.DOT || dots == TokenType.DOTDOT) && tokens[pos + 2].type == TokenType.SLASH
    }

    /**
     * A relative `use`, a path from this file's own folder: `./` once, or one
     * `../` per folder up, then folder names separated by `/`, then the name
     * (or `*`, `**`), with `as` and sibling names as in a dotted `use`:
     * `use ../shared/Plate as P, read_plate`. Dots after the path are an
     * error, since the two notations never mix in one `use`.
     */
    private fun usePathStmt(): Stmt {
        val t = next() // 'use'
        var up = 0
        if (peek().type == TokenType.DOT) {
            next(); expect(TokenType.SLASH)                    // ./
        } else {
            while (peek().type == TokenType.DOTDOT && tokens[pos + 1].type == TokenType.SLASH) {
                next(); next()                                 // ../
                up++
            }
        }
        val parts = ArrayList<String>()
        var wildcard = UseWildcard.NONE
        while (true) {
            when (peek().type) {
                TokenType.STAR -> { next(); wildcard = UseWildcard.STAR }
                TokenType.DSTAR -> { next(); wildcard = UseWildcard.TREE }
                TokenType.NAME -> parts.add(next().value as String)
                else -> throw SyntaxError(
                    "a relative use names a folder or a name after ./ or ../ (use ../shared/Plate)", peek().pos
                )
            }
            if (wildcard != UseWildcard.NONE || peek().type != TokenType.SLASH) break
            next() // '/'
        }
        if (peek().type == TokenType.DOT || peek().type == TokenType.DOTDOT) throw SyntaxError(
            "a relative use separates folders with /, never dots: use ../shared/Plate", peek().pos
        )
        if (wildcard != UseWildcard.NONE) {
            if (funcDepth > 0) throw SyntaxError("use with * is only allowed at module level", t.pos)
            return UseStmt(parts.joinToString("."), emptyList(), wildcard, t.pos, up)
        }
        val names = ArrayList<Alias>()
        var name = parts.removeAt(parts.size - 1)
        while (true) {
            val asName = if (peek().type == TokenType.AS) {
                next()
                expect(TokenType.NAME).value as String
            } else null
            names.add(Alias(name, asName))
            if (peek().type != TokenType.COMMA) break
            next()
            name = expect(TokenType.NAME).value as String
        }
        return UseStmt(parts.joinToString("."), names, UseWildcard.NONE, t.pos, up)
    }

    /** `crate a.b.c` */
    private fun crateStmt(): Stmt {
        val t = next() // 'crate'
        return CrateDecl(dottedName(), t.pos)
    }

    /**
     * `use a.b.c [as x] (, d [as y])*`, `use a.b.*`, `use a.b.**`. The last
     * component of the path is the first name; the names after commas are
     * siblings of it (`use lab.assays.a, b` imports `a` and `b` from
     * `lab.assays`), as in KS.
     */
    private fun useStmt(): Stmt {
        val t = next() // 'use'
        val parts = arrayListOf(expect(TokenType.NAME).value as String)
        var wildcard = UseWildcard.NONE
        while (peek().type == TokenType.DOT) {
            next()
            when (peek().type) {
                TokenType.STAR -> { next(); wildcard = UseWildcard.STAR }
                TokenType.DSTAR -> { next(); wildcard = UseWildcard.TREE }
                else -> parts.add(expect(TokenType.NAME).value as String)
            }
            if (wildcard != UseWildcard.NONE) break
        }
        if (wildcard != UseWildcard.NONE) {
            if (funcDepth > 0) throw SyntaxError("use with * is only allowed at module level", t.pos)
            return UseStmt(parts.joinToString("."), emptyList(), wildcard, t.pos)
        }
        val names = ArrayList<Alias>()
        var name = parts.removeAt(parts.size - 1)
        while (true) {
            val asName = if (peek().type == TokenType.AS) {
                next()
                expect(TokenType.NAME).value as String
            } else null
            names.add(Alias(name, asName))
            if (peek().type != TokenType.COMMA) break
            next()
            name = expect(TokenType.NAME).value as String
        }
        return UseStmt(parts.joinToString("."), names, UseWildcard.NONE, t.pos)
    }

    /** `import a.b [as c], …` */
    private fun importStmt(): Stmt {
        val t = next() // 'import'
        val names = ArrayList<Alias>()
        while (true) {
            val name = dottedName()
            val asName = if (peek().type == TokenType.AS) {
                next()
                expect(TokenType.NAME).value as String
            } else null
            names.add(Alias(name, asName))
            if (peek().type != TokenType.COMMA) break
            next()
        }
        return Import(names, t.pos)
    }

    /** `from [.]module import name [as n], …` / `from module import (…)` / `from module import *` */
    private fun fromStmt(): Stmt {
        val t = next() // 'from'
        var level = 0
        while (peek().type == TokenType.DOT || peek().type == TokenType.DOTDOT) {
            level += if (next().type == TokenType.DOT) 1 else 2
        }
        val module = if (peek().type == TokenType.NAME) dottedName() else ""
        if (level == 0 && module.isEmpty()) throw SyntaxError("invalid syntax", peek().pos)
        expect(TokenType.IMPORT)
        if (peek().type == TokenType.STAR) {
            next()
            return ImportFrom(module, listOf(Alias("*", null)), level, t.pos)
        }
        val parenthesized = peek().type == TokenType.LPAREN
        if (parenthesized) next()
        val names = ArrayList<Alias>()
        while (true) {
            val name = expect(TokenType.NAME).value as String
            val asName = if (peek().type == TokenType.AS) {
                next()
                expect(TokenType.NAME).value as String
            } else null
            names.add(Alias(name, asName))
            if (peek().type != TokenType.COMMA) break
            next()
            if (parenthesized && peek().type == TokenType.RPAREN) break
        }
        if (parenthesized) expect(TokenType.RPAREN)
        return ImportFrom(module, names, level, t.pos)
    }

    /** `assert test[, msg]` */
    private fun assertStmt(): Stmt {
        val t = next() // 'assert'
        val test = ternary()
        val msg = if (peek().type == TokenType.COMMA) {
            next()
            ternary()
        } else null
        return Assert(test, msg, t.pos)
    }

    /** `small_stmt (';' small_stmt)* [';'] NEWLINE` */
    private fun simpleLine(): List<Stmt> {
        val out = ArrayList<Stmt>()
        while (true) {
            val line = lineAt(peek().pos)
            out.add(
                when {
                    atSayKeyword() -> sayStmt()
                    atDottedKeyword("crate") -> crateStmt()
                    atDottedKeyword("use") -> useStmt()
                    atUsePath() -> usePathStmt()
                    else -> statement()
                }.also { if (it.line == 0) it.line = line }
            )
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

    // ── functions ───────────────────────────────────────────────────────────

    /** `NAME (',' NAME)*` — for global/nonlocal declarations. */
    private fun nameList(): List<String> {
        val names = ArrayList<String>()
        names.add(expect(TokenType.NAME).value as String)
        while (peek().type == TokenType.COMMA) {
            next()
            names.add(expect(TokenType.NAME).value as String)
        }
        return names
    }

    /** `'def' NAME '(' params ')' ['->' annotation] ':' suite` */
    private fun funcDef(): Stmt {
        val kw = next() // 'def'
        val nameTok = expect(TokenType.NAME)
        expect(TokenType.LPAREN)
        val params = paramList(TokenType.RPAREN, allowAnnotations = true)
        expect(TokenType.RPAREN)
        var returns: Node? = null
        if (peek().type == TokenType.ARROW) {
            next()
            returns = annotationExpr()
        }
        // A def opens a fresh control-flow context: `break` in the body isn't
        // "inside" an enclosing loop, and `return` becomes legal.
        val savedLoop = loopDepth
        val savedYield = yieldSeen
        val savedClassBody = inClassBody
        loopDepth = 0
        yieldSeen = false
        inClassBody = false
        val walrusMark = walrusLog.size
        funcDepth++
        val body = suite("function definition")
        funcDepth--
        loopDepth = savedLoop
        inClassBody = savedClassBody
        val isGenerator = yieldSeen
        yieldSeen = savedYield
        val walrusNames = takeWalrus(walrusMark)

        // Scope analysis — what CPython's symbol table pass does at compile
        // time: every name bound in the body is local unless declared
        // global/nonlocal; parameters are always local.
        val bound = HashSet<String>(walrusNames)
        val globals = HashSet<String>()
        val nonlocals = HashSet<String>()
        collectBindings(body, bound, globals, nonlocals)
        for (p in params) {
            if (p.name in globals)
                throw SyntaxError("name '${p.name}' is parameter and global", kw.pos)
            if (p.name in nonlocals)
                throw SyntaxError("name '${p.name}' is parameter and nonlocal", kw.pos)
        }
        for (n in globals) if (n in nonlocals)
            throw SyntaxError("name '$n' is nonlocal and global", kw.pos)
        val locals = HashSet<String>(params.map { it.name })
        locals.addAll(bound)
        locals.removeAll(globals)
        locals.removeAll(nonlocals)
        return FunctionDef(
            nameTok.value as String, params, returns, body,
            locals, globals, nonlocals, kw.pos, isGenerator
        )
    }

    // ── classes ─────────────────────────────────────────────────────────────

    /**
     * `'class' NAME ['(' [arglist] ')'] ':' suite`
     *
     * The parenthesized base list reuses [callArguments] verbatim, so
     * `class A(B, C)`, `class A(*bases)` and `class A(B, metaclass=M)` all
     * parse without a second grammar. Keyword arguments (`metaclass=` and
     * friends) are carried on the node and rejected at *runtime* with a
     * message the user can act on, rather than an opaque `SyntaxError` here.
     * An absent or empty base list produces `bases = []`; the implicit
     * `object` base is the interpreter's to supply, so the AST records what
     * was written.
     *
     * A class body resets both control-flow contexts, as in CPython:
     * `return` directly in a class body is `'return' outside function` even
     * when the class sits inside a `def`, and `break` is `'break' outside
     * loop` even when it sits inside a loop. (Documented deviation: CPython
     * permits a `nonlocal` declaration directly in a class body nested in a
     * function; masking [funcDepth] rejects it. Nothing reasonable writes
     * that, and the interpreter's class-body frame could not honor it.)
     *
     * Deliberately **no scope analysis** — see [ClassDef]'s KDoc. A class
     * body resolves names the way a module does, so there is no
     * `localNames` set to compute and no parameter/global collision to
     * reject.
     */
    private fun classDef(): Stmt {
        val kw = next() // 'class'
        val nameTok = expect(TokenType.NAME)
        var bases: List<Node> = emptyList()
        var keywords: List<Keyword> = emptyList()
        if (peek().type == TokenType.LPAREN) {
            next()
            val (a, k) = callArguments()
            expect(TokenType.RPAREN)
            bases = a
            keywords = k
        }
        val savedLoop = loopDepth
        val savedFunc = funcDepth
        val savedClassBody = inClassBody
        loopDepth = 0
        funcDepth = 0
        inClassBody = true
        val body = suite("class definition")
        loopDepth = savedLoop
        funcDepth = savedFunc
        inClassBody = savedClassBody
        return ClassDef(nameTok.value as String, bases, keywords, body, kw.pos)
    }

    /**
     * Formal parameters: positional [with defaults], `*args`, keyword-only,
     * `**kwargs`. Shared by `def` (closer `)`, annotations allowed) and
     * `lambda` (closer `:`, annotations forbidden — in `lambda x: int` the
     * colon is the body separator, so `lambda x: int: x` is a SyntaxError,
     * exactly like CPython).
     */
    private fun paramList(closer: TokenType, allowAnnotations: Boolean): List<Param> {
        val params = ArrayList<Param>()
        val seen = HashSet<String>()
        var afterStar = false      // saw `*` or `*args` — following params are keyword-only
        var bareStar = false       // saw a bare `*` — must be followed by a named param
        var sawVarKeyword = false
        var sawDefault = false
        var sawSlash = false

        fun addParam(p: Param, pos: Int) {
            if (!seen.add(p.name)) throw SyntaxError(
                "duplicate argument '${p.name}' in function definition", pos
            )
            params.add(p)
        }

        fun maybeAnnotation(): Node? = if (allowAnnotations) paramAnnotation() else null

        while (peek().type != closer) {
            if (sawVarKeyword) throw SyntaxError("invalid syntax", peek().pos)
            when (peek().type) {
                TokenType.STAR -> {
                    val st = next()
                    if (afterStar) throw SyntaxError("invalid syntax", st.pos)
                    afterStar = true
                    if (peek().type == TokenType.NAME) {
                        val n = next()
                        if (peek().type == TokenType.ASSIGN) throw SyntaxError(
                            "var-positional argument cannot have default value", n.pos
                        )
                        addParam(Param(n.value as String, maybeAnnotation(), null,
                            ParamKind.VAR_POSITIONAL), n.pos)
                    } else {
                        bareStar = true
                    }
                }
                TokenType.SLASH -> {
                    // `def f(a, b, /, c)`: what comes before is positional-only (PEP 570).
                    val sl = next()
                    if (sawSlash) throw SyntaxError("/ may appear only once", sl.pos)
                    if (afterStar) throw SyntaxError("/ must be ahead of *", sl.pos)
                    if (params.isEmpty()) throw SyntaxError("at least one argument must precede /", sl.pos)
                    sawSlash = true
                    for (i in params.indices) params[i] = params[i].copy(positionalOnly = true)
                }
                TokenType.DSTAR -> {
                    next()
                    val n = expect(TokenType.NAME)
                    if (peek().type == TokenType.ASSIGN) throw SyntaxError(
                        "var-keyword argument cannot have default value", n.pos
                    )
                    addParam(Param(n.value as String, maybeAnnotation(), null,
                        ParamKind.VAR_KEYWORD), n.pos)
                    sawVarKeyword = true
                }
                TokenType.NAME -> {
                    val n = next()
                    val annotation = maybeAnnotation()
                    var default: Node? = null
                    if (peek().type == TokenType.ASSIGN) {
                        next()
                        default = ternary()
                    }
                    val kind = if (afterStar) ParamKind.KEYWORD_ONLY else ParamKind.POSITIONAL
                    if (kind == ParamKind.POSITIONAL) {
                        if (default != null) sawDefault = true
                        else if (sawDefault) throw SyntaxError(
                            "parameter without a default follows parameter with a default",
                            n.pos
                        )
                    }
                    if (kind == ParamKind.KEYWORD_ONLY) bareStar = false
                    addParam(Param(n.value as String, annotation, default, kind), n.pos)
                }
                else -> throw SyntaxError("invalid syntax", peek().pos)
            }
            if (peek().type != TokenType.COMMA) break
            next()
        }
        if (bareStar) throw SyntaxError(
            "named arguments must follow bare *", peek().pos
        )
        return params
    }

    /** Optional `':' annotation` parameter annotation. */
    private fun paramAnnotation(): Node? {
        if (peek().type != TokenType.COLON) return null
        next()
        return annotationExpr()
    }

    /**
     * An annotation — a type expression, optionally followed by a rule-style
     * constraint: `int in 0..150`, `str matches r"\w+"`, `int > 0`. The
     * constrained form produces a [TypeRule]; the plain form is any ordinary
     * expression annotation.
     *
     * ```
     * annotation := range [constraint]        // KI_SYNTAX; else ternary
     * constraint := ('in' | 'not' 'in' | 'matches' | compop) range
     * ```
     *
     * Under KI_SYNTAX the *base* parses at [rangeExpr] level — the level
     * [comparison] feeds its comparators — because that is what makes the
     * constraint operator visible at all: `ternary()` would consume `in` and
     * every compop as a comparison and answer with a bool-valued expression.
     * The operand is [rangeExpr] too, deliberately tighter than `when`
     * matchers: `int in 0..150` works while `int > 0 and flag` stops at
     * `and` and becomes a clean parse error instead of silently swallowing
     * the conjunction.
     *
     * Without KI_SYNTAX this is exactly `ternary()`, so under `# boa: python`
     * the constraint suffix is never recognized and `x: int in range(0, 151)`
     * stays the ordinary expression annotation CPython evaluates and discards
     * — the gate that keeps the Python subset a subset.
     *
     * `matches` is soft here exactly as in [whenMatcher]: only a keyword when
     * followed by an expression, so a type literally named `matches` still
     * annotates. `is` / `is not` are deliberately not constraint operators —
     * the base-type slot already says what `is` would (F4) — so an `is` after
     * the base is left unconsumed for the caller's ordinary error path.
     */
    private fun annotationExpr(): Node {
        if (!kiSyntax) return ternary()
        val base = rangeExpr()
        val t = peek()
        val kind: MatcherKind
        var cmpOp: CmpOp? = null
        when {
            t.type == TokenType.NAME && t.value == "matches" &&
                    tokens[pos + 1].type in EXPR_START -> {
                next()
                kind = MatcherKind.MATCHES
            }
            t.type == TokenType.IS -> return base
            else -> {
                val op = cmpOpOrNull() ?: return base
                when (op) {
                    CmpOp.IN -> kind = MatcherKind.IN
                    CmpOp.NOT_IN -> kind = MatcherKind.NOT_IN
                    else -> { kind = MatcherKind.CMP; cmpOp = op }
                }
            }
        }
        return TypeRule(base, WhenMatcher(kind, rangeExpr(), cmpOp), t.pos)
    }

    /**
     * `'lambda' [params] ':' ternary` — an anonymous function expression.
     *
     * Sits exactly where CPython's grammar puts `lambdef` — the `test`
     * (ternary) level — so `lambda: a if c else b` binds the conditional
     * inside the body, `x = lambda: 1, 2` builds a tuple whose first item is
     * the lambda, and `not lambda: 1` / `1 + lambda: 1` are syntax errors,
     * just as in Python. Parameters reuse the full `def` machinery (defaults,
     * `*args`, keyword-only, `**kwargs`), minus annotations.
     *
     * Desugars to a [FunctionDef] named `<lambda>` whose body is a single
     * `return`, so argument binding, closures, the recursion limit, and call
     * error messages are all shared with `def`. The body is a plain
     * expression — it can bind nothing and declare nothing — so scope
     * analysis reduces to "locals = params"; free names resolve through the
     * closure chain at call time (LEGB), which is what makes
     * `lambda x: x * n` inside a `def` capture `n`.
     */
    private fun lambdaExpr(): Node {
        val kw = next() // 'lambda'
        val params = paramList(TokenType.COLON, allowAnnotations = false)
        expect(TokenType.COLON)
        val walrusMark = walrusLog.size
        val body = ternary()
        val locals = HashSet(params.map { it.name })
        locals.addAll(takeWalrus(walrusMark))
        return Lambda(
            FunctionDef(
                "<lambda>", params, null, listOf(Return(body, kw.pos)),
                locals, emptySet(), emptySet(), kw.pos
            )
        )
    }

    /**
     * Collects the names a statement list binds (assignment targets, for
     * targets, nested def names) and its global/nonlocal declarations —
     * recursing into block bodies and when-expression branch bodies, but
     * never into nested function bodies, which are their own scopes.
     */
    /** The names a binding target binds (`x`, `(a, b)`); subscripts and attributes bind none. */
    private fun targetNames(target: Node?, bound: MutableSet<String>) {
        when (target) {
            is Name -> bound.add(target.id)
            is TupleLit -> target.items.forEach { targetNames(it, bound) }
            is ListLit -> target.items.forEach { targetNames(it, bound) }
            is Starred -> targetNames(target.value, bound)
            else -> {}
        }
    }

    private fun collectBindings(
        stmts: List<Stmt>,
        bound: MutableSet<String>,
        globals: MutableSet<String>,
        nonlocals: MutableSet<String>
    ) {
        fun expr(n: Node?) {
            if (n is WhenExpr) {
                for (b in n.branches) collectBindings(b.body, bound, globals, nonlocals)
                collectBindings(n.orElse, bound, globals, nonlocals)
            }
        }
        for (s in stmts) when (s) {
            is Assign -> {
                for (t in s.targets) targetNames(t, bound)
                expr(s.value)
            }
            is AnnAssign -> (s.target as? Name)?.let { bound.add(it.id) }
            is AugAssign -> {
                if (s.target is Name) bound.add((s.target as Name).id)
                expr(s.value)
            }
            is For -> {
                targetNames(s.target, bound)
                collectBindings(s.body, bound, globals, nonlocals)
                collectBindings(s.orElse, bound, globals, nonlocals)
            }
            is While -> {
                collectBindings(s.body, bound, globals, nonlocals)
                collectBindings(s.orElse, bound, globals, nonlocals)
            }
            is If -> {
                collectBindings(s.body, bound, globals, nonlocals)
                collectBindings(s.orElse, bound, globals, nonlocals)
            }
            is WhenStmt -> {
                for (b in s.branches) collectBindings(b.body, bound, globals, nonlocals)
                s.orElse?.let { collectBindings(it, bound, globals, nonlocals) }
            }
            is Match -> for (c in s.cases) {
                bound.addAll(patternNames(c.pattern))
                collectBindings(c.body, bound, globals, nonlocals)
            }
            is Try -> {
                collectBindings(s.body, bound, globals, nonlocals)
                for (h in s.handlers) {
                    h.name?.let { bound.add(it) }
                    collectBindings(h.body, bound, globals, nonlocals)
                }
                collectBindings(s.orElse, bound, globals, nonlocals)
                collectBindings(s.finalBody, bound, globals, nonlocals)
            }
            is With -> {
                for (item in s.items) targetNames(item.target, bound)
                collectBindings(s.body, bound, globals, nonlocals)
            }
            is Import -> for (a in s.names) bound.add(a.asName ?: a.name.substringBefore('.'))
            is ImportFrom -> for (a in s.names) if (a.name != "*") bound.add(a.asName ?: a.name)
            is UseStmt -> for (a in s.names) bound.add(a.asName ?: a.name)
            is FunctionDef -> bound.add(s.name) // its body is a separate scope
            is Decorated -> when (val d = s.definition) {
                is FunctionDef -> bound.add(d.name)
                is ClassDef -> bound.add(d.name)
                else -> {}
            }
            is ClassDef -> bound.add(s.name)    // its body is a separate namespace
            is Delete -> for (t in s.targets) targetNames(t, bound)
            is GlobalDecl -> globals.addAll(s.names)
            is NonlocalDecl -> nonlocals.addAll(s.names)
            is ExprStmt -> expr(s.expr)
            is Return -> expr(s.value)
            else -> {}
        }
    }

    // ── say (Boa extension) ─────────────────────────────────────────────────

    /**
     * `say` is a *soft* keyword like `when`: it introduces a say statement
     * only at statement start, followed by something an expression can start
     * with. Everything else (`say = 5`, `say += 1`, bare `say`, `say: int`)
     * parses as the ordinary identifier `say`. Note `say(x)` — while it looks
     * like a call — is a say statement with a parenthesized value; shadow
     * `say` with a callable and you lose the statement form's terseness, not
     * correctness.
     */
    private fun atSayKeyword(): Boolean {
        if (!kiSyntax) return false
        val t = peek()
        if (t.type != TokenType.NAME || t.value != "say") return false
        return tokens[pos + 1].type in EXPR_START
    }

    /** `'say' value (',' option)*` */
    private fun sayStmt(): Stmt {
        val kw = next() // 'say'
        val value = ternary()
        var color: Node? = null
        var bold: Node? = null
        var italic: Node? = null
        while (peek().type == TokenType.COMMA) {
            next()
            val t = peek()
            if (t.type == TokenType.NEWLINE || t.type == TokenType.EOF ||
                t.type == TokenType.SEMI) break // trailing comma
            val isOption = t.type == TokenType.NAME && t.value in SAY_OPTIONS &&
                    tokens[pos + 1].type == TokenType.ASSIGN
            if (!isOption) throw SyntaxError(
                "say takes a single value — for several, use a list: say [a, b]", t.pos
            )
            next(); next() // NAME '='
            val v = ternary()
            when (t.value) {
                "color" -> { if (color != null) dupOption(t); color = v }
                "bold" -> { if (bold != null) dupOption(t); bold = v }
                else -> { if (italic != null) dupOption(t); italic = v }
            }
        }
        return Say(value, color, bold, italic, kw.pos)
    }

    private fun dupOption(t: Token): Nothing =
        throw SyntaxError("duplicate say option '${t.value}'", t.pos)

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
        whenExprDepth++
        val parts = try {
            whenParts(isExpression = true)
        } finally {
            whenExprDepth--
        }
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
            // `matches` is soft even here: only a keyword when followed by an
            // expression, so a branch on a variable literally named `matches`
            // (`matches:` / `matches,`) still works.
            t.type == TokenType.NAME && t.value == "matches" &&
                    tokens[pos + 1].type in EXPR_START -> {
                next(); MatcherKind.MATCHES
            }
            else -> MatcherKind.EQ
        }
        if (kind != MatcherKind.EQ && !hasSubject) throw SyntaxError(
            "'${when (kind) {
                MatcherKind.IN, MatcherKind.NOT_IN -> "in"
                MatcherKind.MATCHES -> "matches"
                else -> "is"
            }}' matcher requires a 'when' subject", t.pos
        )
        return WhenMatcher(kind, ternary())
    }

    // ── match (Python's structural pattern matching, PEP 634) ───────────────

    /**
     * True at a `match` statement. `match` is a soft keyword, as in CPython,
     * whose grammar tries `match_stmt` before the simple statements: the
     * word, a subject, `:` and the end of the line make the statement, and
     * anything else (`match = 3`, `match(x)`, `match[0]`, `match: int`) is
     * the name `match`. Python syntax, so recognized in every mode.
     */
    private fun atMatchKeyword(): Boolean {
        val t = peek()
        if (t.type != TokenType.NAME || t.value != "match") return false
        val nxt = tokens[pos + 1].type
        if (nxt !in EXPR_START && nxt != TokenType.STAR) return false
        val save = pos
        val walrusMark = walrusLog.size
        return try {
            next() // 'match'
            matchSubject()
            peek().type == TokenType.COLON &&
                    (tokens[pos + 1].type == TokenType.NEWLINE || tokens[pos + 1].type == TokenType.EOF)
        } catch (e: SyntaxError) {
            false
        } finally {
            pos = save
            walrusLog.subList(walrusMark, walrusLog.size).clear()
        }
    }

    /**
     * A `match` subject, CPython's `subject_expr`: a named expression, or
     * items with a comma between them, which make a tuple (`match x, y:`,
     * `match *xs, last:`).
     */
    private fun matchSubject(): Node {
        val first = starNamedExpr()
        if (peek().type != TokenType.COMMA) return noBareStar(first)
        return testlistFrom(first, named = true)
    }

    /** `'match' subject ':' NEWLINE INDENT case_block+ DEDENT`, with CPython's compile-time checks. */
    private fun matchStmt(): Stmt {
        val kw = next() // 'match'
        val subject = matchSubject()
        expect(TokenType.COLON)
        if (peek().type == TokenType.NEWLINE) next()
        if (peek().type != TokenType.INDENT)
            throw IndentationError("expected an indented block after 'match' statement", kw.pos)
        next() // INDENT
        val cases = ArrayList<MatchCase>()
        while (peek().type != TokenType.DEDENT && peek().type != TokenType.EOF) {
            cases.add(caseBlock())
            skipNewlines()
        }
        expect(TokenType.DEDENT)
        // An irrefutable pattern (a capture or `_`, alone or as an or-pattern's
        // last alternative) is allowed only in the last case, or with a guard.
        for ((i, c) in cases.withIndex())
            checkPattern(c.pattern, c.guard != null || i == cases.size - 1, ArrayList())
        return Match(subject, cases, kw.pos)
    }

    /** `'case' patterns ['if' named_expression] ':' block`. */
    private fun caseBlock(): MatchCase {
        val t = peek()
        if (t.type != TokenType.NAME || t.value != "case") throw SyntaxError("invalid syntax", t.pos)
        next()
        val pattern = casePatterns()
        val guard = if (peek().type == TokenType.IF) {
            next()
            namedExpr()
        } else null
        return MatchCase(pattern, guard, suite("'case' statement"))
    }

    /** `patterns`: a pattern, or items with a comma between them, which make a sequence pattern (`case x, *rest:`). */
    private fun casePatterns(): Pattern {
        val first = maybeStarPattern()
        if (peek().type != TokenType.COMMA) {
            if (first is MatchStar) throw SyntaxError("invalid syntax", peek().pos)
            return first
        }
        val items = arrayListOf(first)
        while (peek().type == TokenType.COMMA) {
            next()
            if (peek().type == TokenType.COLON || peek().type == TokenType.IF) break
            items.add(maybeStarPattern())
        }
        return MatchSequence(items)
    }

    /** A sequence pattern's item: `*name`, `*_`, or a pattern. */
    private fun maybeStarPattern(): Pattern {
        if (peek().type != TokenType.STAR) return pattern()
        next()
        val n = expect(TokenType.NAME).value as String
        return MatchStar(if (n == "_") null else n)
    }

    /** `or_pattern ['as' NAME]`. */
    private fun pattern(): Pattern {
        val p = orPattern()
        if (peek().type != TokenType.AS) return p
        next()
        val t = peek()
        if (t.type != TokenType.NAME) throw SyntaxError("invalid pattern target", t.pos)
        if (t.value == "_") throw SyntaxError("cannot use '_' as a target", t.pos)
        next()
        val after = peek().type
        if (after == TokenType.DOT || after == TokenType.LPAREN || after == TokenType.ASSIGN)
            throw SyntaxError("invalid pattern target", peek().pos)
        return MatchAs(p, t.value as String)
    }

    /** `closed_pattern ('|' closed_pattern)*`. */
    private fun orPattern(): Pattern {
        val first = closedPattern()
        if (peek().type != TokenType.PIPE) return first
        val alternatives = arrayListOf(first)
        while (peek().type == TokenType.PIPE) {
            next()
            alternatives.add(closedPattern())
        }
        return MatchOr(alternatives, patternNames(first))
    }

    /**
     * A literal, capture, wildcard, value (dotted name), group, sequence,
     * mapping or class pattern. In KI_SYNTAX a quantity literal (`case 0mL:`)
     * is a literal too.
     */
    private fun closedPattern(): Pattern {
        val t = peek()
        return when (t.type) {
            TokenType.INT, TokenType.FLOAT, TokenType.MINUS, TokenType.QUANTITY -> MatchValue(Literal(signedNumber()))
            TokenType.STRING, TokenType.BYTES, TokenType.FSTRING -> MatchValue(patternString())
            TokenType.NONE -> { next(); MatchSingleton(null) }
            TokenType.TRUE -> { next(); MatchSingleton(true) }
            TokenType.FALSE -> { next(); MatchSingleton(false) }
            TokenType.NAME -> namePattern()
            TokenType.LPAREN -> {
                next()
                if (peek().type == TokenType.RPAREN) {
                    next()
                    return MatchSequence(emptyList())
                }
                val first = maybeStarPattern()
                if (peek().type == TokenType.RPAREN && first !is MatchStar) {
                    next()
                    return first // a group: `(p)` is p
                }
                if (peek().type != TokenType.COMMA) throw SyntaxError("invalid syntax", peek().pos)
                MatchSequence(patternItems(TokenType.RPAREN, first))
            }
            TokenType.LBRACKET -> {
                next()
                if (peek().type == TokenType.RBRACKET) {
                    next()
                    return MatchSequence(emptyList())
                }
                MatchSequence(patternItems(TokenType.RBRACKET, maybeStarPattern()))
            }
            TokenType.LBRACE -> mappingPattern()
            else -> throw SyntaxError("invalid syntax", t.pos)
        }
    }

    /** A sequence pattern's items after [first], through [closer]. */
    private fun patternItems(closer: TokenType, first: Pattern): List<Pattern> {
        val items = arrayListOf(first)
        while (peek().type == TokenType.COMMA) {
            next()
            if (peek().type == closer) break
            items.add(maybeStarPattern())
        }
        expect(closer)
        return items
    }

    /**
     * `NUMBER` or `-NUMBER` (and a quantity in KI_SYNTAX). A `+` or `-`
     * after it would make a complex literal, which Boa does not have:
     * CPython's message for a real part with no imaginary one.
     */
    private fun signedNumber(): Any? {
        val negative = peek().type == TokenType.MINUS
        if (negative) next()
        val t = peek()
        val value = when (t.type) {
            TokenType.INT, TokenType.FLOAT -> t.value
            TokenType.QUANTITY -> if (kiSyntax) t.value else throw SyntaxError("invalid syntax", t.pos)
            else -> throw SyntaxError("invalid syntax", t.pos)
        }
        next()
        if (peek().type == TokenType.PLUS || peek().type == TokenType.MINUS)
            throw SyntaxError("imaginary number required in complex literal", peek().pos)
        return if (negative) Ops.unary(TokenType.MINUS, value) else value
    }

    /** Adjacent string or bytes literals; an f-string is not a literal here (CPython's message, [what] it would be). */
    private fun patternString(what: String = "patterns"): Node {
        val t = peek()
        var i = pos
        var fString = false
        while (tokens[i].type == TokenType.STRING || tokens[i].type == TokenType.FSTRING || tokens[i].type == TokenType.BYTES)
            if (tokens[i++].type == TokenType.FSTRING) fString = true
        val s = strings()
        // Even `f'x'`, which has no fields and reads as a plain string.
        if (fString) throw SyntaxError("$what may only match literals and attribute lookups", t.pos)
        return s
    }

    /**
     * A pattern that starts with a name: the wildcard `_`, a capture `x`, a
     * value pattern `Color.RED` (a dotted name), or a class pattern
     * `Point(...)` / `shapes.Point(...)`.
     */
    private fun namePattern(): Pattern {
        val t = next()
        val name = t.value as String
        if (peek().type != TokenType.DOT && peek().type != TokenType.LPAREN)
            return MatchAs(null, if (name == "_") null else name)
        // `_` is the wildcard whatever follows it: `_.x` and `_()` are invalid syntax in CPython.
        if (name == "_") throw SyntaxError("invalid syntax", peek().pos)
        var node: Node = Name(name, t.pos)
        while (peek().type == TokenType.DOT) {
            val dot = next()
            node = Attribute(node, expect(TokenType.NAME).value as String, dot.pos)
        }
        return if (peek().type == TokenType.LPAREN) classPattern(node) else MatchValue(node)
    }

    /** `cls(positional, ..., name=pattern, ...)`, with CPython's checks on the keywords. */
    private fun classPattern(cls: Node): Pattern {
        expect(TokenType.LPAREN)
        val patterns = ArrayList<Pattern>()
        val kwdAttrs = ArrayList<String>()
        val kwdPatterns = ArrayList<Pattern>()
        while (peek().type != TokenType.RPAREN) {
            if (peek().type == TokenType.NAME && tokens[pos + 1].type == TokenType.ASSIGN) {
                val n = next()
                next() // '='
                val attr = n.value as String
                if (attr == "__debug__") throw SyntaxError("cannot assign to __debug__", n.pos)
                if (attr in kwdAttrs) throw SyntaxError("attribute name repeated in class pattern: $attr", n.pos)
                kwdAttrs.add(attr)
                kwdPatterns.add(pattern())
            } else {
                if (kwdAttrs.isNotEmpty()) throw SyntaxError("positional patterns follow keyword patterns", peek().pos)
                patterns.add(pattern())
            }
            if (peek().type != TokenType.COMMA) break
            next()
        }
        expect(TokenType.RPAREN)
        return MatchClass(cls, patterns, kwdAttrs, kwdPatterns)
    }

    /**
     * `{key: pattern, ..., **rest}`. Keys are literals or dotted names; two
     * literal keys that are equal (`1` and `True` too, as in a set) are
     * CPython's compile-time error.
     */
    private fun mappingPattern(): Pattern {
        expect(TokenType.LBRACE)
        val keys = ArrayList<Node>()
        val values = ArrayList<Pattern>()
        var rest: String? = null
        val literalKeys = ArrayList<Any?>()
        while (peek().type != TokenType.RBRACE) {
            if (peek().type == TokenType.DSTAR) {
                next()
                val n = expect(TokenType.NAME)
                if (n.value == "_") throw SyntaxError("invalid syntax", n.pos)
                rest = n.value as String
                if (peek().type == TokenType.COMMA) next()
                if (peek().type != TokenType.RBRACE) throw SyntaxError("invalid syntax", peek().pos)
                break
            }
            val keyTok = peek()
            val key = mappingKey()
            if (key is Literal) {
                if (literalKeys.any { Py.eq(it, key.value) })
                    throw SyntaxError("mapping pattern checks duplicate key (${Py.repr(key.value)})", keyTok.pos)
                literalKeys.add(key.value)
            }
            keys.add(key)
            expect(TokenType.COLON)
            values.add(pattern())
            if (peek().type != TokenType.COMMA) break
            next()
        }
        expect(TokenType.RBRACE)
        return MatchMapping(keys, values, rest)
    }

    /** A mapping pattern's key: a literal or a dotted name (a bare name is a SyntaxError, as in CPython). */
    private fun mappingKey(): Node {
        val t = peek()
        return when (t.type) {
            TokenType.INT, TokenType.FLOAT, TokenType.MINUS, TokenType.QUANTITY -> Literal(signedNumber())
            TokenType.STRING, TokenType.BYTES, TokenType.FSTRING -> patternString("mapping pattern keys")
            TokenType.NONE -> { next(); Literal(null) }
            TokenType.TRUE -> { next(); Literal(true) }
            TokenType.FALSE -> { next(); Literal(false) }
            TokenType.NAME -> {
                if (tokens[pos + 1].type != TokenType.DOT) throw SyntaxError("invalid syntax", t.pos)
                next()
                var node: Node = Name(t.value as String, t.pos)
                while (peek().type == TokenType.DOT) {
                    val dot = next()
                    node = Attribute(node, expect(TokenType.NAME).value as String, dot.pos)
                }
                node
            }
            else -> throw SyntaxError("invalid syntax", t.pos)
        }
    }

    /**
     * CPython's compile-time checks on a case's pattern, made once the
     * whole statement is read: each name bound once ([stores], in the order
     * CPython stores them), every alternative of an or-pattern binding the
     * same names, and a capture or `_` standing alone only where
     * [allowIrrefutable] (the last case, a guarded one, or inside a larger
     * pattern), since anything after it could never be reached.
     */
    private fun checkPattern(p: Pattern, allowIrrefutable: Boolean, stores: MutableList<String>) {
        when (p) {
            is MatchValue, is MatchSingleton -> {}
            is MatchAs -> {
                val inner = p.pattern
                if (inner != null) checkPattern(inner, allowIrrefutable, stores)
                else if (!allowIrrefutable) throw SyntaxError(
                    if (p.name != null) "name capture '${p.name}' makes remaining patterns unreachable"
                    else "wildcard makes remaining patterns unreachable"
                )
                p.name?.let { storeName(it, stores) }
            }
            is MatchStar -> p.name?.let { storeName(it, stores) }
            is MatchSequence -> {
                if (p.patterns.count { it is MatchStar } > 1)
                    throw SyntaxError("multiple starred names in sequence pattern")
                for (sub in p.patterns) checkPattern(sub, true, stores)
            }
            is MatchMapping -> {
                for (sub in p.patterns) checkPattern(sub, true, stores)
                p.rest?.let { storeName(it, stores) }
            }
            is MatchClass -> {
                for (sub in p.patterns) checkPattern(sub, true, stores)
                for (sub in p.kwdPatterns) checkPattern(sub, true, stores)
            }
            is MatchOr -> {
                var control: List<String>? = null
                for ((i, alt) in p.patterns.withIndex()) {
                    val altStores = ArrayList<String>()
                    checkPattern(alt, allowIrrefutable && i == p.patterns.size - 1, altStores)
                    if (control == null) control = altStores
                    else if (altStores.size != control.size || !altStores.containsAll(control))
                        throw SyntaxError("alternative patterns bind different names")
                }
                for (n in control!!) storeName(n, stores)
            }
        }
    }

    private fun storeName(name: String, stores: MutableList<String>) {
        if (name == "__debug__") throw SyntaxError("cannot assign to __debug__")
        if (name in stores) throw SyntaxError("multiple assignments to name '$name' in pattern")
        stores.add(name)
    }

    /** The names [p] binds, in the order CPython stores them (an or-pattern: its first alternative's). */
    private fun patternNames(p: Pattern, out: MutableList<String> = ArrayList()): List<String> {
        when (p) {
            is MatchValue, is MatchSingleton -> {}
            is MatchAs -> {
                p.pattern?.let { patternNames(it, out) }
                p.name?.let { out.add(it) }
            }
            is MatchStar -> p.name?.let { out.add(it) }
            is MatchSequence -> for (sub in p.patterns) patternNames(sub, out)
            is MatchMapping -> {
                for (sub in p.patterns) patternNames(sub, out)
                p.rest?.let { out.add(it) }
            }
            is MatchClass -> {
                for (sub in p.patterns) patternNames(sub, out)
                for (sub in p.kwdPatterns) patternNames(sub, out)
            }
            is MatchOr -> out.addAll(p.names)
        }
        return out
    }

    // ── compound statements ─────────────────────────────────────────────────

    private fun ifStmt(): Stmt {
        val line = lineAt(next().pos) // 'if' / 'elif'
        val condition = namedExpr()
        val body = suite("'if' statement")
        val orElse: List<Stmt> = when (peek().type) {
            TokenType.ELIF -> listOf(ifStmt())
            TokenType.ELSE -> {
                next()
                suite("'else' clause")
            }
            else -> emptyList()
        }
        return If(condition, body, orElse).also { it.line = line }
    }

    private fun whileStmt(): Stmt {
        next() // 'while'
        val condition = namedExpr()
        loopDepth++
        val body = suite("'while' statement")
        loopDepth--
        val orElse = elseClauseOrEmpty()
        return While(condition, body, orElse)
    }

    private fun forStmt(): Stmt {
        next() // 'for'
        val target = forTargets()
        expect(TokenType.IN)
        val iterable = noBareStar(testlist())
        loopDepth++
        val body = suite("'for' statement")
        loopDepth--
        val orElse = elseClauseOrEmpty()
        return For(target, iterable, body, orElse)
    }

    /**
     * The target list of a `for` statement or a comprehension's `for`
     * clause, up to its `in`: `x`, `i, x`, `(k, v)`, `i, (k, v)`,
     * `first, *rest`, or `x,` (a one-item unpacking). Items parse at
     * [postfix] level, so the `in` that ends the list is never read as the
     * membership operator; a parenthesized or bracketed group is an ordinary
     * display, which [asTarget] then accepts as a nested target.
     */
    private fun forTargets(): Node {
        val items = ArrayList<Node>()
        var trailingComma = false
        while (true) {
            val t = peek()
            items.add(
                if (t.type == TokenType.STAR) {
                    next()
                    Starred(postfix(), t.pos)
                } else postfix()
            )
            if (peek().type != TokenType.COMMA) break
            next()
            if (peek().type == TokenType.IN) {
                trailingComma = true
                break
            }
        }
        return asTarget(if (items.size == 1 && !trailingComma) items[0] else TupleLit(items))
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
        // CPython's message when the header ends without its colon.
        if (peek().type == TokenType.NEWLINE && peek().type != TokenType.COLON)
            throw SyntaxError("expected ':'", peek().pos)
        expect(TokenType.COLON)
        if (peek().type != TokenType.NEWLINE) {
            // Inline suite: simple statements only.
            val t = peek().type
            if (t == TokenType.IF || t == TokenType.WHILE || t == TokenType.FOR ||
                t == TokenType.TRY || t == TokenType.WITH)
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
            TokenType.RETURN -> {
                val t = next()
                if (funcDepth == 0) throw SyntaxError("'return' outside function", t.pos)
                // assignRhs, not testlist: `return when score:` is natural Boa,
                // so return-position accepts a when-expression like an assignment RHS.
                if (atYield()) throw SyntaxError(YIELD_HERE, peek().pos)
                val value = if (peek().type in EXPR_START || peek().type == TokenType.STAR) assignRhs() else null
                return Return(value, t.pos)
            }
            TokenType.GLOBAL -> {
                val t = next()
                return GlobalDecl(nameList(), t.pos)
            }
            TokenType.NONLOCAL -> {
                val t = next()
                if (funcDepth == 0) throw SyntaxError(
                    "nonlocal declaration not allowed at module level", t.pos
                )
                return NonlocalDecl(nameList(), t.pos)
            }
            TokenType.CONTINUE -> {
                val t = next()
                if (loopDepth == 0) throw SyntaxError("'continue' not properly in loop", t.pos)
                return ContinueStmt(t.pos)
            }
            TokenType.YIELD -> return ExprStmt(yieldExpr())
            TokenType.DEL -> return delStmt()
            TokenType.RAISE -> return raiseStmt()
            TokenType.IMPORT -> return importStmt()
            TokenType.FROM -> return fromStmt()
            TokenType.ASSERT -> return assertStmt()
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
                // `x: int`, and `self.count: int = 0` / `grid[0]: str = ""`,
                // which assign without declaring anything.
                val target = when (first) {
                    is Name, is Attribute, is Subscript -> first
                    is TupleLit -> throw SyntaxError("only single target (not tuple) can be annotated", t.pos)
                    is ListLit -> throw SyntaxError("only single target (not list) can be annotated", t.pos)
                    else -> throw SyntaxError("illegal target for annotation", t.pos)
                }
                next()
                val annotation = annotationExpr()
                val value = if (peek().type == TokenType.ASSIGN) {
                    next()
                    if (atYield()) throw SyntaxError(YIELD_HERE, peek().pos)
                    assignRhs()
                } else null
                AnnAssign(target, annotation, value)
            }
            AUG_OPS.containsKey(t.type) -> {
                next()
                if (atYield()) throw SyntaxError(YIELD_HERE, peek().pos)
                AugAssign(asTarget(first), AUG_OPS[t.type]!!, assignRhs(), t.pos)
            }
            else -> ExprStmt(noBareStar(first))
        }
    }

    /**
     * Validates an assignment target, returning it unchanged.
     *
     * Sequence targets enable unpacking: `a, b = 0, 1` and the swap idiom
     * `a, b = b, a + b`, plus the bracketed and nested forms `[a, b] = pair`
     * and `a, (b, c) = 1, (2, 3)`. Both sequence kinds are checked
     * recursively, so an invalid element is rejected here at parse time
     * rather than part-way through binding at runtime.
     *
     * One item of a sequence target may be starred (`first, *rest = xs`,
     * `*init, last = xs`): it collects what the other items leave, as a
     * list. CPython's three errors are raised here: a second starred item,
     * a starred target outside a sequence (`*a = xs`), and a starred
     * expression anywhere else ([noBareStar]).
     */
    private fun asTarget(node: Node): Node = when (node) {
        is Name, is Subscript, is Attribute -> node
        is TupleLit -> { sequenceTargets(node.items); node }
        is ListLit -> { sequenceTargets(node.items); node }
        is Starred -> throw SyntaxError("starred assignment target must be in a list or tuple", node.pos)
        is Literal -> throw SyntaxError("cannot assign to literal", -1)
        else -> throw SyntaxError("cannot assign to expression here. Maybe you meant '==' instead of '='?", -1)
    }

    /** The items of a sequence target: each one a target, at most one of them starred. */
    private fun sequenceTargets(items: List<Node>) {
        var starred = false
        for (item in items) {
            if (item is Starred) {
                if (starred) throw SyntaxError("multiple starred expressions in assignment", item.pos)
                starred = true
                asTarget(item.value)
            } else asTarget(item)
        }
    }

    /**
     * `star_expr (',' star_expr)* [',']`: 2+ items (or a trailing comma)
     * build a tuple, and any item may be `*iterable` (`x = *a, 1`). A lone
     * `*x` with no comma comes back bare: as an assignment target [asTarget]
     * reports it, anywhere else the caller rejects it with [noBareStar].
     */
    private fun testlist(): Node = testlistFrom(starExpr())

    /**
     * [testlist] after its first item, [first], has been parsed. Inside
     * parentheses ([named]) the items may be assignment expressions too.
     */
    private fun testlistFrom(first: Node, named: Boolean = false): Node {
        if (peek().type != TokenType.COMMA) return first
        val items = arrayListOf(first)
        while (peek().type == TokenType.COMMA) {
            next()
            if (!startsExpression(peek().type) && peek().type != TokenType.STAR) break // trailing comma
            items.add(if (named) starNamedExpr() else starExpr())
        }
        return TupleLit(items)
    }

    /** An item of a tuple, list or set display: `'*' bitor` (unpacked in place) or an expression. */
    private fun starExpr(): Node {
        val t = peek()
        if (t.type != TokenType.STAR) return ternary()
        next()
        return Starred(bitor(), t.pos)
    }

    /** An item of a bracketed display, which may also be an assignment expression (`[y := f(x), y ** 2]`). */
    private fun starNamedExpr(): Node {
        val t = peek()
        if (t.type != TokenType.STAR) return namedExpr()
        next()
        return Starred(bitor(), t.pos)
    }

    /**
     * `NAME ':=' expression` (PEP 572) or an expression, where CPython takes
     * a named expression: `if`/`elif`/`while` conditions, bracketed and
     * parenthesized items, call arguments, subscripts. A target that is not
     * a plain name is CPython's SyntaxError naming what it is.
     */
    private fun namedExpr(): Node {
        if (peek().type == TokenType.NAME && peekAhead(1).type == TokenType.COLONEQ) {
            val nameTok = next()
            next() // ':='
            val value = ternary()
            val name = nameTok.value as String
            walrusLog.add(name)
            return NamedExpr(Name(name, nameTok.pos), value, nameTok.pos)
        }
        val e = ternary()
        if (peek().type == TokenType.COLONEQ) throw SyntaxError(
            "cannot use assignment expressions with " + when (e) {
                is Subscript -> "subscript"
                is Attribute -> "attribute"
                is TupleLit -> "tuple"
                is ListLit -> "list"
                is Literal -> "literal"
                is Call -> "function call"
                else -> "expression"
            }, peek().pos
        )
        return e
    }

    /** The names assignment expressions logged since [mark], removed from the log (a scope takes them). */
    private fun takeWalrus(mark: Int): List<String> {
        val view = walrusLog.subList(mark, walrusLog.size)
        val names = ArrayList(view)
        view.clear()
        return names
    }

    /**
     * Rejects a lone `*x` where a value is needed (`x = *a`, a bare `*a`
     * statement, `for v in *a:`), with CPython's message. Inside a display
     * or a call the same expression is fine, and as a target it unpacks.
     */
    private fun noBareStar(node: Node, message: String = "can't use starred expression here"): Node {
        if (node is Starred) throw SyntaxError(message, node.pos)
        return node
    }

    // ── expressions ─────────────────────────────────────────────────────────

    /** Parses a complete expression and requires EOF (public, for `Evaluator.eval`). */
    fun parseExpr(): Node {
        val node = noBareStar(testlist())
        if (peek().type == TokenType.NEWLINE) next()
        expect(TokenType.EOF)
        return node
    }

    private fun ternary(): Node {
        if (peek().type == TokenType.LAMBDA) return lambdaExpr()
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
        val first = asExpr()
        val ops = ArrayList<CmpOp>()
        val comparators = ArrayList<Node>()
        while (true) {
            val op = cmpOpOrNull() ?: break
            ops.add(op)
            comparators.add(asExpr())
        }
        return if (ops.isEmpty()) first else Compare(first, ops, comparators)
    }

    /**
     * Unit conversion `x as cm` — a Boa extension gated by KI_SYNTAX, as in
     * KS: below arithmetic and ranges, above comparisons, so
     * `10cm + 4mm as mm` converts the sum and `a as cm < b` compares the
     * converted value. Left-associative (`t as °C as K`). The target is a
     * unit symbol, never an expression: `q as m` is metres even when a
     * variable named `m` exists (use `q.to(name)` for a target held in a
     * variable). Without KI_SYNTAX, `as` here is rejected exactly like
     * CPython (`x as y` → `SyntaxError: invalid syntax`).
     */
    private fun asExpr(): Node {
        var node = rangeExpr()
        while (unitAs && peek().type == TokenType.AS) {
            val t = next()
            if (!kiSyntax) throw SyntaxError("invalid syntax", t.pos)
            val target = next()
            val symbol = when (target.type) {
                TokenType.NAME, TokenType.UNIT -> target.value as String
                else -> throw SyntaxError("invalid syntax", target.pos)
            }
            node = Convert(node, symbol, t.pos)
        }
        return node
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
        var node = plusMinus()
        while (peek().type in MUL_OPS || peek().type == TokenType.COMBINE) {
            val op = next()
            // ⚭ (KS's quantity product) is a Boa extension; CPython has no such character.
            if (op.type == TokenType.COMBINE && !kiSyntax) throw SyntaxError("invalid syntax", op.pos)
            node = BinOp(op.type, node, plusMinus(), op.pos)
        }
        return node
    }

    /**
     * A measure `value ± uncertainty` — a Boa extension gated by KI_SYNTAX,
     * placed as KS places it: tighter than `*` and `/` (`2 * 5±1` is
     * `2 * (5±1)`, so a measure written as a literal reads as one value) and
     * looser than unary minus (`-5±1` is `(-5)±1`). Non-associative: a
     * measure has one uncertainty.
     */
    private fun plusMinus(): Node {
        val left = unary()
        if (peek().type != TokenType.PLUSMINUS) return left
        val t = next()
        if (!kiSyntax) throw SyntaxError("invalid syntax", t.pos)
        val node = BinOp(TokenType.PLUSMINUS, left, unary(), t.pos)
        if (peek().type == TokenType.PLUSMINUS) throw SyntaxError(
            "a measure has one uncertainty: write (a ± b) ± c to combine two", peek().pos
        )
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

    /**
     * Call arguments after a consumed `(`: positional, `*iterable`,
     * `name=value`, `**mapping` — parsed up to but not consuming the closing
     * `)`. Extracted from [postfix]'s call branch, byte-identical in logic,
     * so `classDef`'s base list and every call site share one grammar and
     * one set of ordering errors.
     */
    private fun callArguments(): Pair<List<Node>, List<Keyword>> {
        val args = ArrayList<Node>()
        val keywords = ArrayList<Keyword>()
        var sawKeyword = false
        var sawDstarUnpack = false
        if (peek().type != TokenType.RPAREN) {
            while (true) {
                when {
                    peek().type == TokenType.STAR -> {
                        val st = next()
                        if (sawDstarUnpack) throw SyntaxError(
                            "iterable argument unpacking follows " +
                                    "keyword argument unpacking", st.pos
                        )
                        args.add(Starred(ternary(), st.pos))
                    }
                    peek().type == TokenType.DSTAR -> {
                        next()
                        sawKeyword = true
                        sawDstarUnpack = true
                        keywords.add(Keyword(null, ternary()))
                    }
                    peek().type == TokenType.NAME &&
                            tokens[pos + 1].type == TokenType.ASSIGN -> {
                        val nameTok = next()
                        next() // '='
                        val nm = nameTok.value as String
                        if (keywords.any { it.name == nm }) throw SyntaxError(
                            "keyword argument repeated: $nm", nameTok.pos
                        )
                        sawKeyword = true
                        keywords.add(Keyword(nm, ternary()))
                    }
                    else -> {
                        if (sawKeyword) throw SyntaxError(
                            if (sawDstarUnpack)
                                "positional argument follows " +
                                        "keyword argument unpacking"
                            else "positional argument follows keyword argument",
                            peek().pos
                        )
                        val mark = walrusLog.size
                        val arg = namedExpr()
                        if (peek().type == TokenType.FOR) {
                            // `sum(x * x for x in xs)`: a generator expression
                            // needs no parentheses of its own as a call's only argument.
                            val gen = comprehension("<genexpr>", arg, null, null, peek().pos, mark)
                            if (args.isNotEmpty() || keywords.isNotEmpty() || peek().type != TokenType.RPAREN)
                                throw SyntaxError("Generator expression must be parenthesized", peek().pos)
                            args.add(gen)
                            break
                        }
                        args.add(arg)
                    }
                }
                if (peek().type != TokenType.COMMA) break
                next()
                if (peek().type == TokenType.RPAREN) break
            }
        }
        return Pair(args, keywords)
    }

    private fun postfix(): Node {
        var node = atom()
        while (true) {
            val t = peek()
            node = when (t.type) {
                TokenType.LPAREN -> {
                    next()
                    val (args, keywords) = withUnitAs(true) { callArguments() }
                    expect(TokenType.RPAREN)
                    Call(node, args, t.pos, keywords)
                }
                TokenType.LBRACKET -> {
                    next()
                    val index = withUnitAs(true) { subscriptIndex(t.pos) }
                    expect(TokenType.RBRACKET)
                    Subscript(node, index, t.pos)
                }
                TokenType.DOT -> {
                    next()
                    val nameTok = expect(TokenType.NAME)
                    Attribute(node, nameTok.value as String, t.pos)
                }
                else -> return node
            }
        }
    }

    /** Parses `expr`, `lo:hi`, `lo:hi:step` (all parts optional) inside `[ ]`. */
    private fun subscriptIndex(pos: Int): Node {
        var lower: Node? = null
        if (peek().type != TokenType.COLON) {
            lower = if (peek().type == TokenType.STAR) starExpr() else namedExpr()
            // `d[1, 2]`, `grid[row, col]`: several items index with a tuple, as in CPython.
            if (peek().type == TokenType.COMMA) {
                val items = arrayListOf(lower)
                while (peek().type == TokenType.COMMA) {
                    next()
                    if (peek().type == TokenType.RBRACKET) break
                    items.add(starExpr())
                }
                return TupleLit(items)
            }
            if (lower is Starred) return TupleLit(listOf(lower))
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

    // ── string literals and f-strings ───────────────────────────────────────

    /**
     * Adjacent string literals, joined as Python joins them when it
     * compiles: `"a" "b"` is `'ab'`, `"a" f"{x}"` is an f-string, and
     * `b"a" b"b"` is bytes. Bytes join only with bytes. Literals on lines
     * inside brackets are adjacent too, which is how Python writes a long
     * string across lines.
     */
    private fun strings(): Node {
        val nodes = ArrayList<Node>()
        var bytes: java.io.ByteArrayOutputStream? = null
        var sawStr = false
        while (peek().type == TokenType.STRING || peek().type == TokenType.FSTRING || peek().type == TokenType.BYTES) {
            val tok = next()
            if (tok.type == TokenType.BYTES) {
                if (sawStr) throw SyntaxError("cannot mix bytes and nonbytes literals", tok.pos)
                val out = bytes ?: java.io.ByteArrayOutputStream().also { bytes = it }
                out.write(tok.value as ByteArray)
            } else {
                if (bytes != null) throw SyntaxError("cannot mix bytes and nonbytes literals", tok.pos)
                sawStr = true
                if (tok.type == TokenType.STRING) nodes.add(Literal(tok.value as String))
                else fStringNodes((tok.value as FStringTemplate).parts, nodes)
            }
        }
        val joinedBytes = bytes
        if (joinedBytes != null) return Literal(BoaBytes(joinedBytes.toByteArray()))
        return joined(nodes)
    }

    /** [nodes] joined into one string node: neighbouring text merged, plain text left a [Literal]. */
    private fun joined(nodes: List<Node>): Node {
        val merged = ArrayList<Node>()
        for (node in nodes) {
            val last = merged.lastOrNull()
            if (node is Literal && last is Literal) merged[merged.size - 1] = Literal(last.value as String + node.value as String)
            else merged.add(node)
        }
        return when {
            merged.isEmpty() -> Literal("")
            merged.size == 1 && merged[0] is Literal -> merged[0]
            else -> JoinedStr(merged)
        }
    }

    /**
     * An f-string's parts as nodes: its text as [Literal]s and each field as
     * a [FormatValue], after the echoed source of a `{x=}`. The lexer has
     * already read each field's expression as tokens
     * ([FStringField.tokens]), so a field holds any expression, quotes and
     * nested f-strings included, as in CPython 3.12.
     */
    private fun fStringNodes(parts: List<FStringPart>, out: MutableList<Node>) {
        for (part in parts) when (part) {
            is FStringText -> out.add(Literal(part.text))
            is FStringField -> {
                val expr = try {
                    Parser(part.tokens, kiSyntax).parseExpr()
                } catch (e: SyntaxError) {
                    if (e.detail.startsWith("f-string")) throw e
                    throw SyntaxError("f-string: ${e.detail}", e.pos)
                }
                part.debugText?.let { out.add(Literal(it)) }
                // `{x=}` shows the repr unless a conversion or a spec is given, as CPython does.
                val conversion = part.conversion ?: if (part.debugText != null && part.spec == null) 'r' else null
                val spec = part.spec?.let { specParts -> joined(ArrayList<Node>().also { fStringNodes(specParts, it) }) }
                out.add(FormatValue(expr, conversion, spec, part.open))
            }
        }
    }

    private fun atom(): Node {
        val tok = peek()
        return when (tok.type) {
            TokenType.INT, TokenType.FLOAT -> {
                next()
                Literal(tok.value)
            }
            TokenType.STRING, TokenType.FSTRING, TokenType.BYTES -> strings()
            TokenType.QUANTITY -> {
                // `23cm`, `$8.02`: a Boa extension. CPython rejects every such
                // literal (`invalid decimal literal` / `invalid syntax`).
                if (!kiSyntax) throw SyntaxError("invalid syntax", tok.pos)
                next()
                Literal(tok.value)
            }
            TokenType.BAG_LITERAL -> {
                // `.dna("ATG")`: a type bag literal, read by its bag when evaluated.
                if (!kiSyntax) throw SyntaxError("invalid syntax", tok.pos)
                next()
                BagLiteral(tok.value as String, tok.pos)
            }
            TokenType.LANG_BLOCK -> {
                if (!kiSyntax) throw SyntaxError("invalid syntax", tok.pos)
                next()
                langBlock(tok.value as LangBlockText, tok.pos)
            }
            TokenType.TRUE -> { next(); Literal(true) }
            TokenType.FALSE -> { next(); Literal(false) }
            TokenType.NONE -> { next(); Literal(null) }
            TokenType.ELLIPSIS -> { next(); Literal(BoaEllipsis) }
            TokenType.NAME -> {
                next()
                Name(tok.value as String, tok.pos)
            }
            TokenType.LPAREN -> withUnitAs(true) {
                next()
                if (peek().type == TokenType.RPAREN) {
                    next()
                    return TupleLit(emptyList())
                }
                if (peek().type == TokenType.YIELD) throw SyntaxError(YIELD_HERE, peek().pos)
                val mark = walrusLog.size
                val first = starNamedExpr()
                if (peek().type == TokenType.FOR)
                    return comprehension("<genexpr>", noComprehensionStar(first), null, TokenType.RPAREN, tok.pos, mark)
                val inner = noBareStar(testlistFrom(first, named = true), "cannot use starred expression here")
                expect(TokenType.RPAREN)
                inner
            }
            TokenType.YIELD -> throw SyntaxError(YIELD_HERE, tok.pos)
            TokenType.LBRACKET -> withUnitAs(true) {
                next()
                if (peek().type == TokenType.RBRACKET) {
                    next()
                    return ListLit(emptyList())
                }
                val mark = walrusLog.size
                val first = starNamedExpr()
                if (peek().type == TokenType.FOR)
                    return comprehension("<listcomp>", noComprehensionStar(first), null, TokenType.RBRACKET, tok.pos, mark)
                val items = itemList(TokenType.RBRACKET, first)
                expect(TokenType.RBRACKET)
                ListLit(items)
            }
            TokenType.LBRACE -> withUnitAs(true) {
                next()
                braceDisplay(tok.pos)
            }
            TokenType.EOF -> throw SyntaxError("unexpected EOF while parsing", tok.pos)
            else -> throw SyntaxError("invalid syntax", tok.pos)
        }
    }

    /**
     * `{}` (dict), `{a, b}` (set), `{k: v, ...}` (dict), or a set/dict
     * comprehension. Opening brace consumed; [pos] is its offset.
     */
    private fun braceDisplay(pos: Int): Node {
        if (peek().type == TokenType.RBRACE) {
            next()
            return DictLit(emptyList(), emptyList())
        }
        if (peek().type == TokenType.DSTAR) return dictDisplay(null, null)
        val mark = walrusLog.size
        val first = starNamedExpr()
        return if (first !is Starred && first !is NamedExpr && peek().type == TokenType.COLON) {
            next()
            val firstValue = ternary()
            if (peek().type == TokenType.FOR)
                return comprehension("<dictcomp>", first, firstValue, TokenType.RBRACE, pos, mark)
            dictDisplay(first, firstValue)
        } else {
            if (peek().type == TokenType.FOR)
                return comprehension("<setcomp>", noComprehensionStar(first), null, TokenType.RBRACE, pos, mark)
            val items = arrayListOf(first)
            while (peek().type == TokenType.COMMA) {
                next()
                if (peek().type == TokenType.RBRACE) break
                items.add(starNamedExpr())
            }
            expect(TokenType.RBRACE)
            SetLit(items)
        }
    }

    /**
     * The entries of a dict display through its closing brace, after the
     * first `key: value` when [firstValue] is given, else from a leading
     * `**mapping`. A `**mapping` entry is a null key with the mapping as its
     * value ([DictLit]); entries are evaluated and merged left to right, so
     * a later key wins, as in CPython.
     */
    private fun dictDisplay(firstKey: Node?, firstValue: Node?): Node {
        val keys = ArrayList<Node?>()
        val values = ArrayList<Node>()
        fun entry() {
            if (peek().type == TokenType.DSTAR) {
                next()
                keys.add(null)
                values.add(bitor())
                if (peek().type == TokenType.FOR)
                    throw SyntaxError("dict unpacking cannot be used in dict comprehension", peek().pos)
            } else {
                keys.add(ternary())
                expect(TokenType.COLON)
                values.add(ternary())
            }
        }
        if (firstValue != null) {
            keys.add(firstKey)
            values.add(firstValue)
        } else entry()
        while (peek().type == TokenType.COMMA) {
            next()
            if (peek().type == TokenType.RBRACE) break
            entry()
        }
        expect(TokenType.RBRACE)
        return DictLit(keys, values)
    }

    /** A comprehension's element may not be `*x` (CPython's message). */
    private fun noComprehensionStar(elem: Node): Node =
        noBareStar(elem, "iterable unpacking cannot be used in comprehension")

    /**
     * A comprehension — `[x * 2 for x in xs if x > 0]`, `{c for c in s}`,
     * `{k: v for k in keys}` — entered with the element expression(s) already
     * parsed and the current token at `for`. [elemValue] is non-null exactly
     * for dict comprehensions. Consumes through [closer].
     *
     * ## Desugared, not interpreted
     *
     * The comprehension compiles to an immediately-invoked hidden function —
     * CPython's own model: its comprehensions run in a synthesized code
     * object named `<listcomp>`/`<setcomp>`/`<dictcomp>` with the outermost
     * iterable passed in as the argument `.0`. Reusing the [Lambda] carrier
     * (whose called form the evaluator already supports) means no new node
     * reaches the interpreter, and the semantics users can probe come out
     * CPython-exact for free:
     *
     *  - the iteration variable does not leak — comprehension scope is
     *    function scope (contrast the `for` *statement*, where the variable
     *    persists after the loop);
     *  - the *outermost* iterable is evaluated eagerly in the enclosing
     *    scope — it is the call's argument — while inner iterables and every
     *    condition evaluate inside the comprehension, per pass;
     *  - enclosing names resolve through the ordinary closure chain, and the
     *    recursion limit covers the hidden call like any other.
     *
     * The hidden names (`<acc>`, `<iter>`, `<key>`, `<value>`) cannot be
     * minted by source — `<` never starts an identifier — so they can never
     * collide with or shadow user names.
     *
     * A dict comprehension evaluates key first, then value (CPython's
     * `MAP_ADD` order), which a direct `acc[k] = v` desugar would reverse —
     * an assignment evaluates its right side first — hence the two hidden
     * temporaries staging the pair before the store.
     *
     * The clause grammar is CPython's: iterables and conditions parse at
     * [or] level, so a bare conditional expression or lambda in either
     * position needs parentheses. A clause's target is anything a `for`
     * statement takes ([forTargets]): `[v for k, v in pairs]`,
     * `[x for i, (x, y) in enumerate(points)]`.
     */
    private fun comprehension(
        name: String,
        elem: Node,
        elemValue: Node?,
        closer: TokenType?,
        pos: Int,
        walrusMark: Int
    ): Node {
        class ForClause(val target: Node, val iterable: Node)

        val clauses = ArrayList<Any>() // ForClause | Node (an `if` condition)
        val localNames = HashSet<String>()
        while (true) {
            when (peek().type) {
                TokenType.FOR -> {
                    next()
                    val target = forTargets()
                    expect(TokenType.IN)
                    clauses.add(ForClause(target, or()))
                    targetNames(target, localNames)
                }
                TokenType.IF -> {
                    next()
                    clauses.add(or())
                }
                else -> break
            }
        }
        if (closer != null) expect(closer)

        // PEP 572: an assignment expression in a comprehension binds in the
        // scope around it, so the hidden function declares the name nonlocal
        // (in a def) or global (at module level); the names stay in the log
        // for that scope to take as its own.
        val walrus = LinkedHashSet(walrusLog.subList(walrusMark, walrusLog.size))
        if (walrus.isNotEmpty() && inClassBody && funcDepth == 0) throw SyntaxError(
            "assignment expression within a comprehension cannot be used in a class body", pos
        )
        for (w in walrus) if (w in localNames) throw SyntaxError(
            "assignment expression cannot rebind comprehension iteration variable '$w'", pos
        )
        val walrusGlobals: Set<String> = if (funcDepth == 0) walrus else emptySet()
        val walrusNonlocals: Set<String> = if (funcDepth > 0) walrus else emptySet()

        val iter = "<iter>"
        localNames.add(iter)
        if (name == "<genexpr>") return generatorExpression(elem, clauses.map { c ->
            if (c is ForClause) Pair(c.target, c.iterable) else Pair(null, c as Node)
        }, localNames, walrusGlobals, walrusNonlocals, pos)

        val acc = "<acc>"
        localNames.add(acc)

        // The element statements — the innermost loop body.
        var body: List<Stmt> = if (elemValue == null) {
            val method = if (name == "<setcomp>") "add" else "append"
            listOf(ExprStmt(Call(Attribute(Name(acc, pos), method, pos), listOf(elem), pos)))
        } else {
            val key = "<key>"
            val value = "<value>"
            localNames.add(key)
            localNames.add(value)
            listOf(
                Assign(listOf(Name(key, pos)), elem),
                Assign(listOf(Name(value, pos)), elemValue),
                Assign(listOf(Subscript(Name(acc, pos), Name(key, pos), pos)), Name(value, pos))
            )
        }

        // Wrap in the clause chain, innermost-out. The first clause is
        // necessarily a ForClause (the entry token was `for`); its iterable
        // becomes the hidden parameter — the real expression travels outside
        // as the call argument.
        for (i in clauses.indices.reversed()) {
            val c = clauses[i]
            body = if (c is ForClause) {
                val iterable = if (i == 0) Name(iter, pos) else c.iterable
                listOf(For(c.target, iterable, body, emptyList()))
            } else {
                listOf(If(c as Node, body, emptyList()))
            }
        }

        val init = Assign(
            listOf(Name(acc, pos)),
            when (name) {
                "<dictcomp>" -> DictLit(emptyList(), emptyList())
                "<setcomp>" -> SetLit(emptyList())
                else -> ListLit(emptyList())
            }
        )
        val def = FunctionDef(
            name,
            listOf(Param(iter, null, null, ParamKind.POSITIONAL)),
            null,
            listOf(init) + body + listOf(Return(Name(acc, pos), pos)),
            localNames, walrusGlobals, walrusNonlocals, pos
        )
        return Call(Lambda(def), listOf((clauses[0] as ForClause).iterable), pos)
    }

    /**
     * A generator expression, `(x * x for x in xs if x > 0)`, compiled as
     * CPython compiles it: a hidden generator function `<genexpr>` whose body
     * is the clauses' loops and conditions around `yield elem`, called at
     * once with `iter()` of the outermost iterable. So that iterable is
     * evaluated, and found iterable, where the expression is written, while
     * everything else runs lazily, one value per request, in the generator's
     * own scope ([BoaGenerator]). [clauses] are (target, iterable) for a `for`
     * clause and (null, condition) for an `if`.
     */
    private fun generatorExpression(
        elem: Node,
        clauses: List<Pair<Node?, Node>>,
        localNames: Set<String>,
        walrusGlobals: Set<String>,
        walrusNonlocals: Set<String>,
        pos: Int
    ): Node {
        val iter = "<iter>"
        var body: List<Stmt> = listOf(ExprStmt(Yield(elem, false, pos)))
        for (i in clauses.indices.reversed()) {
            val (target, node) = clauses[i]
            body = if (target != null) {
                val iterable = if (i == 0) Name(iter, pos) else node
                listOf(For(target, iterable, body, emptyList()))
            } else listOf(If(node, body, emptyList()))
        }
        val def = FunctionDef(
            "<genexpr>",
            listOf(Param(iter, null, null, ParamKind.POSITIONAL)),
            null, body, localNames, walrusGlobals, walrusNonlocals, pos, isGenerator = true
        )
        val outermost = Call(Literal(Builtins.ITER), listOf(clauses[0].second), pos)
        return Call(Lambda(def), listOf(outermost), pos)
    }

    /**
     * A `lang` block's node: each interpolation's expression parsed as Boa,
     * once per key, with a SyntaxError pointing into the block.
     */
    private fun langBlock(block: LangBlockText, pos: Int): Node {
        val values = LinkedHashMap<String, Node>()
        for (ip in block.interpolations) {
            if (ip.key in values) continue
            values[ip.key] = try {
                Parser(Lexer(ip.expression).tokenize(), kiSyntax).parseExpr()
            } catch (e: SyntaxError) {
                throw SyntaxError(e.detail, ip.expressionStart + maxOf(e.pos, 0))
            }
        }
        return LangBlock(block.language, block.text, block.textStart, values.toList(), pos)
    }

    private fun itemList(closer: TokenType, first: Node? = null): List<Node> {
        val items = ArrayList<Node>()
        if (first != null) items.add(first)
        else {
            if (peek().type == closer) return items
            items.add(starNamedExpr())
        }
        while (peek().type == TokenType.COMMA) {
            next()
            if (peek().type == closer) break
            items.add(starNamedExpr())
        }
        return items
    }

    private fun startsExpression(t: TokenType): Boolean = when (t) {
        TokenType.INT, TokenType.FLOAT, TokenType.STRING, TokenType.FSTRING, TokenType.QUANTITY,
        TokenType.BAG_LITERAL, TokenType.LANG_BLOCK, TokenType.BYTES, TokenType.NAME,
        TokenType.TRUE, TokenType.FALSE, TokenType.NONE, TokenType.ELLIPSIS, TokenType.NOT,
        TokenType.PLUS, TokenType.MINUS, TokenType.TILDE, TokenType.LAMBDA,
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

    /**
     * An assignment RHS: a when-expression (Boa extension), a `yield`
     * (`got = yield x`, also written `got = (yield x)`), or a testlist.
     */
    private fun assignRhs(): Node =
        if (atWhenKeyword()) {
            val e = whenExpr()
            rhsBlockClosed = true
            e
        } else if (peek().type == TokenType.YIELD) {
            yieldExpr()
        } else if (peek().type == TokenType.LPAREN && peekAhead(1).type == TokenType.YIELD) {
            next()
            val y = yieldExpr()
            expect(TokenType.RPAREN)
            val t = peek().type
            if (t != TokenType.NEWLINE && t != TokenType.SEMI && t != TokenType.EOF)
                throw SyntaxError(YIELD_HERE, peek().pos)
            y
        } else noBareStar(testlist())

    /**
     * `del target (',' target)* [',']`. Targets are what an assignment takes
     * (names, subscripts and slices, attributes, and tuples or lists of
     * them), checked here with CPython's messages for anything else.
     */
    private fun delStmt(): Stmt {
        val kw = next() // 'del'
        val targets = ArrayList<Node>()
        while (true) {
            targets.add(asDelTarget(if (peek().type == TokenType.STAR) starExpr() else bitor()))
            if (peek().type != TokenType.COMMA) break
            next()
            val t = peek().type
            if (t == TokenType.NEWLINE || t == TokenType.SEMI || t == TokenType.EOF) break
        }
        return Delete(targets, kw.pos)
    }

    /** A `del` target, with CPython's SyntaxError for what cannot be deleted. */
    private fun asDelTarget(node: Node): Node = when (node) {
        is Name, is Subscript, is Attribute -> node
        is TupleLit -> { node.items.forEach { asDelTarget(it) }; node }
        is ListLit -> { node.items.forEach { asDelTarget(it) }; node }
        is Starred -> throw SyntaxError("cannot delete starred", node.pos)
        is Literal -> throw SyntaxError("cannot delete literal", -1)
        is Call -> throw SyntaxError("cannot delete function call", node.pos)
        else -> throw SyntaxError("cannot delete expression", -1)
    }

    /** Whether a `yield` (bare or parenthesized) starts here. */
    private fun atYield(): Boolean = peek().type == TokenType.YIELD ||
            (peek().type == TokenType.LPAREN && peekAhead(1).type == TokenType.YIELD)

    /**
     * `yield [testlist]` or `yield from expr`, where the parser takes one: a
     * statement, or an assignment's whole value. It makes the enclosing
     * function a generator ([yieldSeen]).
     */
    private fun yieldExpr(): Yield {
        val kw = next() // 'yield'
        if (funcDepth == 0) throw SyntaxError("'yield' outside function", kw.pos)
        if (whenExprDepth > 0) throw SyntaxError(
            "Boa can't pause at a 'yield' inside a when expression; use a when statement", kw.pos
        )
        yieldSeen = true
        if (peek().type == TokenType.FROM) {
            next()
            return Yield(noBareStar(ternary()), true, kw.pos)
        }
        val t = peek().type
        val value = if (startsExpression(t) || t == TokenType.STAR) noBareStar(testlist()) else null
        return Yield(value, false, kw.pos)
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