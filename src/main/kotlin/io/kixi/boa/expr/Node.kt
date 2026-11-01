package io.kixi.boa.expr

/** AST for Boa expressions. */
sealed interface Node

/**
 * A literal value: [java.math.BigInteger] (int), [Double] (float),
 * [String] (str), [Boolean] (bool), null (None), or an immutable
 * [io.kixi.uom.Quantity] (a KI_SYNTAX quantity literal such as `23cm`).
 */
data class Literal(val value: Any?) : Node

/** A name reference, e.g. `x` or `int`. */
data class Name(val id: String, val pos: Int) : Node

/** A binary operation, e.g. `a + b`, `a | b` or `a ** b`. */
data class BinOp(val op: TokenType, val left: Node, val right: Node, val pos: Int = -1) : Node

/** A unary operation: `+x`, `-x` or `~x`. */
data class UnaryOp(val op: TokenType, val operand: Node) : Node

/**
 * Unit conversion `operand as unit` (Boa extension, KI_SYNTAX): [unit] is the
 * symbol as written (`cm`, `°F`, `m2`), resolved when the node evaluates.
 */
data class Convert(val operand: Node, val unit: String, val pos: Int) : Node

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

/**
 * An assignment expression, `(name := value)` (PEP 572): binds [target] and
 * evaluates to the value. Inside a comprehension it binds in the scope that
 * holds the comprehension, as in CPython (the parser declares the name
 * nonlocal or global in the comprehension's hidden function).
 */
data class NamedExpr(val target: Name, val value: Node, val pos: Int) : Node

/** Conditional expression `a if cond else b`. */
data class IfExp(val condition: Node, val then: Node, val orElse: Node) : Node

/** List display `[a, b, c]`; an item may be a [Starred] `*iterable`, unpacked in place. */
data class ListLit(val items: List<Node>) : Node

/**
 * Tuple display `(a, b)` or bare `a, b`; an item may be a [Starred]
 * `*iterable`. As an assignment or `for` target it unpacks, with at most one
 * [Starred] item collecting the rest as a list (`first, *rest = samples`).
 */
data class TupleLit(val items: List<Node>) : Node

/** Set display `{a, b}`; an item may be a [Starred] `*iterable`. */
data class SetLit(val items: List<Node>) : Node

/**
 * Dict display `{k1: v1, k2: v2}`. A null key marks `**mapping`, whose
 * entries are merged in at that point (`{**defaults, 'temp': 37°C}`), with
 * its mapping in [values].
 */
data class DictLit(val keys: List<Node?>, val values: List<Node>) : Node

/** Subscript `target[index]`; [index] may be a [SliceNode]. */
data class Subscript(val target: Node, val index: Node, val pos: Int) : Node

/**
 * Attribute access `target.name`, resolved at runtime by `Methods.getAttr` —
 * one code path shared with the `getattr()` builtin. Instances resolve
 * through their dict and then the class MRO (class-found functions bind into
 * `BoaMethod`s); classes resolve across the MRO unbound; builtin receivers
 * resolve through the method tables (plus `range`'s `start`/`stop`/`step`
 * data attributes) as *bound methods* the ordinary call machinery invokes.
 *
 * As an assignment target this routes through `Methods.setAttr`: instance
 * and class dicts are writable (instance writes shadow, never mutate, the
 * class), while builtin receivers keep CPython's read-only / no-attribute
 * errors. Deletion is reachable only through the `delattr()` builtin, since
 * Boa has no `del` statement.
 */
data class Attribute(val target: Node, val name: String, val pos: Int) : Node

/** Slice `lower:upper:step` inside a subscript; any part may be null. */
data class SliceNode(val lower: Node?, val upper: Node?, val step: Node?) : Node

/**
 * Call `func(a, *b, k=v, **kw)`. [args] holds positional arguments, where a
 * [Starred] element is `*iterable` unpacking; [keywords] holds `name=value`
 * pairs, with a null name meaning `**mapping` unpacking.
 */
data class Call(
    val func: Node,
    val args: List<Node>,
    val pos: Int,
    val keywords: List<Keyword> = emptyList()
) : Node

/** A keyword argument at a call site; null [name] means `**mapping`. */
data class Keyword(val name: String?, val value: Node)

