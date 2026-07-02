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
    private val evaluator = Evaluator(globals)

    /**
     * Executes one physical line (which may hold several `;`-separated
     * statements or a pragma). Returns the repr of each expression statement
     * whose value is not None — i.e. exactly what a Python REPL would echo.
     */
    fun exec(line: String): List<String> {
        Capabilities.parsePragma(line)?.let {
            capabilities = it
            return emptyList()
        }
        val out = ArrayList<String>()
        for (stmt in Parser.parseLine(line)) {
            val value = execStmt(stmt)
            if (stmt is ExprStmt && value != null) out.add(Py.repr(value))
        }
        return out
    }

    /** Executes a multi-line program, line by line. Returns all REPL echoes. */
    fun execProgram(src: String): List<String> {
        val out = ArrayList<String>()
        for (line in src.split("\n")) {
            if (line.isBlank()) continue
            out.addAll(exec(line))
        }
        return out
    }

    /** Evaluates a single expression and returns its Boa value. */
    fun evalExpr(src: String): Any? = evaluator.eval(Parser.parse(src))

    private fun execStmt(stmt: Stmt): Any? = when (stmt) {
        is ExprStmt -> evaluator.eval(stmt.expr)
        is Assign -> {
            val value = evaluator.eval(stmt.value)
            for (target in stmt.targets) assignTo(target, value)
            null
        }
        is AnnAssign -> {
            val annotation = evaluator.eval(stmt.annotation)
            val hasValue = stmt.value != null
            val value = if (hasValue) evaluator.eval(stmt.value!!) else null
            globals.assignAnnotated(stmt.target.id, annotation, value, hasValue)
            null
        }
        is AugAssign -> {
            val current = when (val t = stmt.target) {
                is Name -> globals.lookup(t.id, t.pos)
                is Subscript -> evaluator.evalSubscript(t)
                else -> throw SyntaxError("invalid augmented assignment target")
            }
            val result = Ops.binary(stmt.op, current, evaluator.eval(stmt.value))
            assignTo(stmt.target, result)
            null
        }
        else -> throw IllegalStateException("unknown statement $stmt")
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
