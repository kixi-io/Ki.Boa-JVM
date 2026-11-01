package io.kixi.boa.expr

import java.io.IOException
import java.math.BigInteger
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption

/** Whether paths follow Windows rules (`\`, drives, case-insensitive comparison). */
private val WINDOWS = System.getProperty("os.name").lowercase().startsWith("windows")
private val SEP = if (WINDOWS) "\\" else "/"

/**
 * `pathlib.Path` (`docs/BoaIO-design.md`): a `PosixPath` or `WindowsPath`
 * as the host is, with CPython 3.12's pure behavior (`/`, `name`, `stem`,
 * `suffix`, `parent`, `parts`, `with_suffix`, `relative_to`, normalization
 * of `//` and `.`) and the filesystem methods scripts use (`exists`,
 * `read_text`, `write_text`, `open`, `iterdir`, `glob`, `mkdir`, ...).
 * Relative paths resolve against the interpreter's working directory.
 */
internal class BoaPath private constructor(val anchor: String, val parts: List<String>) : PyObject {

    /** The path as the host writes it (`str(p)`). */
    val str: String = (anchor + parts.joinToString(SEP)).ifEmpty { "." }

    /** The path with forward slashes, as `repr` and `as_posix()` write it. */
    val posix: String = str.replace('\\', '/')

    val name: String get() = parts.lastOrNull() ?: ""

    override val pyType: BoaType get() = if (WINDOWS) WINDOWS_TYPE else POSIX_TYPE

    override fun pyRepr(): String = "${pyType.name}(${Py.repr(posix)})"
    override fun pyStr(): String = str

    private fun key(): List<String> = (listOf(anchor) + parts).map { if (WINDOWS) it.lowercase() else it }
    override fun pyEq(other: Any?): Boolean = other is BoaPath && other.key() == key()
    override fun pyHash(): Int = key().hashCode()
    override fun pyCompare(other: Any?): Int? {
        if (other !is BoaPath) return null
        val a = key(); val b = other.key()
        for (i in 0 until minOf(a.size, b.size)) {
            val c = Str.compare(a[i], b[i])
            if (c != 0) return if (c < 0) -1 else 1
        }
        return a.size.compareTo(b.size)
    }

    fun join(other: BoaPath): BoaPath = if (other.anchor.isNotEmpty()) other else BoaPath(anchor, parts + other.parts)

    val parent: BoaPath get() = if (parts.isEmpty()) this else BoaPath(anchor, parts.dropLast(1))

    private val suffixAt: Int get() {
        val n = name
        val i = n.lastIndexOf('.')
        return if (i > 0 && i < n.length - 1) i else -1
    }
    val suffix: String get() = suffixAt.let { if (it < 0) "" else name.substring(it) }
    val stem: String get() = suffixAt.let { if (it < 0) name else name.substring(0, it) }

    fun withName(n: String): BoaPath {
        if (name.isEmpty()) throw ValueError("${Py.repr(this)} has an empty name")
        if (n.isEmpty() || n == "." || n.contains('/') || (WINDOWS && n.contains('\\'))) throw ValueError("Invalid name ${Py.repr(n)}")
        return BoaPath(anchor, parts.dropLast(1) + n)
    }

    /** The host path, resolved against the working directory, after the access check. */
    fun resolved(): Path = BoaIO.resolve(str)

    private fun io(block: () -> Any?): Any? = try { block() } catch (e: IOException) { throw BoaIO.error(e, str) }

    private fun child(p: Path, base: Path): BoaPath = join(of(base.relativize(p).toString()))

