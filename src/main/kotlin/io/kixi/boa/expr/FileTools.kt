package io.kixi.boa.expr

import java.io.IOException
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * The rest of `os` that scripts reach for (`walk`, `scandir`, `environ`,
 * `getenv`, `replace`, `removedirs`, `cpu_count`, `getpid`, `urandom`,
 * `devnull`), and the `glob`, `shutil` and `tempfile` modules. Every file
 * operation goes through [BoaIO], so the host's working directory and its
 * file-access switch apply (`docs/BoaIO-design.md`).
 */
internal object FileTools {

    private fun path(v: Any?): String = BoaIO.fspath(v)

    private fun io(name: String, block: () -> Any?): Any? =
        try { block() } catch (e: IOException) { throw BoaIO.error(e, name) }

    private fun join(dir: String, child: String): String =
        if (dir.isEmpty()) child else if (dir.endsWith("/")) dir + child else "$dir/$child"

    /** The names in [dir], sorted (CPython's order is the directory's; Boa's is deterministic). */
    private fun names(dir: Path): List<String> =
        Files.list(dir).use { s -> s.map { it.fileName.toString() }.toList() }.sorted()

    // ── os.scandir ──────────────────────────────────────────────────────────

    /** One entry of `os.scandir`: `name`, `path`, `is_dir()`, `is_file()`, `is_symlink()`, `stat()`. */
    class DirEntry(val name: String, val pathText: String, private val resolved: Path) : PyObject {
        override val pyType: BoaType get() = TYPE
        override fun pyRepr(): String = "<DirEntry ${Py.repr(name)}>"
        override fun attr(name: String): Any? = when (name) {
            "name" -> this.name
            "path" -> pathText
            "is_dir" -> method("is_dir") { _, k -> Files.isDirectory(resolved, *follow(k)) }
            "is_file" -> method("is_file") { _, k -> Files.isRegularFile(resolved, *follow(k)) }
            "is_symlink" -> method("is_symlink") { _, _ -> Files.isSymbolicLink(resolved) }
            "stat" -> method("stat") { _, _ -> StatResult(resolved, pathText) }
            "__fspath__" -> method("__fspath__") { _, _ -> pathText }
            else -> PyObject.NO_ATTR
        }

        private fun follow(k: Map<String, Any?>): Array<LinkOption> =
            if (k["follow_symlinks"] == false) arrayOf(LinkOption.NOFOLLOW_LINKS) else emptyArray()

        companion object {
            val TYPE = BoaType("posix.DirEntry", { it is DirEntry })
        }
    }

    /** What `os.scandir` returns: an iterator of entries that is also a context manager. */
    class ScandirIterator(entries: List<DirEntry>) : BoaIterator("posix.ScandirIterator", entries.iterator()), BoaContextManager {
        override fun enter(): Any? = this
        override fun exit(type: Any?, value: Any?, traceback: Any?): Any? = false
    }

    private fun scandir(a: List<Any?>): ScandirIterator {
        val name = if (a.isEmpty() || a[0] == null) "." else path(a[0])
        val dir = BoaIO.resolve(name)
        val list = io(name) { names(dir) } as List<*>
        return ScandirIterator(list.map { n ->
            val s = n as String
            DirEntry(s, if (a.isEmpty() || a[0] == null) "./$s" else join(name, s), dir.resolve(s))
        })
    }

    // ── os.walk ─────────────────────────────────────────────────────────────

    /**
     * `os.walk(top, topdown=True, onerror=None, followlinks=False)`. Top-down,
     * a script may prune the walk by changing the `dirnames` list it got;
     * the walk reads that list when it continues, as CPython's does.
     */
    private class Walk(top: String, private val topdown: Boolean, private val followlinks: Boolean) : Iterator<Any?> {
        private val pending = ArrayDeque<Any>()      // a directory to visit (String), or a finished bottom-up triple
        private var next: BoaTuple? = null
        private var lastDirs: Pair<String, MutableList<Any?>>? = null

        init { pending.addLast(top) }

