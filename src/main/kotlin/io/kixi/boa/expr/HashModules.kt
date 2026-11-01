package io.kixi.boa.expr

import java.math.BigInteger
import java.security.MessageDigest

/**
 * Python's `hashlib` over the JVM's message digests: `md5`, `sha1`, the
 * SHA-2 and SHA-3 families, `new(name)`, and hash objects with `update`,
 * `digest`, `hexdigest`, `copy`, `name`, `digest_size`, `block_size`.
 * BLAKE2 and SHAKE are not available.
 */
internal object HashlibModule {

    private val ALGORITHMS = linkedMapOf(
        "md5" to Pair("MD5", 64), "sha1" to Pair("SHA-1", 64),
        "sha224" to Pair("SHA-224", 64), "sha256" to Pair("SHA-256", 64),
        "sha384" to Pair("SHA-384", 128), "sha512" to Pair("SHA-512", 128),
        "sha3_224" to Pair("SHA3-224", 144), "sha3_256" to Pair("SHA3-256", 136),
        "sha3_384" to Pair("SHA3-384", 104), "sha3_512" to Pair("SHA3-512", 72)
    )

    private fun bytesOf(v: Any?): ByteArray = when (v) {
        is BoaBytes -> v.data
        is String -> throw TypeError("Strings must be encoded before hashing")
        else -> throw TypeError("object supporting the buffer API required")
    }

    class Hash(val name: String, private val md: MessageDigest, private val blockSize: Int) : PyObject {
        override val pyType: BoaType get() = HASH
        override fun pyRepr(): String = "<$name _hashlib.HASH object @ 0x${"%x".format(System.identityHashCode(this))}>"
        override fun attr(name: String): Any? = when (name) {
            "name" -> this.name
            "digest_size" -> BigInteger.valueOf(md.digestLength.toLong())
            "block_size" -> BigInteger.valueOf(blockSize.toLong())
            "update" -> method("update") { a, k ->
                if (k.isNotEmpty() || a.size != 1) throw TypeError("update() takes exactly one argument (${a.size} given)")
                md.update(bytesOf(a[0])); null
            }
            "digest" -> method("digest") { _, _ -> BoaBytes((md.clone() as MessageDigest).digest()) }
            "hexdigest" -> method("hexdigest") { _, _ ->
                (md.clone() as MessageDigest).digest().joinToString("") { "%02x".format(it) }
            }
            "copy" -> method("copy") { _, _ -> Hash(this.name, md.clone() as MessageDigest, blockSize) }
            else -> PyObject.NO_ATTR
        }

        companion object {
            val HASH = BoaType("_hashlib.HASH", { it is Hash })
        }
    }

    private fun make(name: String, data: Any?): Hash {
        val (jvm, block) = ALGORITHMS[name.lowercase().replace("-", "_")] ?: throw ValueError("unsupported hash type $name")
        val h = Hash(name.lowercase(), MessageDigest.getInstance(jvm), block)
        if (data != null) h.attr("update").let { (it as BoaBoundMethod)(listOf(data), emptyMap(), NO_CALL) }
        return h
    }

    private fun constructor(name: String) = BoaCallable("openssl_$name", 0, 1, setOf("string", "data", "usedforsecurity")) { a, k, _ ->
        make(name, a.firstOrNull() ?: k["data"] ?: k["string"])
    }

    fun attributes(): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        for (n in ALGORITHMS.keys) m[n] = constructor(n)
        m["new"] = BoaCallable("new", 1, 2, setOf("data", "string", "usedforsecurity")) { a, k, _ ->
            val name = a[0] as? String ?: throw TypeError("new() argument 'name' must be str, not ${Py.typeName(a[0])}")
            make(name, a.getOrNull(1) ?: k["data"] ?: k["string"])
        }
        val names = BoaSet(frozen = true).also { s -> ALGORITHMS.keys.forEach(s::add) }
        m["algorithms_guaranteed"] = names
        m["algorithms_available"] = names
        return m
    }
}

/**
 * Python's `base64`: Base64 (standard and URL-safe), Base32 and Base16, on
 * bytes; decoding also takes ASCII str, as CPython's does.
 */
internal object Base64Module {

    private fun input(v: Any?, fname: String): ByteArray = when (v) {
        is BoaBytes -> v.data
        is String -> {
            if (v.any { it.code > 127 }) throw ValueError("string argument should contain only ASCII characters")
            v.toByteArray(Charsets.US_ASCII)
        }
        else -> throw TypeError("argument should be a bytes-like object or ASCII string, not '${Py.typeName(v)}'")
    }