/**
 * `*expr`: unpacking inside a call's positional arguments or a display
 * (`[*a, *b]`), or the target that collects the rest of an unpacking
 * (`head, *tail = xs`). Anywhere else the parser rejects it, as CPython does.
 */
data class Starred(val value: Node, val pos: Int) : Node

// ── Statements ──────────────────────────────────────────────────────────────

/**
 * A single statement. A line may contain several, separated by `;`.
 *
 * [line] is the 1-based line of the source the statement starts on, set by
 * the parser (0 for a statement built in code): what a traceback names. It
 * is not part of a statement's equality.
 */
sealed class Stmt {
    @JvmField
    var line: Int = 0
}

/** A bare expression statement — the REPL echoes its value unless it is None. */
data class ExprStmt(val expr: Node) : Stmt()

/**
 * Assignment `t1 = t2 = value`. Targets must be [Name] or [Subscript]
 * (checked by the parser).
 */
data class Assign(val targets: List<Node>, val value: Node) : Stmt()

/**
 * Annotated assignment `name: annotation = value` (value optional).
 *
 * In full Boa mode the annotation is *enforced*: the initial value and all
 * later assignments to [target] must satisfy it. In the Python-subset mode the
 * annotation is evaluated and discarded, exactly like CPython at module level.
 */
data class AnnAssign(val target: Node, val annotation: Node, val value: Node?) : Stmt()

/** Augmented assignment, e.g. `x += 1` or `d['k'] //= 2`. [op] is the base operator. */
data class AugAssign(val target: Node, val op: TokenType, val value: Node, val pos: Int) : Stmt()

// ── Flow control ────────────────────────────────────────────────────────────

/**
 * `if`/`elif`/`else`. An `elif` chain parses as a nested [If] as the sole
 * statement of [orElse], exactly like CPython's AST.
 */
data class If(val condition: Node, val body: List<Stmt>, val orElse: List<Stmt>) : Stmt()

/** `while` loop. [orElse] runs when the loop exits without `break`. */
data class While(val condition: Node, val body: List<Stmt>, val orElse: List<Stmt>) : Stmt()

/**
 * `for target in iterable:` loop. [orElse] runs when the loop exhausts the
 * iterable without `break`. [target] is anything an assignment can bind: a
 * [Name], a [Subscript] or [Attribute], or a [TupleLit] / [ListLit] that
 * unpacks each item (`for well, conc in readings:`, `for i, (k, v) in
 * enumerate(d.items()):`, `for first, *rest in rows:`).
 */
data class For(
    val target: Node,
    val iterable: Node,
    val body: List<Stmt>,
    val orElse: List<Stmt>
) : Stmt()

/** `break` — validated by the parser to appear only inside a loop body. */
data class BreakStmt(val pos: Int) : Stmt()

/** `continue` — validated by the parser to appear only inside a loop body. */
data class ContinueStmt(val pos: Int) : Stmt()

/** `pass` — does nothing. */
data class PassStmt(val pos: Int) : Stmt()

// ── Functions ─────────────────────────────────────────────────────────────────

/** The kind of a formal parameter. */
enum class ParamKind {
    POSITIONAL,      // ordinary (positional-or-keyword)
    VAR_POSITIONAL,  // *args
    KEYWORD_ONLY,    // after `*` / `*args`
    VAR_KEYWORD      // **kwargs
}

/**
 * One formal parameter. [annotation] is evaluated at def time and discarded
 * (CPython semantics) until enforcement/rules land; [default] is evaluated
 * once at def time — Python's mutable-default behavior included.
 */
data class Param(
    val name: String,
    val annotation: Node?,
    val default: Node?,
    val kind: ParamKind,
    /** Before a `/` in the list: passed by position only (PEP 570). */
    val positionalOnly: Boolean = false
)

/**
 * `def name(params) [-> returns]:` with the scope analysis CPython does at
 * compile time baked in by the parser: [localNames] is every name bound in
 * the body (plus parameters) minus [globalDecls]/[nonlocalDecls] — the set
 * that decides local vs. enclosing vs. global lookup, and what makes
 * UnboundLocalError possible.
 */
data class FunctionDef(
    val name: String,
    val params: List<Param>,
    val returns: Node?,
    val body: List<Stmt>,
    val localNames: Set<String>,
    val globalDecls: Set<String>,
    val nonlocalDecls: Set<String>,
    val pos: Int,
    /**
     * True when the body holds a `yield` (outside nested functions and
     * classes), as CPython decides at compile time: calling the function
     * runs nothing yet and returns a generator over its body.
     */
    val isGenerator: Boolean = false
) : Stmt()