        private fun listing(dir: String): Pair<MutableList<Any?>, MutableList<Any?>>? {
            val p = BoaIO.resolve(dir)
            if (!Files.isDirectory(p)) return null
            val dirs = ArrayList<Any?>()
            val files = ArrayList<Any?>()
            try {
                for (n in names(p)) {
                    val child = p.resolve(n)
                    val isDir = if (followlinks) Files.isDirectory(child) else Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)
                    if (isDir) dirs.add(n) else files.add(n)
                }
            } catch (e: IOException) {
                return null
            }
            return Pair(dirs, files)
        }

        private fun advance() {
            // Top-down: the subdirectories of the triple just handed out, as the script left them.
            lastDirs?.let { (dir, dirs) ->
                for (d in dirs.asReversed()) pending.addFirst(join(dir, d as String))
                lastDirs = null
            }
            while (next == null && pending.isNotEmpty()) {
                val item = pending.removeFirst()
                if (item is BoaTuple) { next = item; return }
                val dir = item as String
                val (dirs, files) = listing(dir) ?: continue
                val triple = BoaTuple(listOf(dir, dirs, files))
                if (topdown) {
                    next = triple
                    lastDirs = Pair(dir, dirs)
                } else {
                    pending.addFirst(triple)
                    for (d in dirs.asReversed()) pending.addFirst(join(dir, d as String))
                }
            }
        }

        override fun hasNext(): Boolean {
            if (next == null) advance()
            return next != null
        }

