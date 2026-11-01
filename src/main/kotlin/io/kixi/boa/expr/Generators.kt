package io.kixi.boa.expr

/**
 * What runs a generator's body, step by step. The interpreter implements it
 * (`io.kixi.boa.GeneratorRunner`); [BoaGenerator] keeps the Python protocol
 * (states, `send`, `throw`, `close`) on top of it.
 */
internal interface GeneratorBody {

    /**
     * Runs from where the body paused (or from its start) to its next
     * `yield`, returning the yielded value, or to its end, returning [Done]
     * with what it returned. [sent] is the value of the paused `yield`
     * expression; when [thrown] is given it is raised at the paused `yield`
     * instead. An exception the body does not handle propagates.
     */
    fun resume(sent: Any?, thrown: BoaError?): Any?

    /** The body finished: `return value`, or falling off its end (None). */
    class Done(val value: Any?)
}

/**
 * A generator: what calling a function whose body holds `yield` returns,
 * and what a generator expression (`(x * x for x in xs)`) evaluates to.
 *
 * It is a lazy, single-pass iterator ([BoaIterator], type name
 * `generator`), so `for`, `list()`, `sum()`, `next()` and every other
 * consumer of iterators take it as they take any other, and nothing in its
 * body runs until something asks for the next value. On top of that it has
 * Python's generator protocol, with CPython 3.12's rules and messages:
 *
 *  - `send(value)` resumes it with `value` as the result of the paused
 *    `yield`; a just-created generator accepts only `send(None)`;
 *  - `throw(exc)` raises `exc` at the paused `yield`;
 *  - `close()` raises `GeneratorExit` there, so `finally` blocks and `with`
 *    exits run, and complains when the body yields instead of finishing;
 *  - when the body returns, the next request raises `StopIteration` whose
 *    `value` is the returned value (which `yield from` delivers), and every
 *    request after that raises a bare `StopIteration`;
 *  - a `StopIteration` that escapes the body becomes
 *    `RuntimeError: generator raised StopIteration` (PEP 479);
 *  - resuming a generator from inside its own body is
 *    `ValueError: generator already executing`.
 *
 * Documented deviation: CPython closes a generator when its last reference
 * goes away, running its `finally` blocks then. A Boa generator that is
 * dropped while paused is never resumed, so those blocks run only when the
 * script calls `close()` (or exhausts it).
 */
