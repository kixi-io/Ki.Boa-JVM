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
class Evaluator(var env: Environment) {

    /**
     * Executes a list of statements with the given echo sink — injected by the
     * Interpreter so `when` expressions can run their branch bodies. Null when
     * this Evaluator is used standalone for pure expressions.
     */
    var bodyExecutor: ((List<Stmt>, (String) -> Unit) -> Unit)? = null

    /** Calls a user-defined function — injected by the Interpreter. */
    var functionCaller: ((BoaFunction, List<Any?>, Map<String, Any?>) -> Any?)? = null

    fun eval(node: Node): Any? = when (node) {
        is WhenExpr -> evalWhen(node)
        is Literal -> node.value
        is Name -> env.lookup(node.id, node.pos)

        is UnaryOp -> Ops.unary(node.op, eval(node.operand))
        is BinOp -> Ops.binary(node.op, eval(node.left), eval(node.right))
        is Convert -> Quantities.convert(eval(node.operand), node.unit)
        is BagLiteral -> Bags.literal(node.text, node.pos)
        is JoinedStr -> buildString { for (part in node.parts) append(eval(part) as String) }
        is FormatValue -> {
            val v = eval(node.value)
            val converted = when (node.conversion) {
                's' -> Py.str(v)
                'r' -> Py.repr(v)
                'a' -> Py.ascii(v)
                else -> v
            }
            Builtins.formatValue(converted, node.spec?.let { eval(it) as String } ?: "")
        }

        is BoolOp -> {
            val left = eval(node.left)
            when (node.op) {
                TokenType.OR -> if (Py.truthy(left)) left else eval(node.right)
                TokenType.AND -> if (!Py.truthy(left)) left else eval(node.right)
                else -> throw IllegalStateException("bad bool op ${node.op}")
            }
        }
        is NotOp -> !Py.truthy(eval(node.operand))

        // `a < b < c` is `a < b and b < c`: the value is the first false
        // comparison's result, or the last one's. A class's comparison
        // method may return any object, which is the value as it is.
        is Compare -> {
            var prev = eval(node.first)
            var result: Any? = true
            for (i in node.ops.indices) {
                val cur = eval(node.comparators[i])
                result = Ops.richCompare(node.ops[i], prev, cur)
                if (!Py.truthy(result)) break
                prev = cur
            }
            result
        }

        is IfExp -> if (Py.truthy(eval(node.condition))) eval(node.then) else eval(node.orElse)

        is NamedExpr -> eval(node.value).also { env.assign(node.target.id, it) }

        is LangBlock -> evalLangBlock(node)

        is ListLit -> displayItems(node.items)
        is TupleLit -> BoaTuple(displayItems(node.items))
        is SetLit -> {
            val s = BoaSet()
            for (item in node.items) {
                if (item is Starred) {
                    // CPython's set display reports a plain "not iterable" here,
                    // where list and tuple displays name the `*`.
                    val it = Py.iterator(eval(item.value))
                    while (it.hasNext()) s.add(it.next())
                } else s.add(eval(item))
            }
            s
        }
        is DictLit -> {
            val d = BoaDict()
            for (i in node.keys.indices) {
                val key = node.keys[i]
                if (key == null) {
                    val m = eval(node.values[i])
                    // A dict, or a mapping by `keys()` (a `Mapping` subclass, `ChainMap`).
                    val entries = (m as? BoaDict)?.entries() ?: Methods.mappingEntries(m)
                        ?: throw TypeError("'${Py.typeName(m)}' object is not a mapping")
                    for ((k, v) in entries) d.setItem(k, v)
                } else d.setItem(eval(key), eval(node.values[i]))
            }
            d
        }

        is Subscript -> evalSubscript(node)
        is Attribute -> Methods.getAttr(eval(node.target), node.name, node.pos)

        is Call -> {
            val f = eval(node.func)
            val args = ArrayList<Any?>()
            for (a in node.args) {
                if (a is Starred) {
                    val it = Py.iterator(eval(a.value))
                    while (it.hasNext()) args.add(it.next())
                } else {
                    args.add(eval(a))
                }
            }
            val kwargs = LinkedHashMap<String, Any?>()
            for (k in node.keywords) {
                if (k.name == null) { // **mapping
                    val m = eval(k.value)
                    val entries = (m as? BoaDict)?.entries() ?: Methods.mappingEntries(m) ?: throw TypeError(
                        "argument after ** must be a mapping, not ${Py.typeName(m)}"
                    )
                    for ((key, value) in entries) {
                        if (key !is String) throw TypeError("keywords must be strings")
                        if (kwargs.containsKey(key)) throw TypeError(
                            "${calleeDesc(f)} got multiple values for keyword argument '$key'"
                        )
                        kwargs[key] = value
                    }
                } else {
                    if (kwargs.containsKey(k.name)) throw TypeError(
                        "${calleeDesc(f)} got multiple values for keyword argument '${k.name}'"
                    )
                    kwargs[k.name] = eval(k.value)
                }
            }
            if (f === Builtins.SUPER && args.isEmpty() && kwargs.isEmpty()) zeroArgSuper()
            else invokeCallee(f, args, kwargs, node.pos)
        }

        // A lambda expression evaluates to a fresh function closing over the
        // current frame; defaults are evaluated *now* — on every evaluation of
        // the lambda expression itself — matching CPython's MAKE_FUNCTION
        // (which is what makes `lambda i=i: i` inside a loop capture each i).
        // The closure is [Environment.closureBase] and the qualname carries
        // the frame's prefix, exactly as `defineFunction` does for `def`: a
        // lambda in a class body under `# boa: python` must not capture the
        // class frame, and reprs as `Person.<lambda>`.
        is Lambda -> {
            val d = node.def
            val defaults = LinkedHashMap<String, Any?>()
            for (p in d.params) if (p.default != null) defaults[p.name] = eval(p.default)
            val qualname = env.qualnamePrefix?.let { "$it.${d.name}" } ?: d.name
            BoaFunction(d.name, d, defaults, env.closureBase, qualname)
        }

        // A rule-style annotation (`age: int in 0..150`) evaluates to a
        // BoaRule — which *is* a BoaType, so the annotation consumers'
        // existing `as? BoaType` checks accept it with no new plumbing.
        // The base is evaluated and checked first, byte-identical to the
        // Interpreter's own annotation message, so a non-type base fails
        // before the operand's side effects run; the operand is evaluated
        // exactly once, here — early binding, like a parameter default. A
        // `matches` pattern is compiled in BoaRule's init, so a malformed
        // regex is reported at the annotation site. No capability gate:
        // the parser produces TypeRule only under KI_SYNTAX.
        is TypeRule -> {
            val baseVal = eval(node.type)
            if (baseVal is String) throw TypeError("annotations must be types, not 'str'")
            val base = Typing.annotationType(baseVal) { throw TypeError("annotations must be types, not 'str'") }
            BoaRule(base, node.constraint.kind, node.constraint.cmpOp, eval(node.constraint.expr))
        }

        is SliceNode -> throw SyntaxError("invalid syntax") // only legal inside [ ]
        is Starred -> throw SyntaxError("can't use starred expression here") // rejected by the parser
        else -> throw IllegalStateException("unknown node $node")
    }

