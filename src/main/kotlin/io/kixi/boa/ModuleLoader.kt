package io.kixi.boa

import io.kixi.boa.expr.*
import java.nio.file.Files
import java.nio.file.Path

/**
 * Finds and loads the user's own modules and crates for one [Interpreter]
 * (`docs/BoaCrates-design.md`). For `import a.b`, under each folder of the
 * interpreter's import path (or, below the first name, under the parent
 * package's folder) it looks for, in order:
 *
 * - **a crate**: a folder `a/b/` holding `crate a.b` files (or a
 *   `crate-info.boa`). Every file of the crate adds to one namespace; a
 *   file holds declarations only, and its imports stay its own.
 * - **a package**: a folder `a/b/` with `__init__.boa`, run as the package's
 *   module, as Python runs `__init__.py`.
 * - **a module**: a file `a/b.boa`, run once on first import, as in Python.
 * - **a namespace package**: a plain folder `a/b/`, so `import a.b.c` can
 *   reach `a/b/c.boa`.
 *
 * Nothing found is null, and the interpreter raises ModuleNotFoundError.
 * Every interpreter loads its own copies, so a fresh run sees the files as
 * they are now.
 */
internal class ModuleLoader(private val boa: Interpreter) {

    /**
     * The user modules and crates loading now, outermost first. A crate
     * imported while it is still loading by something it imported is a loop
     * between crates, refused by [checkNotLoading].
     */
    private val loading = ArrayList<BoaModule>()

    /** One statement of a file, with the capabilities in force at it and its 1-based line. */
    private class Located(val stmt: Stmt, val caps: Capabilities, val line: Int)

    /** One file of a crate being loaded: where it is, its statements, and its own frame. */
    private class CrateFile(val path: Path, val where: String, val statements: List<Located>, val frame: Environment)

    /**
     * Loads the user module [name] (its last part looked up as described on
     * the class) below [parent], or returns null when nothing of that name
     * is on disk. A file that is found but fails (a syntax error, a crate
     * file that runs statements) raises. A crate's own file (`fit.boa` in
     * crate `lab.assays`) is no module: when [strict], importing it says so;
     * otherwise, for a lookup that only asks whether a module is there
     * (`use lab.assays.Plate.kind`), it is null.
     */
    fun load(name: String, parent: BoaModule?, strict: Boolean = true): BoaModule? {
        val last = name.substringAfterLast('.')
        val folders = if (parent == null) boa.importRoots()
        else listOfNotNull(parent.location?.takeIf { parent.isPackage })
        for (folder in folders) {
            val dir = folder.resolve(last)
            val file = folder.resolve("$last.boa")
            val isDir = Files.isDirectory(dir)
            if (isDir) {
                val init = dir.resolve("__init__.boa")
                val crate = isCrateFolder(dir)
                if (crate && Files.isRegularFile(init)) throw ImportError(
                    "ImportError", "${shown(dir)} holds both crate files and __init__.boa; a folder is a crate or a package, not both"
                )
                if (crate) return loadCrate(name, dir, parent)
                if (Files.isRegularFile(init)) return loadSource(name, init, parent, packageDir = dir)
            }
            if (Files.isRegularFile(file)) {
                crateLine(file)?.let { c ->
                    if (!strict) return null
                    throw ImportError(
                        "ModuleNotFoundError", "No module named '$name': ${shown(file)} is part of crate $c, so import from $c"
                    )
                }
                return loadSource(name, file, parent, packageDir = null)
            }
            if (isDir) return BoaModule(name, linkedMapOf<String, Any?>("__name__" to name), isPackage = true, location = dir)
                .also { boa.register(name, it, parent) }
        }
        return null
    }

    /**
     * Refuses an import of [module] when it is a crate still loading and the
     * import comes from something that crate is loading in turn: crates may
     * not import each other in a loop (files of one crate may refer to each
     * other freely). The message names the loop, `lab.assays -> lab.units ->
     * lab.assays`. Python modules keep Python's rule (a partly run module).
     */
    fun checkNotLoading(module: BoaModule) {
        if (!module.isCrate) return
        val at = loading.indexOfFirst { it === module }
        if (at < 0 || at == loading.lastIndex) return
        val loop = loading.subList(at, loading.size).map { it.name } + module.name
        throw ImportError("ImportError", "crates can't import each other in a loop: ${loop.joinToString(" -> ")}")
    }

