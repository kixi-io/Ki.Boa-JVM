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

    fun eval(node: Node): Any? = when (node) {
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
}
