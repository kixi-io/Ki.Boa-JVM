package io.kixi.boa.expr

import io.kixi.KiException
import io.kixi.boa.Interop
import io.kixi.text.ParseException
import io.kixi.types.BagFunction
import io.kixi.types.Member
import io.kixi.types.TypeBag
import io.kixi.types.TypeBags
import io.kixi.types.ValueType
import io.kixi.uom.IncompatibleUnitsException
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap

/**
 * Boa's side of Ki type bags (`io.kixi.types`; `docs/BoaTypeBags-design.md`):
 * the same three paths KS has. A bag's literals (`.dna("ATG")`) are read by
 * the bag when evaluated, with no import. Its values' members (`seq.gc`,
 * `seq.slice(1, 4)`) come from the registry. Its functions, constants and
 * types arrive with `import ki.bio`. Bags are found and activated by
 * Ki.Core's [TypeBags]; Boa has no code for any particular domain.
 *
 * Values cross the seam as everywhere else in Boa ([Interop]): arguments go
 * to the bag as Kotlin values (an int as a Long), results come back as Boa
 * values, and a bag value passes through both unchanged.
 */
internal object Bags {

    /** Boa's own runtime values, which are never bag values: checked first, so they never reach the registry. */
    private fun isBoaInternal(v: Any): Boolean = v.javaClass.name.startsWith("io.kixi.boa.expr.")

    /** The bag type of [v], or null when [v] is not a bag value. */
    fun typeOf(v: Any?): ValueType<Any>? =
        if (v == null || isBoaInternal(v)) null else TypeBags.typeFor(v)

    fun isValue(v: Any?): Boolean = typeOf(v) != null

    // ── literals ────────────────────────────────────────────────────────────

    /**
     * Reads a literal (`.dna("ATG")`, whole) through its bag, which is
     * activated by the reference. A literal no bag reads is a NameError, like
     * an unknown name; text the bag refuses is a ValueError.
     */
    fun literal(text: String, pos: Int): Any {
        val name = text.drop(1).takeWhile { it.isLetter() }
        val type = TypeBags.literal(name) ?: throw NameError(
            if (name.lowercase() in TypeBags.RESERVED_LITERALS) ".$name(…) is a KD literal Boa doesn't read"
            else "no type bag reads .$name(…)" + available(),
            pos
        )
        // The inside is KD, whose strings take double quotes; a Python habit
        // (.smiles('CCO')) would reach the bag as a bare token and fail obscurely.
        // When the bag also reads the text bare (.dna(ATG), as KS writes a
        // sequence), the hint offers that form first.
        val inside = text.substringAfter('(').substringBeforeLast(')').trim()
        if (inside.length >= 2 && inside.startsWith('\'') && inside.endsWith('\'')) {
            val body = inside.substring(1, inside.length - 1).replace("\\'", "'")
            val quoted = ".$name(\"" + body.replace("\\", "\\\\").replace("\"", "\\\"") + "\")"
            val bare = ".$name($body)"
            val readsBare = body.isNotEmpty() && body.none { it.isWhitespace() || it in "\"'()`" } &&
                runCatching { type.parse(bare) }.isSuccess
            throw ValueError(
                if (readsBare) "a type bag literal is KD, so its text is bare or in double quotes: $bare or $quoted"
                else "a type bag literal is KD, so its text takes double quotes: $quoted"
            )
        }
        return run(".$name literal") { type.parse(text) }
    }

    /** The bags a script could import, active or not; naming them activates none. */
    fun available(): String {
        val names = TypeBags.available
        return if (names.isEmpty()) " (no type bags are available)" else " (available: ${names.joinToString()})"
    }

    // ── the value protocol ──────────────────────────────────────────────────

    /** `repr`: the literal, which reads back (`.dna("ATG")`), or the value's own text when its type has none. */
    fun repr(v: Any): String = TypeBags.format(v) ?: v.toString()