    /**
     * The names `use base.**` binds: [module]'s public names and those of
     * every crate in the folders below it. One name offered by two crates is
     * an error naming both, since which one wins would be an accident of
     * folder order.
     */
    fun treeNames(module: BoaModule): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        val from = HashMap<String, String>()
        fun add(m: BoaModule) {
            for (k in m.starNames()) {
                val v = m.attrs[k]
                val prev = from[k]
                if (prev != null && out[k] !== v) throw ImportError(
                    "ImportError", "'$k' is in both $prev and ${m.name}; import it by name"
                )
                out[k] = v
                from[k] = m.name
            }
        }
        add(module)
        val dir = module.location?.takeIf { module.isPackage } ?: return out
        val folders = Files.walk(dir).use { s -> s.filter { it != dir && Files.isDirectory(it) }.sorted().toList() }
        for (d in folders) {
            val parts = dir.relativize(d).map { it.toString() }
            if (!parts.all { isIdentifier(it) } || !isCrateFolder(d)) continue
            val sub = boa.loadIfExists(module.name + "." + parts.joinToString(".")) ?: continue
            if (!sub.isCrate) continue
            checkNotLoading(sub)
            add(sub)
        }
        return out
    }

    // ── modules ─────────────────────────────────────────────────────────────

    /**
     * Runs a module file (or a package's `__init__.boa`) as Python does: in
     * its own namespace, with `__name__`, `__file__`, `__package__` and
     * `__doc__` set, registered before it runs so an import loop sees the
     * partly run module (Python's rule), and forgotten again if it fails.
     */
    private fun loadSource(name: String, file: Path, parent: BoaModule?, packageDir: Path?): BoaModule {
        val program = BoaProgram.compileFile(Files.readString(file), boa.startCapabilities, shown(file))
        val env = Environment(boa)
        env.fileName = file.toString()
        boa.registerSource(file.toString(), program.sourceLines)
        env.setRaw("__name__", name)
        env.setRaw("__file__", file.toString())
        env.setRaw("__package__", if (packageDir != null) name else name.substringBeforeLast('.', ""))
        env.setRaw("__doc__", docstring(statementsOf(program).map { it.stmt }))
        val module = BoaModule(name, env.varsMap(), isPackage = packageDir != null, location = packageDir ?: file)
        boa.register(name, module, parent)
        loading.add(module)
        try {
            boa.runModule(program, env)
        } catch (e: Throwable) {
            boa.unregister(name, module, parent)
            throw e
        } finally {
            loading.removeAt(loading.lastIndex)
        }
        return module
    }

    /**
     * Runs a standard library module written in Boa ([Modules.librarySource])
     * as [loadSource] runs a user's module, in Python's semantics (`# boa:
     * python`) whatever the importing script's pragmas say, since most are
     * CPython's own code (a method must not see its class body's names, as
     * `string.Formatter.format_field` calling `format` shows), and its tracebacks naming
     * `boa/lib/<name>.boa`. It is built in: no `__file__`, no location. A
     * library package (`collections`) imports its submodules as library
     * modules too (`collections.abc`).
     */
    fun loadLibrary(name: String, source: String, parent: BoaModule?): BoaModule {
        val isPackage = Modules.isLibraryPackage(name)
        val where = "boa/lib/${name.replace('.', '/')}${if (isPackage) "/__init__" else ""}.boa"
        val program = libraryPrograms.computeIfAbsent(name) { BoaProgram.compileFile(source, Capabilities.PYTHON, where) }
        val env = Environment(boa)
        env.fileName = where
        boa.registerSource(where, program.sourceLines)
        env.setRaw("__name__", name)
        env.setRaw("__package__", if (isPackage) name else name.substringBeforeLast('.', ""))
        env.setRaw("__doc__", docstring(statementsOf(program).map { it.stmt }))
        val module = BoaModule(name, env.varsMap(), isPackage = isPackage)
        boa.register(name, module, parent)
        try {
            boa.runModule(program, env)
        } catch (e: Throwable) {
            boa.unregister(name, module, parent)
            throw e
        }
        return module
    }

    // ── crates ──────────────────────────────────────────────────────────────

    /**
     * Loads the crate [name] from [dir]: its `crate-info.boa` (the crate's
     * description, its `__doc__`) and every `.boa` file there whose crate
     * line names it, in file-name order. Each file gets its own frame over
     * the crate's namespace. All the files' imports run first; then their
     * declarations, any that needs a name another declaration has not
     * defined yet waiting for it ([declare]), so files may refer to each
     * other in any order.
     */
    private fun loadCrate(name: String, dir: Path, parent: BoaModule?): BoaModule {
        val boaFiles = Files.list(dir).use { s ->
            s.filter { it.fileName.toString().endsWith(".boa") && Files.isRegularFile(it) }.sorted().toList()
        }
        val info = boaFiles.firstOrNull { it.fileName.toString() == INFO_FILE }
        val env = Environment(boa)
        env.setRaw("__name__", name)
        env.setRaw("__package__", name)
        env.setRaw("__doc__", info?.let { describe(name, it) })
        val module = BoaModule(name, env.varsMap(), isPackage = true, location = dir, isCrate = true)
        boa.register(name, module, parent)
        loading.add(module)
        try {
            val files = boaFiles.filter { it != info && crateLine(it) != null }.map { path ->
                val where = shown(path)
                val program = BoaProgram.compileFile(Files.readString(path), boa.startCapabilities, where)
                val statements = statementsOf(program)
                checkMember(name, where, statements)
                val frame = Environment(boa, parent = env, declarationsTo = env)
                frame.fileName = path.toString()
                boa.registerSource(path.toString(), program.sourceLines)
                frame.bindFileLocal("__file__", path.toString())
                frame.bindFileLocal("crate_path", cratePath(dir))
                CrateFile(path, where, statements, frame)
            }
            for (f in files) for (s in f.statements) if (s.stmt.isImport()) boa.execIn(f.frame, s.caps, s.stmt)
            declare(name, files)
        } catch (e: Throwable) {
            boa.unregister(name, module, parent)
            throw e
        } finally {
            loading.removeAt(loading.lastIndex)
        }
        return module
    }

    /**
     * Runs the crate's declarations (`def`, `class`, constants) in file and
     * line order, passing over one that fails only because a name another
     * pending declaration will define is not defined yet, and trying it again
     * once a pass has defined more. Kotlin's rule for a package's files: their
     * order does not matter. Declarations that each need the other first are
     * an error naming them.
     */
    private fun declare(crate: String, files: List<CrateFile>) {
        var pending = files.flatMap { f -> f.statements.filter { it.stmt.isDeclaration() }.map { f to it } }
        while (pending.isNotEmpty()) {
            val waiting = HashSet<String>()
            for ((_, s) in pending) waiting.addAll(declaredNames(s.stmt))
            val deferred = ArrayList<Pair<CrateFile, Located>>()
            val needs = ArrayList<String>()
            for ((f, s) in pending) {
                try {
                    for (n in declaredNames(s.stmt)) checkNoModuleClash(crate, f.frame, n)
                    boa.execIn(f.frame, s.caps, s.stmt)
                    waiting.removeAll(declaredNames(s.stmt).toSet())
                } catch (e: NameError) {
                    val missing = missingName(e)
                    if (missing == null || missing !in waiting) throw e
                    deferred.add(f to s)
                    needs.add(missing)
                }
            }
            if (deferred.size == pending.size) {
                val described = deferred.mapIndexed { i, (f, s) ->
                    "${declaredNames(s.stmt).joinToString()} (${f.where}, line ${s.line}) needs ${needs[i]}"
                }
                throw ImportError(
                    "ImportError", "crate $crate: these declarations each need another first: ${described.joinToString("; ")}"
                )
            }
            pending = deferred
        }
    }

    /** A crate's declaration may not take the name of a module already loaded below it (`lab` declaring `assays` beside crate `lab.assays`). */
    private fun checkNoModuleClash(crate: String, frame: Environment, name: String) {
        val existing = frame.moduleVar(name)
        if (existing is BoaModule && existing.name == "$crate.$name") throw ImportError(
            "ImportError", "'$name' is both a name in crate $crate and the module ${existing.name}; rename one"
        )
    }

    /**
     * Checks that a crate file is one: an optional docstring, the crate line
     * naming this crate (its folder names it, so `lab/assays/` files say
     * `crate lab.assays`), then declarations only: `def`, `class`, constants
     * (`NAME = value`, `NAME: type = value`), imports and docstrings. A
     * statement that does something (`print`, a loop) belongs in a script.
     */
    private fun checkMember(crate: String, where: String, statements: List<Located>) {
        var i = if (statements.firstOrNull()?.stmt?.isDocstring() == true) 1 else 0
        val first = statements.getOrNull(i)
        val line = first?.stmt as? CrateDecl ?: throw SyntaxError(
            "$where, line ${first?.line ?: 1}: the crate line (crate $crate) must be the file's first statement"
        )
        if (line.name != crate) throw ImportError(
            "ImportError", "$where says crate ${line.name}, but its folder makes it crate $crate"
        )
        i++
        for (s in statements.drop(i)) when (val st = s.stmt) {
            is FunctionDef, is ClassDef, is Decorated, is AnnAssign, is Import, is ImportFrom, is UseStmt, is PassStmt -> {}
            is Assign -> if (st.targets.any { it !is Name }) throw SyntaxError(
                "$where, line ${s.line}: a crate file's assignment names its constants (NAME = value)"
            )
            is ExprStmt -> if (!st.isDocstring()) notDeclaration(where, s.line)
            is CrateDecl -> throw SyntaxError("$where, line ${s.line}: a crate file has one crate line")
            else -> notDeclaration(where, s.line)
        }
    }

    private fun notDeclaration(where: String, line: Int): Nothing = throw SyntaxError(
        "$where, line $line: a crate file holds declarations only (def, class, constants, imports); " +
                "put statements that do something in a script"
    )

    /**
     * Reads `crate-info.boa`, the crate's description, like Java's
     * `package-info.java`: its crate line and a docstring, which becomes the
     * crate's `__doc__`. Declarations go in the crate's other files.
     */
    private fun describe(crate: String, info: Path): String? {
        val where = shown(info)
        val statements = statementsOf(BoaProgram.compileFile(Files.readString(info), boa.startCapabilities, where))
        var doc: String? = null
        var named = false
        for (s in statements) when (val st = s.stmt) {
            is CrateDecl -> {
                if (st.name != crate) throw ImportError(
                    "ImportError", "$where says crate ${st.name}, but its folder makes it crate $crate"
                )
                named = true
            }
            is ExprStmt -> if (st.isDocstring()) doc = doc ?: ((st.expr as Literal).value as String) else infoOnly(where, s.line)
            is PassStmt -> {}
            else -> infoOnly(where, s.line)
        }
        if (!named) throw SyntaxError("$where: $INFO_FILE needs the crate line (crate $crate)")
        return doc
    }

    private fun infoOnly(where: String, line: Int): Nothing = throw SyntaxError(
        "$where, line $line: $INFO_FILE describes the crate (its crate line and a docstring); " +
                "declarations go in the crate's other files"
    )

    /**
     * `crate_path("bsa-standards.csv")` in a crate's files: a `pathlib.Path`
     * to a file in the crate's own folder, so a crate finds the files shipped
     * beside it wherever it is installed and whatever folder the script runs
     * in. With no arguments, the folder itself.
     */
    private fun cratePath(dir: Path): BoaCallable = BoaCallable("crate_path", 0, -1) { args ->
        var p = dir
        for (a in args) p = p.resolve(BoaPath.of(a).str)
        BoaPath.of(p.toString())
    }

    // ── files ───────────────────────────────────────────────────────────────

    /** True when [dir] is a crate: it has a `crate-info.boa`, or a `.boa` file starting with a crate line. */
    private fun isCrateFolder(dir: Path): Boolean {
        if (Files.isRegularFile(dir.resolve(INFO_FILE))) return true
        return Files.list(dir).use { s ->
            s.anyMatch { it.fileName.toString().endsWith(".boa") && Files.isRegularFile(it) && crateLine(it) != null }
        }
    }

    /**
     * The crate a file's crate line names, or null for a file without one.
     * Read from the text, without parsing the file, so a plain module beside
     * the crate's files is never run or parsed to find out: the first line
     * that is not blank, a comment or a docstring must be `crate a.b`.
     */
    private fun crateLine(file: Path): String? {
        var closing: String? = null
        // Bytes that are not UTF-8 are replaced, not an error: such a file is no crate file.
        for (raw in String(Files.readAllBytes(file), Charsets.UTF_8).lineSequence()) {
            val line = raw.trim()
            if (closing != null) {
                if (line.contains(closing)) closing = null
                continue
            }
            if (line.isEmpty() || line.startsWith("#")) continue
            val m = DOCSTRING.find(line)
            if (m != null) {
                val quote = m.groupValues[1]
                if (quote.length == 3 && line.indexOf(quote, m.range.last + 1) < 0) closing = quote
                continue
            }
            return CRATE_LINE.matchEntire(line)?.groupValues?.get(1)?.filterNot { it.isWhitespace() }
        }
        return null
    }

    /** [path] as messages show it: relative to the import folder it is in, with `/` separators. */
    private fun shown(path: Path): String {
        val root = boa.importRoots().firstOrNull { path.startsWith(it) }
        return (root?.relativize(path) ?: path).toString().replace('\\', '/')
    }

    private fun statementsOf(program: BoaProgram): List<Located> {
        val out = ArrayList<Located>()
        var caps = program.capabilities
        for (step in program.steps) when (step) {
            is BoaProgram.Pragma -> caps = step.capabilities
            is BoaProgram.Code -> for (s in step.statements) out.add(Located(s, caps, step.startLine))
        }
        return out
    }

    private fun docstring(statements: List<Stmt>): String? =
        (statements.firstOrNull() as? ExprStmt)?.takeIf { it.isDocstring() }?.let { (it.expr as Literal).value as String }

    private fun Stmt.isDocstring(): Boolean = this is ExprStmt && expr is Literal && (expr as Literal).value is String
    private fun Stmt.isImport(): Boolean = this is Import || this is ImportFrom || this is UseStmt
    private fun Stmt.isDeclaration(): Boolean =
        this is FunctionDef || this is ClassDef || this is Decorated || this is Assign || this is AnnAssign

    private fun declaredNames(stmt: Stmt): List<String> = when (stmt) {
        is FunctionDef -> listOf(stmt.name)
        is ClassDef -> listOf(stmt.name)
        is Decorated -> declaredNames(stmt.definition)
        is Assign -> stmt.targets.map { (it as Name).id }
        is AnnAssign -> listOfNotNull((stmt.target as? Name)?.id)
        else -> emptyList()
    }

    private fun missingName(e: NameError): String? =
        if (e is UnboundLocalError) null else MISSING.matchEntire(e.detail)?.groupValues?.get(1)

    private fun isIdentifier(s: String): Boolean = IDENTIFIER.matches(s)

    companion object {
        /** The optional file that describes a crate, as Java's `package-info.java` describes a package. */
        const val INFO_FILE = "crate-info.boa"

        /** The standard library's Boa-source modules, compiled once per process (the tree is never changed by running it). */
        private val libraryPrograms = java.util.concurrent.ConcurrentHashMap<String, BoaProgram>()

        private val IDENTIFIER = Regex("""[\p{L}_][\p{L}\p{N}_]*""")
        private val CRATE_LINE = Regex("""crate\s+([\p{L}_][\p{L}\p{N}_]*(?:\s*\.\s*[\p{L}_][\p{L}\p{N}_]*)*)\s*(?:#.*)?""")
        private val DOCSTRING = Regex("^[rRuUbBfF]{0,2}(\"\"\"|'''|\"|')")
        private val MISSING = Regex("""name '(.+)' is not defined""")
    }
}