    override fun attr(name: String): Any? = when (name) {
        "name" -> this.name
        "stem" -> stem
        "suffix" -> suffix
        "suffixes" -> {
            val n = this.name
            if (n.endsWith('.')) ArrayList<Any?>()
            else n.trimStart('.').split('.').drop(1).mapTo(ArrayList<Any?>()) { ".$it" }
        }
        "parent" -> parent
        "parents" -> {
            val out = ArrayList<Any?>()
            var p = this
            while (p.parts.isNotEmpty()) { p = p.parent; out.add(p) }
            BoaTuple(out)
        }
        "parts" -> BoaTuple((if (anchor.isEmpty()) emptyList() else listOf(anchor)) + parts)
        "anchor" -> anchor
        "joinpath" -> method(name) { a, kw ->
            if (kw.isNotEmpty()) throw TypeError("joinpath() takes no keyword arguments")
            a.fold(this) { acc, x -> acc.join(of(x)) }
        }
        "with_name" -> method(name) { a, kw -> withName(Args("with_name", listOf("name"), 1, a, kw).str("name")!!) }
        "with_stem" -> method(name) { a, kw -> withName(Args("with_stem", listOf("stem"), 1, a, kw).str("stem")!! + suffix) }
        "with_suffix" -> method(name) { a, kw ->
            val s = Args("with_suffix", listOf("suffix"), 1, a, kw).str("suffix")!!
            if (s.isNotEmpty() && (!s.startsWith('.') || s == "." || s.contains('/'))) throw ValueError("Invalid suffix ${Py.repr(s)}")
            if (this.name.isEmpty()) throw ValueError("${Py.repr(this)} has an empty name")
            withName(stem + s)
        }
        "is_absolute" -> method(name) { a, kw -> Args("is_absolute", emptyList(), 0, a, kw); anchor.isNotEmpty() }
        "as_posix" -> method(name) { a, kw -> Args("as_posix", emptyList(), 0, a, kw); posix }
        "relative_to" -> method(name) { a, kw ->
            if (kw.isNotEmpty() || a.size != 1) throw TypeError("relative_to() takes exactly one argument (${a.size} given)")
            val other = of(a[0])
            val ok = other.anchor.equals(anchor, WINDOWS) && other.parts.size <= parts.size &&
                    other.parts.indices.all { other.parts[it].equals(parts[it], WINDOWS) }
            if (!ok) throw ValueError("${Py.repr(str)} is not in the subpath of ${Py.repr(other.str)}")
            BoaPath("", parts.drop(other.parts.size))
        }
        "match" -> method(name) { a, kw ->
            val pattern = Args("match", listOf("path_pattern"), 1, a, kw).str("path_pattern")!!
            val pp = of(pattern)
            if (pp.parts.size > parts.size || (pp.anchor.isNotEmpty() && pp.anchor != anchor)) false
            else {
                val tail = parts.takeLast(pp.parts.size)
                pp.parts.indices.all { globMatch(pp.parts[it], tail[it]) }
            }
        }
        "absolute" -> method(name) { a, kw -> Args("absolute", emptyList(), 0, a, kw); if (anchor.isNotEmpty()) this else of(BoaIO.context().cwd.toString()).join(this) }
        "resolve" -> method(name) { a, kw ->
            Args("resolve", listOf("strict"), 0, a, kw)
            val p = resolved()
            of((if (Files.exists(p)) io { p.toRealPath() } as Path else p.normalize()).toString())
        }
        "expanduser" -> method(name) { a, kw ->
            Args("expanduser", emptyList(), 0, a, kw)
            if (parts.firstOrNull() == "~") of(System.getProperty("user.home")).join(BoaPath("", parts.drop(1))) else this
        }
        "exists" -> method(name) { a, kw -> Args("exists", emptyList(), 0, a, kw); Files.exists(resolved()) }
        "is_file" -> method(name) { a, kw -> Args("is_file", emptyList(), 0, a, kw); Files.isRegularFile(resolved()) }
        "is_dir" -> method(name) { a, kw -> Args("is_dir", emptyList(), 0, a, kw); Files.isDirectory(resolved()) }
        "stat" -> method(name) { a, kw -> Args("stat", emptyList(), 0, a, kw); StatResult(resolved(), str) }
        "iterdir" -> method(name) { a, kw ->
            Args("iterdir", emptyList(), 0, a, kw)
            val dir = resolved()
            @Suppress("UNCHECKED_CAST")
            val names = io { Files.list(dir).use { s -> s.map { it.fileName.toString() }.toList() } } as List<String>
            BoaIterator("generator", names.map { join(of(it)) }.iterator())
        }
        "glob", "rglob" -> method(name) { a, kw ->
            val pattern = Args(name, listOf("pattern"), 1, a, kw).str("pattern")!!
            if (pattern.isEmpty()) throw ValueError("Unacceptable pattern: ''")
            val full = if (name == "rglob") "**/$pattern" else pattern
            BoaIterator("generator", glob(full).iterator())
        }
        "mkdir" -> method(name) { a, kw ->
            val p = Args("mkdir", listOf("mode", "parents", "exist_ok"), 0, a, kw)
            val target = resolved()
            if (Files.exists(target)) {
                if (p.bool("exist_ok") && Files.isDirectory(target)) return@method null
                throw Exceptions.osError(17, "File exists", str)
            }
            io { if (p.bool("parents")) Files.createDirectories(target) else Files.createDirectory(target) }
            null
        }
        "rmdir" -> method(name) { a, kw -> Args("rmdir", emptyList(), 0, a, kw); val t = resolved(); io { Files.delete(t) }; null }
        "unlink" -> method(name) { a, kw ->
            val p = Args("unlink", listOf("missing_ok"), 0, a, kw)
            val t = resolved()
            if (Files.isDirectory(t)) throw Exceptions.osError(21, "Is a directory", str)
            if (!Files.exists(t) && p.bool("missing_ok")) null
            else io { Files.delete(t) }.let { null }
        }
        "touch" -> method(name) { a, kw ->
            val p = Args("touch", listOf("mode", "exist_ok"), 0, a, kw, mapOf("exist_ok" to true))
            val t = resolved()
            if (Files.exists(t)) {
                if (!p.bool("exist_ok")) throw Exceptions.osError(17, "File exists", str)
                io { Files.setLastModifiedTime(t, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis())) }
            } else io { Files.createFile(t) }
            null
        }
        "rename", "replace" -> method(name) { a, kw ->
            val target = of(Args(name, listOf("target"), 1, a, kw)["target"])
            val from = resolved()
            val to = target.resolved()
            io {
                if (name == "replace" || !Files.exists(to)) Files.move(from, to, StandardCopyOption.REPLACE_EXISTING)
                else Files.move(from, to)
            }
            target
        }
        "open" -> method(name) { a, kw ->
            val p = Args("open", listOf("mode", "buffering", "encoding", "errors", "newline"), 0, a, kw, mapOf("mode" to "r"))
            Open.open(this, p.str("mode") ?: "r", p.str("encoding"), p.str("errors"), p["newline"], p.has("newline"))
        }
        "read_text" -> method(name) { a, kw ->
            val p = Args("read_text", listOf("encoding", "errors"), 0, a, kw)
            val f = Open.open(this, "r", p.str("encoding"), p.str("errors"), null)
            try { (f.attr("read") as BoaBoundMethod)(emptyList(), emptyMap(), NO_CALL) } finally { f.close() }
        }
        "read_bytes" -> method(name) { a, kw ->
            Args("read_bytes", emptyList(), 0, a, kw)
            val f = Open.open(this, "rb", null, null, null)
            try { (f.attr("read") as BoaBoundMethod)(emptyList(), emptyMap(), NO_CALL) } finally { f.close() }
        }
        "write_text" -> method(name) { a, kw ->
            val p = Args("write_text", listOf("data", "encoding", "errors", "newline"), 1, a, kw)
            val data = p["data"] as? String ?: throw TypeError("data must be str, not ${Py.typeName(p["data"])}")
            val f = Open.open(this, "w", p.str("encoding"), p.str("errors"), p["newline"], p.has("newline"))
            try { (f.attr("write") as BoaBoundMethod)(listOf(data), emptyMap(), NO_CALL) } finally { f.close() }
        }
        "write_bytes" -> method(name) { a, kw ->
            val p = Args("write_bytes", listOf("data"), 1, a, kw)
            val data = p["data"] as? BoaBytes ?: throw TypeError("memoryview: a bytes-like object is required, not '${Py.typeName(p["data"])}'")
            val f = Open.open(this, "wb", null, null, null)
            try { (f.attr("write") as BoaBoundMethod)(listOf(data), emptyMap(), NO_CALL) } finally { f.close() }
        }
        else -> PyObject.NO_ATTR
    }

    /** The paths under this one matching [pattern] (`*.csv`, or a recursive `**` pattern), as `pathlib` returns them. */
    private fun glob(pattern: String): List<BoaPath> {
        val base = resolved()
        if (!Files.isDirectory(base)) return emptyList()
        val segments = pattern.split('/').filter { it.isNotEmpty() && it != "." }
        val recursive = "**" in segments
        val matcher = FileSystems.getDefault().getPathMatcher("glob:" + segments.joinToString("/"))
        val out = ArrayList<BoaPath>()
        @Suppress("UNCHECKED_CAST")
        val found = io {
            Files.walk(base, if (recursive) Int.MAX_VALUE else segments.size).use { s -> s.filter { it != base }.toList() }
        } as List<Path>
        for (p in found) {
            val rel = base.relativize(p)
            val relText = rel.toString().replace('\\', '/')
            // `**/x` also matches `x` at the top, as pathlib's does.
            val hit = matcher.matches(Paths.get(relText)) ||
                    (pattern.startsWith("**/") && FileSystems.getDefault().getPathMatcher("glob:" + pattern.removePrefix("**/")).matches(Paths.get(relText)))
            if (hit) out.add(child(p, base))
        }
        return out
    }

    companion object {
        /** A path from a str or a path; the parts normalized as CPython's are (`a//b`, `a/./b`, `./a`). */
        fun of(v: Any?): BoaPath = when (v) {
            is BoaPath -> v
            is String -> parse(v)
            else -> throw TypeError(
                "argument should be a str or an os.PathLike object where __fspath__ returns a str, not '${Py.typeName(v)}'"
            )
        }

        private fun parse(s: String): BoaPath {
            if (WINDOWS) {
                val root = try { Paths.get(s).root?.toString() ?: "" } catch (e: Exception) { "" }
                val rest = s.substring(minOf(root.length, s.length))
                return BoaPath(root, rest.split('/', '\\').filter { it.isNotEmpty() && it != "." })
            }
            val anchor = if (s.startsWith("/")) "/" else ""
            return BoaPath(anchor, s.split('/').filter { it.isNotEmpty() && it != "." })
        }

        private val construct: (List<Any?>, Map<String, Any?>, BoaCall) -> Any? = { args, kwargs, _ ->
            if (kwargs.isNotEmpty()) throw TypeError("Path() takes no keyword arguments")
            args.fold(BoaPath("", emptyList())) { acc, x -> acc.join(of(x)) }
        }

        val PATH_TYPE: BoaType = BoaType("Path", { it is BoaPath }, constructKw = construct)
        val POSIX_TYPE: BoaType = BoaType("PosixPath", { it is BoaPath && !WINDOWS }, constructKw = construct)
        val WINDOWS_TYPE: BoaType = BoaType("WindowsPath", { it is BoaPath && WINDOWS }, constructKw = construct)

        /** `pathlib`: `Path` (and `PosixPath` / `WindowsPath`, which `Path()` makes). */
        fun module(): Map<String, Any?> = linkedMapOf(
            "Path" to PATH_TYPE,
            "PosixPath" to POSIX_TYPE,
            "WindowsPath" to WINDOWS_TYPE,
        )

        /** `Path.cwd()` and `Path.home()`, which a type object answers in `Methods.getAttr`. */
        fun classAttribute(name: String): Any? = when (name) {
            "cwd" -> BoaCallable("cwd", 0, 0) { BoaIO.checkAccess(); of(BoaIO.context().cwd.toString()) }
            "home" -> BoaCallable("home", 0, 0) { BoaIO.checkAccess(); of(System.getProperty("user.home")) }
            else -> PyObject.NO_ATTR
        }
    }
}