    /**
     * `str`: the value's own text, as KS shows it (`C6H12O6`, a sequence's
     * letters), Python's split between `str` and `repr`; the literal when the
     * class has no text of its own (only `Object.toString`).
     */
    fun str(v: Any): String =
        if (v.javaClass.getMethod("toString").declaringClass == Any::class.java) repr(v) else v.toString()

    /** A bag value's `length` when its type has that property: what `len()` and truth use. */
    fun length(v: Any): BigInteger? {
        val m = TypeBags.member(v, "length") ?: return null
        if (!m.isProperty) return null
        return Py.asBigInt(Interop.toBoa(run("length") { m.invoke(v, emptyList()) }))
    }

    /** Truth: a value with a `length` is false when it is 0, as a Python object with `__len__`; otherwise true. */
    fun truthy(v: Any): Boolean = length(v)?.let { it.signum() != 0 } ?: true

    /**
     * `item in container` for a bag value whose type has a one-argument
     * `contains`, or null when it has none.
     */
    fun contains(container: Any, item: Any?): Boolean? {
        val m = TypeBags.member(container, "contains") ?: return null
        val arity = m.arity ?: return null
        if (1 !in arity) return null
        return Py.truthy(run("contains()") { m.invoke(container, listOf(Interop.toKotlin(item))) })
    }

    /**
     * `<` and friends: two values of one ordered bag type compare by their
     * sort keys, as KQ and RevDB's indexes order them. Null when the two are
     * not that (the caller raises Python's TypeError naming both types).
     */
    fun compare(a: Any?, b: Any?): Int? {
        val l = typeOf(a) ?: return null
        val r = typeOf(b) ?: return null
        if (l !== r || !l.ordered) return null
        val c = java.util.Arrays.compareUnsigned(l.sortKey(a!!), l.sortKey(b!!))
        return if (c < 0) -1 else if (c > 0) 1 else 0
    }

    // ── members ─────────────────────────────────────────────────────────────

    /** Returned by [member] when the value's type has no such member. */
    val NO_MEMBER = Any()

    /** `v.name`: a property's value, or a method bound to [v]; [NO_MEMBER] when the type has none. */
    fun member(v: Any, name: String): Any? {
        val m = TypeBags.member(v, name) ?: return NO_MEMBER
        if (m.isProperty) return Interop.toBoa(run(name) { m.invoke(v, emptyList()) })
        return method(v, m)
    }

    private fun method(v: Any, m: Member<Any>): BoaBoundMethod {
        val typeName = typeOf(v)?.name ?: v.javaClass.simpleName
        return BoaBoundMethod(m.name, typeName, v) { recv, args, kwargs, _ ->
            checkCall(m.name, m.arity ?: 0..0, args, kwargs)
            Interop.toBoa(run("${m.name}()") { m.invoke(recv!!, args.map { Interop.toKotlin(it) }) })
        }
    }

    /** CPython's arity wording for a function of [arity] given [args]. */
    private fun checkCall(name: String, arity: IntRange, args: List<Any?>, kwargs: Map<String, Any?>) {
        if (kwargs.isNotEmpty()) throw TypeError("$name() takes no keyword arguments")
        if (args.size in arity) return
        val n = args.size
        throw TypeError(
            when {
                arity.first == arity.last -> when (arity.first) {
                    0 -> "$name() takes no arguments ($n given)"
                    1 -> "$name() takes exactly one argument ($n given)"
                    else -> "$name() takes exactly ${arity.first} arguments ($n given)"
                }
                n < arity.first -> "$name() takes at least ${arity.first} argument${if (arity.first == 1) "" else "s"} ($n given)"
                else -> "$name() takes at most ${arity.last} argument${if (arity.last == 1) "" else "s"} ($n given)"
            }
        )
    }

    // ── types ───────────────────────────────────────────────────────────────

