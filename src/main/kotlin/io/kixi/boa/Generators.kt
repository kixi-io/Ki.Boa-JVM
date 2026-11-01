package io.kixi.boa

import io.kixi.boa.expr.*
import java.util.IdentityHashMap

/**
 * Runs a generator function's body one step at a time, from its start or a
 * paused `yield` to the next `yield` or its end ([GeneratorBody]).
 *
 * ## Why an explicit stack
 *
 * The interpreter runs statements recursively on the JVM stack, which cannot
 * stop part way and continue later. So a generator's body runs here, on a
 * small machine over the same statements: each compound statement that holds
 * a `yield` (`for`, `while`, `if`, `try`, `with`, `match`, a `when` statement) becomes
 * a [Block] on an explicit stack, and the machine can stop at a `yield` with
 * its whole position in that stack. Every statement without a `yield` runs in
 * the interpreter as usual, whole loops and called functions included, so the
 * machine only steps through the parts of the body that can pause, and the
 * interpreter's own code keeps deciding what everything else means.
 *
 * Control flow follows CPython: `break` and `continue` leave or continue the
 * innermost loop, `return value` ends the body with that value (the
 * generator's StopIteration carries it), and an exception looks for an
 * `except` clause outward. On the way out of a block, `finally` clauses and
 * `with` exits run, and a pending exit continues once they are done (or is
 * replaced by what the `finally` clause raises, returns or breaks with, as
 * in the interpreter's `execTry`). An exception handled in an `except`
 * clause that pauses at a `yield` stays the one a bare `raise` re-raises
 * when the body continues ([Interpreter.runGenerator]).
 *
 * The parser allows `yield` only where this machine can pause: as a
 * statement (`yield x`, `yield from xs`) or as the whole value of an
 * assignment (`got = yield x`), so [exec] sees a `yield` only in those two
 * shapes and in the compound statements above.
 */