/**
 * `yield value`, `yield` (None) or `yield from iterable` in a generator
 * function's body. Boa takes it as a statement (`yield x`) or as the whole
 * value of an assignment (`got = yield x`), where the generator can pause;
 * anywhere inside a larger expression the parser rejects it with a message
 * that says so. [value] is null for a bare `yield`.
 */
data class Yield(val value: Node?, val isFrom: Boolean, val pos: Int) : Node

/**
 * A `def` or `class` with decorators (`@property`, `@staticmethod`,
 * `@functools.cache`; any expression, PEP 614). The decorators are evaluated
 * top to bottom before the definition runs, then applied bottom to top, and
 * only the result is bound to the name: `@a @b def f` binds `f = a(b(f))`.
 */
data class Decorated(val decorators: List<Node>, val definition: Stmt, val pos: Int) : Stmt()

/**
 * `del a, b[i], c.attr, d[1:3]`: removes each binding left to right, as an
 * assignment to the same target would have bound it. A deleted name counts
 * as bound in its function, so `del x` makes `x` local, as in CPython.
 */
data class Delete(val targets: List<Node>, val pos: Int) : Stmt()

/** `return [value]` — validated by the parser to appear only inside a def. */
data class Return(val value: Node?, val pos: Int) : Stmt()

/**
 * `lambda params: expr` — an anonymous function expression (CPython
 * semantics). The parser desugars it into a [FunctionDef] carrier named
 * `<lambda>` whose body is a single [Return] of the expression, so argument
 * binding, closures, the recursion limit, and every call error message are
 * shared with `def`. Parameter defaults are evaluated each time the lambda
 * expression itself evaluates — exactly CPython's MAKE_FUNCTION timing.
 */
data class Lambda(val def: FunctionDef) : Node

/** `global n1, n2, ...` — scope directive; a no-op at execution time. */
data class GlobalDecl(val names: List<String>, val pos: Int) : Stmt()

/**
 * `lang KQ { ... }`, `lang KD { ... }` (Ki syntax): a block of an embedded
 * language (`io.kixi.lang.EmbeddedLanguage`), as KS has them. [text] is the
 * block as written between its braces, starting at [textStart] in the
 * chunk; [values] are its interpolations (`$name`, `${expression}`) by key,
 * each a Boa expression evaluated in the script's scope when the block is.
 * The language gets the text unchanged and the values, never one spliced
 * into the other: KQ binds them as query parameters.
 */
data class LangBlock(
    val language: io.kixi.lang.EmbeddedLanguage,
    val text: String,
    val textStart: Int,
    val values: List<Pair<String, Node>>,
    val pos: Int
) : Node

/** A type bag literal, `.dna("ATG")`, kept whole for its bag to read when evaluated. */
data class BagLiteral(val text: String, val pos: Int) : Node

/**
 * An f-string, or string literals joined with one (`"a" f"{x}"`): its
 * [parts] are [Literal] strings and [FormatValue]s, whose text is joined.
 * CPython's `JoinedStr`.
 */
data class JoinedStr(val parts: List<Node>) : Node

/**
 * One f-string field: [value] converted by [conversion] (`s`, `r`, `a`, or
 * null for none) and formatted with [spec] (a node giving the spec's text,
 * or null for no `:`). CPython's `FormattedValue`; it calls no name, so a
 * script that rebinds `str` or `format` does not change its f-strings.
 */
data class FormatValue(val value: Node, val conversion: Char?, val spec: Node?, val pos: Int) : Node

/** One `except [type [as name]]:` clause; [type] null is a bare `except:`. */
data class ExceptHandler(val type: Node?, val name: String?, val body: List<Stmt>, val pos: Int)

/** `try` / `except` / `else` / `finally` (at least one handler or a `finally`). */
data class Try(
    val body: List<Stmt>,
    val handlers: List<ExceptHandler>,
    val orElse: List<Stmt>,
    val finalBody: List<Stmt>,
    val pos: Int
) : Stmt()

/** `raise`, `raise exc`, `raise exc from cause`. */
data class Raise(val exc: Node?, val cause: Node?, val pos: Int) : Stmt()

/** One `with` item: `context [as target]`. */
data class WithItem(val context: Node, val target: Node?)