/** `glob`-style matching of one name (`*`, `?`, `[...]`). */
private fun globMatch(pattern: String, name: String): Boolean =
    FileSystems.getDefault().getPathMatcher("glob:$pattern").matches(Paths.get(name))

/** What `Path.stat()` and `os.stat()` return: `st_size`, `st_mtime`. */
internal class StatResult(path: Path, name: String) : PyObject {
    private val size: Long
    private val mtime: Double

    init {
        try {
            size = Files.size(path)
            mtime = Files.getLastModifiedTime(path).toMillis() / 1000.0
        } catch (e: IOException) {
            throw BoaIO.error(e, name)
        }
    }

    override val pyType: BoaType get() = TYPE
    override fun pyRepr(): String = "os.stat_result(st_size=$size, st_mtime=${Num.repr(mtime)})"
    override fun attr(name: String): Any? = when (name) {
        "st_size" -> BigInteger.valueOf(size)
        "st_mtime" -> mtime
        else -> PyObject.NO_ATTR
    }

    companion object {
        val TYPE = BoaType("stat_result", { it is StatResult })
    }
}

/**
 * `os` and `os.path`, the subset scripts reach for when they don't use
 * `pathlib`: the working directory, listing and making directories,
 * removing and renaming, and `os.path`'s string functions (POSIX rules on
 * macOS and Linux).
 */
