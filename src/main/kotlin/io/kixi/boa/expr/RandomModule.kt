package io.kixi.boa.expr

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Python's `random`, CPython 3.12's generator and algorithms, so a seeded
 * script draws CPython's exact numbers: a plate layout randomized with
 * `random.seed(42)` comes out the same in Boa and in CPython.
 *
 * - The Mersenne Twister of CPython's `_random` (`init_by_array` over the
 *   32-bit words of `abs(seed)`; `random()` from two 32-bit outputs;
 *   `getrandbits` word by word, least significant first).
 * - `seed(str)`, `seed(bytes)`: version 2, the text's UTF-8 bytes followed
 *   by their SHA-512 digest, read as one big-endian int; version 1 too.
 *   `seed(float)` seeds with the float's hash, as CPython does. An
 *   unseeded generator seeds from the system's entropy.
 * - `randrange`, `randint`, `choice`, `shuffle`, `sample` through
 *   `_randbelow` (rejection sampling on `getrandbits`); `choices` with
 *   `weights`, `cum_weights` and `k`; `uniform`, `triangular`, `gauss`,
 *   `normalvariate`, `lognormvariate`, `expovariate`, `vonmisesvariate`,
 *   `gammavariate`, `betavariate`, `paretovariate`, `weibullvariate`;
 *   `getrandbits`, `randbytes`, `getstate`, `setstate`.
 * - `Random(seed)` instances with the same methods, and `SystemRandom`.
 *
 * The module-level functions share one generator per interpreter, so
 * concurrent interpreters never draw from each other's sequence.
 *
 * The distributions call [CorrectlyRounded]'s `exp`, `log`, `sin`, `cos`,
 * `acos` and `pow`, so they give the same numbers on every JVM. CPython calls
 * the C library: glibc is correctly rounded in all but about 7 calls in
 * 10,000, so such a draw can differ from CPython's on Linux in its last
 * digit (CPython's own draws differ between Linux and macOS the same way).
 * Every other function is exact. Documented deviation: `binomialvariate`
 * (new in 3.12) is not provided.
 */
internal object RandomModule {

    private val RANDOM_CLASS: NativeType = NativeType(
        "random.Random", "Random", { it is RandomValue && !it.system },
        { a, kw, _ ->
            val p = PyArgs("Random.__init__", listOf("x"), mapOf("x" to null), a, kw)
            RandomValue(system = false).also { it.seed(p["x"], BigInteger.TWO) }
        }
    )

    private val SYSTEM_RANDOM_CLASS: NativeType = NativeType(
        "random.SystemRandom", "SystemRandom", { it is RandomValue && it.system },
        { a, kw, _ ->
            PyArgs("Random.__init__", listOf("x"), mapOf("x" to null), a, kw)
            RandomValue(system = true)
        }
    )

    /** The type of [RandomValue] (`random.Random` or `random.SystemRandom`). */
    fun typeOf(system: Boolean): BoaType = if (system) SYSTEM_RANDOM_CLASS else RANDOM_CLASS

    private val FUNCTIONS = listOf(
        "seed", "random", "uniform", "triangular", "randint", "choice", "randrange", "sample", "shuffle", "choices",
        "normalvariate", "lognormvariate", "expovariate", "vonmisesvariate", "gammavariate", "gauss",
        "betavariate", "paretovariate", "weibullvariate", "getstate", "setstate", "getrandbits", "randbytes"
    )

    /** The module's namespace: the classes, and the functions bound to this interpreter's generator. */
    fun attributes(): Map<String, Any?> {
        val inst = RandomValue(system = false).also { it.seed(null, BigInteger.TWO) }
        val attrs = linkedMapOf<String, Any?>("Random" to RANDOM_CLASS, "SystemRandom" to SYSTEM_RANDOM_CLASS)
        for (name in FUNCTIONS) attrs[name] = inst.attr(name)
        return attrs
    }
}

/**
 * Binds a Python-level function's arguments, with CPython's messages for
 * a function defined in Python (`Random.randint() missing 1 required
 * positional argument: 'b'`). [params] are positional-or-keyword, those in
 * [defaults] optional; [keywordOnly] follow a bare `*`. For a method,
 * counts include `self`, as CPython's do.
 */
internal class PyArgs(
    private val qualname: String,
    private val params: List<String>,
    defaults: Map<String, Any?>,
    args: List<Any?>,
    kwargs: Map<String, Any?>,
    keywordOnly: Map<String, Any?> = emptyMap(),
    method: Boolean = true
) {
    private val values = HashMap<String, Any?>()

    init {
        val self = if (method) 1 else 0
        if (args.size > params.size) {
            val max = params.size + self
            val min = params.count { it !in defaults } + self
            val takes = if (min == max) "$max" else "from $min to $max"
            val given = args.size + self
            throw TypeError(
                "$qualname() takes $takes positional argument${if (max == 1) "" else "s"} but $given ${if (given == 1) "was" else "were"} given"
            )
        }
        for (i in args.indices) values[params[i]] = args[i]
        for ((k, v) in kwargs) {
            when {
                k in params -> {
                    if (values.containsKey(k)) throw TypeError("$qualname() got multiple values for argument '$k'")
                    values[k] = v
                }
                keywordOnly.containsKey(k) -> values[k] = v
                else -> throw TypeError("$qualname() got an unexpected keyword argument '$k'")
            }
        }
        val missing = params.filter { it !in values && it !in defaults }
        if (missing.isNotEmpty()) {
            val names = missing.map { "'$it'" }
            val list = if (names.size == 1) names[0]
            else names.dropLast(1).joinToString(", ") + " and " + names.last()
            throw TypeError(
                "$qualname() missing ${missing.size} required positional argument${if (missing.size == 1) "" else "s"}: $list"
            )
        }
        for ((k, v) in defaults) if (k !in values) values[k] = v
        for ((k, v) in keywordOnly) if (k !in values) values[k] = v
    }

    /** The value bound to [name]. */
    operator fun get(name: String): Any? = values[name]

    /** True when [name] has a value. */
    fun has(name: String): Boolean = values.containsKey(name)
}

/**
 * A `random.Random` (or, with [system], a `random.SystemRandom`): CPython's
 * Mersenne Twister state ([mt], [index]) and `gauss`'s cached second value.
 */
internal class RandomValue(val system: Boolean) : PyObject {

    private val mt = IntArray(N)
    private var index = N + 1
    private var gaussNext: Double? = null

    override val pyType: BoaType get() = RandomModule.typeOf(system)

    override fun pyRepr(): String =
        String.format("<random.%s object at 0x%016x>", if (system) "SystemRandom" else "Random", System.identityHashCode(this).toLong())

    // ── the generator (CPython's _randommodule.c) ──────────────────────────

    /** CPython's `init_genrand`: the state from one 32-bit seed. */
    private fun initGenrand(s: Int) {
        mt[0] = s
        for (i in 1 until N) mt[i] = 1812433253 * (mt[i - 1] xor (mt[i - 1] ushr 30)) + i
        index = N
    }

    /** CPython's `init_by_array`: the state from the 32-bit words of a seed, least significant first. */
    private fun initByArray(key: IntArray) {
        initGenrand(19650218)
        var i = 1
        var j = 0
        var k = maxOf(N, key.size)
        while (k > 0) {
            mt[i] = (mt[i] xor ((mt[i - 1] xor (mt[i - 1] ushr 30)) * 1664525)) + key[j] + j
            i++; j++
            if (i >= N) { mt[0] = mt[N - 1]; i = 1 }
            if (j >= key.size) j = 0
            k--
        }
        k = N - 1
        while (k > 0) {
            mt[i] = (mt[i] xor ((mt[i - 1] xor (mt[i - 1] ushr 30)) * 1566083941)) - i
            i++
            if (i >= N) { mt[0] = mt[N - 1]; i = 1 }
            k--
        }
        mt[0] = 0x80000000.toInt()
    }

    /** The next 32-bit output, unsigned in a Long. */
    private fun genrand(): Long {
        if (index >= N) {
            var kk = 0
            while (kk < N - M) {
                val y = (mt[kk] and UPPER) or (mt[kk + 1] and LOWER)
                mt[kk] = mt[kk + M] xor (y ushr 1) xor (if (y and 1 != 0) MATRIX_A else 0)
                kk++
            }
            while (kk < N - 1) {
                val y = (mt[kk] and UPPER) or (mt[kk + 1] and LOWER)
                mt[kk] = mt[kk + (M - N)] xor (y ushr 1) xor (if (y and 1 != 0) MATRIX_A else 0)
                kk++
            }
            val y = (mt[N - 1] and UPPER) or (mt[0] and LOWER)
            mt[N - 1] = mt[M - 1] xor (y ushr 1) xor (if (y and 1 != 0) MATRIX_A else 0)
            index = 0
        }
        var y = mt[index++]
        y = y xor (y ushr 11)
        y = y xor ((y shl 7) and 0x9d2c5680.toInt())
        y = y xor ((y shl 15) and 0xefc60000.toInt())
        y = y xor (y ushr 18)
        return y.toLong() and 0xffffffffL
    }

    /** `random()`: a float in [0.0, 1.0) with 53 random bits. */
    fun random(): Double {
        if (system) return (BigInteger(1, entropy(7)).shiftRight(3).toLong()) * RECIP_BPF
        val a = genrand() ushr 5
        val b = genrand() ushr 6
        return (a * 67108864.0 + b) * (1.0 / 9007199254740992.0)
    }

    /** `getrandbits(k)`: CPython's word order, least significant first. */
    fun getrandbits(k: Int): BigInteger {
        if (k < 0) throw ValueError("number of bits must be non-negative")
        if (k == 0) return BigInteger.ZERO
        if (system) {
            val n = (k + 7) / 8
            return BigInteger(1, entropy(n)).shiftRight(n * 8 - k)
        }
        if (k <= 32) return BigInteger.valueOf(genrand() ushr (32 - k))
        var result = BigInteger.ZERO
        var bits = k
        var shift = 0
        while (bits > 0) {
            var r = genrand()
            if (bits < 32) r = r ushr (32 - bits)
            result = result.or(BigInteger.valueOf(r).shiftLeft(shift))
            shift += 32
            bits -= 32
        }
        return result
    }

    /** `_randbelow(n)` for n > 0: CPython's `_randbelow_with_getrandbits`. */
    fun randbelow(n: BigInteger): BigInteger {
        val k = n.bitLength()
        var r = getrandbits(k)
        while (r >= n) r = getrandbits(k)
        return r
    }

    /** [randbelow] for a small bound. */
    private fun randbelow(n: Int): Int = randbelow(BigInteger.valueOf(n.toLong())).toInt()

    /** [n] bytes of the system's entropy. */
    private fun entropy(n: Int): ByteArray = ByteArray(n).also { SECURE.nextBytes(it) }

    // ── seeding and state ───────────────────────────────────────────────────

    /** `seed(a, version)`, as `Random.seed` and the C generator's `random_seed` do it. */
    fun seed(a: Any?, version: BigInteger?) {
        gaussNext = null
        if (system) return
        val n: BigInteger? = when {
            a == null -> null
            version == BigInteger.ONE && (a is String || a is BoaBytes) -> {
                val s = if (a is BoaBytes) a.data.map { (it.toInt() and 0xff).toChar() }.joinToString("") else a as String
                val cps = Str.codePoints(s).map { it.codePointAt(0).toLong() }
                var x = if (cps.isEmpty()) 0L else cps[0] shl 7
                for (c in cps) x = (1000003L * x) xor c
                x = x xor cps.size.toLong()
                BigInteger.valueOf(if (x == -1L) -2L else x).let { if (it.signum() < 0) it.add(TWO64) else it }
            }
            version == BigInteger.TWO && (a is String || a is BoaBytes) -> {
                val bytes = if (a is BoaBytes) a.data else (a as String).toByteArray(Charsets.UTF_8)
                BigInteger(1, bytes + MessageDigest.getInstance("SHA-512").digest(bytes))
            }
            a is Boolean || a is BigInteger -> Py.asBigInt(a)!!.abs()
            a is Double -> floatHash(a).let { BigInteger.valueOf(it).let { h -> if (h.signum() < 0) h.add(TWO64) else h } }
            a is String || a is BoaBytes -> Py.hash(a).toLong().let { BigInteger.valueOf(it).let { h -> if (h.signum() < 0) h.add(TWO64) else h } }
            else -> throw TypeError("The only supported seed types are: None,\nint, float, str, bytes, and bytearray.")
        }
        if (n == null) {
            val key = IntArray(N)
            val bytes = entropy(4 * N)
            for (i in 0 until N) key[i] = java.nio.ByteBuffer.wrap(bytes, 4 * i, 4).int
            initByArray(key)
            return
        }
        val words = if (n.signum() == 0) 1 else (n.bitLength() - 1) / 32 + 1
        val key = IntArray(words) { n.shiftRight(32 * it).toInt() }
        initByArray(key)
    }

    /** `getstate()`: `(3, (624 words..., index), gauss_next)`. */
    private fun getstate(): BoaTuple {
        if (system) throw BoaRaise(Exceptions.create(Exceptions.NOT_IMPLEMENTED_ERROR, listOf("System entropy source does not have state.")))
        val words = ArrayList<Any?>(N + 1)
        for (w in mt) words.add(BigInteger.valueOf(w.toLong() and 0xffffffffL))
        words.add(BigInteger.valueOf(index.toLong()))
        return BoaTuple(listOf(BigInteger.valueOf(3), BoaTuple(words), gaussNext))
    }

    /** `setstate(state)`, with CPython's checks. */
    private fun setstate(state: Any?) {
        if (system) throw BoaRaise(Exceptions.create(Exceptions.NOT_IMPLEMENTED_ERROR, listOf("System entropy source does not have state.")))
        val parts = Py.iterator(state).asSequence().toList()
        val version = Ops.getItem(state, BigInteger.ZERO)
        if (!Py.eq(version, BigInteger.valueOf(3)) && !Py.eq(version, BigInteger.TWO)) throw ValueError(
            "state with version ${Py.str(version)} passed to Random.setstate() of version 3"
        )
        if (parts.size != 3) throw ValueError(
            if (parts.size > 3) "too many values to unpack (expected 3)" else "not enough values to unpack (expected 3, got ${parts.size})"
        )
        val internal = parts[1] as? BoaTuple ?: throw TypeError("state vector must be a tuple")
        if (internal.items.size != N + 1) throw ValueError("state vector is the wrong size")
        val v2 = Py.eq(version, BigInteger.TWO)
        val words = IntArray(N)
        for (i in 0 until N) {
            var w = Py.asBigInt(internal.items[i]) ?: throw TypeError("an integer is required")
            if (v2) w = w.mod(TWO32)
            if (w.signum() < 0) throw OverflowError("can't convert negative int to unsigned")
            if (w.bitLength() > 64) throw OverflowError("Python int too large to convert to C unsigned long")
            words[i] = w.toLong().toInt()
        }
        val idx = Py.asBigInt(internal.items[N]) ?: throw TypeError("an integer is required")
        if (idx.signum() < 0 || idx > BigInteger.valueOf(N.toLong())) throw ValueError("invalid state")
        words.copyInto(mt)
        index = idx.toInt()
        gaussNext = parts[2] as? Double
    }

    // ── the distributions (CPython's random.py) ─────────────────────────────

    /** `operator.index(x)`: an int, with CPython's message for anything else. */
    private fun index(v: Any?): BigInteger =
        Py.asBigInt(v) ?: throw TypeError("'${Py.typeName(v)}' object cannot be interpreted as an integer")

    /** A real argument as a float. */
    private fun float(v: Any?, what: String = "must be real number"): Double = when (v) {
        is Boolean, is BigInteger -> Num.toDouble(Py.asBigInt(v)!!)
        is Double -> v
        is java.math.BigDecimal -> v.toDouble()
        else -> throw TypeError("$what, not ${Py.typeName(v)}")
    }

    /** `len(v)`, Boa's builtin. */
    private fun len(v: Any?): BigInteger = (Builtins.python["len"] as BoaCallable)(listOf(v)) as BigInteger

    /** `randrange(start, stop, step)`, CPython's algorithm and messages (which show the arguments as given). */
    private fun randrange(start: Any?, stop: Any?, step: Any?, stepGiven: Boolean): BigInteger {
        val istart = index(start)
        if (stop == null) {
            if (stepGiven) throw TypeError("Missing a non-None stop argument")
            if (istart.signum() > 0) return randbelow(istart)
            throw ValueError("empty range for randrange()")
        }
        val istop = index(stop)
        val width = istop.subtract(istart)
        val istep = if (stepGiven) index(step) else BigInteger.ONE
        if (istep == BigInteger.ONE) {
            if (width.signum() > 0) return istart.add(randbelow(width))
            throw ValueError("empty range in randrange(${Py.str(start)}, ${Py.str(stop)})")
        }
        val n = when {
            istep.signum() > 0 -> width.add(istep).subtract(BigInteger.ONE).let { floorDiv(it, istep) }
            istep.signum() < 0 -> width.add(istep).add(BigInteger.ONE).let { floorDiv(it, istep) }
            else -> throw ValueError("zero step for randrange()")
        }
        if (n.signum() <= 0) throw ValueError("empty range in randrange(${Py.str(start)}, ${Py.str(stop)}, ${Py.str(step)})")
        return istart.add(istep.multiply(randbelow(n)))
    }

    /** `a // b` on ints. */
    private fun floorDiv(a: BigInteger, b: BigInteger): BigInteger {
        val qr = a.divideAndRemainder(b)
        return if (qr[1].signum() != 0 && qr[1].signum() != b.signum()) qr[0].subtract(BigInteger.ONE) else qr[0]
    }

    /** True for a value `sample` accepts as a population (CPython's `Sequence`). */
    private fun isSequence(v: Any?): Boolean =
        v is String || v is List<*> || v is BoaTuple || v is BoaRange || v is BoaBytes || v is BoaRow || v is StructSeq

    /** `sample(population, k, counts=)`: CPython's pool or set strategy, by the same size rule, so the draws match. */
    private fun sample(population: Any?, kArg: Any?, counts: Any?): MutableList<Any?> {
        if (!isSequence(population)) throw TypeError("Population must be a sequence.  For dicts or sets, use sorted(d).")
        val n = len(population)
        if (counts != null) {
            val cum = accumulate(counts)
            if (BigInteger.valueOf(cum.size.toLong()) != n) throw ValueError("The number of counts does not match the population")
            val total = cum.removeAt(cum.size - 1)
            if (total !is BigInteger && total !is Boolean) throw TypeError("Counts must be integers")
            if (Py.asBigInt(total)!!.signum() <= 0) throw ValueError("Total of counts must be greater than zero")
            val selections = sample(BoaRange(BigInteger.ZERO, Py.asBigInt(total)!!, BigInteger.ONE), kArg, null)
            return selections.mapTo(ArrayList()) { s -> Ops.getItem(population, BigInteger.valueOf(bisect(cum, s, 0, cum.size).toLong())) }
        }
        val kBig = index(kArg)
        if (kBig.signum() < 0 || kBig > n) throw ValueError("Sample larger than population or is negative")
        val k = kBig.toInt()
        val result = ArrayList<Any?>(k)
        var setsize = BigInteger.valueOf(21)
        if (k > 5) setsize = setsize.add(BigInteger.valueOf(4).pow(Math.ceil(CorrectlyRounded.log(k * 3.0) / CorrectlyRounded.log(4.0)).toInt()))
        if (n <= setsize) {
            val size = n.toInt()
            val pool = Py.iterator(population).asSequence().toMutableList()
            for (i in 0 until k) {
                val j = randbelow(size - i)
                result.add(pool[j])
                pool[j] = pool[size - i - 1]
            }
        } else {
            val selected = HashSet<BigInteger>()
            for (i in 0 until k) {
                var j = randbelow(n)
                while (j in selected) j = randbelow(n)
                selected.add(j)
                result.add(Ops.getItem(population, j))
            }
        }
        return result
    }

    /** `itertools.accumulate`: running sums with `+`. */
    private fun accumulate(v: Any?): MutableList<Any?> {
        val out = ArrayList<Any?>()
        var acc: Any? = null
        for (x in Py.iterator(v)) {
            acc = if (out.isEmpty()) x else Ops.binary(TokenType.PLUS, acc, x)
            out.add(acc)
        }
        return out
    }

    /** `bisect.bisect_right(a, x, lo, hi)`. */
    private fun bisect(a: List<Any?>, x: Any?, lo0: Int, hi0: Int): Int {
        var lo = lo0
        var hi = hi0
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (Ops.compare(CmpOp.LT, x, a[mid])) hi = mid else lo = mid + 1
        }
        return lo
    }

    /** `choices(population, weights, cum_weights=, k=)`. */
    private fun choices(population: Any?, weights: Any?, cumWeights0: Any?, kArg: Any?): MutableList<Any?> {
        val n = len(population).toInt()
        var cumWeights = cumWeights0
        var k = kArg
        if (cumWeights == null) {
            if (weights == null) {
                val nf = n.toDouble()
                val count = index(k).toLong()
                val out = ArrayList<Any?>()
                for (i in 0 until count) out.add(Ops.getItem(population, BigInteger.valueOf(Math.floor(random() * nf).toLong())))
                return out
            }
            cumWeights = try {
                accumulate(weights)
            } catch (e: TypeError) {
                if (weights !is BigInteger) throw e
                throw TypeError("The number of choices must be a keyword argument: k=${Py.repr(weights)}")
            }
        } else if (weights != null) throw TypeError("Cannot specify both weights and cumulative weights")
        val cum = cumWeights as? List<*> ?: Py.iterator(cumWeights).asSequence().toList()
        if (cum.size != n) throw ValueError("The number of weights does not match the population")
        if (cum.isEmpty()) throw IndexError("list index out of range")
        val total = float(Ops.binary(TokenType.PLUS, cum.last(), 0.0))
        if (total <= 0.0) throw ValueError("Total of weights must be greater than zero")
        if (!total.isFinite()) throw ValueError("Total of weights must be finite")
        val hi = n - 1
        val count = index(k).toLong()
        val out = ArrayList<Any?>()
        @Suppress("UNCHECKED_CAST")
        for (i in 0 until count) out.add(Ops.getItem(population, BigInteger.valueOf(bisect(cum as List<Any?>, random() * total, 0, hi).toLong())))
        return out
    }

    /** `shuffle(x)`: Fisher-Yates from the end, as CPython swaps. */
    private fun shuffle(x: Any?) {
        val n = len(x).toInt()
        for (i in n - 1 downTo 1) {
            val j = randbelow(i + 1)
            val bi = BigInteger.valueOf(i.toLong())
            val bj = BigInteger.valueOf(j.toLong())
            val xi = Ops.getItem(x, bi)
            val xj = Ops.getItem(x, bj)
            Ops.setItem(x, bi, xj)
            Ops.setItem(x, bj, xi)
        }
    }

    /** `gauss(mu, sigma)`: Box-Muller, keeping the second value for the next call. */
    private fun gauss(mu: Double, sigma: Double): Double {
        var z = gaussNext
        gaussNext = null
        if (z == null) {
            val x2pi = random() * TWOPI
            val g2rad = Math.sqrt(-2.0 * CorrectlyRounded.log(1.0 - random()))
            z = CorrectlyRounded.cos(x2pi) * g2rad
            gaussNext = CorrectlyRounded.sin(x2pi) * g2rad
        }
        return mu + z * sigma
    }

    /** `normalvariate(mu, sigma)`: Kinderman and Monahan's ratio of uniforms. */
    private fun normalvariate(mu: Double, sigma: Double): Double {
        var z: Double
        while (true) {
            val u1 = random()
            val u2 = 1.0 - random()
            z = NV_MAGICCONST * (u1 - 0.5) / u2
            val zz = z * z / 4.0
            if (zz <= -CorrectlyRounded.log(u2)) break
        }
        return mu + z * sigma
    }

    /** `gammavariate(alpha, beta)`: Cheng's method above 1, algorithm GS below. */
    private fun gammavariate(alpha: Double, beta: Double): Double {
        if (alpha <= 0.0 || beta <= 0.0) throw ValueError("gammavariate: alpha and beta must be > 0.0")
        if (alpha > 1.0) {
            val ainv = Math.sqrt(2.0 * alpha - 1.0)
            val bbb = alpha - LOG4
            val ccc = alpha + ainv
            while (true) {
                val u1 = random()
                if (!(1e-7 < u1 && u1 < 0.9999999)) continue
                val u2 = 1.0 - random()
                val v = CorrectlyRounded.log(u1 / (1.0 - u1)) / ainv
                val x = alpha * CorrectlyRounded.exp(v)
                val z = u1 * u1 * u2
                val r = bbb + ccc * v - x
                if (r + SG_MAGICCONST - 4.5 * z >= 0.0 || r >= CorrectlyRounded.log(z)) return x * beta
            }
        } else if (alpha == 1.0) {
            return -CorrectlyRounded.log(1.0 - random()) * beta
        } else {
            var x: Double
            while (true) {
                val u = random()
                val b = (Math.E + alpha) / Math.E
                val p = b * u
                x = if (p <= 1.0) pow(p, 1.0 / alpha) else -CorrectlyRounded.log((b - p) / alpha)
                val u1 = random()
                if (p > 1.0) {
                    if (u1 <= pow(x, alpha - 1.0)) break
                } else if (u1 <= CorrectlyRounded.exp(-x)) break
            }
            return x * beta
        }
    }

    /** `vonmisesvariate(mu, kappa)`: Fisher's algorithm. */
    private fun vonmisesvariate(mu: Double, kappa: Double): Double {
        if (kappa <= 1e-6) return TWOPI * random()
        val s = 0.5 / kappa
        val r = s + Math.sqrt(1.0 + s * s)
        var z: Double
        while (true) {
            val u1 = random()
            z = CorrectlyRounded.cos(Math.PI * u1)
            val d = z / (r + z)
            val u2 = random()
            if (u2 < 1.0 - d * d || u2 <= (1.0 - d) * CorrectlyRounded.exp(d)) break
        }
        val q = 1.0 / r
        val f = (q + z) / (1.0 + q * z)
        val u3 = random()
        val theta = if (u3 > 0.5) mu + CorrectlyRounded.acos(f) else mu - CorrectlyRounded.acos(f)
        return pyMod(theta, TWOPI)
    }

    /** Python's float `%`: the result takes the divisor's sign. */
    private fun pyMod(a: Double, b: Double): Double {
        val m = a % b
        return if (m != 0.0 && (m < 0) != (b < 0)) m + b else m
    }

    /** A float division with Python's `ZeroDivisionError`. */
    private fun div(a: Double, b: Double): Double {
        if (b == 0.0) throw ZeroDivisionError("float division by zero")
        return a / b
    }

    /** `a ** b` for floats, correctly rounded, with Python's errors (`0.0 ** -1`). */
    private fun pow(a: Double, b: Double): Double = CorrectlyRounded.pow(a, b)

    // ── the Python surface ──────────────────────────────────────────────────

    /** A method of this generator. */
    private fun m(name: String, body: (List<Any?>, Map<String, Any?>) -> Any?): BoaBoundMethod = method(name, body)

    private val qual: String get() = if (system) "SystemRandom" else "Random"

    override fun attr(name: String): Any? = when (name) {
        "VERSION" -> BigInteger.valueOf(3)
        "gauss_next" -> gaussNext
        "seed" -> m(name) { a, kw ->
            if (system) return@m null
            val p = PyArgs("$qual.seed", listOf("a", "version"), mapOf("a" to null, "version" to BigInteger.TWO), a, kw)
            seed(p["a"], Py.asBigInt(p["version"]))
            null
        }
        "random" -> m(name) { a, kw ->
            if (kw.isNotEmpty()) throw TypeError("random() takes no keyword arguments")
            if (a.isNotEmpty()) throw TypeError("$qual.random() takes no arguments (${a.size} given)")
            random()
        }
        "getrandbits" -> m(name) { a, kw ->
            if (kw.isNotEmpty()) throw TypeError("getrandbits() takes no keyword arguments")
            if (a.size != 1) throw TypeError("getrandbits() takes exactly one argument (${a.size} given)")
            val k = index(a[0])
            if (k.signum() < 0) throw ValueError("number of bits must be non-negative")
            if (k.bitLength() > 31) throw OverflowError("Python int too large to convert to C int")
            getrandbits(k.toInt())
        }
        "randbytes" -> m(name) { a, kw ->
            val p = PyArgs("$qual.randbytes", listOf("n"), emptyMap(), a, kw)
            val n = index(p["n"])
            if (n.signum() < 0) throw ValueError("number of bits must be non-negative")
            val bytes = getrandbits(n.toInt() * 8).toByteArray().reversedArray()
            BoaBytes(ByteArray(n.toInt()) { if (it < bytes.size) bytes[it] else 0 })
        }
        "randrange" -> m(name) { a, kw ->
            val p = PyArgs("$qual.randrange", listOf("start", "stop", "step"), mapOf("stop" to null, "step" to BigInteger.ONE), a, kw)
            randrange(p["start"], p["stop"], p["step"], a.size >= 3 || kw.containsKey("step"))
        }
        "randint" -> m(name) { a, kw ->
            val p = PyArgs("$qual.randint", listOf("a", "b"), emptyMap(), a, kw)
            val b1 = Ops.binary(TokenType.PLUS, p["b"], BigInteger.ONE)
            randrange(p["a"], b1, BigInteger.ONE, false)
        }
        "choice" -> m(name) { a, kw ->
            val p = PyArgs("$qual.choice", listOf("seq"), emptyMap(), a, kw)
            val seq = p["seq"]
            val n = len(seq)
            if (n.signum() == 0) throw IndexError("Cannot choose from an empty sequence")
            Ops.getItem(seq, randbelow(n))
        }
        "shuffle" -> m(name) { a, kw ->
            val p = PyArgs("$qual.shuffle", listOf("x"), emptyMap(), a, kw)
            shuffle(p["x"])
            null
        }
        "sample" -> m(name) { a, kw ->
            val p = PyArgs("$qual.sample", listOf("population", "k"), emptyMap(), a, kw, keywordOnly = mapOf("counts" to null))
            sample(p["population"], p["k"], p["counts"])
        }
        "choices" -> m(name) { a, kw ->
            val p = PyArgs("$qual.choices", listOf("population", "weights"), mapOf("weights" to null), a, kw,
                keywordOnly = mapOf("cum_weights" to null, "k" to BigInteger.ONE))
            choices(p["population"], p["weights"], p["cum_weights"], p["k"])
        }
        "uniform" -> m(name) { a, kw ->
            val p = PyArgs("$qual.uniform", listOf("a", "b"), emptyMap(), a, kw)
            val lo = p["a"]
            Ops.binary(TokenType.PLUS, lo, Ops.binary(TokenType.STAR, Ops.binary(TokenType.MINUS, p["b"], lo), random()))
        }
        "triangular" -> m(name) { a, kw ->
            val p = PyArgs("$qual.triangular", listOf("low", "high", "mode"), mapOf("low" to 0.0, "high" to 1.0, "mode" to null), a, kw)
            var low = float(p["low"])
            var high = float(p["high"])
            val u0 = random()
            val c0 = if (p["mode"] == null) 0.5 else {
                val span = high - low
                if (span == 0.0) return@m p["low"]
                (float(p["mode"]) - low) / span
            }
            var u = u0
            var c = c0
            if (u > c) { u = 1.0 - u; c = 1.0 - c; val t = low; low = high; high = t }
            low + (high - low) * Math.sqrt(u * c)
        }
        "normalvariate" -> m(name) { a, kw ->
            val p = PyArgs("$qual.normalvariate", listOf("mu", "sigma"), mapOf("mu" to 0.0, "sigma" to 1.0), a, kw)
            normalvariate(float(p["mu"]), float(p["sigma"]))
        }
        "gauss" -> m(name) { a, kw ->
            val p = PyArgs("$qual.gauss", listOf("mu", "sigma"), mapOf("mu" to 0.0, "sigma" to 1.0), a, kw)
            gauss(float(p["mu"]), float(p["sigma"]))
        }
        "lognormvariate" -> m(name) { a, kw ->
            val p = PyArgs("$qual.lognormvariate", listOf("mu", "sigma"), emptyMap(), a, kw)
            CorrectlyRounded.exp(normalvariate(float(p["mu"]), float(p["sigma"])))
        }
        "expovariate" -> m(name) { a, kw ->
            val p = PyArgs("$qual.expovariate", listOf("lambd"), mapOf("lambd" to 1.0), a, kw)
            div(-CorrectlyRounded.log(1.0 - random()), float(p["lambd"]))
        }
        "vonmisesvariate" -> m(name) { a, kw ->
            val p = PyArgs("$qual.vonmisesvariate", listOf("mu", "kappa"), emptyMap(), a, kw)
            vonmisesvariate(float(p["mu"]), float(p["kappa"]))
        }
        "gammavariate" -> m(name) { a, kw ->
            val p = PyArgs("$qual.gammavariate", listOf("alpha", "beta"), emptyMap(), a, kw)
            gammavariate(float(p["alpha"]), float(p["beta"]))
        }
        "betavariate" -> m(name) { a, kw ->
            val p = PyArgs("$qual.betavariate", listOf("alpha", "beta"), emptyMap(), a, kw)
            val y = gammavariate(float(p["alpha"]), 1.0)
            if (y != 0.0) y / (y + gammavariate(float(p["beta"]), 1.0)) else 0.0
        }
        "paretovariate" -> m(name) { a, kw ->
            val p = PyArgs("$qual.paretovariate", listOf("alpha"), emptyMap(), a, kw)
            val u = 1.0 - random()
            pow(u, div(-1.0, float(p["alpha"])))
        }
        "weibullvariate" -> m(name) { a, kw ->
            val p = PyArgs("$qual.weibullvariate", listOf("alpha", "beta"), emptyMap(), a, kw)
            val u = 1.0 - random()
            float(p["alpha"]) * pow(-CorrectlyRounded.log(u), div(1.0, float(p["beta"])))
        }
        "getstate" -> m(name) { a, kw -> PyArgs("$qual.getstate", emptyList(), emptyMap(), a, kw); getstate() }
        "setstate" -> m(name) { a, kw ->
            val p = PyArgs("$qual.setstate", listOf("state"), emptyMap(), a, kw)
            setstate(p["state"])
            null
        }
        else -> PyObject.NO_ATTR
    }

    companion object {
        private const val N = 624
        private const val M = 397
        private const val MATRIX_A = 0x9908b0df.toInt()
        private const val UPPER = 0x80000000.toInt()
        private const val LOWER = 0x7fffffff

        private const val RECIP_BPF = 1.0 / 9007199254740992.0
        private val TWOPI = 2.0 * Math.PI
        private val NV_MAGICCONST = 4 * CorrectlyRounded.exp(-0.5) / Math.sqrt(2.0)
        private val LOG4 = CorrectlyRounded.log(4.0)
        private val SG_MAGICCONST = 1.0 + CorrectlyRounded.log(4.5)

        private val TWO32: BigInteger = BigInteger.ONE.shiftLeft(32)
        private val TWO64: BigInteger = BigInteger.ONE.shiftLeft(64)
        private val SECURE = SecureRandom()

        private val MODULUS: BigInteger = BigInteger.ONE.shiftLeft(61).subtract(BigInteger.ONE)

        /** CPython's `hash(float)`: the value's exact ratio reduced modulo 2**61 - 1. */
        fun floatHash(d: Double): Long {
            if (d.isNaN()) return 0
            if (d.isInfinite()) return if (d > 0) 314159 else -314159
            val (num, den) = TimedeltaValue.ratio(d)
            var h = num.abs().mod(MODULUS).multiply(den.modInverse(MODULUS)).mod(MODULUS).toLong()
            if (num.signum() < 0) h = -h
            return if (h == -1L) -2 else h
        }
    }
}