/** `with item, item: body` (or the parenthesized item list). */
data class With(val items: List<WithItem>, val body: List<Stmt>, val pos: Int) : Stmt()

/** A name in an import, with its `as` binding: `math`, `math as m`, `ki.bio as bio`. */
data class Alias(val name: String, val asName: String?)

/** `import a, b.c as d`. */
data class Import(val names: List<Alias>, val pos: Int) : Stmt()

/** `from module import a, b as c` / `from module import *`; [level] counts leading dots. */
data class ImportFrom(val module: String, val names: List<Alias>, val level: Int, val pos: Int) : Stmt()

/**
 * `crate lab.assays` (KI_SYNTAX): the line that makes a file part of crate
 * `lab.assays`, the first statement of a crate file (a docstring may come
 * before it). The crate loader reads it; executed anywhere else (a crate file
 * run as a script) it is an error, since a crate file holds declarations for
 * scripts to import. See `docs/BoaCrates-design.md`.
 */
data class CrateDecl(val name: String, val pos: Int) : Stmt()

/** What a `use` imports: the [UseStmt.names] given, `*` (public names) or `**` (and every crate below). */
enum class UseWildcard { NONE, STAR, TREE }

/**
 * `use lab.assays.protein_conc [as p], bsa_curve`, `use lab.assays.*`,
 * `use lab.**` (KI_SYNTAX): KS's spelling of an import, with Python's
 * meaning. [base] is the dotted path before the names (`lab.assays`; empty
 * for `use lab`), and each name is looked up as a member of [base] or a
 * module below it. `use a.b.C` is `from a.b import C`; `use a.b.*` is
 * `from a.b import *`; `use a.b.**` adds the public names of every crate
 * below `a.b`, which Python's grammar has no form for.
 *
 * A relative `use` writes a path from the file's own folder with slashes:
 * `use ./plates/PlateMap` (this folder), `use ../shared/Plate` (the parent
 * folder), `use ../../shared/Plate` (two up). [up] is how many folders it
 * goes up: 0 for `./`, 1 for `../`, and -1 for a full dotted name. Its
 * [base] holds the folder names after the `./` or `../`s, dotted
 * (`shared`), so a relative use resolves as the full name it stands for.
 */
data class UseStmt(
    val base: String,
    val names: List<Alias>,
    val wildcard: UseWildcard,
    val pos: Int,
    val up: Int = -1
) : Stmt() {
    /** True for a slash path from the file's own folder (`./x`, `../x`). */
    val isRelative: Boolean get() = up >= 0

    /** The path as written, for messages: `../shared/Plate`, `lab.assays.x`. */
    fun shown(): String {
        val last = when (wildcard) {
            UseWildcard.STAR -> "*"
            UseWildcard.TREE -> "**"
            UseWildcard.NONE -> names.joinToString(", ") { it.name }
        }
        if (!isRelative) return listOf(base, last).filter { it.isNotEmpty() }.joinToString(".")
        val start = if (up == 0) "./" else "../".repeat(up)
        return start + (if (base.isEmpty()) "" else base.replace('.', '/') + "/") + last
    }
}

/** `assert test[, msg]`. */
data class Assert(val test: Node, val msg: Node?, val pos: Int) : Stmt()

/** `nonlocal n1, n2, ...` — scope directive; a no-op at execution time. */
data class NonlocalDecl(val names: List<String>, val pos: Int) : Stmt()

// ── Classes ───────────────────────────────────────────────────────────────────

/**
 * `class Name(bases, **keywords):` — a class definition.
 *
 * [bases] holds the positional base expressions, where a [Starred] element is
 * `*bases` unpacking; each must evaluate to a class. An empty list means the
 * implicit `object` base, which the interpreter supplies rather than the
 * parser, so the AST reflects what was written.
 *
 * [keywords] carries `metaclass=` and any other class keyword, in the same
 * shape as a [Call]'s. C1 parses these and rejects them at runtime with a
 * clear message rather than a `SyntaxError` the user cannot act on; shipping
 * the field now means the node shape does not change when metaclasses land.
 *
 * Unlike [FunctionDef] there is no scope analysis here. CPython executes a
 * class body in a namespace that resolves names the way a module does — no
 * local/enclosing distinction, so no UnboundLocalError is possible — which
 * means there is no `localNames` set for the interpreter to consult.
 *
 * Whether the methods defined in the body close over that namespace is a
 * separate question, decided at execution time by `BoaFeature.CLASS_SCOPE`
 * rather than by anything recorded here: with the feature off, name
 * resolution inside a method matches CPython exactly.
 */