internal object OsModule {

    private fun path(v: Any?): String = BoaIO.fspath(v)

    private fun f(name: String, min: Int, max: Int, body: (List<Any?>) -> Any?) = BoaCallable(name, min, max, body)

    private fun io(name: String, block: () -> Any?): Any? = try { block() } catch (e: IOException) { throw BoaIO.error(e, name) }

    fun os(): Map<String, Any?> = linkedMapOf(
        "name" to if (WINDOWS) "nt" else "posix",
        "sep" to SEP,
        "linesep" to BoaIO.LINE_SEP,
        "getcwd" to f("getcwd", 0, 0) { BoaIO.checkAccess(); BoaIO.context().cwd.toString() },
        "chdir" to f("chdir", 1, 1) { a ->
            val p = BoaIO.resolve(path(a[0]))
            if (!Files.isDirectory(p)) throw Exceptions.osError(if (Files.exists(p)) 20 else 2,
                if (Files.exists(p)) "Not a directory" else "No such file or directory", path(a[0]))
            BoaIO.context().cwd = p.normalize()
            null
        },
        "listdir" to f("listdir", 0, 1) { a ->
            val name = if (a.isEmpty()) "." else path(a[0])
            val p = BoaIO.resolve(name)
            @Suppress("UNCHECKED_CAST")
            (io(name) { Files.list(p).use { s -> s.map { it.fileName.toString() }.toList() } } as List<String>).toMutableList<Any?>()
        },
        "mkdir" to f("mkdir", 1, 2) { a ->
            val name = path(a[0]); val p = BoaIO.resolve(name)
            if (Files.exists(p)) throw Exceptions.osError(17, "File exists", name)
            io(name) { Files.createDirectory(p) }; null
        },
        "makedirs" to BoaCallable("makedirs", 0, -1, setOf("name", "mode", "exist_ok")) { args, kwargs, _ ->
            val p = Args("makedirs", listOf("name", "mode", "exist_ok"), 1, args, kwargs)
            val name = path(p["name"]); val target = BoaIO.resolve(name)
            if (Files.exists(target)) {
                if (p.bool("exist_ok") && Files.isDirectory(target)) return@BoaCallable null
                throw Exceptions.osError(17, "File exists", name)
            }
            io(name) { Files.createDirectories(target) }; null
        },
        "remove" to f("remove", 1, 1) { a -> remove(path(a[0])) },
        "unlink" to f("unlink", 1, 1) { a -> remove(path(a[0])) },
        "rmdir" to f("rmdir", 1, 1) { a -> val name = path(a[0]); val p = BoaIO.resolve(name); io(name) { Files.delete(p) }; null },
        "rename" to f("rename", 2, 2) { a ->
            val from = path(a[0]); val src = BoaIO.resolve(from); val dst = BoaIO.resolve(path(a[1]))
            io(from) { Files.move(src, dst) }; null
        },
        "fspath" to f("fspath", 1, 1) { a -> path(a[0]) },
        "stat" to f("stat", 1, 1) { a -> StatResult(BoaIO.resolve(path(a[0])), path(a[0])) },
    )