    /**
     * A `lang` block: its interpolations evaluated here, in order, and
     * handed to the language as Kotlin values with the block's text
     * ([io.kixi.lang.EmbeddedLanguage.evaluate]); the result comes back as a
     * Boa value (a KQ query, a KD tag). An error the language reports is a
     * `KQError` (named after the language) at its place in the block.
     */
    private fun evalLangBlock(node: LangBlock): Any? {
        val values = LinkedHashMap<String, Any?>()
        for ((key, expr) in node.values) values[key] = io.kixi.boa.Interop.toKotlin(eval(expr))
        return try {
            io.kixi.boa.Interop.toBoa(node.language.evaluate(io.kixi.lang.EmbeddedSource(node.text), values))
        } catch (e: io.kixi.lang.EmbeddedLanguageException) {
            throw BoaError("${node.language.name}Error", e.message ?: e.reason, node.textStart + maxOf(e.offset, 0))
        }
    }

    /**
     * The values of a list or tuple display, left to right, with each
     * [Starred] item's iterable unpacked in place (`[*plates, extra]`).
     */
    private fun displayItems(items: List<Node>): ArrayList<Any?> {
        val out = ArrayList<Any?>(items.size)
        for (item in items) {
            if (item is Starred) {
                val v = eval(item.value)
                val it = try {
                    Py.iterator(v)
                } catch (e: TypeError) {
                    throw TypeError("Value after * must be an iterable, not ${Py.typeName(v)}")
                }
                while (it.hasNext()) out.add(it.next())
            } else out.add(eval(item))
        }
        return out
    }

