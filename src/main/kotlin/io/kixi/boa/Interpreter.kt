package io.kixi.boa

import io.kixi.boa.expr.*

/**
 * A variable scope. Resolves names first against user bindings, then the
 * builtin namespaces (which the current [Capabilities] may narrow).
 */
class Environment(private val owner: Interpreter) {

    private val vars = LinkedHashMap<String, Any?>()

    /** Enforced annotations (`x: int = ...`) — full Boa mode only. */
    private val declared = HashMap<String, BoaType>()

    fun lookup(name: String, pos: Int): Any? {
        if (vars.containsKey(name)) return vars[name]
        Builtins.python[name]?.let { return it }
        if (owner.capabilities.has(BoaFeature.KI_TYPES))
            Builtins.ki[name]?.let { return it }
        throw NameError("name '$name' is not defined", pos)
    }

    fun contains(name: String): Boolean =
        vars.containsKey(name) || Builtins.python.containsKey(name) ||
            (owner.capabilities.has(BoaFeature.KI_TYPES) && Builtins.ki.containsKey(name))

    /** Plain assignment — re-checks any enforced annotation on [name]. */
    fun assign(name: String, value: Any?) {
        if (owner.capabilities.has(BoaFeature.TYPE_ENFORCEMENT)) {
            val t = declared[name]
            if (t != null && !t.matches(value)) {
                throw TypeError(
                    "cannot assign value of type '${Py.typeName(value)}' to variable '$name: ${t.name}'"
                )
            }
        }
        vars[name] = value
    }

    /** Annotated assignment `name: type [= value]`. */
    fun assignAnnotated(name: String, annotation: Any?, value: Any?, hasValue: Boolean) {
        if (!owner.capabilities.has(BoaFeature.TYPE_ENFORCEMENT)) {
            // Python semantics: annotation evaluated, not enforced, not recorded.
            if (hasValue) vars[name] = value
            return
        }
        val t = annotation as? BoaType
            ?: throw TypeError("annotations must be types, not '${Py.typeName(annotation)}'")
        declared[name] = t
        if (hasValue) {
            if (!t.matches(value)) {
                throw TypeError(
                    "cannot assign value of type '${Py.typeName(value)}' to variable '$name: ${t.name}'"
                )
            }
            vars[name] = value
        }
    }

    /** Kotlin interop: raw access to the binding map. */
    fun bindings(): Map<String, Any?> = vars

    fun setRaw(name: String, value: Any?) {
        vars[name] = value
    }

    fun getRaw(name: String): Any? = vars[name]
}

/**
 * A persistent Boa interpreter session: variables survive across lines, and
 * `# boa: ...` pragmas adjust the active [Capabilities] (see that class for
 * the pragma syntax).
 *
 * From Kotlin:
 * ```kotlin
 * val boa = Interpreter()
 * boa["radius"] = 3                       // Kotlin Int → Boa int
 * boa.exec("area = 3.14159 * radius ** 2")
 * val area = boa.getKotlin("area")        // Boa float → Kotlin Double
 * ```
 */
class Interpreter(var capabilities: Capabilities = Capabilities.FULL) {

    val globals = Environment(this)
    private val evaluator = Evaluator(globals).also { ev ->
        ev.bodyExecutor = { stmts, echo -> execStmts(stmts, echo) }
    }

    /**
     * Executes one physical line (which may hold several `;`-separated
     * statements or a pragma). Returns the repr of each expression statement
     * whose value is not None — i.e. exactly what a Python REPL would echo.
     */
    fun exec(src: String): List<String> {
        val out = ArrayList<String>()
        exec(src) { out.add(it) }
        return out
    }

    /**
     * Executes one chunk (a top-level statement with its block, a pragma line,
     * or `;`-separated simple statements), streaming each expression
     * statement's non-None repr to [echo] in execution order — the semantics
     * of CPython's interactive (`single`) compilation mode, where expression
     * statements echo even inside loop and branch bodies.
     */
    fun exec(src: String, echo: (String) -> Unit) {
        if (src.lines().all { it.isBlank() || it.trimStart().startsWith("#") }) {
            for (line in src.lines()) {
                Capabilities.parsePragma(line)?.let { capabilities = it }
            }
            return
        }
        execStmts(Parser.parseModule(src, capabilities.has(BoaFeature.KI_SYNTAX)), echo)
    }

    /** Executes a multi-line program as top-level chunks. Returns all REPL echoes. */
    fun execProgram(src: String): List<String> {
        val out = ArrayList<String>()
        for (chunk in Input.fileChunks(src.split("\n"))) exec(chunk) { out.add(it) }
        return out
    }

    /** Evaluates a single expression and returns its Boa value. */
    fun evalExpr(src: String): Any? = evaluator.eval(Parser.parse(src))

    private object BreakSignal : RuntimeException() {
        private fun readResolve(): Any = BreakSignal
        override fun fillInStackTrace(): Throwable = this
    }