    private fun bytesIn(v: Any?): ByteArray = (v as? BoaBytes)?.data
        ?: throw TypeError("a bytes-like object is required, not '${Py.typeName(v)}'")

    /** `binascii.Error`, a ValueError, which base64's decoders raise. */
    val ERROR: BoaClass = Exceptions.moduleClass(BoaClass("Error", listOf(Exceptions.VALUE_ERROR), LinkedHashMap(), module = "binascii"))

    private fun binasciiError(message: String): Nothing = throw BoaRaise(Exceptions.create(ERROR, listOf(message)))

    private fun b64decode(data: ByteArray, alt: ByteArray?, validate: Boolean): BoaBytes {
        var s = String(data, Charsets.ISO_8859_1)
        if (alt != null) {
            if (alt.size != 2) throw BoaError("AssertionError", Py.repr(BoaBytes(alt)))
            s = s.replace(alt[0].toInt().toChar(), '+').replace(alt[1].toInt().toChar(), '/')
        }
        if (validate) {
            if (!Regex("[A-Za-z0-9+/]*={0,2}").matches(s)) binasciiError("Only base64 data is allowed")
        } else s = s.filter { it.isLetterOrDigit() && it.code < 128 || it == '+' || it == '/' || it == '=' }
        val body = s.trimEnd('=')
        if (body.length % 4 == 1) binasciiError(
            "Invalid base64-encoded string: number of data characters (${body.length}) cannot be 1 more than a multiple of 4"
        )
        val padded = body + "=".repeat((4 - body.length % 4) % 4)
        if (s.length < padded.length && s.length != body.length) binasciiError("Incorrect padding")
        if (s.length != padded.length && s.length == body.length && body.length % 4 != 0) binasciiError("Incorrect padding")
        return BoaBytes(java.util.Base64.getDecoder().decode(padded))
    }

    private val B32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    private fun b32encode(data: ByteArray): String {
        val sb = StringBuilder()
        var i = 0
        while (i < data.size) {
            val chunk = data.copyOfRange(i, minOf(i + 5, data.size))
            var bits = 0L
            for (k in 0 until 5) bits = (bits shl 8) or (if (k < chunk.size) (chunk[k].toLong() and 0xff) else 0L)
            val chars = when (chunk.size) { 1 -> 2; 2 -> 4; 3 -> 5; 4 -> 7; else -> 8 }
            for (k in 0 until 8) sb.append(if (k < chars) B32[((bits shr (35 - 5 * k)) and 31).toInt()] else '=')
            i += 5
        }
        return sb.toString()
    }

