package io.kixi.boa.expr

/**
 * Boa's object model: user-defined classes, their instances, and the bound
 * methods that instance attribute access produces.
 *
 * Kept apart from `Values.kt` — which holds Python's builtin value types —
 * because the coupling runs the other way. [BoaClass], [BoaInstance] and
 * [BoaMethod] are inseparable from each other and depend on almost nothing in
 * the value zoo, while `BoaDict` and `BoaTuple` are entirely indifferent to
 * whether classes exist at all. CPython draws the same seam, keeping
 * `typeobject.c` separate from `listobject.c` and friends.
 *
 * ## A class is a type
 *
 * [BoaClass] extends [BoaType], which is what makes `isinstance(alice,
 * Person)`, `type(alice)`, `x: Person = alice` annotation enforcement, and
 * `when x: is Person` all work with no new plumbing — each of those already
 * routes through [BoaType.matches].
 *
 * ## What lives elsewhere
 *
 * Instantiation is *not* here. Calling a class runs `__init__`, which needs
 * the interpreter's keyword-aware call machinery, so it lives in
 * `Evaluator.invokeCallee` beside the existing user-function branch. This file
 * stays free of any dependency on the interpreter.
 */

/**
 * A user-defined class.
 *
 * @property bases The direct base classes, in declaration order. Empty only
 *                 for [OBJECT] itself; every other class gets at least
 *                 `object`, supplied by the interpreter when the source names
 *                 no bases.
 * @property dict  Names bound in the class body: methods, class attributes,
 *                 and anything else the body assigned.
 */
class BoaClass(
    name: String,
    val bases: List<BoaClass>,
    val dict: LinkedHashMap<String, Any?>
) : BoaType(name) {

    /**
     * The method resolution order — this class first, then every ancestor in
     * C3 linearization order, exactly as CPython computes it.
     *
     * C3 rather than a depth-first walk from the start: the two agree for
     * single inheritance but diverge on diamonds, and a wrong MRO fails
     * silently by calling the wrong override. Doing it correctly once is
     * cheaper than shipping an approximation and unpicking it later.
     */
    val mro: List<BoaClass> = linearize(this, bases)

    /**
     * `isinstance(v, this)`.
     *
     * [OBJECT] matches everything, since in Python every value is an
     * `object` — including ints, strings and builtin containers, which are
     * not [BoaInstance]s.
     */
    override fun matches(v: Any?): Boolean =
        this === OBJECT || (v is BoaInstance && this in v.cls.mro)

    /** `issubclass(this, other)`. */
    fun isSubclassOf(other: BoaClass): Boolean = other in mro

    /**
     * The first binding for [name] across the MRO, or null when no class in
     * the chain defines it. Note that a legitimately-`None` class attribute
     * is indistinguishable from absence here; callers that need to tell them
     * apart use [lookupOwner].
     */
    fun lookup(name: String): Any? {
        for (cls in mro) if (cls.dict.containsKey(name)) return cls.dict[name]
        return null
    }

    /**
     * The class in the MRO that actually defines [name], or null if none
     * does. Used when binding a method, so an inherited method reports its
     * *defining* class — `<bound method Animal.speak of <Dog object ...>>`,
     * matching CPython.
     */
    fun lookupOwner(name: String): BoaClass? {
        for (cls in mro) if (cls.dict.containsKey(name)) return cls
        return null
    }

    override fun toString(): String = "<class '$name'>"

    companion object {

        /**
         * The root of every class hierarchy, and the implicit base of any
         * class declared without one.
         *
         * Its dict is empty: `object`'s behaviors (default `__repr__`,
         * identity `__eq__`, and so on) are supplied by the runtime's
         * fallbacks rather than by entries here, so a user class that
         * overrides none of them costs nothing to look up.
         */
        val OBJECT = BoaClass("object", emptyList(), LinkedHashMap())

        /**
         * C3 linearization — CPython's algorithm, and Dylan's before it.
         *
         * Merges the MROs of every base plus the base list itself, repeatedly
         * taking the first head that appears in no other sequence's tail. A
         * head that always appears in some tail means the hierarchy cannot be
         * ordered consistently, which is the `TypeError` CPython raises at
         * class-creation time.
         */
        private fun linearize(cls: BoaClass, bases: List<BoaClass>): List<BoaClass> {
            if (bases.isEmpty()) return listOf(cls)

            val pending = ArrayList<ArrayList<BoaClass>>()
            for (base in bases) pending.add(ArrayList(base.mro))
            pending.add(ArrayList(bases))

            val result = ArrayList<BoaClass>()
            result.add(cls)

            while (true) {
                pending.removeAll { it.isEmpty() }
                if (pending.isEmpty()) return result

                var head: BoaClass? = null
                for (seq in pending) {
                    val candidate = seq[0]
                    // A valid head appears in no other sequence's tail.
                    if (pending.none { it.indexOf(candidate) > 0 }) {
                        head = candidate
                        break
                    }
                }

                if (head == null) {
                    throw TypeError(
                        "Cannot create a consistent method resolution order (MRO) " +
                                "for bases " + bases.joinToString(", ") { it.name }
                    )
                }

                result.add(head)
                for (seq in pending) {
                    if (seq.isNotEmpty() && seq[0] === head) seq.removeAt(0)
                }
            }
        }
    }
}

/**
 * An instance of a [BoaClass].
 *
 * [dict] holds the per-instance attributes. Attribute *reads* fall through to
 * the class MRO when the instance dict misses; attribute *writes* always land
 * here, never on the class — the data-descriptor precedence that would change
 * that arrives with the descriptor protocol.
 */
class BoaInstance(val cls: BoaClass) {

    val dict = LinkedHashMap<String, Any?>()

    /**
     * CPython's default instance repr, minus the module prefix.
     *
     * CPython renders `<__main__.Person object at 0x...>`; Boa has no module
     * system, so the prefix is omitted — the same deviation, documented for
     * the same reason, as `Evaluator.calleeDesc`.
     *
     * The address is the JVM identity hash rather than a real memory address,
     * which is the closest honest analogue: distinct objects get distinct
     * values and the value is stable for an object's lifetime, which is all
     * the repr promises.
     */
    override fun toString(): String =
        "<${cls.name} object at 0x%012x>".format(System.identityHashCode(this))
}

/**
 * A user-defined method bound to its receiver — the value `alice.greet`
 * produces.
 *
 * Distinct from `BoaBoundMethod`, which wraps a *builtin* method: that type
 * dispatches straight into a Kotlin lambda and reprs as
 * `<built-in method ...>`, while this one carries a [BoaFunction] that the
 * interpreter's ordinary call machinery invokes with [receiver] prepended.
 *
 * @property owner The class in the MRO that defines [func], which is not
 *                 necessarily the receiver's own class. An inherited method
 *                 reports where it was defined, as CPython does.
 */
class BoaMethod(
    val func: BoaFunction,
    val receiver: Any?,
    val owner: BoaClass
) {

    /**
     * Python's bound-method equality: two bindings are equal when they wrap
     * the same function and the same receiver, but they are never *identical*
     * — each attribute access mints a fresh binding. So `a.greet == a.greet`
     * is True while `a.greet is a.greet` is False, matching CPython and the
     * behavior already pinned for builtin bound methods.
     */
    override fun equals(other: Any?): Boolean =
        other is BoaMethod &&
                other.func === func &&
                Py.identical(other.receiver, receiver)

    override fun hashCode(): Int =
        System.identityHashCode(func) * 31 + System.identityHashCode(receiver)

    override fun toString(): String =
        "<bound method ${owner.name}.${func.name} of ${Py.repr(receiver)}>"
}