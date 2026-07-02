package io.kixi.boa.expr

/** AST for Boa expressions. */
sealed interface Node

/**
 * A literal value: [java.math.BigInteger] (int), [Double] (float),
 * [String] (str), [Boolean] (bool), or null (None).
 */
data class Literal(val value: Any?) : Node

/** A name reference, e.g. `x` or `int`. */
data class Name(val id: String, val pos: Int) : Node

/** A binary operation, e.g. `a + b`, `a | b` or `a ** b`. */
data class BinOp(val op: TokenType, val left: Node, val right: Node, val pos: Int = -1) : Node

/** A unary operation: `+x`, `-x` or `~x`. */
data class UnaryOp(val op: TokenType, val operand: Node) : Node

/** Short-circuit boolean operation: `a and b` / `a or b`. Returns an operand, not a bool. */
data class BoolOp(val op: TokenType, val left: Node, val right: Node) : Node

/** Logical negation `not x` — always returns a bool. */
data class NotOp(val operand: Node) : Node

/** Comparison operator kinds, including membership and identity tests. */
enum class CmpOp(val sym: String) {
    EQ("=="), NE("!="), LT("<"), LE("<="), GT(">"), GE(">="),
    IN("in"), NOT_IN("not in"), IS("is"), IS_NOT("is not")
}

/**
 * A (possibly chained) comparison, e.g. `a < b <= c`.
 * `ops.size == comparators.size`; evaluation short-circuits left to right.
 */
data class Compare(val first: Node, val ops: List<CmpOp>, val comparators: List<Node>) : Node

/** Conditional expression `a if cond else b`. */
data class IfExp(val condition: Node, val then: Node, val orElse: Node) : Node

/** List display `[a, b, c]`. */
data class ListLit(val items: List<Node>) : Node

/** Tuple display `(a, b)` or bare `a, b`. */
data class TupleLit(val items: List<Node>) : Node

/** Set display `{a, b}`. */
data class SetLit(val items: List<Node>) : Node

/** Dict display `{k1: v1, k2: v2}`. */
data class DictLit(val keys: List<Node>, val values: List<Node>) : Node

/** Subscript `target[index]`; [index] may be a [SliceNode]. */
data class Subscript(val target: Node, val index: Node, val pos: Int) : Node

/** Slice `lower:upper:step` inside a subscript; any part may be null. */
data class SliceNode(val lower: Node?, val upper: Node?, val step: Node?) : Node

/** Call `func(arg, ...)`. */
data class Call(val func: Node, val args: List<Node>, val pos: Int) : Node

// ── Statements ──────────────────────────────────────────────────────────────

/** A single statement. A line may contain several, separated by `;`. */
sealed interface Stmt

/** A bare expression statement — the REPL echoes its value unless it is None. */
data class ExprStmt(val expr: Node) : Stmt

/**
 * Assignment `t1 = t2 = value`. Targets must be [Name] or [Subscript]
 * (checked by the parser).
 */
data class Assign(val targets: List<Node>, val value: Node) : Stmt

/**
 * Annotated assignment `name: annotation = value` (value optional).
 *
 * In full Boa mode the annotation is *enforced*: the initial value and all
 * later assignments to [target] must satisfy it. In the Python-subset mode the
 * annotation is evaluated and discarded, exactly like CPython at module level.
 */
data class AnnAssign(val target: Name, val annotation: Node, val value: Node?) : Stmt

/** Augmented assignment, e.g. `x += 1` or `d['k'] //= 2`. [op] is the base operator. */
data class AugAssign(val target: Node, val op: TokenType, val value: Node, val pos: Int) : Stmt