data class ClassDef(
    val name: String,
    val bases: List<Node>,
    val keywords: List<Keyword>,
    val body: List<Stmt>,
    val pos: Int
) : Stmt()

// ── say (Boa extension: KS's say, Pythonized) ───────────────────────────────

/**
 * The `say` statement — KS's beloved paren-free output, e.g.
 * `say score, color="green", bold=True`.
 *
 * Takes exactly one [value] expression, rendered with `str()` — for several
 * values use a list (`say [a, b]`), the KS idiom. The optional trailing
 * [color] / [bold] / [italic] options style the output with ANSI codes.
 * Output goes to the Interpreter's `sayOut` sink (stdout by default;
 * redirectable from Kotlin). Like `when`, `say` is a soft keyword gated by
 * KI_SYNTAX — `say` remains a legal identifier everywhere.
 */
data class Say(
    val value: Node,
    val color: Node?,
    val bold: Node?,
    val italic: Node?,
    val pos: Int
) : Stmt()

// ── when (Boa extension: Kotlin's when, Pythonized) ─────────────────────────

/** How a `when` branch matcher relates the branch value to the subject. */
enum class MatcherKind {
    EQ,      // plain expression: subject == value (or truthy test if subjectless)
    IN,      // `in expr`:     subject in expr
    NOT_IN,  // `not in expr`: subject not in expr
    IS,      // `is expr`:     isinstance if expr is a type, else identity
    IS_NOT,  // `is not expr`: negation of IS
    MATCHES, // `matches expr`: full regex match of a str subject
    CMP      // `< expr`, `>= expr`, ...: the operator is carried on the matcher
}

/**
 * One matcher within a `when` branch, e.g. `301`, `in range(10)`, `is str` —
 * and, since rule-style annotations landed, one constraint within a
 * [TypeRule], e.g. `in 0..150`.
 *
 * [cmpOp] is set only for [MatcherKind.CMP], where the matcher's meaning
 * depends on which comparison operator was written; every other kind ignores
 * it. Defaulted so existing construction sites are unaffected.
 *
 * The two consumers share this shape but not their evaluation. A `when`
 * matcher evaluates [expr] against the environment at match time; a
 * [TypeRule]'s constraint is evaluated once, when the annotation is, so the
 * resulting rule is a self-contained value.
 */
data class WhenMatcher(
    val kind: MatcherKind,
    val expr: Node,
    val cmpOp: CmpOp? = null
)

/** One `when` branch: comma-separated matchers and a suite. */
data class WhenBranch(val matchers: List<WhenMatcher>, val body: List<Stmt>)

/**
 * The `when` statement. [subject] is null for the subjectless form, where
 * matchers are plain boolean conditions. [orElse] is null when no `else`
 * branch is present (a statement `when` may match nothing and do nothing).
 */
data class WhenStmt(
    val subject: Node?,
    val branches: List<WhenBranch>,
    val orElse: List<Stmt>?
) : Stmt()

/**
 * The `when` expression — `y = when x:` followed by an indented branch block.
 * The parser guarantees an `else` branch is present and that every branch
 * body ends with an expression statement, whose value becomes the result.
 */
data class WhenExpr(
    val subject: Node?,
    val branches: List<WhenBranch>,
    val orElse: List<Stmt>
) : Node

// ── match (Python's structural pattern matching, PEP 634) ──────────────────

/**
 * A `case` clause's pattern, CPython's `pattern` AST. The parser has already
 * made CPython's compile-time checks (one binding per name, the same names in
 * every alternative of an or-pattern, irrefutable patterns only last, no
 * repeated mapping keys or class keywords), so the interpreter only matches.
 */
sealed interface Pattern

/**
 * A literal (`404`, `-1.5`, `"on"`, `b"\x00"`) or a dotted name
 * (`Color.RED`), matched with `subject == value`. A dotted name is looked
 * up each time the pattern is tried.
 */
data class MatchValue(val value: Node) : Pattern

/** `None`, `True` or `False`, matched with `is`. */
data class MatchSingleton(val value: Any?) : Pattern