    /**
     * How CPython names the callee in call-site kwargs-merge errors
     * (`X got multiple values for keyword argument 'k'`): functions, builtins
     * and types as `name()`, anything else by its repr. User functions report
     * their qualname (`Person.greet()`), as CPython 3.10+ does. A [BoaClass]
     * needs no case of its own — the `is BoaType` branch already renders
     * `Person()`. Documented deviation: CPython 3.12 prefixes user-defined
     * functions with their defining module (`__main__.f()`); Boa has no
     * module system yet, so the prefix is omitted.
     */
    private fun calleeDesc(f: Any?): String = when (f) {
        is BoaFunction -> "${f.qualname}()"
        is BoaCallable -> "${f.name}()"
        is BoaBoundMethod -> "${f.typeName}.${f.name}()"
        is BoaMethod -> "${f.owner.name}.${f.func.name}()"
        is BoaType -> "${f.name}()"
        else -> Py.repr(f)
    }

    /**
     * Calls any callable value. Builtins ([BoaCallable]) and type constructors
     * ([BoaType]) receive the keyword arguments and [callHook], so builtins
     * like `map` and `sorted(key=)` can invoke user functions; types without
     * a keyword-aware constructor reject keywords with CPython's generic
     * message.
     *
     * ## Classes and methods (C1)
     *
     * `is BoaClass` must precede `is BoaType` — a class *is* a type, and a
     * `when` matches in order. Construction allocates the instance directly
     * (a class with its own `__new__` goes through [newInstance]) and runs `__init__`
     * found across the MRO with the instance prepended and the full keyword
     * map passed through. A class with no `__init__` anywhere gets CPython's
     * `Person() takes no arguments` when arguments are supplied, and
     * `__init__` is re-dispatched through this same function, so a
     * non-function `__init__` (`__init__ = 5`) fails with the ordinary
     * `'int' object is not callable`, as in CPython.
     *
     * A [BoaMethod] prepends its receiver and delegates to the function
     * machinery — which is all "bound" means.
     */
    internal fun invokeCallee(
        f: Any?,
        args: List<Any?>,
        kwargs: Map<String, Any?>,
        pos: Int = -1
    ): Any? = when (f) {
        is BoaFunction -> {
            val caller = functionCaller
                ?: throw IllegalStateException("function call outside an interpreter")
            caller(f, args, kwargs)
        }
        is BoaCallable -> f(args, kwargs, callHook)
        is BoaBoundMethod -> f(args, kwargs, callHook)
        is BoaMethod -> invokeCallee(f.func, listOf(f.receiver) + args, kwargs, pos)
        is BoaStaticMethod -> invokeCallee(f.func, args, kwargs, pos) // callable since Python 3.10
        is PyCallable -> f.pyCall(args, kwargs) { g, a, k -> invokeCallee(g, a, k, pos) }
        // An instance whose class defines `__call__`, which gets the call's arguments, keywords too.
        is BoaInstance -> {
            val target = SpecialMethods.callTarget(f)
            if (target === PyObject.NO_ATTR) throw TypeError("'${Py.typeName(f)}' object is not callable", pos)
            invokeCallee(target, args, kwargs, pos)
        }
        // A class with a `__new__` of its own (a namedtuple's, a script's) makes the object with it.
        is BoaClass if f.lookupOwner("__new__").let { it != null && it !== BoaClass.OBJECT } ->
            newInstance(f, args, kwargs, pos)
        is BoaClass -> {
            // `OSError(2, 'x')` constructs the subclass its errno names, as in CPython.
            val cls = if (f === Exceptions.OS_ERROR && args.size in 2..5) Exceptions.osErrorClassFor(args[0]) else f
            val instance = BoaInstance(cls)
            // An exception gets its `args` before any `__init__` runs, as
            // CPython's `BaseException.__new__` gives them, so a subclass
            // `__init__` that never calls up still has `e.args`.
            if (Exceptions.isExceptionClass(f)) {
                Exceptions.prepare(instance, args)
                if (kwargs.isNotEmpty() && Exceptions.isBuiltin(f.lookupOwner("__init__")))
                    throw TypeError("${f.name}() takes no keyword arguments")
            }
            val owner = f.lookupOwner("__init__")
            if (owner == null) {
                if (args.isNotEmpty() || kwargs.isNotEmpty())
                    throw TypeError("${f.name}() takes no arguments")
            } else {
                val result = invokeCallee(
                    owner.dict["__init__"], listOf(instance) + args, kwargs, pos
                )
                if (result != null) throw TypeError(
                    "__init__() should return None, not '${Py.typeName(result)}'"
                )
            }
            instance
        }
        is BoaType -> {
            val ctorKw = f.constructKw
            if (ctorKw != null) ctorKw(args, kwargs, callHook)
            else {
                if (kwargs.isNotEmpty())
                    throw TypeError("${f.name}() takes no keyword arguments")
                val ctor = f.construct
                    ?: throw TypeError("cannot create '${f.name}' instances")
                ctor(args)
            }
        }
        else -> throw TypeError("'${Py.typeName(f)}' object is not callable", pos)
    }