        override fun next(): Any? {
            if (!hasNext()) throw NoSuchElementException()
            return next.also { next = null }
        }
    }

    // ── glob ────────────────────────────────────────────────────────────────

    /** A glob pattern part as a regex, as fnmatch translates it. */
    private fun partRegex(part: String): Regex {
        val sb = StringBuilder()
        var i = 0
        while (i < part.length) {
            val c = part[i++]
            when (c) {
                '*' -> sb.append(".*")
                '?' -> sb.append(".")
                '[' -> {
                    val end = part.indexOf(']', i + (if (i < part.length && part[i] == '!') 2 else 1))
                    if (end < 0) sb.append("\\[")
                    else {
                        var body = part.substring(i, end)
                        if (body.startsWith("!")) body = "^" + body.substring(1)
                        sb.append('[').append(body.replace("\\", "\\\\")).append(']')
                        i = end + 1
                    }
                }
                else -> sb.append(Regex.escape(c.toString()))
            }
        }
        return Regex(sb.toString(), RegexOption.DOT_MATCHES_ALL)
    }

    private fun hasMagic(s: String): Boolean = s.any { it == '*' || it == '?' || it == '[' }

    /** `glob.glob(pattern, recursive=False, include_hidden=False)`, sorted. */
    fun glob(pattern: String, recursive: Boolean, includeHidden: Boolean, rootDir: String?): List<String> {
        val absolute = pattern.startsWith("/")
        val parts = pattern.split("/").filter { it.isNotEmpty() }
        val base = rootDir ?: if (absolute) "/" else ""
        var results = listOf(if (absolute) "/" else "")
        for ((idx, part) in parts.withIndex()) {
            val last = idx == parts.size - 1
            val out = ArrayList<String>()
            for (prefix in results) {
                val dirText = if (prefix.isEmpty()) (if (rootDir != null) rootDir else ".") else
                    if (rootDir != null && !absolute) join(rootDir, prefix) else prefix
                val dir = BoaIO.resolve(dirText)
                if (recursive && part == "**") {
                    // Zero or more directories (and, as the last part, every file too);
                    // as the last part, the zero-directory match is the folder itself, `runs/`.
                    out.add(if (last && prefix.isNotEmpty() && !prefix.endsWith("/")) "$prefix/" else prefix)
                    fun walk(rel: String, d: Path) {
                        val kids = try { names(d) } catch (e: IOException) { return }
                        for (n in kids) {
                            if (n.startsWith(".") && !includeHidden) continue
                            val child = d.resolve(n)
                            val r = if (rel.isEmpty()) n else join(rel, n)
                            val isDir = Files.isDirectory(child)
                            if (isDir || last) out.add(r.let { if (prefix.isEmpty()) it else join(prefix, it) })
                            if (isDir) walk(r, child)
                        }
                    }
                    if (Files.isDirectory(dir)) walk("", dir)
                } else if (!hasMagic(part)) {
                    val candidate = if (prefix.isEmpty()) part else join(prefix, part)
                    val target = BoaIO.resolve(if (rootDir != null && !absolute) join(rootDir, candidate) else candidate)
                    if (if (last) Files.exists(target) else Files.isDirectory(target)) out.add(candidate)
                } else {
                    if (!Files.isDirectory(dir)) continue
                    val rx = partRegex(part)
                    val kids = try { names(dir) } catch (e: IOException) { continue }
                    for (n in kids) {
                        if (n.startsWith(".") && !part.startsWith(".") && !includeHidden) continue
                        if (!rx.matches(n)) continue
                        val candidate = if (prefix.isEmpty()) n else join(prefix, n)
                        if (!last && !Files.isDirectory(dir.resolve(n))) continue
                        out.add(candidate)
                    }
                }
            }
            results = out.distinct()
        }
        val trailingSlash = pattern.endsWith("/")
        return results.filter { it.isNotEmpty() }.map { if (trailingSlash && !it.endsWith("/")) "$it/" else it }.sorted()
            .let { if (base == "/" && it.isEmpty()) it else it }
    }

    private val GLOB = BoaCallable("glob", 1, 1, setOf("root_dir", "dir_fd", "recursive", "include_hidden")) { a, k, _ ->
        BoaIO.checkAccess()
        glob(path(a[0]), Py.truthy(k["recursive"] ?: false), Py.truthy(k["include_hidden"] ?: false), k["root_dir"]?.let { path(it) })
            .toMutableList<Any?>()
    }

    // ── shutil ──────────────────────────────────────────────────────────────

    private fun copyTree(src: Path, dst: Path, dstName: String, existOk: Boolean) {
        if (Files.exists(dst) && !existOk) throw Exceptions.osError(17, "File exists", dstName)
        Files.walk(src).use { s ->
            for (p in s.toList()) {
                val target = dst.resolve(src.relativize(p).toString())
                if (Files.isDirectory(p)) Files.createDirectories(target)
                else Files.copy(p, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
            }
        }
    }

    private fun deleteTree(p: Path) {
        Files.walk(p).use { s -> for (x in s.sorted(Comparator.reverseOrder()).toList()) Files.delete(x) }
    }

    /** Where a copy goes: [dst] itself, or [dst]/basename when [dst] is a directory. */
    private fun target(src: String, dst: String): String =
        if (Files.isDirectory(BoaIO.resolve(dst))) join(dst, src.substringAfterLast('/')) else dst

    private fun copyFile(src: String, dst: String, attributes: Boolean): String {
        val s = BoaIO.resolve(src)
        if (Files.isDirectory(s)) throw Exceptions.osError(21, "Is a directory", src)
        val opts = if (attributes) arrayOf(StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
        else arrayOf(StandardCopyOption.REPLACE_EXISTING)
        io(src) { Files.copy(s, BoaIO.resolve(dst), *opts) }
        return dst
    }

    fun shutil(): Map<String, Any?> = linkedMapOf(
        "copyfile" to BoaCallable("copyfile", 2, 2, setOf("follow_symlinks")) { a, _, _ ->
            BoaIO.checkAccess(); copyFile(path(a[0]), path(a[1]), false)
        },
        "copy" to BoaCallable("copy", 2, 2, setOf("follow_symlinks")) { a, _, _ ->
            BoaIO.checkAccess(); val src = path(a[0]); copyFile(src, target(src, path(a[1])), false)
        },
        "copy2" to BoaCallable("copy2", 2, 2, setOf("follow_symlinks")) { a, _, _ ->
            BoaIO.checkAccess(); val src = path(a[0]); copyFile(src, target(src, path(a[1])), true)
        },
        "copytree" to BoaCallable("copytree", 2, 2, setOf("symlinks", "ignore", "copy_function", "ignore_dangling_symlinks", "dirs_exist_ok")) { a, k, _ ->
            BoaIO.checkAccess()
            val src = path(a[0]); val dst = path(a[1])
            io(src) { copyTree(BoaIO.resolve(src), BoaIO.resolve(dst), dst, Py.truthy(k["dirs_exist_ok"] ?: false)) }
            dst
        },
        "rmtree" to BoaCallable("rmtree", 1, 1, setOf("ignore_errors", "onerror", "onexc")) { a, k, _ ->
            BoaIO.checkAccess()
            val name = path(a[0])
            try { io(name) { deleteTree(BoaIO.resolve(name)) } } catch (e: BoaError) { if (!Py.truthy(k["ignore_errors"] ?: false)) throw e }
            null
        },
        "move" to BoaCallable("move", 2, 2, setOf("copy_function")) { a, _, _ ->
            BoaIO.checkAccess()
            val src = path(a[0]); val dst = target(src, path(a[1]))
            io(src) { Files.move(BoaIO.resolve(src), BoaIO.resolve(dst), StandardCopyOption.REPLACE_EXISTING) }
            dst
        },
        "which" to BoaCallable("which", 1, 1, setOf("mode", "path")) { a, _, _ ->
            val cmd = a[0] as? String ?: throw TypeError("which() argument must be str")
            (System.getenv("PATH") ?: "").split(':').map { java.io.File(it, cmd) }.firstOrNull { it.canExecute() && it.isFile }?.path
        },
        "disk_usage" to BoaCallable("disk_usage", 1, 1) { a ->
            BoaIO.checkAccess()
            val store = io(path(a[0])) { Files.getFileStore(BoaIO.resolve(path(a[0]))) } as java.nio.file.FileStore
            val total = BigInteger.valueOf(store.totalSpace)
            val free = BigInteger.valueOf(store.usableSpace)
            BoaTuple(listOf(total, total.subtract(BigInteger.valueOf(store.unallocatedSpace)), free))
        }
    )

    // ── tempfile ────────────────────────────────────────────────────────────

    /** `tempfile.TemporaryDirectory()`: a fresh folder, removed when the `with` block ends or on `cleanup()`. */
    class TemporaryDirectory(val name: String) : PyObject, BoaContextManager {
        override val pyType: BoaType get() = TEMP_DIR
        override fun pyRepr(): String = "<TemporaryDirectory ${Py.repr(name)}>"
        override fun attr(name: String): Any? = when (name) {
            "name" -> this.name
            "cleanup" -> method("cleanup") { _, _ -> cleanup(); null }
            else -> PyObject.NO_ATTR
        }
        fun cleanup() {
            val p = Path.of(name)
            if (Files.exists(p)) deleteTree(p)
        }
        override fun enter(): Any? = name
        override fun exit(type: Any?, value: Any?, traceback: Any?): Any? { cleanup(); return false }

        companion object {
            val TEMP_DIR = BoaType("TemporaryDirectory", { it is TemporaryDirectory })
        }
    }

    private fun tempRoot(dir: Any?): Path = if (dir == null) Path.of(System.getProperty("java.io.tmpdir")) else BoaIO.resolve(path(dir))

    fun tempfile(): Map<String, Any?> = linkedMapOf(
        "gettempdir" to BoaCallable("gettempdir", 0, 0) { _ -> Path.of(System.getProperty("java.io.tmpdir")).toString() },
        "mkdtemp" to BoaCallable("mkdtemp", 0, 3, setOf("suffix", "prefix", "dir")) { a, k, _ ->
            BoaIO.checkAccess()
            val suffix = (k["suffix"] ?: a.getOrNull(0)) as String? ?: ""
            val prefix = (k["prefix"] ?: a.getOrNull(1)) as String? ?: "tmp"
            val p = Files.createTempDirectory(tempRoot(k["dir"] ?: a.getOrNull(2)), prefix)
            if (suffix.isEmpty()) p.toString() else Files.move(p, p.resolveSibling(p.fileName.toString() + suffix)).toString()
        },
        "mkstemp" to BoaCallable("mkstemp", 0, 4, setOf("suffix", "prefix", "dir", "text")) { a, k, _ ->
            BoaIO.checkAccess()
            val suffix = (k["suffix"] ?: a.getOrNull(0)) as String? ?: ""
            val prefix = (k["prefix"] ?: a.getOrNull(1)) as String? ?: "tmp"
            val p = Files.createTempFile(tempRoot(k["dir"] ?: a.getOrNull(2)), prefix, suffix)
            BoaTuple(listOf(BigInteger.valueOf(-1), p.toString()))
        },
        "TemporaryDirectory" to BoaCallable("TemporaryDirectory", 0, 3, setOf("suffix", "prefix", "dir", "ignore_cleanup_errors", "delete")) { a, k, _ ->
            BoaIO.checkAccess()
            val suffix = (k["suffix"] ?: a.getOrNull(0)) as String? ?: ""
            val prefix = (k["prefix"] ?: a.getOrNull(1)) as String? ?: "tmp"
            var p = Files.createTempDirectory(tempRoot(k["dir"] ?: a.getOrNull(2)), prefix)
            if (suffix.isNotEmpty()) p = Files.move(p, p.resolveSibling(p.fileName.toString() + suffix))
            TemporaryDirectory(p.toString())
        }
    )

    // ── os additions ────────────────────────────────────────────────────────

    private val random = java.security.SecureRandom()

    /** `os.environ`: the process environment as a dict (changes stay in this interpreter). */
    private fun environ(): BoaDict = BoaDict().also { d -> System.getenv().toSortedMap().forEach { (k, v) -> d.setItem(k, v) } }

    fun os(): Map<String, Any?> {
        return linkedMapOf(
            "walk" to BoaCallable("walk", 1, 1, setOf("topdown", "onerror", "followlinks")) { a, k, _ ->
                BoaIO.checkAccess()
                BoaIterator("generator", Walk(path(a[0]), Py.truthy(k["topdown"] ?: true), Py.truthy(k["followlinks"] ?: false)))
            },
            "scandir" to BoaCallable("scandir", 0, 1) { a -> BoaIO.checkAccess(); scandir(a) },
            "environ" to environ(),
            "getenv" to BoaCallable("getenv", 1, 2, setOf("default")) { a, k, _ ->
                val key = a[0] as? String ?: throw TypeError("str expected, not ${Py.typeName(a[0])}")
                System.getenv(key) ?: (a.getOrNull(1) ?: k["default"])
            },
            "replace" to BoaCallable("replace", 2, 2) { a ->
                BoaIO.checkAccess()
                val src = path(a[0])
                io(src) { Files.move(BoaIO.resolve(src), BoaIO.resolve(path(a[1])), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }
                null
            },
            "removedirs" to BoaCallable("removedirs", 1, 1) { a ->
                BoaIO.checkAccess()
                val name = path(a[0])
                io(name) { Files.delete(BoaIO.resolve(name)) }
                var parent = name.trimEnd('/').substringBeforeLast('/', "")
                while (parent.isNotEmpty()) {
                    try { Files.delete(BoaIO.resolve(parent)) } catch (e: IOException) { break }
                    parent = parent.substringBeforeLast('/', "")
                }
                null
            },
            "cpu_count" to BoaCallable("cpu_count", 0, 0) { _ -> BigInteger.valueOf(Runtime.getRuntime().availableProcessors().toLong()) },
            "getpid" to BoaCallable("getpid", 0, 0) { _ -> BigInteger.valueOf(ProcessHandle.current().pid()) },
            "urandom" to BoaCallable("urandom", 1, 1) { a ->
                val n = Py.asBigInt(a[0])?.toInt() ?: throw TypeError("'${Py.typeName(a[0])}' object cannot be interpreted as an integer")
                if (n < 0) throw ValueError("negative argument not allowed")
                BoaBytes(ByteArray(n).also { random.nextBytes(it) })
            },
            "devnull" to "/dev/null",
            "fsencode" to BoaCallable("fsencode", 1, 1) { a -> BoaBytes(path(a[0]).toByteArray(Charsets.UTF_8)) },
            "fsdecode" to BoaCallable("fsdecode", 1, 1) { a ->
                when (val v = a[0]) { is BoaBytes -> String(v.data, Charsets.UTF_8); else -> path(v) }
            }
        )
    }

    fun glob(): Map<String, Any?> = linkedMapOf(
        "glob" to GLOB,
        "iglob" to BoaCallable("iglob", 1, 1, setOf("root_dir", "dir_fd", "recursive", "include_hidden")) { a, k, call ->
            BoaIterator("generator", (GLOB(a, k, call) as List<*>).iterator())
        },
        "escape" to BoaCallable("escape", 1, 1) { a ->
            (a[0] as? String ?: throw TypeError("expected str")).replace(Regex("([*?\\[])"), "[$1]")
        },
        "has_magic" to BoaCallable("has_magic", 1, 1) { a -> hasMagic(a[0] as? String ?: "") }
    )
}