    private fun remove(name: String): Any? {
        val p = BoaIO.resolve(name)
        if (Files.isDirectory(p)) throw Exceptions.osError(if (WINDOWS) 13 else 21, if (WINDOWS) "Permission denied" else "Is a directory", name)
        io(name) { Files.delete(p) }
        return null
    }

    // ── os.path (posixpath) ─────────────────────────────────────────────────

    private fun join(parts: List<String>): String {
        var out = parts[0]
        for (b in parts.drop(1)) {
            out = when {
                b.startsWith(SEP) -> b
                out.isEmpty() || out.endsWith(SEP) -> out + b
                else -> out + SEP + b
            }
        }
        return out
    }

    private fun split(p: String): Pair<String, String> {
        val i = p.lastIndexOf(SEP) + 1
        var head = p.substring(0, i)
        val tail = p.substring(i)
        if (head.isNotEmpty() && head != SEP.repeat(head.length)) head = head.trimEnd(SEP[0])
        return head to tail
    }

    private fun splitext(p: String): Pair<String, String> {
        val sepAt = p.lastIndexOf(SEP)
        val dot = p.lastIndexOf('.')
        if (dot > sepAt) {
            var k = sepAt + 1
            while (k < dot) { if (p[k] != '.') return p.substring(0, dot) to p.substring(dot); k++ }
        }
        return p to ""
    }

