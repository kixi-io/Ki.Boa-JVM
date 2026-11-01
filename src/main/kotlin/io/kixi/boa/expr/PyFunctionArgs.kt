package io.kixi.boa.expr

/**
 * Binds a call's arguments the way CPython binds them for a function
 * written in Python, with its messages: `re.match`, `json.dumps` and
 * `csv.DictWriter` are Python functions in CPython, so a mistake in calling
 * them reads `match() missing 1 required positional argument: 'string'`,
 * not the argument clinic's wording that [Args] produces for C functions.
 *
 * [positional] are the positional-or-keyword parameters, the first
 * [required] of them required; [keywordOnly] follow a `*`. A parameter
 * without a value in [defaults] defaults to None. With [varKeywords]
 * (`**kw`), unknown keyword arguments are collected in [extra] instead of
 * being refused.
 */
internal class PyFunctionArgs(
    private val fname: String,
    private val positional: List<String>,
    private val required: Int,
    args: List<Any?>,
    kwargs: Map<String, Any?>,
    defaults: Map<String, Any?> = emptyMap(),
    private val keywordOnly: List<String> = emptyList(),
    varKeywords: Boolean = false
) {
    private val values = HashMap<String, Any?>()
    private val given = HashSet<String>()

    /** Keyword arguments no parameter took, when the function has `**kw`. */
    val extra = LinkedHashMap<String, Any?>()

    init {
        for (i in 0 until minOf(args.size, positional.size)) { values[positional[i]] = args[i]; given.add(positional[i]) }
        for ((k, v) in kwargs) {
            if (k in positional || k in keywordOnly) {
                if (k in given) throw TypeError("$fname() got multiple values for argument '$k'")
                values[k] = v; given.add(k)
            } else if (varKeywords) extra[k] = v
            else throw TypeError("$fname() got an unexpected keyword argument '$k'")
        }
        if (args.size > positional.size) {
            val takes = if (required == positional.size) "${positional.size}" else "from $required to ${positional.size}"
            val noun = if (required == positional.size && positional.size == 1) "argument" else "arguments"
            val verb = if (args.size == 1) "was" else "were"
            throw TypeError("$fname() takes $takes positional $noun but ${args.size} $verb given")
        }
        val missing = positional.take(required).filter { it !in given }
        if (missing.isNotEmpty()) throw TypeError(missingMessage(missing, "positional"))
        for (p in positional + keywordOnly) if (p !in given) values[p] = defaults[p]
    }

    /** CPython's wording: `'a'`, `'a' and 'b'`, `'a', 'b', and 'c'`. */
    private fun missingMessage(names: List<String>, kind: String): String {
        val quoted = names.map { "'$it'" }
        val list = when (quoted.size) {
            1 -> quoted[0]
            2 -> "${quoted[0]} and ${quoted[1]}"
            else -> quoted.dropLast(1).joinToString(", ") + ", and " + quoted.last()
        }
        val s = if (names.size == 1) "" else "s"
        return "$fname() missing ${names.size} required $kind argument$s: $list"
    }

    operator fun get(name: String): Any? = values[name]

    /** Whether the caller passed [name]. */
    fun has(name: String): Boolean = name in given
}

/**
 * A keyword-name set that admits every name: for a [BoaCallable] whose body
 * binds its own keywords with [PyFunctionArgs], so an unknown keyword gets
 * Python's `got an unexpected keyword argument` rather than the argument
 * clinic's message. [BoaCallable] only asks it [contains].
 */
internal object EveryKeyword : AbstractSet<String>() {
    override val size: Int get() = 0
    override fun contains(element: String): Boolean = true
    override fun iterator(): Iterator<String> = emptyList<String>().iterator()
}

/** A module function written in Python in CPython: any keywords reach [body], which binds them itself. */
internal fun pyFunction(name: String, body: (List<Any?>, Map<String, Any?>, BoaCall) -> Any?): BoaCallable =
    BoaCallable(name, 0, -1, EveryKeyword, name, body)
