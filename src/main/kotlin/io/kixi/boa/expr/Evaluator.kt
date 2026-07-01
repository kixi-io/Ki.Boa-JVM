package io.kixi.boa.expr

/**
 * Evaluates a Boa expression AST to a number value ([java.math.BigInteger] or
 * [Double]).
 *
 * ```
 * val result = Evaluator.eval("2 ** 10 // 3")   // BigInteger(341)
 * val shown  = Evaluator.evalToString("1 / 3")  // "0.3333333333333333"
 * ```
 */
object Evaluator {

    /** Parse and evaluate [src], returning a BigInteger (int) or Double (float). */
    fun eval(src: String): Any = evalNode(Parser.parse(src))

    /** Parse, evaluate, and render the result the way Python's `repr` would. */
    fun evalToString(src: String): String = Num.repr(eval(src))

    fun evalNode(node: Node): Any = when (node) {
        is NumberLit -> node.value
        is UnaryOp -> {
            val v = evalNode(node.operand)
            when (node.op) {
                TokenType.PLUS -> Num.pos(v)
                TokenType.MINUS -> Num.neg(v)
                else -> throw IllegalStateException("bad unary op ${node.op}")
            }
        }
        is BinOp -> {
            val l = evalNode(node.left)
            val r = evalNode(node.right)
            when (node.op) {
                TokenType.PLUS -> Num.add(l, r)
                TokenType.MINUS -> Num.sub(l, r)
                TokenType.STAR -> Num.mul(l, r)
                TokenType.SLASH -> Num.trueDiv(l, r)
                TokenType.DSLASH -> Num.floorDiv(l, r)
                TokenType.PERCENT -> Num.mod(l, r)
                TokenType.DSTAR -> Num.pow(l, r)
                else -> throw IllegalStateException("bad binary op ${node.op}")
            }
        }
    }
}