    private fun normpath(p: String): String {
        if (p.isEmpty()) return "."
        val abs = p.startsWith(SEP)
        val out = ArrayList<String>()
        for (c in p.split(SEP)) {
            when {
                c.isEmpty() || c == "." -> {}
                c == ".." && out.isNotEmpty() && out.last() != ".." -> out.removeAt(out.size - 1)
                c == ".." && abs -> {}
                else -> out.add(c)
            }
        }
        val s = (if (abs) SEP else "") + out.joinToString(SEP)
        return s.ifEmpty { "." }
    }

    fun path(): Map<String, Any?> = linkedMapOf(
        "sep" to SEP,
        "join" to f("join", 1, -1) { a -> join(a.map { path(it) }) },
        "split" to f("split", 1, 1) { a -> split(path(a[0])).let { BoaTuple(listOf(it.first, it.second)) } },
        "splitext" to f("splitext", 1, 1) { a -> splitext(path(a[0])).let { BoaTuple(listOf(it.first, it.second)) } },
        "basename" to f("basename", 1, 1) { a -> split(path(a[0])).second },
        "dirname" to f("dirname", 1, 1) { a -> split(path(a[0])).first },
        "isabs" to f("isabs", 1, 1) { a -> path(a[0]).startsWith(SEP) },
        "normpath" to f("normpath", 1, 1) { a -> normpath(path(a[0])) },
        "abspath" to f("abspath", 1, 1) { a ->
            val p = path(a[0])
            BoaIO.checkAccess()
            normpath(if (p.startsWith(SEP)) p else join(listOf(BoaIO.context().cwd.toString(), p)))
        },
        "expanduser" to f("expanduser", 1, 1) { a ->
            val p = path(a[0])
            if (p == "~" || p.startsWith("~$SEP")) System.getProperty("user.home") + p.substring(1) else p
        },
        "exists" to f("exists", 1, 1) { a -> Files.exists(BoaIO.resolve(path(a[0]))) },
        "isfile" to f("isfile", 1, 1) { a -> Files.isRegularFile(BoaIO.resolve(path(a[0]))) },
        "isdir" to f("isdir", 1, 1) { a -> Files.isDirectory(BoaIO.resolve(path(a[0]))) },
        "getsize" to f("getsize", 1, 1) { a ->
            val name = path(a[0])
            val p = BoaIO.resolve(name)
            BigInteger.valueOf(io(name) { Files.size(p) } as Long)
        },
        "getmtime" to f("getmtime", 1, 1) { a -> fileTime(path(a[0]), "lastModifiedTime") },
        "getatime" to f("getatime", 1, 1) { a -> fileTime(path(a[0]), "lastAccessTime") },
        "getctime" to f("getctime", 1, 1) { a -> fileTime(path(a[0]), "creationTime") },
        "islink" to f("islink", 1, 1) { a -> Files.isSymbolicLink(BoaIO.resolve(path(a[0]))) },
        "lexists" to f("lexists", 1, 1) { a -> Files.exists(BoaIO.resolve(path(a[0])), java.nio.file.LinkOption.NOFOLLOW_LINKS) },
        "isjunction" to f("isjunction", 1, 1) { _ -> false },
        "ismount" to f("ismount", 1, 1) { a -> normpath(path(a[0])) == SEP },
        "samefile" to f("samefile", 2, 2) { a ->
            io(path(a[0])) { Files.isSameFile(BoaIO.resolve(path(a[0])), BoaIO.resolve(path(a[1]))) }
        },
        "realpath" to f("realpath", 1, 1) { a ->
            val p = BoaIO.resolve(path(a[0]))
            (try { p.toRealPath() } catch (e: IOException) { p.toAbsolutePath().normalize() }).toString()
        },
        "relpath" to f("relpath", 1, 2) { a ->
            val p = path(a[0])
            if (p.isEmpty()) throw ValueError("no path specified")
            val start = if (a.size > 1 && a[1] != null) path(a[1]) else BoaIO.context().cwd.toString()
            fun abs(x: String) = normpath(if (x.startsWith(SEP)) x else join(listOf(BoaIO.context().cwd.toString(), x)))
            val from = abs(start).split(SEP).filter { it.isNotEmpty() }
            val to = abs(p).split(SEP).filter { it.isNotEmpty() }
            var i = 0
            while (i < from.size && i < to.size && from[i] == to[i]) i++
            val rel = List(from.size - i) { ".." } + to.drop(i)
            if (rel.isEmpty()) "." else rel.joinToString(SEP)
        },
        "commonprefix" to f("commonprefix", 1, 1) { a ->
            val items = Py.iterator(a[0]).asSequence().map { path(it) }.toList()
            if (items.isEmpty()) "" else {
                val lo = items.min()
                val hi = items.max()
                var i = 0
                while (i < lo.length && i < hi.length && lo[i] == hi[i]) i++
                lo.substring(0, i)
            }
        },
        "commonpath" to f("commonpath", 1, 1) { a ->
            val items = Py.iterator(a[0]).asSequence().map { path(it) }.toList()
            if (items.isEmpty()) throw ValueError("commonpath() arg is an empty sequence")
            val absolute = items.map { it.startsWith(SEP) }.toSet()
            if (absolute.size > 1) throw ValueError("Can't mix absolute and relative paths")
            val split = items.map { p -> p.split(SEP).filter { it.isNotEmpty() && it != "." } }
            val first = split.minByOrNull { it.size }!!
            var n = 0
            while (n < first.size && split.all { it[n] == first[n] }) n++
            (if (absolute.first()) SEP else "") + first.take(n).joinToString(SEP)
        },
        "normcase" to f("normcase", 1, 1) { a -> path(a[0]) },
        "splitdrive" to f("splitdrive", 1, 1) { a -> BoaTuple(listOf("", path(a[0]))) },
        "splitroot" to f("splitroot", 1, 1) { a ->
            val p = path(a[0])
            when {
                !p.startsWith(SEP) -> BoaTuple(listOf("", "", p))
                p.startsWith("$SEP$SEP") && !p.startsWith("$SEP$SEP$SEP") -> BoaTuple(listOf("", "$SEP$SEP", p.substring(2)))
                else -> BoaTuple(listOf("", SEP, p.substring(1)))
            }
        },
        "expandvars" to f("expandvars", 1, 1) { a ->
            Regex("""\$(\w+|\{[^}]*\})""").replace(path(a[0])) { m ->
                val name = m.groupValues[1].removePrefix("{").removeSuffix("}")
                System.getenv(name) ?: m.value
            }
        },
        "curdir" to ".", "pardir" to "..", "extsep" to ".", "pathsep" to ":", "altsep" to null,
        "defpath" to "/bin:/usr/bin", "devnull" to "/dev/null", "supports_unicode_filenames" to false,
    )

    /** A file's time attribute as seconds since the epoch, a float as in CPython. */
    private fun fileTime(name: String, attribute: String): Double {
        val p = BoaIO.resolve(name)
        val t = io(name) { Files.getAttribute(p, attribute) } as java.nio.file.attribute.FileTime
        return t.to(java.util.concurrent.TimeUnit.NANOSECONDS) / 1e9
    }
}
