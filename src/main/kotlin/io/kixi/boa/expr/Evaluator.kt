package io.kixi.boa.expr

import io.kixi.boa.Environment
import io.kixi.boa.Interpreter

/**
 * Evaluates a Boa expression AST against an [Environment].
 *
 * For one-off, variable-free evaluation the static helpers keep the original
 * convenience API:
 * ```
 * val result = Evaluator.eval("2 ** 10 // 3")   // BigInteger(341)
 * val shown  = Evaluator.evalToString("1 / 3")  // "0.3333333333333333"
 * ```
 */
class Evaluator(private val env: Environment) {

    /**
     * Executes a list of statements with the given echo sink — injected by the
     * Interpreter so `when` expressions can run their branch bodies. Null when
     * this Evaluator is used standalone for pure expressions.
     */
    var bodyExecutor: ((List<Stmt>, (String) -> Unit) -> Unit)? = null

    fun eval(node: Node): Any? = when (node) {
        is WhenExpr -> evalWhen(node)
        is Literal -> node.value
        is Name -> env.lookup(node.id, node.pos)

        is UnaryOp -> Ops.unary(node.op, eval(node.operand))
        is BinOp -> Ops.binary(node.op, eval(node.left), eval(node.right))

        is BoolOp -> {
            val left = eval(node.left)
            when (node.op) {
                TokenType.OR -> if (Py.truthy(left)) left else eval(node.right)
                TokenType.AND -> if (!Py.truthy(left)) left else eval(node.right)
                else -> throw IllegalStateException("bad bool op ${node.op}")
            }
        }
        is NotOp -> !Py.truthy(eval(node.operand))

        is Compare -> {
            var prev = eval(node.first)
            var result = true
            for (i in node.ops.indices) {
                val cur = eval(node.comparators[i])
                if (!Ops.compare(node.ops[i], prev, cur)) {
                    result = false
                    break
                }
                prev = cur
            }
            result
        }

        is IfExp -> if (Py.truthy(eval(node.condition))) eval(node.then) else eval(node.orElse)

        is ListLit -> node.items.mapTo(ArrayList()) { eval(it) }
        is TupleLit -> BoaTuple(node.items.map { eval(it) })
        is SetLit -> {
            val s = BoaSet()
            for (item in node.items) s.add(eval(item))
            s
        }
        is DictLit -> {
            val d = BoaDict()
            for (i in node.keys.indices) d.setItem(eval(node.keys[i]), eval(node.values[i]))
            d
        }

        is Subscript -> evalSubscript(node)

        is Call -> {
            val f = eval(node.func)
            val args = node.args.map { eval(it) }
            when (f) {
                is BoaCallable -> f(args)
                is BoaType -> {
                    val ctor = f.construct
                        ?: throw TypeError("cannot create '${f.name}' instances")
                    ctor(args)
                }
                else -> throw TypeError("'${Py.typeName(f)}' object is not callable", node.pos)
            }
        }

        is SliceNode -> throw SyntaxError("invalid syntax") // only legal inside [ ]
        else -> throw IllegalStateException("unknown node $node")
    }

    fun evalSubscript(node: Subscript): Any? =
        Ops.getItem(eval(node.target), evalIndex(node.index))

    /** Evaluates a subscript index, turning [SliceNode] into an [Ops.BoaSlice]. */
    fun evalIndex(index: Node): Any? {
        if (index !is SliceNode) return eval(index)
        fun part(n: Node?): java.math.BigInteger? {
            if (n == null) return null
            val v = eval(n)
            return Py.asBigInt(v) ?: throw TypeError(
                "slice indices must be integers or None or have an __index__ method"
            )
        }
        return Ops.BoaSlice(part(index.lower), part(index.upper), part(index.step))
    }

    companion object {
        /** Parse and evaluate [src] in a fresh scope. */
        fun eval(src: String): Any? = Interpreter().evalExpr(src)

        /** Parse, evaluate, and render the result the way Python's `repr` would. */
        fun evalToString(src: String): String = Py.repr(eval(src))
    }

    // ── when (Boa extension) ────────────────────────────────────────────────

    /**
     * Selects the body of the first matching `when` branch (or the else body,
     * or null). Shared by the statement form (Interpreter) and the expression
     * form. The subject is evaluated exactly once, by the caller.
     */
    fun selectWhenBody(
        hasSubject: Boolean,
        subject: Any?,
        branches: List<WhenBranch>,
        orElse: List<Stmt>?
    ): List<Stmt>? {
        for (branch in branches) {
            for (m in branch.matchers) {
                if (matcherHits(m, hasSubject, subject)) return branch.body
            }
        }
        return orElse
    }

    private fun matcherHits(m: WhenMatcher, hasSubject: Boolean, subject: Any?): Boolean =
        when (m.kind) {
            MatcherKind.EQ ->
                if (hasSubject) Py.eq(subject, eval(m.expr))
                else Py.truthy(eval(m.expr))
            MatcherKind.IN -> Ops.contains(eval(m.expr), subject)
            MatcherKind.NOT_IN -> !Ops.contains(eval(m.expr), subject)
            MatcherKind.IS -> isMatch(subject, eval(m.expr))
            MatcherKind.IS_NOT -> !isMatch(subject, eval(m.expr))
        }

    /**
     * `is` in matcher position: a type operand means `isinstance` (the Kotlin
     * reading — `when x: is int:` tests the type), anything else is Python
     * identity (so `is None` keeps its Python meaning).
     */
    private fun isMatch(subject: Any?, operand: Any?): Boolean =
        if (operand is BoaType) operand.matches(subject) else Py.identical(subject, operand)

    private fun evalWhen(node: WhenExpr): Any? {
        val body = selectWhenBody(
            node.subject != null,
            node.subject?.let { eval(it) },
            node.branches,
            node.orElse
        )!! // parser guarantees an else branch
        // All but the final expression run silently; its value is the result.
        if (body.size > 1) {
            val exec = bodyExecutor
                ?: throw IllegalStateException("when expression outside an interpreter")
            exec(body.subList(0, body.size - 1)) { }
        }
        return eval((body.last() as ExprStmt).expr)
    }
}