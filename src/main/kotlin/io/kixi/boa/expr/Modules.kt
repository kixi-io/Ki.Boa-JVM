package io.kixi.boa.expr

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.util.concurrent.ConcurrentHashMap

/**
 * A module: what `import math` binds. Its attributes are its namespace;
 * scripts may read and (as in Python) assign them.
 *
 * @property isPackage True when submodules may be imported through it
 *                     (`ki`, whose submodules are the type bags).
 */
class BoaModule(
    val name: String,
    val attrs: LinkedHashMap<String, Any?> = LinkedHashMap(),
    val isPackage: Boolean = false,
    /**
     * Where a user module lives: a module's `.boa` file, or the folder of a
     * package or crate. Null for a built-in module.
     */
    val location: java.nio.file.Path? = null,
    /** True for a crate: the `crate a.b` files of one folder, one namespace (`docs/BoaCrates-design.md`). */
    val isCrate: Boolean = false
) {
    /**
     * True when [attr] is one of this crate's internal names: a name with a
     * leading underscore, which every file of the crate sees and nothing
     * outside it may import or read (`_fit_line`). Dunder names
     * (`__doc__`, `__all__`) are not internal. Always false for a module,
     * where Python's underscore is only advice.
     */
    fun isInternal(attr: String): Boolean =
        isCrate && attr.startsWith("_") && !(attr.startsWith("__") && attr.endsWith("__"))

    /**
     * The names `from m import *` and `use m.*` bind: the module's
     * `__all__` when it has one (each must exist, as in CPython), else every
     * name without a leading underscore.
     */
    fun starNames(): List<String> {
        val all = attrs["__all__"] ?: return attrs.keys.filter { !it.startsWith("_") }
        return Py.iterator(all).asSequence().map { n ->
            val s = n as? String ?: throw TypeError(
                "Item in $name.__all__ must be str, not ${Py.typeName(n)}"
            )
            if (!attrs.containsKey(s)) throw AttributeError("module '$name' has no attribute '$s'")
            if (isInternal(s)) throw ImportError("ImportError", "'$s' in $name.__all__ is internal to crate $name")
            s
        }.toList()
    }

    /** CPython's reprs (`<module 'math' (built-in)>`, `<module 'helpers' from '...'>`), and `(crate)` for a crate. */
    override fun toString(): String = when {
        location == null -> "<module '$name' (built-in)>"
        isCrate -> "<module '$name' (crate) from '$location'>"
        isPackage && attrs["__file__"] is String -> "<module '$name' from '${attrs["__file__"]}'>"
        isPackage -> "<module '$name' (namespace) from ['$location']>"
        else -> "<module '$name' from '$location'>"
    }
}

/**
 * The built-in modules `import` can load (`docs/BoaFoundations-design.md`
 * section 3), by dotted name. A host extends the table with [register];
 * each interpreter builds its own module objects from the factories (and
 * caches them, as `sys.modules` does), so module state never leaks between
 * interpreters. The user's own `.boa` modules and crates are found on disk
 * by the interpreter's module loader (`docs/BoaCrates-design.md`), after
 * these, so a file cannot shadow a built-in module.
 */
object Modules {

    private val factories = ConcurrentHashMap<String, (io.kixi.boa.Interpreter) -> Map<String, Any?>>()

    init {
        register("math") { MathModule.attributes() }
        register("io") { IoModule.attributes() }
        register("pathlib") { BoaPath.module() }
        register("os") { OsModule.os() + FileTools.os() + ("path" to BoaModule("os.path", LinkedHashMap(OsModule.path()))) }
        register("glob") { FileTools.glob() }
        register("shutil") { FileTools.shutil() }
        register("tempfile") { FileTools.tempfile() }
        register("os.path") { OsModule.path() }
        register("posixpath") { OsModule.path() }
        register("ki.io") { KiIO.attributes() }
        register("ki.kd") { BoaTag.module() }
        register("typing") { Typing.module() }
        register("operator") { OperatorModule.attributes() }
        register("functools") { FunctoolsModule.attributes() }
        register("copy") { CopyModule.attributes() }
        register("_string") { StringModule.attributes() }
        register("contextvars") { ContextVarsModule.attributes() }
        register("types") { TypesModule.attributes() }
        register("hashlib") { HashlibModule.attributes() }
        register("base64") { Base64Module.attributes() }
        register("binascii") { mapOf("Error" to Base64Module.ERROR) }
        register("uuid") { UuidModule.attributes() }
        register("__future__") { Typing.futureModule() }
        registerFor("sys") { SysModule.attributes(it) }
        registerFor("importlib") { interp ->
            linkedMapOf(
                "import_module" to BoaCallable("import_module", 1, 2, setOf("package")) { a, _, _ ->
                    val name = a[0] as? String ?: throw TypeError("module name must be str, not ${Py.typeName(a[0])}")
                    if (name.startsWith(".")) throw BoaUnsupported("relative import_module is not supported in Boa")
                    interp.importModule(name)
                },
                "invalidate_caches" to BoaCallable("invalidate_caches", 0, 0) { _ -> null }
            )
        }
        register("time") { TimeModule.attributes() }
        register("datetime") { DateTimeModule.attributes() }
        register("random") { RandomModule.attributes() }
        register("statistics") { StatisticsModule.attributes() }
        register("re") { ReModule.attributes() }
        register("json") { JsonModule.attributes() }
        register("csv") { CsvModule.attributes() }
        register("_collections") { CollectionsModule.attributes() }
    }