    private fun b32decode(s0: String, casefold: Boolean): ByteArray {
        val s = if (casefold) s0.uppercase() else s0
        if (s.length % 8 != 0) binasciiError("Incorrect padding")
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val block = s.substring(i, i + 8)
            val pad = block.length - block.trimEnd('=').length
            val bytes = when (pad) { 0 -> 5; 1 -> 4; 3 -> 3; 4 -> 2; 6 -> 1; else -> binasciiError("Incorrect padding") }
            if (pad > 0 && i + 8 != s.length) binasciiError("Non-base32 digit found")
            var bits = 0L
            for (c in block.trimEnd('=').padEnd(8, 'A')) {
                val v = B32.indexOf(c)
                if (v < 0) binasciiError("Non-base32 digit found")
                bits = (bits shl 5) or v.toLong()
            }
            for (k in 0 until bytes) out.write(((bits shr (32 - 8 * k)) and 0xff).toInt())
            i += 8
        }
        return out.toByteArray()
    }

    private fun f(name: String, min: Int, max: Int, kw: Set<String>, body: (List<Any?>, Map<String, Any?>) -> Any?) =
        name to BoaCallable(name, min, max, kw) { a, k, _ -> body(a, k) }

    fun attributes(): Map<String, Any?> = linkedMapOf(
        f("b64encode", 1, 2, setOf("altchars")) { a, k ->
            var s = java.util.Base64.getEncoder().encodeToString(bytesIn(a[0]))
            (a.getOrNull(1) ?: k["altchars"])?.let { alt ->
                val ab = bytesIn(alt)
                s = s.replace('+', ab[0].toInt().toChar()).replace('/', ab[1].toInt().toChar())
            }
            BoaBytes(s.toByteArray(Charsets.ISO_8859_1))
        },
        f("b64decode", 1, 3, setOf("altchars", "validate")) { a, k ->
            val alt = (a.getOrNull(1) ?: k["altchars"])?.let { input(it, "b64decode") }
            b64decode(input(a[0], "b64decode"), alt, Py.truthy(a.getOrNull(2) ?: k["validate"] ?: false))
        },
        f("standard_b64encode", 1, 1, emptySet()) { a, _ ->
            BoaBytes(java.util.Base64.getEncoder().encode(bytesIn(a[0])))
        },
        f("standard_b64decode", 1, 1, emptySet()) { a, _ -> b64decode(input(a[0], "b64decode"), null, false) },
        f("urlsafe_b64encode", 1, 1, emptySet()) { a, _ ->
            BoaBytes(java.util.Base64.getUrlEncoder().encode(bytesIn(a[0])))
        },
        f("urlsafe_b64decode", 1, 1, emptySet()) { a, _ ->
            b64decode(input(a[0], "b64decode"), "-_".toByteArray(), false)
        },
        f("b32encode", 1, 1, emptySet()) { a, _ -> BoaBytes(b32encode(bytesIn(a[0])).toByteArray(Charsets.US_ASCII)) },
        f("b32decode", 1, 3, setOf("casefold", "map01")) { a, k ->
            BoaBytes(b32decode(String(input(a[0], "b32decode"), Charsets.ISO_8859_1), Py.truthy(a.getOrNull(1) ?: k["casefold"] ?: false)))
        },
        f("b16encode", 1, 1, emptySet()) { a, _ ->
            BoaBytes(bytesIn(a[0]).joinToString("") { "%02X".format(it) }.toByteArray(Charsets.US_ASCII))
        },
        f("b16decode", 1, 2, setOf("casefold")) { a, k ->
            var s = String(input(a[0], "b16decode"), Charsets.ISO_8859_1)
            if (Py.truthy(a.getOrNull(1) ?: k["casefold"] ?: false)) s = s.uppercase()
            if (s.length % 2 != 0) binasciiError("Odd-length string")
            if (!Regex("[0-9A-F]*").matches(s)) binasciiError("Non-base16 digit found")
            BoaBytes(ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() })
        },
        f("encodebytes", 1, 1, emptySet()) { a, _ ->
            val s = java.util.Base64.getEncoder().encodeToString(bytesIn(a[0]))
            val lines = s.chunked(76).joinToString("") { "$it\n" }
            BoaBytes(lines.toByteArray(Charsets.US_ASCII))
        },
        f("decodebytes", 1, 1, emptySet()) { a, _ -> b64decode(bytesIn(a[0]), null, false) }
    )
}

/**
 * Python's `uuid`: `UUID` (from hex text, `bytes=`, `int=`), `uuid4()`,
 * `uuid3`/`uuid5` (name-based), `uuid1()`, the `NAMESPACE_*` constants,
 * and a UUID's `hex`, `int`, `bytes`, `urn`, `version`, `variant`.
 */
internal object UuidModule {

    class Uuid(val value: BigInteger) : PyObject {
        override val pyType: BoaType get() = UUID_TYPE
        private val hex: String get() = value.toString(16).padStart(32, '0')
        override fun pyStr(): String = hex.let { "${it.substring(0, 8)}-${it.substring(8, 12)}-${it.substring(12, 16)}-${it.substring(16, 20)}-${it.substring(20)}" }
        override fun pyRepr(): String = "UUID('${pyStr()}')"
        override fun pyEq(other: Any?): Boolean = other is Uuid && other.value == value
        override fun pyHash(): Int = value.hashCode()
        override fun pyCompare(other: Any?): Int? = (other as? Uuid)?.let { value.compareTo(it.value) }
        override fun attr(name: String): Any? = when (name) {
            "hex" -> hex
            "int" -> value
            "bytes" -> BoaBytes(ByteArray(16) { i -> value.shiftRight(8 * (15 - i)).toInt().toByte() })
            "urn" -> "urn:uuid:${pyStr()}"
            "version" -> if (value.shiftRight(62).and(BigInteger.valueOf(3)) == BigInteger.TWO)
                BigInteger.valueOf(value.shiftRight(76).and(BigInteger.valueOf(15)).toLong()) else null
            "variant" -> "specified in RFC 4122"
            else -> PyObject.NO_ATTR
        }
    }