    /**
     * `C(...)` for a class whose `__new__` is its own, CPython's
     * `type.__call__`: `__new__` (a static method, given the class) makes the
     * object; `__init__` then runs with the same arguments only when the
     * object is an instance of the class. `object`'s `__init__` takes any
     * arguments here, since `__new__` has had them.
     */
    private fun newInstance(f: BoaClass, args: List<Any?>, kwargs: Map<String, Any?>, pos: Int): Any? {
        val new = f.lookup("__new__").let { (it as? BoaStaticMethod)?.func ?: it }
        val made = invokeCallee(new, listOf(f) + args, kwargs, pos)
        if (made !is BoaInstance || !made.cls.isSubclassOf(f)) return made
        val owner = made.cls.lookupOwner("__init__") ?: return made
        val result = invokeCallee(owner.dict["__init__"], listOf(made) + args, kwargs, pos)
        if (result != null) throw TypeError("__init__() should return None, not '${Py.typeName(result)}'")
        return made
    }

    /**
     * Zero-argument `super()`: the class the running method was defined in
     * (CPython's `__class__` cell, [BoaFunction.definingClass]) and the
     * method's first argument, with CPython's RuntimeErrors when either is
     * missing.
     */
    private fun zeroArgSuper(): BoaSuper {
        // CPython's order: the argument first, then the `__class__` cell.
        val fn = env.function ?: throw RuntimeError("super(): no arguments")
        val first = fn.def.params.firstOrNull()
        if (first == null || first.kind != ParamKind.POSITIONAL) throw RuntimeError("super(): no arguments")
        if (!env.bindings().containsKey(first.name)) throw RuntimeError("super(): arg[0] deleted")
        val cls = fn.definingClass ?: throw RuntimeError("super(): __class__ cell not found")
        return Builtins.superOf(cls, env.getRaw(first.name))
    }