    /**
     * Makes `import [name]` load a module whose namespace [attributes]
     * builds (called once per interpreter that imports it). A dotted name
     * (`ki.bio`) makes its parents importable packages.
     */
    @JvmStatic
    fun register(name: String, attributes: () -> Map<String, Any?>) {
        factories[name] = { _ -> attributes() }
    }

    /**
     * [register] for a module whose namespace belongs to the interpreter
     * importing it: `sys`, whose `argv` and `stdout` are that interpreter's.
     */
    internal fun registerFor(name: String, attributes: (io.kixi.boa.Interpreter) -> Map<String, Any?>) {
        factories[name] = attributes
    }

    /** True when some registered module lives under [name] (`ki` for `ki.bio`). */
    private fun hasSubmodules(name: String): Boolean = factories.keys.any { it.startsWith("$name.") }

    /**
     * `ki.<bag>` names a Ki type bag (`docs/BoaTypeBags-design.md`); the bag
     * name, or null for any other module name.
     */
    private fun bagName(name: String): String? =
        if (name.startsWith("ki.") && name.indexOf('.', 3) < 0) name.substring(3) else null

    /** True when `import [name]` would find a module (or package). */
    internal fun exists(name: String): Boolean =
        factories.containsKey(name) || hasSubmodules(name) || name == "ki" ||
                bagName(name)?.let { it in io.kixi.types.TypeBags.available } == true ||
                librarySource(name) != null

    private val librarySources = ConcurrentHashMap<String, java.util.Optional<String>>()

    /**
     * The source of a standard library module written in Boa itself
     * (`itertools`, `functools`): the resource `io/kixi/boa/lib/<name>.boa`,
     * or for a package (`collections`, whose submodule is `collections.abc`)
     * `io/kixi/boa/lib/<name>/__init__.boa`; null when there is neither.
     * These load after the Kotlin modules registered here, so a
     * name is either one or the other; a Boa-source module may import a
     * Kotlin helper (`_collections`), as CPython's `collections` imports
     * `_collections`. Read once per process; each interpreter runs its own
     * copy, so module state never leaks between interpreters.
     */
    internal fun librarySource(name: String): String? = librarySources.computeIfAbsent(name) {
        val path = "/io/kixi/boa/lib/${name.replace('.', '/')}"
        val text = (Modules::class.java.getResourceAsStream("$path.boa")
            ?: Modules::class.java.getResourceAsStream("$path/__init__.boa"))
            ?.use { String(it.readAllBytes(), Charsets.UTF_8) }
        java.util.Optional.ofNullable(text)
    }.orElse(null)

    /** True when the library module [name] is a package (`lib/<name>/__init__.boa`), so its submodules import. */
    internal fun isLibraryPackage(name: String): Boolean =
        Modules::class.java.getResource("/io/kixi/boa/lib/${name.replace('.', '/')}.boa") == null &&
            Modules::class.java.getResource("/io/kixi/boa/lib/${name.replace('.', '/')}/__init__.boa") != null

    /** A new module object for [name], imported by [interpreter], or null when no module of that name exists. */
    internal fun create(name: String, interpreter: io.kixi.boa.Interpreter): BoaModule? {
        val factory = factories[name]
        val pkg = hasSubmodules(name) || name == "ki"
        if (factory == null) bagName(name)?.let { b ->
            // Importing the module activates the bag (and the bags it requires).
            val bag = io.kixi.types.TypeBags.byName(b) ?: return null
            return BoaModule(name, LinkedHashMap(Bags.moduleAttributes(bag)))
        }
        if (factory == null && !pkg) return null
        val attrs = LinkedHashMap<String, Any?>()
        if (factory != null) attrs.putAll(factory(interpreter))
        return BoaModule(name, attrs, isPackage = pkg)
    }
}