    val UUID_TYPE: BoaType = BoaType("UUID", { it is Uuid }, null) { a, k, _ ->
        val hex = a.getOrNull(0) ?: k["hex"]
        val v: BigInteger = when {
            hex != null -> {
                val s = (hex as? String ?: throw TypeError("one of the hex, bytes, bytes_le, fields, or int arguments must be given"))
                    .replace("urn:", "").replace("uuid:", "").trim('{', '}').replace("-", "")
                if (s.length != 32 || !s.all { it in "0123456789abcdefABCDEF" }) throw ValueError("badly formed hexadecimal UUID string")
                BigInteger(s, 16)
            }
            k["bytes"] != null -> {
                val b = (k["bytes"] as? BoaBytes)?.data ?: throw TypeError("bytes must be bytes")
                if (b.size != 16) throw ValueError("bytes is not a 16-char string")
                BigInteger(1, b)
            }
            k["int"] != null -> {
                val i = Py.asBigInt(k["int"]) ?: throw TypeError("int must be an int")
                if (i.signum() < 0 || i.bitLength() > 128) throw ValueError("int is out of range (need a 128-bit value)")
                i
            }
            else -> throw TypeError("one of the hex, bytes, bytes_le, fields, or int arguments must be given")
        }
        Uuid(v)
    }

    private fun withVersion(raw: ByteArray, version: Int): Uuid {
        raw[6] = ((raw[6].toInt() and 0x0f) or (version shl 4)).toByte()
        raw[8] = ((raw[8].toInt() and 0x3f) or 0x80).toByte()
        return Uuid(BigInteger(1, raw.copyOf(16)))
    }

    private fun nameBased(algorithm: String, version: Int, a: List<Any?>): Uuid {
        val ns = a[0] as? Uuid ?: throw TypeError("namespace must be a UUID")
        val name = when (val n = a[1]) {
            is String -> n.toByteArray(Charsets.UTF_8)
            is BoaBytes -> n.data
            else -> throw TypeError("name must be str or bytes")
        }
        val md = java.security.MessageDigest.getInstance(algorithm)
        md.update((ns.attr("bytes") as BoaBytes).data)
        md.update(name)
        return withVersion(md.digest(), version)
    }

    private val random = java.security.SecureRandom()

    fun attributes(): Map<String, Any?> = linkedMapOf(
        "UUID" to UUID_TYPE,
        "uuid4" to BoaCallable("uuid4", 0, 0) { _ -> withVersion(ByteArray(16).also { random.nextBytes(it) }, 4) },
        "uuid3" to BoaCallable("uuid3", 2, 2) { a -> nameBased("MD5", 3, a) },
        "uuid5" to BoaCallable("uuid5", 2, 2) { a -> nameBased("SHA-1", 5, a) },
        "uuid1" to BoaCallable("uuid1", 0, 2) { _ ->
            // Time-based: 100 ns intervals since 1582-10-15, a random clock sequence and node.
            val t = BigInteger.valueOf(System.currentTimeMillis()).multiply(BigInteger.valueOf(10000))
                .add(BigInteger("122192928000000000"))
            val low = t.and(BigInteger.valueOf(0xffffffffL))
            val mid = t.shiftRight(32).and(BigInteger.valueOf(0xffff))
            val hi = t.shiftRight(48).and(BigInteger.valueOf(0x0fff)).or(BigInteger.valueOf(0x1000))
            val seq = BigInteger.valueOf((random.nextInt(0x3fff) or 0x8000).toLong())
            val node = BigInteger(48, random).or(BigInteger.ONE.shiftLeft(40))
            Uuid(low.shiftLeft(96).or(mid.shiftLeft(80)).or(hi.shiftLeft(64)).or(seq.shiftLeft(48)).or(node))
        },
        "NAMESPACE_DNS" to Uuid(BigInteger("6ba7b8109dad11d180b400c04fd430c8", 16)),
        "NAMESPACE_URL" to Uuid(BigInteger("6ba7b8119dad11d180b400c04fd430c8", 16)),
        "NAMESPACE_OID" to Uuid(BigInteger("6ba7b8129dad11d180b400c04fd430c8", 16)),
        "NAMESPACE_X500" to Uuid(BigInteger("6ba7b8149dad11d180b400c04fd430c8", 16)),
        "RFC_4122" to "specified in RFC 4122"
    )
}