/**
 * `[a, *rest]`, `(x, y)`, `a, b`: a sequence that is not a str or bytes,
 * whose items match [patterns]; at most one of them is a [MatchStar].
 */
data class MatchSequence(val patterns: List<Pattern>) : Pattern

/** `*name`, or `*_` (null [name]), in a sequence pattern: the items left over, as a list. */
data class MatchStar(val name: String?) : Pattern

/**
 * `{"id": id, Color.RED: v, **rest}`: a mapping holding every one of [keys]
 * (literals or dotted names), whose values match [patterns]; [rest], when
 * given, binds a dict of the other entries.
 */
data class MatchMapping(val keys: List<Node>, val patterns: List<Pattern>, val rest: String?) : Pattern

/**
 * `Point(0, y=y)`: an instance of [cls] (a name or dotted name) whose
 * attributes match: positional [patterns] through the class's
 * `__match_args__` (or the subject itself for `int(x)` and the other
 * built-in types that match themselves), then each of [kwdAttrs] against
 * the [kwdPatterns] at the same index.
 */
data class MatchClass(
    val cls: Node,
    val patterns: List<Pattern>,
    val kwdAttrs: List<String>,
    val kwdPatterns: List<Pattern>
) : Pattern

/**
 * `pattern as name`; a capture pattern `name` when [pattern] is null; the
 * wildcard `_` when both are null.
 */
data class MatchAs(val pattern: Pattern?, val name: String?) : Pattern

/**
 * `p1 | p2 | ...`: the first alternative that matches. Every alternative
 * binds the same names; [names] lists them in the first alternative's order,
 * the order CPython stores them in.
 */
data class MatchOr(val patterns: List<Pattern>, val names: List<String>) : Pattern

/** One `case pattern [if guard]: body`. */
data class MatchCase(val pattern: Pattern, val guard: Node?, val body: List<Stmt>)

/**
 * The `match` statement (Python 3.10+, PEP 634): [subject] is evaluated
 * once, then each case is tried in order; the first whose pattern matches
 * binds its names and, when its guard holds, runs its body. The names stay
 * bound afterwards, as assignments do (also when the guard then fails).
 * `match` and `case` are soft keywords: anywhere else they are names.
 */
data class Match(val subject: Node, val cases: List<MatchCase>, val pos: Int) : Stmt()

// ── Type rules (Boa extension: a type plus a constraint to honor) ───────────

/**
 * A rule-style annotation — `age: int in 0..150`, `name: str matches r"\w+"`,
 * `n: int > 0`.
 *
 * Sits only in annotation position (parameter, return, and annotated
 * assignment), produced by the parser's `annotationExpr()` and gated by
 * `BoaFeature.KI_SYNTAX`: under `# boa: python` the constraint suffix is never
 * recognized, so `x: int in 0..150` stays an ordinary expression annotation
 * that CPython would evaluate and discard. That gate is what keeps the Python
 * subset a subset rather than a lookalike.
 *
 * ## Why a node of its own
 *
 * `int in 0..150` is *also* a legal comparison expression, and the two mean
 * entirely different things: as an expression it asks whether the `int` type
 * is a member of a range and answers `False`; as an annotation it declares a
 * constraint the bound value must honor. A dedicated node means the AST says
 * which one was written, so the distinction never rests on inspecting an
 * evaluated result.
 *
 * ## Shape
 *
 * [constraint] reuses [WhenMatcher] because a constraint *is* a subjectless
 * matcher applied to whatever value is being bound — `in 0..150` is
 * [MatcherKind.IN], `matches r"\w+"` is [MatcherKind.MATCHES], `> 0` is
 * [MatcherKind.CMP] carrying `CmpOp.GT`. Exactly one constraint for now;
 * multiples need a conjunction spelling, and comma can't be it since comma
 * means *or* between `when` matchers and would read backwards here.
 *
 * Evaluating a TypeRule yields a `BoaRule`, which *is* a `BoaType` — so every
 * enforcement path already routes through `BoaType.matches` and needs no new
 * plumbing, the same property that made `BoaClass` free.
 *
 * @property type       The base type expression, checked before [constraint]
 *                      so a `matches` constraint can only ever see a `str`.
 * @property constraint The single constraint the value must satisfy.
 */
data class TypeRule(
    val type: Node,
    val constraint: WhenMatcher,
    val pos: Int
) : Node