    /**
     * Positional-only re-entry into the call machinery, handed to builtins so
     * higher-order builtins can call back into user code (`map(f, xs)`,
     * `sorted(key=f)`, `iter(f, sentinel)`). Captured by lazy iterators at
     * creation time, keeping them bound to their creating interpreter.
     */
    internal val callHook: BoaCall = { f, args -> invokeCallee(f, args, emptyMap()) }

    fun evalSubscript(node: Subscript): Any? =
        Ops.getItem(eval(node.target), evalIndex(node.index))

    /**
     * Evaluates a subscript index, turning [SliceNode] into an [Ops.BoaSlice]
     * of whatever its bounds evaluate to (None when left out), as CPython's
     * `BUILD_SLICE` does: the container that receives it reads them, so a
     * built-in sequence raises CPython's "slice indices must be integers"
     * while a class's `__getitem__` gets `slice('A', 'C', None)` as it is.
     */
    fun evalIndex(index: Node): Any? {
        if (index !is SliceNode) return eval(index)
        return Ops.BoaSlice(index.lower?.let { eval(it) }, index.upper?.let { eval(it) }, index.step?.let { eval(it) })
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

    /**
     * Tests one matcher against the subject.
     *
     * [MatcherKind.CMP] is implemented here rather than stubbed even though
     * `whenMatcher()` does not yet produce it: the kind exists for rule-style
     * annotations, and this is the correct meaning for it in matcher position
     * too, so wiring the `when` grammar for `when x: > 5:` later is a parser
     * change alone. Rule constraints do *not* route through here — they hold
     * an already-evaluated operand and match without an environment — so the
     * two paths share the vocabulary and call the same [Ops] helpers while
     * keeping their own dispatch.
     */
    private fun matcherHits(m: WhenMatcher, hasSubject: Boolean, subject: Any?): Boolean =
        when (m.kind) {
            MatcherKind.EQ ->
                if (hasSubject) Py.eq(subject, eval(m.expr))
                else Py.truthy(eval(m.expr))
            MatcherKind.IN -> Ops.contains(eval(m.expr), subject)
            MatcherKind.NOT_IN -> !Ops.contains(eval(m.expr), subject)
            MatcherKind.IS -> isMatch(subject, eval(m.expr))
            MatcherKind.IS_NOT -> !isMatch(subject, eval(m.expr))
            MatcherKind.MATCHES -> regexMatch(subject, eval(m.expr))
            MatcherKind.CMP -> Ops.compare(
                m.cmpOp ?: throw IllegalStateException("CMP matcher without an operator"),
                subject,
                eval(m.expr)
            )
        }

    /**
     * `matches` matcher: full-match regex test (Kotlin `Regex.matches`, in the
     * pattern-matching spirit of `when` — use `.*` to search). Patterns are
     * typically raw strings, e.g. `matches r"\d+"`.
     *
     * The two operands are treated asymmetrically, and deliberately so:
     *
     *  - A non-str *subject* simply doesn't match — the branch falls through,
     *    which is what makes heterogeneous `when` dispatch work (`is int`
     *    and `matches r"\d+"` branches over the same subject). Every kindred
     *    construct behaves this way — a Python `match` pattern or Kotlin
     *    `when` branch that can't apply just doesn't — and
     *    `BoaRule.constraintHolds` already does exactly this for the same
     *    [MatcherKind.MATCHES] on the rule side, so the two consumers of the
     *    shared matcher shape agree.
     *
     *  - A non-str *pattern* fails loudly: that's a coding error in the
     *    branch itself, not a dispatch miss, and the rule side
     *    (`BoaRule.compile`) raises the same TypeError.
     */
    private fun regexMatch(subject: Any?, pattern: Any?): Boolean {
        if (pattern !is String) throw TypeError(
            "'matches' pattern must be str, not '${Py.typeName(pattern)}'"
        )
        if (subject !is String) return false
        val re = try {
            Regex(pattern)
        } catch (e: Exception) {
            throw ValueError("invalid regex pattern: ${e.message?.lineSequence()?.first()}")
        }
        return re.matches(subject)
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