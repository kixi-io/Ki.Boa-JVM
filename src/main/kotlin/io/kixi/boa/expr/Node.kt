package io.kixi.boa.expr

import java.math.BigInteger

/** AST for Boa's basic numeric expression grammar. */
sealed interface Node

/** A numeric literal: [value] is a [BigInteger] (int) or [Double] (float). */
data class NumberLit(val value: Any) : Node

/** A binary operation, e.g. `a + b` or `a ** b`. */
data class BinOp(val op: TokenType, val left: Node, val right: Node) : Node

/** A unary operation, `+x` or `-x`. */
data class UnaryOp(val op: TokenType, val operand: Node) : Node