class BoaGenerator internal constructor(
    /** `__name__`: the function's name, or `<genexpr>`. */
    val name: String,
    /** `__qualname__`, which the repr shows. */
    val qualname: String,
    private val body: GeneratorBody
) : BoaIterator("generator", emptyList<Any?>().iterator()), PyObject {

    private enum class State { CREATED, SUSPENDED, RUNNING, CLOSED }

    private var state = State.CREATED

    /** A value the Kotlin [hasNext] already ran to, kept for [next]; [NONE] when there is none. */
    private var buffered: Any? = NONE

    /** What the body returned, delivered once, by the [StopIteration] of the request that saw it finish. */
    private var returned: Any? = null

    /**
     * Runs the body to its next `yield` and returns the value, or returns
     * [EXHAUSTED] when it finishes (keeping what it returned for the
     * `StopIteration`). The state checks come first, with CPython's
     * messages; a body that raises leaves the generator closed.
     */
    internal fun advance(sent: Any?, thrown: BoaError?): Any? {
        when (state) {
            State.RUNNING -> throw ValueError("generator already executing")
            State.CLOSED -> {
                if (thrown != null) throw thrown
                return EXHAUSTED
            }
            State.CREATED -> {
                if (thrown != null) {
                    state = State.CLOSED
                    throw thrown
                }
                if (sent != null) throw TypeError("can't send non-None value to a just-started generator")
            }
            State.SUSPENDED -> {}
        }
        state = State.RUNNING
        val r = try {
            body.resume(sent, thrown)
        } catch (e: BoaError) {
            state = State.CLOSED
            throw escaped(e)
        } catch (t: Throwable) {
            state = State.CLOSED
            throw t
        }
        if (r is GeneratorBody.Done) {
            state = State.CLOSED
            returned = r.value
            return EXHAUSTED
        }
        state = State.SUSPENDED
        return r
    }

    /** What the body returned, for `yield from`, which reads it once the generator is exhausted. */
    internal fun takeReturned(): Any? = returned.also { returned = null }

    /** `g.send(value)` (and `next(g)`, which sends None): the next yielded value, or StopIteration. */
    fun send(value: Any?): Any? {
        if (buffered !== NONE) return buffered.also { buffered = NONE }
        val v = advance(value, null)
        if (v === EXHAUSTED) throw stopIteration()
        return v
    }

    /** `next(g, default)`: the next value, or [default] once the generator is exhausted. */
    fun nextOr(default: Any?): Any? {
        if (buffered !== NONE) return buffered.also { buffered = NONE }
        val v = advance(null, null)
        if (v === EXHAUSTED) {
            returned = null
            return default
        }
        return v
    }

    /**
     * `g.throw(exc)`: raises [exc] at the paused `yield`. The body may handle
     * it and yield again (the value is returned), finish (StopIteration), or
     * let it (or another exception) propagate.
     */
    fun throwIn(exc: BoaError): Any? {
        buffered = NONE
        val v = advance(null, exc)
        if (v === EXHAUSTED) throw stopIteration()
        return v
    }

    /**
     * `g.close()`: raises `GeneratorExit` at the paused `yield`. Finishing,
     * or letting `GeneratorExit` (or StopIteration) out, closes it quietly;
     * yielding a value instead is CPython's RuntimeError. A generator that
     * never started, or already finished, just becomes closed.
     */
    fun close() {
        buffered = NONE
        when (state) {
            State.CREATED, State.CLOSED -> {
                state = State.CLOSED
                return
            }
            State.RUNNING -> throw ValueError("generator already executing")
            State.SUSPENDED -> {}
        }
        val v = try {
            advance(null, BoaRaise(Exceptions.create(Exceptions.GENERATOR_EXIT, emptyList())))
        } catch (e: BoaError) {
            val cls = Exceptions.instanceFor(e).cls
            if (cls.isSubclassOf(Exceptions.GENERATOR_EXIT) || cls.isSubclassOf(Exceptions.STOP_ITERATION)) return
            throw e
        }
        if (v === EXHAUSTED) {
            returned = null
            return
        }
        throw RuntimeError("generator ignored GeneratorExit")
    }

    // ── Kotlin iteration (for, list(), sum(), ...) ──────────────────────────

    override fun hasNext(): Boolean {
        if (buffered !== NONE) return true
        val v = advance(null, null)
        if (v === EXHAUSTED) {
            returned = null
            return false
        }
        buffered = v
        return true
    }

    override fun next(): Any? {
        if (!hasNext()) throw NoSuchElementException()
        return buffered.also { buffered = NONE }
    }

    // ── the Python object ───────────────────────────────────────────────────

    override val pyType: BoaType get() = Builtins.iteratorType("generator")

    override fun pyRepr(): String =
        String.format("<generator object %s at 0x%016x>", qualname, System.identityHashCode(this).toLong())

    override fun pyIter(): Iterator<Any?> = this

    override fun attr(name: String): Any? = when (name) {
        "send" -> BoaBoundMethod("send", "generator", this) { _, args, kwargs, _ ->
            noKeywords("send", kwargs)
            if (args.size != 1) throw TypeError("generator.send() takes exactly one argument (${args.size} given)")
            send(args[0])
        }
        "throw" -> BoaBoundMethod("throw", "generator", this) { _, args, kwargs, call ->
            noKeywords("throw", kwargs)
            if (args.isEmpty()) throw TypeError("throw expected at least 1 argument, got 0")
            if (args.size > 3) throw TypeError("throw expected at most 3 arguments, got ${args.size}")
            throwIn(thrownError(args, call))
        }
        "close" -> BoaBoundMethod("close", "generator", this) { _, args, kwargs, _ ->
            noKeywords("close", kwargs)
            if (args.isNotEmpty()) throw TypeError("generator.close() takes no arguments (${args.size} given)")
            close()
            null
        }
        "__next__" -> BoaBoundMethod("__next__", "generator", this) { _, args, _, _ ->
            if (args.isNotEmpty()) throw TypeError("expected 0 arguments, got ${args.size}")
            send(null)
        }
        "__iter__" -> BoaBoundMethod("__iter__", "generator", this) { _, args, _, _ ->
            if (args.isNotEmpty()) throw TypeError("expected 0 arguments, got ${args.size}")
            this
        }
        "__name__" -> this.name
        "__qualname__" -> qualname
        "gi_running" -> state == State.RUNNING
        else -> PyObject.NO_ATTR
    }

    private fun noKeywords(method: String, kwargs: Map<String, Any?>) {
        if (kwargs.isNotEmpty()) throw TypeError("generator.$method() takes no keyword arguments")
    }

    /**
     * The exception `g.throw(...)` raises: an instance as itself; a class
     * instantiated with the second argument as its value (none, one
     * argument, or a tuple of them), the older three-argument form that
     * CPython 3.12 still accepts.
     */
    private fun thrownError(args: List<Any?>, call: BoaCall): BoaError {
        val typ = args[0]
        val value = args.getOrNull(1)
        val inst: BoaInstance = when {
            Exceptions.isException(typ) -> {
                if (args.size > 1 && value != null) throw TypeError("instance exception may not have a separate value")
                typ as BoaInstance
            }
            Exceptions.isExceptionClass(typ) -> {
                val cls = typ as BoaClass
                if (Exceptions.isException(value) && (value as BoaInstance).cls.isSubclassOf(cls)) value
                else {
                    val ctorArgs = when (value) {
                        null -> emptyList()
                        is BoaTuple -> value.items
                        else -> listOf(value)
                    }
                    Exceptions.raisable(call(cls, ctorArgs)) { call(it, emptyList()) }
                }
            }
            else -> throw TypeError(
                "exceptions must be classes or instances deriving from BaseException, not ${Py.typeName(typ)}"
            )
        }
        return BoaRaise(inst)
    }

    /** The StopIteration for the request that found the body finished, carrying its return value once. */
    private fun stopIteration(): BoaError {
        val r = returned
        returned = null
        return BoaRaise(Exceptions.create(Exceptions.STOP_ITERATION, if (r == null) emptyList() else listOf(r)))
    }

    /** PEP 479: a StopIteration out of the body is a RuntimeError, caused by it. */
    private fun escaped(e: BoaError): BoaError {
        val inst = Exceptions.instanceFor(e)
        if (!inst.cls.isSubclassOf(Exceptions.STOP_ITERATION)) return e
        val err = Exceptions.create(Exceptions.RUNTIME_ERROR, listOf("generator raised StopIteration"))
        err.dict["__cause__"] = inst
        err.dict["__context__"] = inst
        err.dict["__suppress_context__"] = true
        return BoaRaise(err)
    }

    internal companion object {
        /** [advance]'s answer when the body finished instead of yielding. */
        val EXHAUSTED = Any()
        private val NONE = Any()
    }
}