/**
 * Python's `math`, CPython 3.12 semantics: float results computed by the
 * JVM's `Math` (the same C library behavior CPython wraps), `floor`/`ceil`/
 * `trunc` returning ints, exact `fsum`, and CPython's domain and range
 * errors (`math domain error`, `math range error`).
 */
internal object MathModule {

    /** A real argument as a double, with CPython's TypeError for anything else. */
    private fun real(v: Any?): Double = when (v) {
        // An int or float subclass (an IntEnum member) as its value; another object by `__float__` or `__index__`.
        is BoaInstance -> when {
            v.payload != null -> real(v.payload)
            SpecialMethods.defines(v, "__float__") || SpecialMethods.defines(v, "__index__") -> SpecialMethods.toFloat(v)
            else -> throw TypeError("must be real number, not ${Py.typeName(v)}")
        }
        is Boolean -> if (v) 1.0 else 0.0
        is BigInteger -> {
            val d = v.toDouble()
            if (d.isInfinite()) throw OverflowError("int too large to convert to float")
            d
        }
        is Double -> v
        is BigDecimal -> v.toDouble()
        else -> throw TypeError("must be real number, not ${Py.typeName(v)}")
    }

    /** An integer argument, with CPython's message for a float. */
    private fun integer(v: Any?): BigInteger = Py.asBigInt(BuiltinBases.unwrap(v))
        ?: throw TypeError("'${Py.typeName(v)}' object cannot be interpreted as an integer")

    /** A float result: NaN from a non-NaN input is a domain error, ∞ from finite inputs a range error. */
    private fun checked(result: Double, vararg inputs: Double): Double {
        if (result.isNaN() && inputs.none { it.isNaN() }) throw ValueError("math domain error")
        if (result.isInfinite() && inputs.all { it.isFinite() }) throw OverflowError("math range error")
        return result
    }

    private fun f1(name: String, op: (Double) -> Double) = name to BoaCallable(name, 1, 1) { a ->
        val x = real(a[0])
        checked(op(x), x)
    }

    private fun f2(name: String, op: (Double, Double) -> Double) = name to BoaCallable(name, 2, 2) { a ->
        val x = real(a[0])
        val y = real(a[1])
        checked(op(x, y), x, y)
    }

    /** `floor`/`ceil`/`trunc`: an int, exact for ints and Decs. */
    private fun rounding(name: String, mode: RoundingMode) = name to BoaCallable(name, 1, 1) { a ->
        when (val v = a[0]) {
            is Boolean, is BigInteger -> Py.asBigInt(v)
            is BigDecimal -> v.setScale(0, mode).toBigIntegerExact()
            else -> {
                val d = real(v)
                if (d.isNaN()) throw ValueError("cannot convert float NaN to integer")
                if (d.isInfinite()) throw OverflowError("cannot convert float infinity to integer")
                BigDecimal(d).setScale(0, mode).toBigIntegerExact()
            }
        }
    }

    private fun domain(ok: Boolean) {
        if (!ok) throw ValueError("math domain error")
    }

    fun attributes(): Map<String, Any?> = mathAttributes().also { it.putAll(MathExtra.attributes()) }