internal class GeneratorRunner(
    private val interp: Interpreter,
    private val frame: Environment,
    body: List<Stmt>
) : GeneratorBody {

    // ── the stack ───────────────────────────────────────────────────────────

    private sealed class Block

    /** A statement list, run from [pc]. */
    private class Seq(val stmts: List<Stmt>) : Block() {
        var pc = 0
    }

    /** A `for` loop over [items]: each step binds the next item and runs the body. */
    private class ForLoop(val stmt: For, val items: Iterator<Any?>) : Block()

    /** A `while` loop: each step tests the condition and runs the body. */
    private class WhileLoop(val stmt: While) : Block()

    private enum class Phase { BODY, HANDLER, ELSE, FINALLY }

    /** A `try` statement, in one of its phases. */
    private class TryBlock(val stmt: Try) : Block() {
        var phase = Phase.BODY
        /** The `except` clause running (HANDLER phase), and the exception it handles. */
        var handler: ExceptHandler? = null
        var handled: BoaError? = null
        /** What the `finally` clause interrupted, to continue with once it completes. */
        var pending: Signal? = null
    }

    /** One `with` item whose manager has been entered; [exit] runs when the block is left. */
    private class WithBlock(val exit: (Any?, Any?, Any?) -> Any?) : Block()

    /** A paused plain `yield`: the value sent in is bound to [targets] (an assignment's), or dropped. */
    private class Resume(val targets: List<Node>?) : Block()

    /**
     * A `yield from`: [source]'s items pass straight through until it ends.
     * When [sub] is a generator, `send`, `throw` and `close` go to it, and its
     * return value is the result, bound to [targets].
     */
    private class Delegate(
        val source: Iterator<Any?>,
        val sourceValue: Any?,
        val sub: BoaGenerator?,
        val targets: List<Node>?
    ) : Block()

    /** A non-local exit being carried outward. */
    private sealed class Signal {
        object Break : Signal()
        object Continue : Signal()
        class Return(val value: Any?) : Signal()
        class Raise(val error: BoaError) : Signal()
    }

    /** What [exec] and the delegate step answer when the body yields. */
    private class Yielded(val value: Any?)

    private val stack = ArrayList<Block>().apply { add(Seq(body)) }

    private fun push(b: Block) {
        stack.add(b)
    }

    private fun pop() {
        stack.removeAt(stack.size - 1)
    }

    private fun eval(node: Node): Any? = interp.evaluator.eval(node)

    // ── GeneratorBody ───────────────────────────────────────────────────────

    override fun resume(sent: Any?, thrown: BoaError?): Any? {
        val handled = stack.mapNotNull { (it as? TryBlock)?.takeIf { t -> t.phase == Phase.HANDLER }?.handled }
        return interp.runGenerator(frame, handled) { drive(sent, thrown) }
    }

    /** Runs to the next `yield` (its value) or the end ([GeneratorBody.Done]). */
    private fun drive(sent: Any?, thrown: BoaError?): Any? {
        var signal: Signal? = null
        // Where the body paused, if it has started: a `yield` or a `yield from`.
        when (val top = stack.last()) {
            is Resume -> {
                pop()
                signal = if (thrown != null) Signal.Raise(thrown)
                else top.targets?.let { targets -> guarded { for (t in targets) interp.assignTo(t, sent) } }
            }
            is Delegate -> when (val r = stepDelegate(top, sent, thrown)) {
                is Yielded -> return r.value
                is Signal -> signal = r
            }
            else -> if (thrown != null) signal = Signal.Raise(thrown)
        }

        while (true) {
            if (signal != null) {
                if (stack.isEmpty()) return finish(signal)
                signal = unwind(signal)
                continue
            }
            val top = stack.lastOrNull() ?: return GeneratorBody.Done(null)
            when (top) {
                is Seq -> {
                    if (top.pc == top.stmts.size) {
                        pop()
                        continue
                    }
                    when (val r = exec(top.stmts[top.pc++])) {
                        is Yielded -> return r.value
                        is Signal -> signal = r
                    }
                }
                is ForLoop -> signal = guarded {
                    if (top.items.hasNext()) {
                        interp.assignTo(top.stmt.target, top.items.next())
                        push(Seq(top.stmt.body))
                    } else {
                        pop()
                        push(Seq(top.stmt.orElse))
                    }
                }
                is WhileLoop -> signal = guarded {
                    if (Py.truthy(eval(top.stmt.condition))) push(Seq(top.stmt.body))
                    else {
                        pop()
                        push(Seq(top.stmt.orElse))
                    }
                }
                is TryBlock -> signal = completed(top)
                is WithBlock -> {
                    pop()
                    signal = guarded { top.exit(null, null, null) }
                }
                is Resume, is Delegate -> error("a paused yield is only resumed at the start of a step")
            }
        }
    }

    /** The body ended with [s] still pending: its return value, or its exception. */
    private fun finish(s: Signal): Any? = when (s) {
        is Signal.Return -> GeneratorBody.Done(s.value)
        is Signal.Raise -> throw s.error
        else -> error("break or continue outside a loop") // the parser rejects these
    }

    // ── statements ──────────────────────────────────────────────────────────

    /**
     * Runs [block], answering the exit it ended with, or null when it
     * completed: a Boa exception, or the interpreter's `break`, `continue`
     * and `return` signals from a statement it ran whole.
     */
    private inline fun guarded(block: () -> Unit): Signal? = try {
        block()
        null
    } catch (e: BoaError) {
        Signal.Raise(e)
    } catch (e: Interpreter.BreakSignal) {
        Signal.Break
    } catch (e: Interpreter.ContinueSignal) {
        Signal.Continue
    } catch (e: Interpreter.ReturnSignal) {
        Signal.Return(e.value)
    } catch (e: StackOverflowError) {
        Signal.Raise(RecursionError("maximum recursion depth exceeded"))
    }

    /** Runs one statement: whole, in the interpreter, unless it holds a `yield`. Answers [Yielded], a [Signal], or null. */
    private fun exec(stmt: Stmt): Any? {
        if (!holdsYield(stmt)) return guarded { interp.execStmt(stmt, NO_ECHO) }
        return when (stmt) {
            is ExprStmt -> yieldOf(stmt.expr as Yield, null)
            is Assign -> yieldOf(stmt.value as Yield, stmt.targets)
            is If -> guarded { push(Seq(if (Py.truthy(eval(stmt.condition))) stmt.body else stmt.orElse)) }
            is While -> {
                push(WhileLoop(stmt))
                null
            }
            is For -> guarded { push(ForLoop(stmt, Py.iterator(eval(stmt.iterable)))) }
            is Try -> {
                push(TryBlock(stmt))
                push(Seq(stmt.body))
                null
            }
            is With -> enterWith(stmt)
            is WhenStmt -> guarded {
                val body = interp.evaluator.selectWhenBody(
                    stmt.subject != null,
                    stmt.subject?.let { eval(it) },
                    stmt.branches,
                    stmt.orElse
                )
                push(Seq(body ?: emptyList()))
            }
            is Match -> guarded { push(Seq(interp.matchBody(stmt) ?: emptyList())) }
            else -> error("yield in an unexpected statement: $stmt") // the parser allows no other
        }
    }

    /**
     * `with a, b: body` as nested blocks, entered left to right: if entering
     * a later manager (or binding its target) fails, the ones already
     * entered are exited with the exception, as in the interpreter.
     */
    private fun enterWith(stmt: With): Signal? {
        for (item in stmt.items) {
            val r = guarded {
                val (enter, exit) = interp.contextProtocol(eval(item.context))
                val value = enter()
                push(WithBlock(exit))
                item.target?.let { interp.assignTo(it, value) }
            }
            if (r != null) return r
        }
        push(Seq(stmt.body))
        return null
    }

    /** A `yield` or `yield from` statement, or an assignment whose value is one. */
    private fun yieldOf(y: Yield, targets: List<Node>?): Any? {
        if (!y.isFrom) {
            var value: Any? = null
            guarded { value = y.value?.let { eval(it) } }?.let { return it }
            push(Resume(targets))
            return Yielded(value)
        }
        var delegate: Delegate? = null
        guarded {
            val source = eval(y.value!!)
            delegate = Delegate(Py.iterator(source), source, source as? BoaGenerator, targets)
        }?.let { return it }
        push(delegate!!)
        return stepDelegate(delegate!!, null, null)
    }

    /**
     * One step of a `yield from`, as CPython's `yield from` does it: [sent]
     * and [thrown] go to a generator source (`send`, `throw`; `GeneratorExit`
     * closes it and is then raised here); a source that is a plain iterator
     * takes only None, and an exception thrown in is raised here. Answers the
     * next value ([Yielded]), or, when the source ends, binds its result to
     * the targets and answers null, or a [Signal] when that fails.
     */
    private fun stepDelegate(d: Delegate, sent: Any?, thrown: BoaError?): Any? {
        val sub = d.sub
        val next = try {
            when {
                thrown != null && sub != null && isGeneratorExit(thrown) -> {
                    pop()
                    sub.close()
                    return Signal.Raise(thrown)
                }
                thrown != null && sub != null -> sub.advance(null, thrown)
                thrown != null -> {
                    pop()
                    return Signal.Raise(thrown)
                }
                sub != null -> sub.advance(sent, null)
                sent != null -> throw AttributeError("'${Py.typeName(d.sourceValue)}' object has no attribute 'send'")
                d.source.hasNext() -> d.source.next()
                else -> BoaGenerator.EXHAUSTED
            }
        } catch (e: BoaError) {
            pop()
            return Signal.Raise(e)
        }
        if (next !== BoaGenerator.EXHAUSTED) return Yielded(next)
        pop()
        val result = sub?.takeReturned()
        return d.targets?.let { targets -> guarded { for (t in targets) interp.assignTo(t, result) } }
    }

    private fun isGeneratorExit(e: BoaError): Boolean =
        Exceptions.instanceFor(e).cls.isSubclassOf(Exceptions.GENERATOR_EXIT)

    // ── leaving blocks ──────────────────────────────────────────────────────

    /** The top block meets the exit [s]: answers the exit to carry on with, or null when absorbed. */
    private fun unwind(s: Signal): Signal? {
        when (val top = stack.last()) {
            is Seq, is Resume, is Delegate -> {
                pop()
                return s
            }
            is ForLoop, is WhileLoop -> return when (s) {
                Signal.Break -> {
                    pop()
                    null
                }
                Signal.Continue -> null // the loop is on top again; its next step continues
                else -> {
                    pop()
                    s
                }
            }
            is TryBlock -> return unwindTry(top, s)
            is WithBlock -> {
                pop()
                if (s is Signal.Raise) {
                    val e = s.error
                    val inst = Exceptions.instanceFor(e)
                    var suppress = false
                    val failed = guarded { suppress = interp.handlingOf(e) { Py.truthy(top.exit(inst.cls, inst, null)) } }
                    return failed ?: if (suppress) null else s
                }
                return guarded { top.exit(null, null, null) } ?: s
            }
        }
    }

    /**
     * A `try` statement meets the exit [s]: an exception from its body looks
     * for a matching `except` clause, as `execTry` does (a raise while
     * handling another exception gets it as its `__context__`); any other
     * exit, or an unmatched exception, runs the `finally` clause first and
     * continues once it completes.
     */
    private fun unwindTry(t: TryBlock, s: Signal): Signal? {
        when (t.phase) {
            Phase.BODY -> if (s is Signal.Raise && t.stmt.handlers.isNotEmpty()) {
                val e = s.error
                val inst = Exceptions.instanceFor(e)
                interp.handling.lastOrNull()?.let { if (it !== e) interp.chain(e, it) }
                var match: ExceptHandler? = null
                val failed = guarded {
                    match = interp.handlingOf(e) {
                        t.stmt.handlers.firstOrNull { h -> h.type == null || Exceptions.matches(inst, eval(h.type)) }
                    }
                }
                if (failed != null) return toFinally(t, failed)
                val handler = match ?: return toFinally(t, s)
                t.phase = Phase.HANDLER
                t.handler = handler
                t.handled = e
                interp.handling.add(e)
                handler.name?.let { frame.assign(it, inst) }
                push(Seq(handler.body))
                return null
            }
            Phase.HANDLER -> {
                val handled = t.handled!!
                if (s is Signal.Raise && s.error !== handled) interp.chain(s.error, handled)
                leaveHandler(t)
            }
            Phase.ELSE -> {}
            Phase.FINALLY -> {
                // What the `finally` clause raised, returned or broke with replaces what was pending.
                pop()
                return s
            }
        }
        return toFinally(t, s)
    }

    /** A phase of the `try` statement on top completed normally: on to the next one. */
    private fun completed(t: TryBlock): Signal? {
        when (t.phase) {
            Phase.BODY -> {
                t.phase = Phase.ELSE
                if (t.stmt.orElse.isNotEmpty()) {
                    push(Seq(t.stmt.orElse))
                    return null
                }
            }
            Phase.HANDLER -> leaveHandler(t)
            Phase.ELSE -> {}
            Phase.FINALLY -> {
                pop()
                return t.pending
            }
        }
        if (t.stmt.finalBody.isEmpty()) {
            pop()
            return null
        }
        t.phase = Phase.FINALLY
        t.pending = null
        push(Seq(t.stmt.finalBody))
        return null
    }

    /** Runs the `finally` clause with [s] pending, or carries [s] on when there is none. */
    private fun toFinally(t: TryBlock, s: Signal): Signal? {
        if (t.stmt.finalBody.isEmpty()) {
            pop()
            return s
        }
        t.phase = Phase.FINALLY
        t.pending = s
        push(Seq(t.stmt.finalBody))
        return null
    }

    /** The end of an `except` clause: its name is unbound (as CPython deletes it) and its exception is no longer handled. */
    private fun leaveHandler(t: TryBlock) {
        t.handler?.name?.let { frame.unbind(it) }
        val handled = t.handled
        val i = interp.handling.lastIndexOf(handled)
        if (i >= 0) interp.handling.removeAt(i)
        t.handler = null
        t.handled = null
    }

    // ── where yields are ────────────────────────────────────────────────────

    private val holdsYieldCache = IdentityHashMap<Stmt, Boolean>()

    /** Whether [stmt] can pause: it is a `yield`, or a compound statement with one inside (not in nested defs). */
    private fun holdsYield(stmt: Stmt): Boolean = holdsYieldCache.getOrPut(stmt) {
        when (stmt) {
            is ExprStmt -> stmt.expr is Yield
            is Assign -> stmt.value is Yield
            is If -> anyYield(stmt.body) || anyYield(stmt.orElse)
            is While -> anyYield(stmt.body) || anyYield(stmt.orElse)
            is For -> anyYield(stmt.body) || anyYield(stmt.orElse)
            is Try -> anyYield(stmt.body) || stmt.handlers.any { anyYield(it.body) } ||
                    anyYield(stmt.orElse) || anyYield(stmt.finalBody)
            is With -> anyYield(stmt.body)
            is WhenStmt -> stmt.branches.any { anyYield(it.body) } || (stmt.orElse?.let { anyYield(it) } ?: false)
            is Match -> stmt.cases.any { anyYield(it.body) }
            else -> false
        }
    }

    private fun anyYield(stmts: List<Stmt>): Boolean = stmts.any { holdsYield(it) }

    private companion object {
        /** Function bodies never echo. */
        val NO_ECHO: (String) -> Unit = {}
    }
}