    /**
     * A bag type as a Boa type object: `isinstance(s, DNA)`, `type(s) is DNA`,
     * annotations, and construction from text (`DNA("ATG")` reads the
     * literal `.dna("ATG")`). One object per bag type for the life of the
     * JVM, so `type(s) is DNA` holds across imports and interpreters.
     */
    class BagType(val valueType: ValueType<*>) : BoaType(
        valueType.name,
        { valueType.kotlinClass.isInstance(it) },
        { args -> construct(valueType, args) }
    )

    private val typeObjects = ConcurrentHashMap<ValueType<*>, BagType>()

    fun typeObject(t: ValueType<*>): BagType = typeObjects.computeIfAbsent(t) { BagType(it) }

    private fun construct(t: ValueType<*>, args: List<Any?>): Any? {
        val name = t.name
        if (args.size != 1) throw TypeError("$name() takes exactly one argument (${args.size} given)")
        val a = args[0]
        return when {
            t.kotlinClass.isInstance(a) -> a
            a !is String -> throw TypeError("$name() argument must be str, not '${Py.typeName(a)}'")
            t.literals.isEmpty() -> throw TypeError("$name has no literal to read text with")
            else -> run("$name()") {
                val quoted = a.replace("\\", "\\\\").replace("\"", "\\\"")
                t.parse(".${t.literals[0]}(\"$quoted\")")
            }
        }
    }

    // ── modules ─────────────────────────────────────────────────────────────

    /**
     * The namespace of module `ki.<bag>`: the bag's functions as builtin
     * functions, its constants, and its types as type objects.
     */
    fun moduleAttributes(bag: TypeBag): Map<String, Any?> {
        val attrs = LinkedHashMap<String, Any?>()
        for (f in bag.functions) attrs[f.name] = function(f)
        for ((k, v) in bag.constants) attrs[k] = Interop.toBoa(v)
        for (t in bag.types) attrs[t.name] = typeObject(t)
        return attrs
    }

    private fun function(f: BagFunction): BoaCallable =
        BoaCallable(f.name, 0, -1, null) { args, kwargs, _ ->
            checkCall(f.name, f.arity, args, kwargs)
            Interop.toBoa(run("${f.name}()") { f.invoke(args.map { Interop.toKotlin(it) }) })
        }

    // ── errors ──────────────────────────────────────────────────────────────

    /**
     * Runs bag code, turning its exceptions into Python's: bad input
     * (`KiException`, `IllegalArgumentException`) is a ValueError, a unit
     * mismatch or an argument of the wrong class a TypeError, an index out of
     * range an IndexError, arithmetic ZeroDivisionError or OverflowError;
     * anything else is a RuntimeError naming [what] failed.
     */
    private inline fun <T> run(what: String, block: () -> T): T = try {
        block()
    } catch (e: BoaError) {
        throw e
    } catch (e: IncompatibleUnitsException) {
        throw TypeError(message(e))
    } catch (e: IndexOutOfBoundsException) {
        throw IndexError(message(e))
    } catch (e: ArithmeticException) {
        if (message(e).contains("zero", ignoreCase = true)) throw ZeroDivisionError("division by zero")
        throw OverflowError(message(e))
    } catch (e: KiException) {
        throw ValueError(message(e))
    } catch (e: IllegalArgumentException) {
        throw ValueError(message(e))
    } catch (e: IllegalStateException) {
        throw ValueError(message(e))
    } catch (e: ClassCastException) {
        throw TypeError("bad argument type for $what")
    } catch (e: Exception) {
        throw RuntimeError("$what failed: ${message(e)}")
    }

    /**
     * The bag's own words. A [ParseException]'s message is decorated
     * (`ParseException "Not a Seq: AXG" index: 3`), so its text is taken from
     * inside the quotes.
     */
    private fun message(e: Throwable): String {
        val m = e.message ?: return e.javaClass.simpleName
        val head = "${e.javaClass.simpleName} \""
        if (e is ParseException && m.startsWith(head)) {
            val end = m.lastIndexOf('"')
            if (end >= head.length) return m.substring(head.length, end)
        }
        return m
    }
}