    private fun mathAttributes(): LinkedHashMap<String, Any?> = linkedMapOf(
        "pi" to Math.PI, "e" to Math.E, "tau" to 2 * Math.PI,
        "inf" to Double.POSITIVE_INFINITY, "nan" to Double.NaN,

        f1("sqrt") { domain(it >= 0 || it.isNaN()); Math.sqrt(it) },
        f1("exp") { Math.exp(it) },
        f1("log10") { domain(it > 0 || it.isNaN()); Math.log10(it) },
        f1("log2") { domain(it > 0 || it.isNaN()); Math.log(it) / Math.log(2.0) },
        f1("fabs") { Math.abs(it) },
        f1("sin") { Math.sin(it) }, f1("cos") { Math.cos(it) }, f1("tan") { Math.tan(it) },
        f1("asin") { domain(it in -1.0..1.0 || it.isNaN()); Math.asin(it) },
        f1("acos") { domain(it in -1.0..1.0 || it.isNaN()); Math.acos(it) },
        f1("atan") { Math.atan(it) },
        f1("sinh") { Math.sinh(it) }, f1("cosh") { Math.cosh(it) }, f1("tanh") { Math.tanh(it) },
        f1("degrees") { Math.toDegrees(it) }, f1("radians") { Math.toRadians(it) },
        f2("atan2") { y, x -> Math.atan2(y, x) },
        f2("pow") { x, y -> domain(!(x == 0.0 && y < 0)); Math.pow(x, y) },
        f2("copysign") { x, y -> Math.copySign(x, y) },
        f2("fmod") { x, y -> domain(y != 0.0 && !x.isInfinite()); x % y },   // Kotlin's % is C's fmod
        rounding("floor", RoundingMode.FLOOR),
        rounding("ceil", RoundingMode.CEILING),
        rounding("trunc", RoundingMode.DOWN),

        "log" to BoaCallable("log", 1, 2) { a ->
            val x = real(a[0])
            domain(x > 0 || x.isNaN())
            if (a.size == 1) Math.log(x)
            else {
                val b = real(a[1])
                domain(b > 0 && b != 1.0)
                Math.log(x) / Math.log(b)
            }
        },
        "hypot" to BoaCallable("hypot", 0, -1) { a ->
            var acc = 0.0
            for (v in a) acc = Math.hypot(acc, real(v))
            acc
        },
        "isfinite" to BoaCallable("isfinite", 1, 1) { a -> real(a[0]).isFinite() },
        "isinf" to BoaCallable("isinf", 1, 1) { a -> real(a[0]).isInfinite() },
        "isnan" to BoaCallable("isnan", 1, 1) { a -> real(a[0]).isNaN() },
        "isclose" to BoaCallable("isclose", 2, 2, setOf("rel_tol", "abs_tol"), "isclose") { a, kw, _ ->
            val x = real(a[0])
            val y = real(a[1])
            val rel = kw["rel_tol"]?.let { real(it) } ?: 1e-9
            val abs = kw["abs_tol"]?.let { real(it) } ?: 0.0
            if (rel < 0 || abs < 0) throw ValueError("tolerances must be non-negative")
            when {
                x == y -> true
                x.isInfinite() || y.isInfinite() -> false
                else -> {
                    val diff = Math.abs(x - y)
                    diff <= Math.abs(rel * y) || diff <= Math.abs(rel * x) || diff <= abs
                }
            }
        },
        // Exact: the doubles' true values summed as decimals, rounded once.
        "fsum" to BoaCallable("fsum", 1, 1) { a ->
            var acc = BigDecimal.ZERO
            var special: Double? = null
            for (v in Py.iterator(a[0])) {
                val d = real(v)
                if (!d.isFinite()) special = (special ?: 0.0) + d else acc = acc.add(BigDecimal(d))
            }
            special ?: acc.toDouble()
        },
        "prod" to BoaCallable("prod", 1, 1, setOf("start"), "prod") { a, kw, _ ->
            var acc: Any? = kw["start"] ?: BigInteger.ONE
            for (v in Py.iterator(a[0])) acc = Ops.binary(TokenType.STAR, acc, v)
            acc
        },
        "factorial" to BoaCallable("factorial", 1, 1) { a ->
            val n = integer(a[0])
            if (n.signum() < 0) throw ValueError("factorial() not defined for negative values")
            var acc = BigInteger.ONE
            var i = BigInteger.TWO
            while (i <= n) { acc = acc.multiply(i); i = i.add(BigInteger.ONE) }
            acc
        },
        "gcd" to BoaCallable("gcd", 0, -1) { a -> a.fold(BigInteger.ZERO) { g, v -> g.gcd(integer(v)) } },
        "lcm" to BoaCallable("lcm", 0, -1) { a ->
            a.fold(BigInteger.ONE) { l, v ->
                val n = integer(v).abs()
                if (l.signum() == 0 || n.signum() == 0) BigInteger.ZERO else l.multiply(n).divide(l.gcd(n))
            }
        },
        "comb" to BoaCallable("comb", 2, 2) { a -> combinations(integer(a[0]), integer(a[1])) },
        "perm" to BoaCallable("perm", 1, 2) { a ->
            val n = integer(a[0])
            val k = if (a.size == 2) integer(a[1]) else n
            if (n.signum() < 0) throw ValueError("n must be a non-negative integer")
            if (k.signum() < 0) throw ValueError("k must be a non-negative integer")
            if (k > n) BigInteger.ZERO
            else {
                var acc = BigInteger.ONE
                var i = n.subtract(k).add(BigInteger.ONE)
                while (i <= n) { acc = acc.multiply(i); i = i.add(BigInteger.ONE) }
                acc
            }
        }
    )

    private fun combinations(n: BigInteger, k: BigInteger): BigInteger {
        if (n.signum() < 0) throw ValueError("n must be a non-negative integer")
        if (k.signum() < 0) throw ValueError("k must be a non-negative integer")
        if (k > n) return BigInteger.ZERO
        val kk = k.min(n.subtract(k))
        var acc = BigInteger.ONE
        var i = BigInteger.ZERO
        while (i < kk) {
            acc = acc.multiply(n.subtract(i)).divide(i.add(BigInteger.ONE))
            i = i.add(BigInteger.ONE)
        }
        return acc
    }
}