    private object ContinueSignal : RuntimeException() {
        private fun readResolve(): Any = ContinueSignal
        override fun fillInStackTrace(): Throwable = this
    }

    private fun execStmts(stmts: List<Stmt>, echo: (String) -> Unit) {
        for (stmt in stmts) execStmt(stmt, echo)
    }

    private fun execStmt(stmt: Stmt, echo: (String) -> Unit) {
        when (stmt) {
        is ExprStmt -> {
            val value = evaluator.eval(stmt.expr)
            if (value != null) echo(Py.repr(value))
        }

        is If ->
            if (Py.truthy(evaluator.eval(stmt.condition))) execStmts(stmt.body, echo)
            else execStmts(stmt.orElse, echo)

        is While -> {
            var broke = false
            while (Py.truthy(evaluator.eval(stmt.condition))) {
                try {
                    execStmts(stmt.body, echo)
                } catch (e: BreakSignal) {
                    broke = true
                    break
                } catch (e: ContinueSignal) {
                    // next iteration
                }
            }
            if (!broke) execStmts(stmt.orElse, echo)
        }

        is For -> {
            val it = Py.iterator(evaluator.eval(stmt.iterable))
            var broke = false
            while (it.hasNext()) {
                globals.assign(stmt.target.id, it.next())
                try {
                    execStmts(stmt.body, echo)
                } catch (e: BreakSignal) {
                    broke = true
                    break
                } catch (e: ContinueSignal) {
                    // next iteration
                }
            }
            if (!broke) execStmts(stmt.orElse, echo)
        }

        is WhenStmt -> {
            val body = evaluator.selectWhenBody(
                stmt.subject != null,
                stmt.subject?.let { evaluator.eval(it) },
                stmt.branches,
                stmt.orElse
            )
            if (body != null) execStmts(body, echo)
        }

        is BreakStmt -> throw BreakSignal
        is ContinueStmt -> throw ContinueSignal
        is PassStmt -> {}

        else -> execSimple(stmt)
        }
    }

    private fun execSimple(stmt: Stmt) {
        when (stmt) {
        is Assign -> {
            val value = evaluator.eval(stmt.value)
            for (target in stmt.targets) assignTo(target, value)
        }
        is AnnAssign -> {
            val annotation = evaluator.eval(stmt.annotation)
            val hasValue = stmt.value != null
            val value = if (hasValue) evaluator.eval(stmt.value!!) else null
            globals.assignAnnotated(stmt.target.id, annotation, value, hasValue)
        }
        is AugAssign -> {
            val current = when (val t = stmt.target) {
                is Name -> globals.lookup(t.id, t.pos)
                is Subscript -> evaluator.evalSubscript(t)
                else -> throw SyntaxError("invalid augmented assignment target")
            }
            val result = augmented(stmt.op, current, evaluator.eval(stmt.value))
            assignTo(stmt.target, result)
        }
        else -> throw IllegalStateException("unknown statement $stmt")
        }
    }

    /**
     * Augmented assignment. Python dispatches to `__iadd__`/`__imul__` first,
     * which for lists mutates *in place* (observable through aliases) and, for
     * `+=`, accepts any iterable — unlike binary `+`, which requires a list.
     * All other type/operator combinations fall through to the binary op.
     */
    private fun augmented(op: TokenType, current: Any?, value: Any?): Any? {
        if (current is MutableList<*>) {
            @Suppress("UNCHECKED_CAST")
            val list = current as MutableList<Any?>
            when (op) {
                TokenType.PLUS -> {           // list += iterable → extend in place
                    val it = Py.iterator(value)
                    while (it.hasNext()) list.add(it.next())
                    return list
                }
                TokenType.STAR -> {           // list *= n → repeat in place
                    val n = Py.asBigInt(value) ?: return Ops.binary(op, current, value)
                    val times = n.toInt()
                    if (times <= 0) list.clear()
                    else {
                        val snapshot = ArrayList(list)
                        for (k in 1 until times) list.addAll(snapshot)
                    }
                    return list
                }
                else -> {}
            }
        }
        return Ops.binary(op, current, value)
    }

    private fun assignTo(target: Node, value: Any?) {
        when (target) {
            is Name -> globals.assign(target.id, value)
            is Subscript -> {
                val container = evaluator.eval(target.target)
                val index = evaluator.evalIndex(target.index)
                Ops.setItem(container, index, value)
            }
            else -> throw SyntaxError("cannot assign to expression")
        }
    }

    // ── Kotlin interop ──────────────────────────────────────────────────────

    /** Sets a variable from Kotlin; the value is converted with [Interop.toBoa]. */
    operator fun set(name: String, value: Any?) {
        globals.setRaw(name, Interop.toBoa(value))
    }

    /** Gets a variable's raw Boa value (BigInteger, Double, BoaTuple, ...). */
    operator fun get(name: String): Any? = globals.getRaw(name)

    /** Gets a variable converted to idiomatic Kotlin ([Interop.toKotlin]). */
    fun getKotlin(name: String): Any? = Interop.toKotlin(globals.getRaw(name))
}
