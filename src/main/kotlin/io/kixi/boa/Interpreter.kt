package io.kixi.boa

import io.kixi.boa.expr.*

/**
 * True when an enforcement failure of [t] against [v] is the *constraint's*
 * doing rather than the type's: [t] is a rule whose base type accepted [v].
 * The single test that picks between the two message families at every
 * enforcement site — `200 violates 'age: int in 0..150'` versus
 * `can't assign value of type 'str' to variable 'age: int'`. The check order
 * mirrors [BoaRule.matches], where base-before-constraint is load-bearing.
 *
 * Register note, deliberate and recorded in the rules design doc: Boa's own
 * messages speak in contractions (`can't`, `doesn't`); every message with a
 * CPython counterpart stays byte-exact, which means `cannot`. The contraction
 * tells you Boa is talking, not relaying Python. Do not normalize either way.
 */
private fun constraintFailed(t: BoaType, v: Any?): Boolean =
    t is BoaRule && t.base.matches(v)

/**
 * A variable scope — one link in Boa's lexical scope chain.
 *
 * The module scope has no [parent]; each function call creates a child of
 * the function's defining (closure) environment. Name resolution follows
 * Python's LEGB rule, with the parser-computed [localNames] deciding what is
 * local (making UnboundLocalError possible), and [globalDecls] /
 * [nonlocalDecls] rerouting reads *and* writes the way `global`/`nonlocal`
 * declarations do. Builtins resolve last, narrowed by the current
 * [Capabilities].
 */
class Environment(
    private val owner: Interpreter,
    val parent: Environment? = null,
    private val localNames: Set<String> = emptySet(),
    private val globalDecls: Set<String> = emptySet(),
    private val nonlocalDecls: Set<String> = emptySet(),
    /**
     * A class-body frame whose names methods must **not** capture — i.e. a
     * class body executing with `CLASS_SCOPE` off, where name resolution
     * inside methods must be CPython-exact. See [closureBase].
     */
    private val opaqueToClosures: Boolean = false,
    /**
     * The dotted qualname prefix for functions defined in this frame:
     * `"Person"` in a class body (so `def greet` becomes `Person.greet`),
     * chaining for nested classes (`A.B`). Null everywhere else, in which
     * case a function's qualname is just its name. Documented deviation:
     * functions nested in *functions* keep plain names, where CPython
     * reports `outer.<locals>.inner`.
     */
    internal val qualnamePrefix: String? = null,
    /**
     * Set for the frame of one crate file (`docs/BoaCrates-design.md`): the
     * crate's shared namespace, where this file's declarations (`def`,
     * `class`, constants) go, so every file of the crate sees them. The
     * file's imports, `__file__` and `crate_path` stay in this frame
     * ([bindFileLocal]), visible to this file only, as Kotlin's imports are.
     * Lookups read this frame, then the crate, then the builtins.
     */
    internal val declarationsTo: Environment? = null
) {

    private val vars = LinkedHashMap<String, Any?>()

    /** The names a crate file's frame keeps to itself: its imports, `__file__`, `crate_path`. */
    private val fileLocals = HashSet<String>()

    /**
     * Binds [name] where an import statement binds it: in a crate file's
     * frame, to the file alone (never the crate's namespace); anywhere else,
     * as an assignment does.
     */
    internal fun bindFileLocal(name: String, value: Any?) {
        if (declarationsTo == null) return assign(name, value)
        if (name in declaredHere) throw SyntaxError("'$name' is both declared in this crate file and imported into it; rename one")
        fileLocals.add(name)
        vars[name] = value
    }

    /** Names this crate file has declared into its crate, to catch one that is also imported. */
    private val declaredHere = HashSet<String>()

    /**
     * Where a module-level assignment of [name] lands: the crate namespace
     * for a crate file's declarations, else this frame. A name the file
     * imported cannot also be declared by it.
     */
    private fun declarationTarget(name: String): Environment? {
        val crate = declarationsTo ?: return null
        if (name in fileLocals) throw SyntaxError("'$name' is both imported into this crate file and declared in it; rename one")
        declaredHere.add(name)
        return crate
    }

    /**
     * The function whose call this frame is; null for module and class-body
     * frames. Zero-argument `super()` reads it for the defining class and the
     * first argument, which is what CPython's `__class__` cell gives it.
     */
    internal var function: BoaFunction? = null

    /**
     * The file a module frame's code comes from, as tracebacks name it (a
     * module's path, `boa/lib/decimal.boa`, `<string>` for `exec`); null
     * for the main script's globals, whose file is the interpreter's
     * [Interpreter.mainFile], and for frames that take their file from
     * the frames around them.
     */
    internal var fileName: String? = null

    /**
     * A class body's namespace when its metaclass's `__prepare__` gave an
     * object other than a dict (enum's `_EnumDict`): each binding the body
     * makes goes through it, and the body reads back the value it then
     * holds under the name ([ClassMachinery.NamespaceHook]).
     */
    internal var namespaceHook: ClassMachinery.NamespaceHook? = null

    /** Functions a class body's `def`s created, given their class once it exists (for `super()`). */
    internal val classBodyFunctions: MutableList<BoaFunction>? =
        if (qualnamePrefix != null) ArrayList() else null

    /** Enforced annotations (`x: int = ...`) — full Boa mode only. */
    private val declared = HashMap<String, BoaType>()

    /**
     * Registers an enforced type for [name] without assigning a value — how
     * parameter annotations arm the same machinery variable annotations use,
     * so a reassignment inside the body (`def f(x: int): x = "s"`) is checked
     * by [assign] with no extra plumbing.
     */
    internal fun declareType(name: String, t: BoaType) {
        declared[name] = t
    }

    /**
     * The frame a nested `def` captures as its closure. Ordinary frames
     * capture themselves; an [opaqueToClosures] class-body frame is skipped,
     * so its methods close over the *enclosing* scope exactly as CPython's
     * do. This single indirection is the entire `CLASS_SCOPE` feature.
     */
    internal val closureBase: Environment
        get() = if (opaqueToClosures) parent!! else this

    /**
     * This frame's live binding map — the same object, not a copy. A class
     * body hands it to [io.kixi.boa.expr.BoaClass] as the class dict, so the
     * class namespace and the scope its methods may close over (under
     * `CLASS_SCOPE`) are one thing: `Person.limit = 20` and
     * `setattr`/`delattr` are immediately visible to bare-name reads inside
     * methods, and never drift.
     */
    internal fun varsMap(): LinkedHashMap<String, Any?> = vars

    /** True for a module's globals, and for a crate file's frame, which is module level too. */
    val isModule: Boolean get() = parent == null || declarationsTo != null

    /** A variable of this frame's module (the chain's root; a crate's namespace for a crate file), or null. */
    internal fun moduleVar(name: String): Any? = module.vars[name]

    private val module: Environment
        get() {
            var e = this
            while (e.parent != null) e = e.parent!!
            return e
        }

    /**
     * True under `from __future__ import annotations` in this frame's module
     * (PEP 563): annotations are kept as their source text, and enforcement
     * looks them up when it first needs them.
     */
    internal val annotationsDeferred: Boolean
        get() {
            var e: Environment = this
            while (!e.isModule) e = e.parent ?: break
            return (e.vars["annotations"] as? Typing.FutureFeature)?.featureName == "annotations"
        }

    /** Evaluates [text], an annotation's source (a forward reference such as `'Node'`), in this frame. */
    internal fun evalText(text: String): Any? = owner.evalTextIn(this, text)

    /**
     * Records `name: annotation` in `__annotations__` at module and class
     * level, as CPython does (dataclasses read a class's); a function's local
     * annotations are not recorded.
     */
    internal fun recordAnnotation(name: String, annotation: Any?) {
        if (!isModule && classBodyFunctions == null) return
        val target = declarationsTo ?: this
        val annotations = target.vars.getOrPut("__annotations__") { BoaDict() } as? BoaDict ?: return
        annotations.setItem(name, annotation)
    }

    /**
     * The `__qualname__` of [name] defined in this frame, as CPython builds
     * it: `Plate.wells` in a class body, `outer.<locals>.inner` in a
     * function, the bare name at module level.
     */
    internal fun qualnameFor(name: String): String =
        qualnamePrefix?.let { "$it.$name" }
            ?: function?.let { "${it.qualname}.<locals>.$name" }
            ?: name

    /** The frame of this frame's module: its globals. */
    internal val moduleFrame: Environment get() = module

    /** This frame's names and values, as `locals()` and `globals()` show them (this interpreter's own `print` left out). */
    internal fun snapshot(): BoaDict {
        val d = BoaDict()
        for ((k, v) in vars) if (!(k == "print" && v === owner.printBuiltin)) d.setItem(k, v)
        return d
    }

    /** True when [name] is one of this frame's locals (bound or not yet). */
    internal fun hasLocal(name: String): Boolean =
        name in localNames || vars.containsKey(name)

    /** The nearest enclosing *function* frame owning [name], for nonlocal. */
    private fun nonlocalOwner(name: String): Environment? {
        var e = parent
        while (e != null && !e.isModule) {
            if (e.hasLocal(name)) return e
            e = e.parent
        }
        return null
    }

    fun lookup(name: String, pos: Int): Any? {
        if (!isModule) {
            if (name in globalDecls) return module.lookup(name, pos)
            if (name in nonlocalDecls) {
                val o = nonlocalOwner(name)
                if (o != null && o.vars.containsKey(name)) return o.vars[name]
                throw NameError(
                    "cannot access free variable '$name' where it is not " +
                            "associated with a value in enclosing scope", pos
                )
            }
            if (name in localNames) {
                if (vars.containsKey(name)) return vars[name]
                throw UnboundLocalError(
                    "cannot access local variable '$name' where it is not " +
                            "associated with a value", pos
                )
            }
        }
        var e: Environment? = this
        while (e != null) {
            if (e.vars.containsKey(name)) return e.vars[name]
            e = e.parent
        }
        // This interpreter's own print, for module and crate namespaces
        // (the main globals bind it directly; see Interpreter's init).
        if (name == "print") return owner.printBuiltin
        owner.frameBuiltins[name]?.let { return it }
        Builtins.python[name]?.let { return it }
        if (owner.capabilities.has(BoaFeature.KI_TYPES))
            Builtins.ki[name]?.let { return it }
        throw NameError("name '$name' is not defined", pos)
    }

    fun contains(name: String): Boolean {
        var e: Environment? = this
        while (e != null) {
            if (e.vars.containsKey(name)) return true
            e = e.parent
        }
        return Builtins.python.containsKey(name) || owner.frameBuiltins.containsKey(name) ||
                (owner.capabilities.has(BoaFeature.KI_TYPES) && Builtins.ki.containsKey(name))
    }

    /** Plain assignment — honors global/nonlocal and enforced annotations. */
    fun assign(name: String, value: Any?) {
        declarationTarget(name)?.let { return it.assign(name, value) }
        if (!isModule) {
            if (name in globalDecls) {
                module.assign(name, value)
                return
            }
            if (name in nonlocalDecls) {
                val o = nonlocalOwner(name)
                    ?: throw NameError("no binding for nonlocal '$name' found")
                o.vars[name] = value
                return
            }
        }
        if (owner.capabilities.has(BoaFeature.TYPE_ENFORCEMENT)) {
            val t = declared[name]
            if (t != null && !t.matches(value)) throw assignFailure(name, t, value)
        }
        val hook = namespaceHook
        vars[name] = if (hook != null) hook.set(name, value) else value
    }

    /**
     * `del name`: removes the binding an assignment would have made, with
     * CPython's errors for one that is not there: an unbound local, a free
     * variable with no value, or a name not defined at all.
     */
    internal fun delete(name: String, pos: Int) {
        if (!isModule) {
            if (name in globalDecls) return module.delete(name, pos)
            if (name in nonlocalDecls) {
                val o = nonlocalOwner(name)
                if (o != null && o.vars.containsKey(name)) {
                    o.vars.remove(name)
                    return
                }
                throw NameError(
                    "cannot access free variable '$name' where it is not " +
                            "associated with a value in enclosing scope", pos
                )
            }
            if (name in localNames) {
                if (vars.containsKey(name)) {
                    vars.remove(name)
                    return
                }
                throw UnboundLocalError(
                    "cannot access local variable '$name' where it is not " +
                            "associated with a value", pos
                )
            }
        }
        val crate = declarationsTo
        if (crate != null && name !in fileLocals && crate.vars.containsKey(name)) {
            crate.vars.remove(name)
            return
        }
        if (!vars.containsKey(name)) throw NameError("name '$name' is not defined", pos)
        namespaceHook?.delete(name)
        vars.remove(name)
    }

    /** Annotated assignment `name: type [= value]`. */
    fun assignAnnotated(name: String, annotation: Any?, value: Any?, hasValue: Boolean) {
        declarationTarget(name)?.let { return it.assignAnnotated(name, annotation, value, hasValue) }
        val hook = namespaceHook
        if (!owner.capabilities.has(BoaFeature.TYPE_ENFORCEMENT)) {
            // Python semantics: annotation evaluated, not enforced, not recorded.
            if (hasValue) vars[name] = if (hook != null) hook.set(name, value) else value
            return
        }
        val t = Typing.annotationType(annotation) { text -> evalText(text) }
        declared[name] = t
        if (hasValue) {
            if (!t.matches(value)) throw assignFailure(name, t, value)
            vars[name] = if (hook != null) hook.set(name, value) else value
        }
    }

    /**
     * The variable-enforcement failure for binding [v] to `name: t` — the
     * constraint wording when the rule's base accepted the value
     * (`200 violates 'age: int in 0..150'`), the type wording otherwise
     * (`can't assign value of type 'str' to variable 'age: int'`). Shared by
     * [assign] and [assignAnnotated], which by design speak identically.
     */
    private fun assignFailure(name: String, t: BoaType, v: Any?): TypeError = TypeError(
        if (constraintFailed(t, v))
            "${Py.repr(v)} violates '$name: ${t.name}'"
        else
            "can't assign value of type '${Py.typeName(v)}' to variable '$name: ${t.name}'"
    )

    /**
     * Removes [name]'s binding where an assignment would have put it: what
     * the end of an `except ... as name:` handler does (CPython deletes the
     * name so the exception's traceback does not keep the frame alive). An
     * absent name is not an error, as CPython's `name = None; del name`.
     */
    internal fun unbind(name: String) {
        if (!isModule) {
            if (name in globalDecls) return module.unbind(name)
            if (name in nonlocalDecls) {
                nonlocalOwner(name)?.vars?.remove(name)
                return
            }
        }
        vars.remove(name)
    }

    /** Kotlin interop: raw access to this frame's binding map. */
    fun bindings(): Map<String, Any?> = vars

    fun setRaw(name: String, value: Any?) {
        vars[name] = value
    }

    fun getRaw(name: String): Any? = vars[name]
}

/**
 * A persistent Boa interpreter session: variables survive across lines, and
 * `# boa: ...` pragmas adjust the active [Capabilities] (see that class for
 * the pragma syntax).
 *
 * From Kotlin:
 * ```kotlin
 * val boa = Interpreter()
 * boa["radius"] = 3                       // Kotlin Int → Boa int
 * boa.exec("area = 3.14159 * radius ** 2")
 * val area = boa.getKotlin("area")        // Boa float → Kotlin Double
 * ```
 */
class Interpreter(var capabilities: Capabilities = Capabilities.FULL) {

    /**
     * Where `say` writes. Defaults to stdout; assign from Kotlin to redirect,
     * e.g. `boa.sayOut = { logView.append(it + "\n") }`. Receives the final
     * (possibly ANSI-styled) line without a trailing newline.
     */
    var sayOut: (String) -> Unit = ::println

    /**
     * Where the `print` builtin writes. Defaults to stdout; assign from
     * Kotlin to redirect, e.g. `boa.printOut = { pane.append(it) }`.
     *
     * Unlike [sayOut], this is a **character stream, not a line stream**.
     * The text arrives exactly as `print` would have written it to stdout,
     * including its terminator, so `print("a", end="")` delivers `"a"` with
     * no newline. A host that wants lines must accumulate until it sees
     * `\n` and flush any remainder when execution ends. Funnel both hooks
     * into the same accumulator to keep `print("a", end="")` followed by
     * `say "b"` in the right order.
     *
     * Reassignment takes effect immediately, including mid-execution: the
     * binding installed below reads this property on every call rather than
     * capturing it.
     */
    var printOut: (String) -> Unit = { text ->
        kotlin.io.print(text)
        System.out.flush()
    }

    /**
     * `sys.argv`: the script's name and arguments, as a host passes them
     * (`listOf("plate.boa", "--plate", "P1")`). Empty unless the host sets
     * it; `import sys` copies it into the list the script sees.
     */
    var argv: List<String> = emptyList()

    /**
     * This interpreter's file system view (`docs/BoaIO-design.md`): where
     * relative paths resolve and whether file access is allowed. Every
     * execution entry point installs it for the code it runs.
     */
    val io = IOContext()

    /** Where relative paths resolve: `os.getcwd()`, `Path.cwd()`. Defaults to the JVM's working directory. */
    var workingDirectory: java.nio.file.Path
        get() = io.cwd
        set(value) { io.cwd = value.toAbsolutePath() }

    /**
     * Whether scripts may touch files (`open`, `pathlib`, `os`, `ki.io`).
     * A host turns it off for code that runs without the user asking, as
     * RevGrid does for formulas; in-memory `io.StringIO` and `BytesIO`
     * still work. A refused operation raises PermissionError.
     */
    var fileAccess: Boolean
        get() = io.fileAccess
        set(value) { io.fileAccess = value }

    /**
     * The folders `import` searches for user modules and crates, in order:
     * Python's `sys.path` (`docs/BoaCrates-design.md`). Empty means the
     * [workingDirectory] at the time of the import, which is how a host
     * that runs scripts in one folder (RevNexus runs Boa scripts in the Boa
     * scripts folder) gets its modules found with nothing to set. Built-in
     * modules (`math`, `pathlib`, `ki.sci`, ...) are found first and cannot be
     * shadowed by a file. With [fileAccess] off, no files are searched.
     */
    val importPath: MutableList<java.nio.file.Path> = ArrayList()

    /**
     * The file of the script being run, when it has one: the Scripts app
     * passes a saved script's path; it is null for an unsaved script, the
     * REPL and code run from Kotlin. Two things follow from it
     * (`docs/BoaCrates-design.md`, section 5):
     *
     * - a relative `use` in the script starts from its folder
     *   (`use ./plates/PlateMap`, `use ../shared/Plate`);
     * - the script's plain imports look in its folder first, as Python puts
     *   the script's folder first on `sys.path`, so `import helpers` finds
     *   the `helpers.boa` beside it.
     *
     * Null means the script counts from the first import folder.
     */
    var scriptPath: java.nio.file.Path? = null

    /** The running script's folder, absolute and normalized, or null without a [scriptPath]. */
    private fun scriptFolder(): java.nio.file.Path? = scriptPath?.toAbsolutePath()?.normalize()?.parent

    /**
     * The folders searched for user modules now: [importPath], or the
     * working directory. The running script's folder comes first of all
     * when no dotted name reaches it: when it lies outside those folders (a
     * script opened from anywhere), or when a folder on the way is not a
     * valid name (`projects/2026-10/`). Such a script finds the files beside
     * it by their short names, as in Python, and its relative paths start
     * there.
     */
    internal fun importRoots(): List<java.nio.file.Path> {
        val roots = importPath.ifEmpty { listOf(workingDirectory) }.map { it.toAbsolutePath().normalize() }
        val folder = scriptFolder() ?: return roots
        val root = roots.firstOrNull { folder.startsWith(it) }
        val named = root != null && root.relativize(folder).all { it.toString().isEmpty() || IDENTIFIER.matches(it.toString()) }
        return if (named) roots else listOf(folder) + roots
    }

    /**
     * The running script's folder as a dotted package path, relative to the
     * import folder that holds it: `[projects, elisa]` for
     * `projects/elisa/run.boa`, empty for a script in the import folder
     * itself (or outside every import folder, whose own folder is then a
     * root). Folder names that are not valid names (`2026-10`) are kept as
     * they are; [currentFolder] refuses them when a relative path needs them.
     */
    private fun scriptPackage(): List<String> {
        val folder = scriptFolder() ?: return emptyList()
        val root = importRoots().firstOrNull { folder.startsWith(it) } ?: return emptyList()
        return root.relativize(folder).map { it.toString() }.filter { it.isNotEmpty() }
    }

    /** True while the code running is the main script's own (its `__name__` is `__main__`). */
    private fun inMainScript(): Boolean = env.moduleVar("__name__") == "__main__"

    /** True while the code running belongs to a crate file (directly or in a function it defined). */
    private fun inCrateFile(): Boolean =
        (env.moduleVar("__name__") as? String)?.let { modules[it]?.isCrate } == true

    /**
     * The folder the running code's file is in, as a dotted package path:
     * where a relative `use` starts. The main script's folder
     * ([scriptPackage]); a crate's folder (its name); a package's folder (its
     * name, for its `__init__.boa`); a module's folder (`lab.tools` for
     * `lab/tools/stats.boa`). [what] names the statement in the message
     * for a folder whose name can't be part of a module's name.
     */
    private fun currentFolder(what: String): List<String> {
        val parts = if (inMainScript()) scriptPackage()
        else (env.moduleVar("__package__") as? String)?.takeIf { it.isNotEmpty() }?.split('.') ?: emptyList()
        parts.firstOrNull { !IDENTIFIER.matches(it) }?.let { bad ->
            throw ImportError(
                "ImportError", "$what: the folder '$bad' is not a valid name, so a path can't go through it; rename it"
            )
        }
        return parts
    }

    /**
     * The full name an absolute import of [name] means here, Python's rule
     * that the running script's folder is searched first:
     * `import helpers` in `projects/elisa/run.boa` (or in a module that
     * script imports) is `projects.elisa.helpers` when a `helpers.boa` or
     * `helpers/` is beside the script, so a file is one module whichever
     * way it is reached (`import helpers`, `use ./helpers`). Built-in
     * modules still come first, and a crate's files never look beside the
     * script: a crate means the same thing whoever uses it.
     */
    private fun scriptRelative(name: String): String {
        val pkg = scriptPackage()
        if (pkg.isEmpty() || inCrateFile() || !fileAccess) return name
        val first = name.substringBefore('.')
        if (Modules.exists(first) || !pkg.all { IDENTIFIER.matches(it) }) return name
        val folder = scriptFolder() ?: return name
        val beside = java.nio.file.Files.isDirectory(folder.resolve(first)) ||
                java.nio.file.Files.isRegularFile(folder.resolve("$first.boa"))
        return if (beside) pkg.joinToString(".") + "." + name else name
    }

    /**
     * The capabilities a user module or crate file starts with (its own
     * pragmas may change them): this interpreter's at construction, not
     * whatever pragma the importing script has switched to.
     */
    internal val startCapabilities: Capabilities = capabilities

    /**
     * This interpreter's `print`, writing to [printOut]. Bound into the main
     * globals and found by every module's lookups (see [Environment.lookup]),
     * so concurrent interpreters (an editor's Run on a worker thread beside a
     * REPL) never fight over one process-wide sink.
     */
    internal val printBuiltin: BoaCallable = Builtins.printCallable({ printOut(it) }) { stdoutOverride() }

    /** `sys.stdout` when a script has replaced it (an `io.StringIO`, a redirect); null while it is the host's stream. */
    private fun stdoutOverride(): Any? {
        val out = modules["sys"]?.attrs?.get("stdout") ?: return null
        return if (out is io.kixi.boa.expr.StdStream) null else out
    }

    /** The exception an `except` clause is handling now, innermost, or null: `sys.exc_info()`, `sys.exception()`. */
    internal fun currentException(): BoaError? = handling.lastOrNull()

    /** `import name` from Kotlin: `importlib.import_module` and `__import__`. */
    internal fun importModule(name: String): BoaModule = load(name)

    /**
     * The builtins that read the calling frame, this interpreter's own as
     * [printBuiltin] is: `globals()`, `locals()`, `vars()`, `dir()`, `eval`
     * and `exec`. A builtin runs in its caller's frame, so [env] is that
     * frame. `globals()` and `locals()` are snapshots: assigning into the
     * dict they return does not bind a name.
     */
    internal val frameBuiltins: Map<String, BoaCallable> = mapOf(
        // `__import__(name, globals, locals, fromlist, level)`: the top package, or with a fromlist the module itself.
        "__import__" to BoaCallable("__import__", 1, 5, setOf("globals", "locals", "fromlist", "level")) { a, kw, _ ->
            val name = a[0] as? String ?: throw TypeError("__import__() argument 1 must be str, not ${Py.typeName(a[0])}")
            val level = Py.asBigInt(a.getOrNull(4) ?: kw["level"] ?: java.math.BigInteger.ZERO) ?: java.math.BigInteger.ZERO
            if (level.signum() != 0) throw BoaUnsupported("relative __import__ is not supported in Boa")
            val module = importModule(name)
            val fromlist = a.getOrNull(3) ?: kw["fromlist"]
            if (fromlist != null && Py.truthy(fromlist)) module else importModule(name.substringBefore('.'))
        },
        "globals" to BoaCallable("globals", 0, 0) { _ -> env.moduleFrame.snapshot() },
        "locals" to BoaCallable("locals", 0, 0) { _ -> env.snapshot() },
        "vars" to BoaCallable("vars", 0, 1) { a -> if (a.isEmpty()) env.snapshot() else Builtins.varsOf(a[0]) },
        "dir" to BoaCallable("dir", 0, 1) { a ->
            if (a.isEmpty()) env.snapshot().keys().map { it as String }.sorted().toMutableList<Any?>()
            else Builtins.dirOf(a[0])
        },
        "eval" to BoaCallable("eval", 1, 3, setOf("globals", "locals")) { a, kw, _ ->
            runSource("eval", a, kw) { stmts, frame ->
                val expr = (stmts.singleOrNull() as? ExprStmt)?.expr ?: throw SyntaxError("invalid syntax")
                var result: Any? = null
                inFrame(frame, capabilities) { result = evaluator.eval(expr) }
                result
            }
        },
        "exec" to BoaCallable("exec", 1, 3, setOf("globals", "locals")) { a, kw, _ ->
            runSource("exec", a, kw) { stmts, frame ->
                for (s in stmts) execIn(frame, capabilities, s)
                null
            }
        }
    )

    /**
     * `eval(source, globals, locals)` and `exec`: [source] parsed with this
     * interpreter's capabilities and run in the caller's frame, or, given
     * dicts, in a fresh module frame holding their names, which are written
     * back to the dict afterwards (`locals` over `globals` when both are given).
     */
    private fun runSource(
        name: String, a: List<Any?>, kw: Map<String, Any?>,
        run: (List<Stmt>, Environment) -> Any?
    ): Any? {
        val source = a[0] as? String ?: throw TypeError("$name() arg 1 must be a string, bytes or code object")
        val globalsDict = (if (a.size > 1) a[1] else kw["globals"]) ?: null
        val localsDict = (if (a.size > 2) a[2] else kw["locals"]) ?: null
        if (globalsDict != null && globalsDict !is BoaDict) throw TypeError("$name() globals must be a dict, not ${Py.typeName(globalsDict)}")
        if (localsDict != null && localsDict !is BoaDict) throw TypeError("locals must be a mapping")
        val src = if (name == "eval") source.trim() else source
        val stmts = Parser.parseModule(src, capabilities.has(BoaFeature.KI_SYNTAX))
        registerSource("<string>", src.split("\n"))
        if (globalsDict == null && localsDict == null) {
            val saved = execInPlace
            execInPlace = env
            try {
                return run(stmts, env)
            } finally {
                execInPlace = saved
            }
        }
        val frame = Environment(this)
        frame.fileName = "<string>"
        val dicts = listOfNotNull(globalsDict as BoaDict?, localsDict as BoaDict?)
        for (d in dicts) for (k in d.keys()) if (k is String) frame.setRaw(k, d.getItem(k))
        try {
            return run(stmts, frame)
        } finally {
            val target = dicts.last()
            for ((k, v) in frame.varsMap()) target.setItem(k, v)
        }
    }

    val globals = Environment(this)
    internal val evaluator = Evaluator(globals).also { ev ->
        ev.bodyExecutor = { stmts, echo -> execStmts(stmts, echo) }
        ev.functionCaller = { fn, posArgs, kwArgs -> callFunction(fn, posArgs, kwArgs) }
    }

    init {
        // Bind the per-interpreter `print` into module globals, shadowing the
        // shared stdout builtin in Builtins.python. Name resolution reaches
        // globals before builtins, so this wins for every lookup in this
        // interpreter and in no other.
        globals.setRaw("print", printBuiltin)
        // The program being run is the main module, as in Python, so
        // `if __name__ == "__main__":` holds here and not in an imported module.
        globals.setRaw("__name__", "__main__")
    }

    /** Finds and loads user modules and crates (`docs/BoaCrates-design.md`). */
    private val loader = ModuleLoader(this)

    /**
     * Runs a user module's [program] with [moduleEnv] as its globals,
     * discarding echoes (only a REPL echoes), then restores the caller's
     * frame and capabilities, whatever happens.
     */
    internal fun runModule(program: BoaProgram, moduleEnv: Environment) =
        inFrame(moduleEnv, program.capabilities) {
            for (step in program.steps) when (step) {
                is BoaProgram.Pragma -> capabilities = step.capabilities
                is BoaProgram.Code -> execStmts(step.statements) {}
            }
        }

    /** Executes one statement [stmt] in [frame] under [caps], restoring the caller's frame and capabilities after. */
    internal fun execIn(frame: Environment, caps: Capabilities, stmt: Stmt) =
        inFrame(frame, caps) { execStmt(stmt) {} }

    private inline fun inFrame(frame: Environment, caps: Capabilities, body: () -> Unit) {
        val savedEnv = env
        val savedCaps = capabilities
        env = frame
        capabilities = caps
        try {
            body()
        } finally {
            env = savedEnv
            capabilities = savedCaps
        }
    }

    /** The current frame — module globals at top level, a call frame inside one. */
    internal var env: Environment
        get() = evaluator.env
        set(value) { evaluator.env = value }

    /** Guards against runaway recursion, like CPython's recursion limit. */
    internal var callDepth = 0

    /**
     * Executes one physical line (which may hold several `;`-separated
     * statements or a pragma). Returns the repr of each expression statement
     * whose value is not None — i.e. exactly what a Python REPL would echo.
     */
    fun exec(src: String): List<String> {
        val out = ArrayList<String>()
        exec(src) { out.add(it) }
        return out
    }

    /**
     * Executes one chunk (a top-level statement with its block, a pragma line,
     * or `;`-separated simple statements), streaming each expression
     * statement's non-None repr to [echo] in execution order — the semantics
     * of CPython's interactive (`single`) compilation mode, where expression
     * statements echo even inside loop and branch bodies.
     */
    fun exec(src: String, echo: (String) -> Unit): Unit = execChunk(src, 1, echo)

    /** [exec] for a chunk of a file starting at [firstLine], so its statements carry the file's lines. */
    private fun execChunk(src: String, firstLine: Int, echo: (String) -> Unit): Unit = BoaIO.using(io) {
        if (src.lines().all { it.isBlank() || it.trimStart().startsWith("#") }) {
            for (line in src.lines()) {
                Capabilities.parsePragma(line)?.let { capabilities = it }
            }
            return@using
        }
        execStmts(Parser.parseModule(src, capabilities.has(BoaFeature.KI_SYNTAX), firstLine), echo)
    }

    /**
     * Executes a multi-line program as top-level chunks, each parsed as it
     * comes. Returns all REPL echoes. An error carries the frames it passed
     * through, with lines of this source ([BoaError.renderTraceback]); a
     * syntax error, its line and column.
     */
    fun execProgram(src: String): List<String> {
        val out = ArrayList<String>()
        val lines = src.split("\n")
        val file = mainFile()
        registerSource(file, lines)
        for (chunk in Input.locatedChunks(lines)) {
            try {
                execChunk(chunk.src, chunk.startLine) { out.add(it) }
            } catch (e: SyntaxError) {
                throw BoaProgram.locate(e, chunk, file, lines)
            }
        }
        return out
    }

    // ── tracebacks ──────────────────────────────────────────────────────────

    /** The source lines of what this interpreter ran, by file: what tracebacks quote (CPython's `linecache`). */
    private val sources = HashMap<String, List<String>>()

    internal fun registerSource(file: String, lines: List<String>) {
        sources[file] = lines
    }

    /** The main script's file as tracebacks name it: its absolute path, or `<string>` without one. */
    internal fun mainFile(): String = scriptPath?.toAbsolutePath()?.normalize()?.toString() ?: "<string>"

    /** The frame running source given to `exec` in place (no dicts), which tracebacks show as `<string>`. */
    private var execInPlace: Environment? = null

    /**
     * Records in [e] the frame it is leaving, at the statement on [line]:
     * once per frame, at the innermost statement running there, as
     * CPython's traceback has one entry per frame.
     */
    private fun noteFrame(e: BoaError, line: Int) {
        val frame = env
        val inExec = frame === execInPlace
        val key: Any = if (inExec) EXEC_FRAME else frame
        if (e.traceFrame === key) return
        e.traceFrame = key
        val file = if (inExec) "<string>" else fileOf(frame)
        val name = when {
            inExec -> "<module>"
            frame.function != null -> frame.function!!.def.name
            frame.qualnamePrefix != null -> frame.qualnamePrefix.substringAfterLast('.')
            else -> "<module>"
        }
        e.addTrace(TraceEntry(file, line, name, sources[file]?.getOrNull(line - 1)))
    }

    private fun fileOf(frame: Environment): String {
        var f: Environment? = frame
        while (f != null) {
            f.fileName?.let { return it }
            f = f.parent
        }
        return mainFile()
    }

    /**
     * Parses [src] once, under this interpreter's current [capabilities], into
     * a [BoaProgram] that [execProgram] / [exec] can run repeatedly, here or
     * in other interpreters.
     */
    fun compile(src: String): BoaProgram = BoaProgram.compile(src, capabilities, mainFile())

    /** Runs a compiled [program]. Returns all REPL echoes, as [execProgram] with a source does. */
    fun execProgram(program: BoaProgram): List<String> {
        val out = ArrayList<String>()
        exec(program) { out.add(it) }
        return out
    }

    /**
     * Runs a compiled [program], streaming each echo to [echo]. Sets
     * [capabilities] to the program's own first (see [BoaProgram]), then
     * replays its pragmas as they come.
     */
    fun exec(program: BoaProgram, echo: (String) -> Unit): Unit = BoaIO.using(io) {
        registerSource(mainFile(), program.sourceLines)
        capabilities = program.capabilities
        for (step in program.steps) {
            when (step) {
                is BoaProgram.Pragma -> capabilities = step.capabilities
                is BoaProgram.Code -> execStmts(step.statements, echo)
            }
        }
    }

    /** Evaluates a single expression and returns its Boa value. */
    fun evalExpr(src: String): Any? = BoaIO.using(io) { evaluator.eval(Parser.parse(src)) }

    internal object BreakSignal : RuntimeException() {
        private fun readResolve(): Any = BreakSignal
        override fun fillInStackTrace(): Throwable = this
    }

    internal object ContinueSignal : RuntimeException() {
        private fun readResolve(): Any = ContinueSignal
        override fun fillInStackTrace(): Throwable = this
    }

    internal class ReturnSignal(val value: Any?) : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    private fun execStmts(stmts: List<Stmt>, echo: (String) -> Unit) {
        for (stmt in stmts) execStmt(stmt, echo)
    }

    internal fun execStmt(stmt: Stmt, echo: (String) -> Unit) {
        // One method, not a wrapper around another: a call in Boa costs JVM
        // stack per statement level, and the recursion a script can reach
        // depends on it.
        try {
            // A host stops a script as Ctrl-C stops Python: it interrupts the
            // script's thread, and the statement about to run raises
            // KeyboardInterrupt in its place (once: the flag is cleared here).
            // Every loop body and function body is statements, so a script that
            // never sleeps or waits is stopped too.
            if (Thread.interrupted()) throw BoaRaise(Exceptions.create(Exceptions.KEYBOARD_INTERRUPT, emptyList()))
            when (stmt) {
                is ExprStmt -> {
                    val value = evaluator.eval(stmt.expr)
                    if (value != null) echo(Py.repr(value))
                }

                is If ->
                    if (Py.truthy(evaluator.eval(stmt.condition))) execStmts(stmt.body, echo)
                    else execStmts(stmt.orElse, echo)

                is While -> {
                    var broke = false
                    while (Py.truthy(evaluator.eval(stmt.condition))) {
                        try {
                            execStmts(stmt.body, echo)
                        } catch (e: BreakSignal) {
                            broke = true
                            break
                        } catch (e: ContinueSignal) {
                            // next iteration
                        }
                    }
                    if (!broke) execStmts(stmt.orElse, echo)
                }

                is For -> {
                    val it = Py.iterator(evaluator.eval(stmt.iterable))
                    var broke = false
                    while (it.hasNext()) {
                        assignTo(stmt.target, it.next())
                        try {
                            execStmts(stmt.body, echo)
                        } catch (e: BreakSignal) {
                            broke = true
                            break
                        } catch (e: ContinueSignal) {
                            // next iteration
                        }
                    }
                    if (!broke) execStmts(stmt.orElse, echo)
                }

                is WhenStmt -> {
                    val body = evaluator.selectWhenBody(
                        stmt.subject != null,
                        stmt.subject?.let { evaluator.eval(it) },
                        stmt.branches,
                        stmt.orElse
                    )
                    if (body != null) execStmts(body, echo)
                }

                is Match -> matchBody(stmt)?.let { execStmts(it, echo) }

                is Say -> execSay(stmt)

                is FunctionDef -> defineFunction(stmt)
                is ClassDef -> execClassDef(stmt)
                is Decorated -> execDecorated(stmt)
                is Return -> throw ReturnSignal(stmt.value?.let { evaluator.eval(it) })
                is GlobalDecl -> {}    // scope directive — applied by the parser's analysis
                is NonlocalDecl -> {}  // scope directive — applied by the parser's analysis

                is BreakStmt -> throw BreakSignal
                is ContinueStmt -> throw ContinueSignal
                is PassStmt -> {}

                is Try -> execTry(stmt, echo)
                is With -> execWith(stmt.items, 0, stmt.body, echo)
                is Raise -> execRaise(stmt)
                is Assert ->
                    if (!Py.truthy(evaluator.eval(stmt.test))) {
                        val args = stmt.msg?.let { listOf(evaluator.eval(it)) } ?: emptyList()
                        throw BoaRaise(Exceptions.create(Exceptions.ASSERTION_ERROR, args), stmt.pos)
                    }
                is Import -> execImport(stmt)
                is ImportFrom -> execImportFrom(stmt)
                is UseStmt -> execUse(stmt)
                is CrateDecl -> throw SyntaxError(
                    "this is a crate file (crate ${stmt.name}): it holds declarations for scripts to " +
                            "import (from ${stmt.name} import ...), so there is nothing to run", stmt.pos
                )

                else -> execSimple(stmt)
            }
        } catch (e: BoaError) {
            if (stmt.line > 0) noteFrame(e, stmt.line)
            throw e
        }
    }

    /**
     * The body a `match` statement runs, or null when no case matches: the
     * subject is evaluated once, then each case's pattern is tried in order
     * ([Patterns]). A pattern that matches binds its names at once, so a
     * guard sees them and they stay bound when it fails, as in CPython; the
     * first case whose guard holds (or that has none) is the one. Shared
     * with the generator runner, which runs the body itself.
     */
    internal fun matchBody(stmt: Match): List<Stmt>? {
        val subject = evaluator.eval(stmt.subject)
        val binds = ArrayList<Pair<String, Any?>>()
        for (case in stmt.cases) {
            binds.clear()
            if (!Patterns.match(evaluator, case.pattern, subject, binds)) continue
            for ((name, value) in binds) env.assign(name, value)
            if (case.guard == null || Py.truthy(evaluator.eval(case.guard))) return case.body
        }
        return null
    }

    // ── exceptions ──────────────────────────────────────────────────────────

    /**
     * The exceptions whose `except` clauses (or `with` exits) are running,
     * innermost last: what a bare `raise` re-raises, and the `__context__`
     * of an exception raised while handling another.
     */
    internal val handling = ArrayList<BoaError>()

    /**
     * Runs [body] as the handler of [e]: [e] is the exception being handled
     * meanwhile, and one raised out of [body] gets it as its `__context__`.
     */
    internal inline fun <T> handlingOf(e: BoaError, body: () -> T): T {
        handling.add(e)
        try {
            return body()
        } catch (raised: BoaError) {
            if (raised !== e) chain(raised, e)
            throw raised
        } finally {
            handling.removeAt(handling.size - 1)
        }
    }

    /** Sets [raised]'s `__context__` to [handled] unless it already has one (or is it). */
    internal fun chain(raised: BoaError, handled: BoaError) {
        val inst = Exceptions.instanceFor(raised)
        val ctx = Exceptions.instanceFor(handled)
        if (inst !== ctx && inst.dict["__context__"] == null) inst.dict["__context__"] = ctx
    }

    /**
     * `try` / `except` / `else` / `finally`. The handlers see only the body's
     * exceptions (not the `else` clause's); the `finally` clause runs on
     * every exit, and whatever it raises, returns or breaks with replaces
     * what was pending (Kotlin's `finally` and Python's agree on that).
     * Only Boa errors are catchable: Kotlin's control-flow signals (`return`,
     * `break`, `continue`) pass through the handlers to the `finally`.
     */
    private fun execTry(stmt: Try, echo: (String) -> Unit) {
        try {
            var completed = false
            try {
                execStmts(stmt.body, echo)
                completed = true
            } catch (e: BoaError) {
                if (stmt.handlers.isEmpty()) throw e
                val inst = Exceptions.instanceFor(e)
                handling.lastOrNull()?.let { if (it !== e) chain(e, it) }
                val handler = handlingOf(e) {
                    stmt.handlers.firstOrNull { h ->
                        h.type == null || Exceptions.matches(inst, evaluator.eval(h.type))
                    }
                } ?: throw e
                handlingOf(e) {
                    val name = handler.name
                    if (name != null) env.assign(name, inst)
                    try {
                        execStmts(handler.body, echo)
                    } finally {
                        if (name != null) env.unbind(name)
                    }
                }
            }
            if (completed) execStmts(stmt.orElse, echo)
        } finally {
            if (stmt.finalBody.isNotEmpty()) execStmts(stmt.finalBody, echo)
        }
    }

    /**
     * `raise`, `raise E`, `raise E(...)`, `raise E from cause`. A class is
     * instantiated with no arguments; the cause may be an exception, a class
     * (instantiated) or None (`from None` suppresses the context display).
     */
    private fun execRaise(stmt: Raise) {
        if (stmt.exc == null) {
            throw handling.lastOrNull() ?: RuntimeError("No active exception to reraise")
        }
        val instantiate: (BoaClass) -> Any? = { evaluator.invokeCallee(it, emptyList(), emptyMap()) }
        val inst = Exceptions.raisable(evaluator.eval(stmt.exc), instantiate)
        if (stmt.cause != null) {
            val c = evaluator.eval(stmt.cause)
            inst.dict["__cause__"] = when {
                c == null -> null
                Exceptions.isException(c) || Exceptions.isExceptionClass(c) -> Exceptions.raisable(c, instantiate)
                else -> throw TypeError("exception causes must derive from BaseException")
            }
            inst.dict["__suppress_context__"] = true
        }
        throw BoaRaise(inst, stmt.pos)
    }

    /**
     * One `with` item and, recursively, the rest: `with a, b: body` is
     * `with a: with b: body`. The manager's `__exit__` runs on every exit:
     * with the exception's class, instance and traceback (None) when the
     * block raised, its truthy result suppressing the exception; with three
     * Nones otherwise, including `return`, `break` and `continue`.
     */
    private fun execWith(items: List<WithItem>, i: Int, body: List<Stmt>, echo: (String) -> Unit) {
        if (i == items.size) return execStmts(body, echo)
        val item = items[i]
        val manager = evaluator.eval(item.context)
        val (enter, exit) = contextProtocol(manager)
        val value = enter()
        var exitPending = true
        try {
            item.target?.let { assignTo(it, value) }
            execWith(items, i + 1, body, echo)
        } catch (e: BoaError) {
            exitPending = false
            val inst = Exceptions.instanceFor(e)
            val suppress = handlingOf(e) { Py.truthy(exit(inst.cls, inst, null)) }
            if (!suppress) throw e
        } finally {
            if (exitPending) exit(null, null, null)
        }
    }

    /**
     * A context manager's enter and exit: a native [BoaContextManager]'s own,
     * or `__enter__` / `__exit__` looked up on an instance's class (never the
     * instance, as CPython does), with CPython's messages when one is missing.
     */
    internal fun contextProtocol(m: Any?): Pair<() -> Any?, (Any?, Any?, Any?) -> Any?> {
        if (m is BoaContextManager) return Pair({ m.enter() }, { t, v, tb -> m.exit(t, v, tb) })
        val unsupported = "'${Py.typeName(m)}' object does not support the context manager protocol"
        if (m !is BoaInstance) throw TypeError(unsupported)
        val enterOwner = m.cls.lookupOwner("__enter__") ?: throw TypeError(unsupported)
        val exitOwner = m.cls.lookupOwner("__exit__")
            ?: throw TypeError("$unsupported (missed __exit__ method)")
        fun bound(owner: BoaClass, name: String): Any? = when (val f = owner.dict[name]) {
            is BoaFunction -> BoaMethod(f, m, owner)
            else -> f
        }
        val enter = bound(enterOwner, "__enter__")
        val exit = bound(exitOwner, "__exit__")
        return Pair(
            { evaluator.invokeCallee(enter, emptyList(), emptyMap()) },
            { t, v, tb -> evaluator.invokeCallee(exit, listOf(t, v, tb), emptyMap()) }
        )
    }

    // ── imports ─────────────────────────────────────────────────────────────

    /** This interpreter's loaded modules by dotted name: its `sys.modules`. */
    private val modules = HashMap<String, BoaModule>()

    /**
     * Loads [name] and its parents (`ki.bio` loads `ki`, then `ki.bio`, and
     * sets `bio` on `ki`), returning the module named: a built-in module
     * first, else a user module, package or crate on the [importPath]
     * (`docs/BoaCrates-design.md`). CPython's messages when a module is
     * missing or its parent is not a package.
     */
    private fun load(name: String): BoaModule {
        modules[name]?.let { return it }
        val dot = name.lastIndexOf('.')
        val parent = if (dot < 0) null else load(name.substring(0, dot))
        if (parent != null && !parent.isPackage) throw ImportError(
            "ModuleNotFoundError", "No module named '$name'; '${parent.name}' is not a package"
        )
        if (parent?.location == null) {
            Modules.create(name, this)?.let { module ->
                register(name, module, parent)
                return module
            }
            Modules.librarySource(name)?.let { return loader.loadLibrary(name, it, parent) }
        }
        if (fileAccess) loader.load(name, parent)?.let { return it }
        throw ImportError("ModuleNotFoundError", "No module named '$name'")
    }

    /** [load] for a name that may not exist: null when nothing of that name is there, built in or on disk. */
    internal fun loadIfExists(name: String): BoaModule? {
        modules[name]?.let { return it }
        val dot = name.lastIndexOf('.')
        val parent = if (dot < 0) null else (loadIfExists(name.substring(0, dot)) ?: return null)
        if (parent != null && !parent.isPackage) return null
        if (parent?.location == null && Modules.exists(name)) return load(name)
        return if (fileAccess) loader.load(name, parent, strict = false) else null
    }

    /**
     * Records [module] as loaded and sets it on its [parent] package
     * (`ki.bio` becomes `ki.bio`'s attribute `bio`). A crate's name and a
     * module below it may not clash: `lab` declaring `assays` and a crate
     * `lab.assays` is an error, rather than one silently hiding the other.
     */
    internal fun register(name: String, module: BoaModule, parent: BoaModule?) {
        modules[name] = module
        if (parent == null) return
        val key = name.substringAfterLast('.')
        val existing = parent.attrs[key]
        if (parent.isCrate && parent.attrs.containsKey(key) && existing !== module) throw ImportError(
            "ImportError", "'$key' is both a name in crate ${parent.name} and the module $name; rename one"
        )
        parent.attrs[key] = module
    }

    /** Forgets a user module whose loading failed, as CPython drops it from `sys.modules`. */
    internal fun unregister(name: String, module: BoaModule, parent: BoaModule?) {
        if (modules[name] === module) modules.remove(name)
        val key = name.substringAfterLast('.')
        if (parent != null && parent.attrs[key] === module) parent.attrs.remove(key)
    }

    /**
     * `import a.b` binds `a`; `import a.b as c` binds the module `a.b` itself
     * to `c`. A name beside the running script is found there first
     * ([scriptRelative]); `a` is then bound to that module, as Python does.
     */
    private fun execImport(stmt: Import) {
        for (alias in stmt.names) {
            val full = scriptRelative(alias.name)
            val module = load(full)
            loader.checkNotLoading(module)
            if (alias.asName != null) env.bindFileLocal(alias.asName, module)
            else {
                val top = alias.name.substringBefore('.')
                env.bindFileLocal(top, modules[full.removeSuffix(alias.name) + top])
            }
        }
    }

    /**
     * `from m import a, b as c` and `from m import *`. A name the module
     * lacks may be a submodule (`from ki import bio`); otherwise CPython's
     * ImportError. `*` binds the module's `__all__`, else every name not
     * starting with `_`. A relative import (`from . import x`,
     * `from ..units import y`) resolves against the module's own package, as
     * in CPython. A crate's internal names (`_helper`) are refused.
     */
    private fun execImportFrom(stmt: ImportFrom) {
        val moduleName = if (stmt.level == 0) scriptRelative(stmt.module) else relativeTarget(stmt)
        if (moduleName.isEmpty()) {
            // `from . import helpers` in a script in the import folder itself:
            // the names are the modules beside it.
            for (alias in stmt.names) {
                if (alias.name == "*") throw ImportError("ImportError", "from . import * names no package; name the module")
                env.bindFileLocal(alias.asName ?: alias.name, load(alias.name).also { loader.checkNotLoading(it) })
            }
            return
        }
        val module = load(moduleName)
        loader.checkNotLoading(module)
        for (alias in stmt.names) {
            if (alias.name == "*") {
                for (k in module.starNames()) env.bindFileLocal(k, module.attrs[k])
                continue
            }
            env.bindFileLocal(alias.asName ?: alias.name, member(module, alias.name))
        }
    }

    /**
     * The module a relative import names: [ImportFrom.level] dots up from
     * the importing module's package (`__package__`: a module's package, a
     * package's or crate's own name), then [ImportFrom.module] below it.
     *
     * The script being run counts from its own folder too, a Boa extension
     * with Ki syntax on: `from ..shared import Plate` in
     * `projects/elisa/run.boa`. In Python mode it keeps CPython's rule, that
     * a script being run has no package. The result is empty for
     * `from . import x` in a script in the import folder itself.
     */
    private fun relativeTarget(stmt: ImportFrom): String {
        val main = inMainScript()
        val parts: List<String> = when {
            main && capabilities.has(BoaFeature.KI_SYNTAX) -> currentFolder("from ${".".repeat(stmt.level)}${stmt.module} import")
            main -> throw ImportError("ImportError", "attempted relative import with no known parent package")
            else -> {
                val pkg = env.moduleVar("__package__") as? String
                if (pkg.isNullOrEmpty()) throw ImportError(
                    "ImportError", "attempted relative import with no known parent package"
                )
                pkg.split('.')
            }
        }
        val up = stmt.level - 1
        // A module's package may not be climbed out of (CPython); the main
        // script may reach the import folder itself, never above it.
        if (up > parts.size || (up == parts.size && !main)) throw ImportError(
            "ImportError", "attempted relative import beyond top-level package"
        )
        val base = parts.dropLast(up).joinToString(".")
        return listOf(base, stmt.module).filter { it.isNotEmpty() }.joinToString(".")
    }

    /**
     * `module.name` for an import: an attribute, else a submodule of a
     * package (`from ki import bio`), else CPython's ImportError. A crate's
     * internal name is refused with a message that says so.
     */
    private fun member(module: BoaModule, name: String): Any? {
        if (module.isInternal(name)) throw ImportError(
            "ImportError", "cannot import name '$name' from '${module.name}': it is internal to the crate"
        )
        if (module.attrs.containsKey(name)) return module.attrs[name]
        if (module.isPackage) loadIfExists("${module.name}.$name")?.let { return it }
        throw ImportError(
            "ImportError",
            "cannot import name '$name' from '${module.name}' (${module.location ?: "unknown location"})"
        )
    }

    /**
     * `use` (KI_SYNTAX), KS's spelling of an import with Python's meaning:
     * `use a.b.c` is `from a.b import c` (a member or a module below
     * `a.b`), `use lab` binds the module `lab`, `use a.b.*` is
     * `from a.b import *`, and `use a.b.**` adds the public names of every
     * crate below `a.b` (two crates offering one name is an error). The
     * path is read as the longest module prefix and then attributes, so
     * `use lab.assays.Plate.from_csv` imports a class's member.
     */
    private fun execUse(stmt: UseStmt) {
        // The folders before the names, as a full dotted path: a relative
        // path from this file's folder, or a full name (looked up beside the
        // running script first, as an import is).
        val base: List<String> = if (stmt.isRelative) relativeBase(stmt)
        else stmt.base.takeIf { it.isNotEmpty() }?.let { scriptRelative(it).split('.') } ?: emptyList()
        try {
            when (stmt.wildcard) {
                UseWildcard.STAR, UseWildcard.TREE -> {
                    if (base.isEmpty()) throw ImportError(
                        "ImportError", "use ${stmt.shown()} names no folder; name one, as in use ./plates/*"
                    )
                    val module = load(base.joinToString(".")).also { loader.checkNotLoading(it) }
                    val names = if (stmt.wildcard == UseWildcard.STAR) module.starNames().associateWith { module.attrs[it] }
                    else loader.treeNames(module)
                    for ((k, v) in names) env.bindFileLocal(k, v)
                }
                UseWildcard.NONE -> for (alias in stmt.names) {
                    val value = when {
                        base.isEmpty() -> {
                            val full = if (stmt.isRelative) alias.name else scriptRelative(alias.name)
                            load(full).also { loader.checkNotLoading(it) }
                        }
                        // A path's parts are all folders or module files, the name a member of the last.
                        stmt.isRelative -> {
                            val module = relativeModule(stmt, base)
                            try {
                                member(module, alias.name)
                            } catch (e: ImportError) {
                                if (module.isInternal(alias.name)) throw e    // its own message says why
                                val at = (if (stmt.up == 0) "./" else "../".repeat(stmt.up)) + stmt.base.replace('.', '/')
                                throw ImportError("ImportError", "use ${stmt.shown()}: $at has no module, crate or name '${alias.name}'")
                            }
                        }
                        else -> useTarget(base, alias.name)
                    }
                    env.bindFileLocal(alias.asName ?: alias.name, value)
                }
            }
        } catch (e: ImportError) {
            // A relative path that leads nowhere says so in its own terms,
            // not by the full name it was turned into.
            if (!stmt.isRelative || e.kind != "ModuleNotFoundError" || e.detail.startsWith("use ")) throw e
            throw ImportError("ModuleNotFoundError", "use ${stmt.shown()}: there is no such module or crate (${e.detail})")
        }
    }

    /**
     * A relative use's folders as a full dotted path: the running code's
     * own folder ([currentFolder]), [UseStmt.up] folders higher, then the
     * folders the path names. `../` may not climb above the import folder.
     */
    private fun relativeBase(stmt: UseStmt): List<String> {
        val folder = currentFolder("use ${stmt.shown()}")
        if (stmt.up > folder.size) throw ImportError(
            "ImportError", "use ${stmt.shown()}: ../ goes above the scripts folder"
        )
        return folder.dropLast(stmt.up) + stmt.base.split('.').filter { it.isNotEmpty() }
    }

    /**
     * The module a relative use's folders lead to ([base], already made a
     * full dotted path), or ModuleNotFoundError naming the path as written:
     * `use ./nothing/X: there is no module or crate at ./nothing`.
     */
    private fun relativeModule(stmt: UseStmt, base: List<String>): BoaModule {
        val module = loadIfExists(base.joinToString(".")) ?: throw ImportError(
            "ModuleNotFoundError",
            "use ${stmt.shown()}: there is no module or crate at " +
                    (if (stmt.up == 0) "./" else "../".repeat(stmt.up)) + stmt.base.replace('.', '/')
        )
        loader.checkNotLoading(module)
        return module
    }

    /** What `use base.name` names: the longest prefix of [base] that is a module, then members down to [name]. */
    private fun useTarget(base: List<String>, name: String): Any? {
        for (k in base.size downTo 1) {
            val module = loadIfExists(base.take(k).joinToString(".")) ?: continue
            loader.checkNotLoading(module)
            var value: Any? = module
            for (part in base.drop(k) + name) {
                value = if (value is BoaModule) member(value, part).also { if (it is BoaModule) loader.checkNotLoading(it) }
                else Methods.getAttr(value, part)
            }
            return value
        }
        throw ImportError("ModuleNotFoundError", "No module named '${base[0]}'")
    }

    /** ANSI color palette for `say`'s color option (256-color indices). */
    private val sayColors = mapOf(
        "black" to 0, "red" to 1, "green" to 2, "yellow" to 3, "blue" to 4,
        "magenta" to 5, "cyan" to 6, "white" to 7, "gray" to 8, "grey" to 8,
        "orange" to 208, "aqua" to 37, "darkred" to 124, "pink" to 213,
        "purple" to 129, "teal" to 30
    )

    private fun execSay(stmt: Say) {
        val text = Py.str(evaluator.eval(stmt.value))
        val codes = ArrayList<String>()
        stmt.color?.let {
            val c = evaluator.eval(it)
            if (c != null) {
                if (c !is String) throw TypeError(
                    "say color must be str, not '${Py.typeName(c)}'"
                )
                val idx = sayColors[c.lowercase()]
                    ?: throw ValueError(
                        "unknown say color '$c' (try: ${sayColors.keys.joinToString(", ")})"
                    )
                codes.add("38;5;$idx")
            }
        }
        stmt.bold?.let { if (Py.truthy(evaluator.eval(it))) codes.add("1") }
        stmt.italic?.let { if (Py.truthy(evaluator.eval(it))) codes.add("3") }
        sayOut(
            if (codes.isEmpty()) text
            else "\u001B[${codes.joinToString(";")}m$text\u001B[0m"
        )
    }

    private fun execSimple(stmt: Stmt) {
        when (stmt) {
            is Assign -> {
                val value = evaluator.eval(stmt.value)
                for (target in stmt.targets) assignTo(target, value)
            }
            is AnnAssign -> {
                // A local variable's annotation is never evaluated in CPython
                // (PEP 526); Boa evaluates it when it enforces it.
                val topLevel = env.isModule || env.classBodyFunctions != null
                val target = stmt.target
                if (target !is Name) {
                    // `self.count: int = 0`: the annotation is evaluated at
                    // module and class level only, nothing is recorded or
                    // enforced, and the value is assigned as by `=`.
                    if (topLevel) annotationValue(stmt.annotation)
                    stmt.value?.let { assignTo(target, evaluator.eval(it)) }
                    return
                }
                val annotation = if (topLevel || capabilities.has(BoaFeature.TYPE_ENFORCEMENT))
                    annotationValue(stmt.annotation) else null
                val hasValue = stmt.value != null
                val value = if (hasValue) evaluator.eval(stmt.value!!) else null
                if (topLevel) env.recordAnnotation(target.id, annotation)
                // A class body's annotation describes its instances' attribute
                // (a dataclass field, a NamedTuple item), not the class
                // attribute: recorded, never enforced on the value
                // (`items: list = field(default_factory=list)`), as in CPython.
                if (env.classBodyFunctions != null) {
                    if (hasValue) env.assign(target.id, value)
                    return
                }
                env.assignAnnotated(target.id, annotation, value, hasValue)
            }
            is AugAssign -> {
                val current = when (val t = stmt.target) {
                    is Name -> env.lookup(t.id, t.pos)
                    is Subscript -> evaluator.evalSubscript(t)
                    // CPython evaluates the read first: `x.y += 1` fails on
                    // the read for unknown attributes ('has no attribute').
                    is Attribute -> evaluator.eval(t)
                    else -> throw SyntaxError("invalid augmented assignment target")
                }
                val result = augmented(stmt.op, current, evaluator.eval(stmt.value))
                assignTo(stmt.target, result)
            }
            is Delete -> for (t in stmt.targets) deleteTarget(t)
            else -> throw IllegalStateException("unknown statement $stmt")
        }
    }

    /** One `del` target: a name's binding, an item or slice ([Ops.delItem]), an attribute, or each of a sequence's. */
    private fun deleteTarget(target: Node) {
        when (target) {
            is Name -> env.delete(target.id, target.pos)
            is Subscript -> Ops.delItem(evaluator.eval(target.target), evaluator.evalIndex(target.index))
            is Attribute -> Methods.delAttr(evaluator.eval(target.target), target.name)
            is TupleLit -> target.items.forEach { deleteTarget(it) }
            is ListLit -> target.items.forEach { deleteTarget(it) }
            else -> throw SyntaxError("cannot delete expression")
        }
    }

    // ── functions ───────────────────────────────────────────────────────────

    /**
     * An annotation's value: evaluated, or under `from __future__ import
     * annotations` its source text (PEP 563), unless it is a shape whose
     * text Boa does not keep ([Typing.unparse]), which is evaluated.
     */
    private fun annotationValue(node: Node): Any? =
        if (env.annotationsDeferred) Typing.unparse(node) ?: evaluator.eval(node) else evaluator.eval(node)

    /** True for a body that is only `...`, after an optional docstring: a stub. */
    private fun isStub(body: List<Stmt>): Boolean {
        val rest = if ((body.firstOrNull() as? ExprStmt)?.expr.let { it is Literal && it.value is String }) body.drop(1) else body
        return rest.size == 1 && ((rest[0] as? ExprStmt)?.expr as? Literal)?.value === BoaEllipsis
    }

    /** Evaluates [text], an annotation's source, in [frame]: how a forward reference is looked up. */
    internal fun evalTextIn(frame: Environment, text: String): Any? {
        val stmts = Parser.parseModule(text.trim(), capabilities.has(BoaFeature.KI_SYNTAX))
        val expr = (stmts.singleOrNull() as? ExprStmt)?.expr
            ?: throw SyntaxError("Forward reference must be an expression -- got ${Py.repr(text)}")
        var result: Any? = null
        inFrame(frame, capabilities) { result = evaluator.eval(expr) }
        return result
    }

    /** Executes a `def`: evaluates annotations/defaults now, binds the function. */
    private fun defineFunction(stmt: FunctionDef) {
        env.assign(stmt.name, makeFunction(stmt))
    }

    /**
     * A decorated `def` or `class` ([Decorated]): the decorators first, top
     * to bottom, then the definition, then each decorator called with the
     * result, bottom to top. Only the final value is bound to the name, so
     * a decorator that returns something else (a `property`, a wrapper)
     * replaces the function entirely, as in CPython.
     */
    private fun execDecorated(stmt: Decorated) {
        val decorators = stmt.decorators.map { evaluator.eval(it) }
        val (name, made) = when (val d = stmt.definition) {
            is FunctionDef -> Pair(d.name, makeFunction(d))
            is ClassDef -> Pair(d.name, makeClass(d))
            else -> throw IllegalStateException("decorated $d")
        }
        var value: Any? = made
        for (dec in decorators.asReversed()) value = evaluator.invokeCallee(dec, listOf(value), emptyMap(), stmt.pos)
        env.assign(name, value)
    }

    /** A `def`'s function: annotations and defaults evaluated now, as [defineFunction] binds it. */
    private fun makeFunction(stmt: FunctionDef): BoaFunction {
        // nonlocal declarations must resolve to an enclosing function local —
        // CPython rejects this at compile time; Boa rejects when the def runs.
        for (nm in stmt.nonlocalDecls) {
            var e: Environment? = env
            var found = false
            while (e != null && !e.isModule) {
                if (e.hasLocal(nm)) { found = true; break }
                e = e.parent
            }
            if (!found) throw SyntaxError("no binding for nonlocal '$nm' found", stmt.pos)
        }
        // Annotations are always evaluated at def time (CPython). Under
        // TYPE_ENFORCEMENT they are also *captured*: each must be a type, and
        // they travel on the BoaFunction, so enforcement is a property of the
        // def site — a function defined in full mode stays enforced wherever
        // it is later called. `*args` / `**kwargs` annotations are evaluated
        // and discarded in every mode (per-element enforcement is a deferred
        // design question, recorded in the C1 doc).
        // An annotation becomes the type enforcement checks with through
        // Typing.annotationType: `-> None` is NoneType, `float` takes ints,
        // and a string (or, under `from __future__ import annotations`,
        // every annotation) is looked up in this frame when first needed.
        val enforce = capabilities.has(BoaFeature.TYPE_ENFORCEMENT)
        val defSite = env
        val resolve: (String) -> Any? = { text -> defSite.evalText(text) }
        val annotations = BoaDict()
        val defaults = LinkedHashMap<String, Any?>()
        val paramTypes = LinkedHashMap<String, BoaType>()
        for (p in stmt.params) {
            val ann = p.annotation?.let { annotationValue(it) }
            if (p.annotation != null) annotations.setItem(p.name, ann)
            if (enforce && p.annotation != null &&
                (p.kind == ParamKind.POSITIONAL || p.kind == ParamKind.KEYWORD_ONLY)
            ) {
                paramTypes[p.name] = Typing.annotationType(ann, resolve)
            }
            if (p.default != null) defaults[p.name] = evaluator.eval(p.default)
        }
        val retAnn = stmt.returns?.let { annotationValue(it) }
        if (stmt.returns != null) annotations.setItem("return", retAnn)
        // A stub (`def area(self) -> float: ...`, a protocol's or an abstract
        // method's body) promises nothing, so its return is not checked.
        val returnType = if (enforce && stmt.returns != null && !isStub(stmt.body)) Typing.annotationType(retAnn, resolve) else null

        // In a class body the frame carries a qualname prefix (`Person`), so
        // methods report as `Person.greet` in reprs and call errors; and the
        // closure is [Environment.closureBase], which under `# boa: python`
        // skips the class frame so method name resolution is CPython-exact.
        val qualname = env.qualnameFor(stmt.name)

        // Defaults are checked at def time: the mistake in
        // `def f(x: int = "oops")` is on the def line, so the error is too.
        for ((n, t) in paramTypes) {
            if (defaults.containsKey(n) && !t.matches(defaults[n])) {
                val v = defaults[n]
                throw TypeError(
                    if (constraintFailed(t, v))
                        "default ${Py.repr(v)} violates param '$n: ${t.name}' of $qualname()"
                    else
                        "default value of type '${Py.typeName(v)}' " +
                                "doesn't satisfy param '$n: ${t.name}' of $qualname()"
                )
            }
        }
        val fn = BoaFunction(stmt.name, stmt, defaults, env.closureBase, qualname, paramTypes, returnType)
        fn.annotations = annotations
        env.classBodyFunctions?.add(fn)
        return fn
    }

    /**
     * Calls a user-defined function: binds arguments with CPython's algorithm
     * and error messages, runs the body in a fresh frame whose parent is the
     * function's closure, and unwinds `return` via [ReturnSignal]. Expression
     * statements inside function bodies never echo.
     */
    internal fun callFunction(
        fn: BoaFunction,
        posArgs: List<Any?>,
        kwArgs: Map<String, Any?>
    ): Any? {
        val d = fn.def
        val posParams = d.params.filter { it.kind == ParamKind.POSITIONAL }
        val varPos = d.params.firstOrNull { it.kind == ParamKind.VAR_POSITIONAL }
        val kwOnly = d.params.filter { it.kind == ParamKind.KEYWORD_ONLY }
        val varKw = d.params.firstOrNull { it.kind == ParamKind.VAR_KEYWORD }
        val slots = LinkedHashMap<String, Any?>()

        // positional arguments
        for (i in posParams.indices) if (i < posArgs.size) slots[posParams[i].name] = posArgs[i]
        if (posArgs.size > posParams.size) {
            if (varPos == null) throw TypeError(takesMessage(fn, posParams, posArgs.size))
            slots[varPos.name] = BoaTuple(posArgs.subList(posParams.size, posArgs.size).toList())
        } else if (varPos != null) {
            slots[varPos.name] = BoaTuple(emptyList())
        }

        // keyword arguments
        val extra = if (varKw != null) BoaDict() else null
        // A positional-only parameter's name given as a keyword goes to
        // **kwargs, or is CPython's error naming every such argument.
        if (extra == null) {
            val posOnly = kwArgs.keys.filter { k -> d.params.any { it.name == k && it.positionalOnly } }
            if (posOnly.isNotEmpty()) throw TypeError(
                "${fn.qualname}() got some positional-only arguments passed as keyword arguments: " +
                        posOnly.joinToString(", ") { "'$it'" }
            )
        }
        for ((k, v) in kwArgs) {
            val matches = d.params.any {
                it.name == k && !it.positionalOnly &&
                        (it.kind == ParamKind.POSITIONAL || it.kind == ParamKind.KEYWORD_ONLY)
            }
            when {
                matches -> {
                    if (slots.containsKey(k)) throw TypeError(
                        "${fn.qualname}() got multiple values for argument '$k'"
                    )
                    slots[k] = v
                }
                extra != null -> extra.setItem(k, v)
                else -> throw TypeError(
                    "${fn.qualname}() got an unexpected keyword argument '$k'"
                )
            }
        }
        if (varKw != null) slots[varKw.name] = extra!!

        // defaults, then missing-argument errors
        fun fillOrMissing(params: List<Param>, kindLabel: String) {
            val missing = ArrayList<String>()
            for (p in params) {
                if (slots.containsKey(p.name)) continue
                if (fn.defaults.containsKey(p.name)) slots[p.name] = fn.defaults[p.name]
                else missing.add(p.name)
            }
            if (missing.isNotEmpty()) {
                val names = when (missing.size) {
                    1 -> "'${missing[0]}'"
                    2 -> "'${missing[0]}' and '${missing[1]}'"
                    else -> missing.dropLast(1).joinToString(", ") { "'$it'" } +
                            ", and '${missing.last()}'"
                }
                throw TypeError(
                    "${fn.qualname}() missing ${missing.size} required $kindLabel " +
                            "argument${if (missing.size == 1) "" else "s"}: $names"
                )
            }
        }
        fillOrMissing(posParams, "positional")
        fillOrMissing(kwOnly, "keyword-only")

        // Enforced parameter annotations (TYPE_ENFORCEMENT, captured at the
        // def site). Every enforced name is guaranteed bound by now —
        // missing-argument errors already threw — and defaults were verified
        // at def time, so this re-check of a filled default cannot fire.
        for ((n, t) in fn.paramTypes) {
            val v = slots[n]
            if (!t.matches(v)) throw TypeError(
                if (constraintFailed(t, v))
                    "${Py.repr(v)} violates param '$n: ${t.name}' of ${fn.qualname}()"
                else
                    "can't pass value of type '${Py.typeName(v)}' " +
                            "to param '$n: ${t.name}' of ${fn.qualname}()"
            )
        }

        // A generator function runs nothing yet: its frame, with the
        // arguments bound, goes into the generator the call returns.
        if (d.isGenerator) {
            val genFrame = Environment(this, fn.closure, d.localNames, d.globalDecls, d.nonlocalDecls)
            genFrame.function = fn
            for ((k, v) in slots) genFrame.setRaw(k, v)
            for ((n, t) in fn.paramTypes) genFrame.declareType(n, t)
            return BoaGenerator(d.name, fn.qualname, GeneratorRunner(this, genFrame, d.body))
        }

        // run the body in a fresh frame
        if (callDepth >= RECURSION_LIMIT)
            throw RecursionError("maximum recursion depth exceeded")
        val frame = Environment(this, fn.closure, d.localNames, d.globalDecls, d.nonlocalDecls)
        frame.function = fn
        for ((k, v) in slots) frame.setRaw(k, v)
        // Arm the frame so body reassignments to annotated parameters are
        // checked by the same machinery as annotated variables.
        for ((n, t) in fn.paramTypes) frame.declareType(n, t)
        val saved = env
        env = frame
        callDepth++
        try {
            execStmts(d.body) { }  // function bodies never echo
            return checkedReturn(fn, null)
        } catch (e: ReturnSignal) {
            return checkedReturn(fn, e.value)
        } catch (e: StackOverflowError) {
            // The JVM stack can run out before RECURSION_LIMIT on very deep
            // recursion; surface it as Python would rather than killing the REPL.
            throw RecursionError("maximum recursion depth exceeded")
        } finally {
            env = saved
            callDepth--
        }
    }

    /**
     * Runs one step of a generator's body ([GeneratorRunner]) in the
     * generator's [frame], as a call runs a function's body: the recursion
     * limit counts it, and [handled] (the exceptions whose `except` clauses
     * the body is paused in) are being handled again while it runs, so a
     * bare `raise` and `__context__` see them. Everything is restored when
     * the step ends, at a `yield` or otherwise.
     */
    internal fun <T> runGenerator(frame: Environment, handled: List<BoaError>, body: () -> T): T {
        if (callDepth >= RECURSION_LIMIT)
            throw RecursionError("maximum recursion depth exceeded")
        val saved = env
        val base = handling.size
        env = frame
        callDepth++
        handling.addAll(handled)
        try {
            return BoaIO.using(io) { body() }
        } catch (e: StackOverflowError) {
            throw RecursionError("maximum recursion depth exceeded")
        } finally {
            env = saved
            callDepth--
            while (handling.size > base) handling.removeAt(handling.size - 1)
        }
    }

    /**
     * Applies an enforced return annotation (`-> int`) to a function's result
     * on **every** exit — explicit `return`s and the implicit `None` at the
     * end of the body alike, because a `def f() -> int` that falls off the end
     * is exactly as wrong as one that returns a string.
     */
    private fun checkedReturn(fn: BoaFunction, v: Any?): Any? {
        val t = fn.returnType ?: return v
        if (!t.matches(v)) throw TypeError(
            if (constraintFailed(t, v))
                "${Py.repr(v)} violates return constraint: ${fn.qualname}() -> ${t.name}"
            else
                "can't return value of type '${Py.typeName(v)}' " +
                        "from ${fn.qualname}() -> ${t.name}"
        )
        return v
    }

    private fun takesMessage(fn: BoaFunction, posParams: List<Param>, given: Int): String {
        val required = posParams.count { !fn.defaults.containsKey(it.name) }
        val total = posParams.size
        val takes =
            if (required == total) "$total positional argument${if (total == 1) "" else "s"}"
            else "from $required to $total positional arguments"
        val were = if (given == 1) "1 was" else "$given were"
        return "${fn.qualname}() takes $takes but $were given"
    }

    // ── classes ─────────────────────────────────────────────────────────────

    /**
     * Executes a `class` statement:
     *
     * 1. Rejects keywords (`metaclass=` and friends) — parsed by design so
     *    the user gets an actionable message here rather than an opaque
     *    `SyntaxError`, and rejected *before* evaluation, since evaluating
     *    arguments to a construct that cannot proceed buys nothing.
     * 2. Evaluates bases left to right, unpacking `*bases`, validating each
     *    through [asBase], defaulting an empty list to `object` — supplied
     *    here rather than by the parser, so the AST records what was
     *    written.
     * 3. Runs the body in a fresh class-body frame: `localNames` empty (so
     *    resolution is module-like, read-through — no `UnboundLocalError`
     *    possible, matching CPython's class-namespace rules), opaque to
     *    closures exactly when `CLASS_SCOPE` is off, and carrying the
     *    dotted qualname prefix for the methods defined inside.
     * 4. Builds the [BoaClass] over the frame's **live** binding map (see
     *    [Environment.varsMap]) — C3 linearization runs in the constructor,
     *    so an inconsistent MRO raises its `TypeError` here, at class
     *    creation, as in CPython.
     * 5. Binds the class name in the defining frame through the ordinary
     *    assignment path.
     *
     * Class bodies never echo, like function bodies: `class A: 3` prints
     * nothing at the REPL.
     */
    private fun execClassDef(stmt: ClassDef) {
        env.assign(stmt.name, makeClass(stmt))
    }

    /**
     * A `class` statement's class, made as [execClassDef] describes, not yet
     * bound to its name: the bases, then the keywords (`metaclass=` and the
     * rest, which go to the metaclass and `__init_subclass__`), the
     * metaclass's `__prepare__`, the body, and the class made by the
     * metaclass ([ClassMachinery]). A metaclass may make something other
     * than a class, which is bound as it is. When a base builds the class
     * itself ([BoaTypeForm.buildClass]: `typing.NamedTuple`, `TypedDict`),
     * the class is what it builds from the namespace and the keywords
     * (`total=False`).
     */
    private fun makeClass(stmt: ClassDef): Any? {
        val bases = ArrayList<BoaClass>()
        val baseValues = ArrayList<Any?>()
        var builder: BoaTypeForm? = null
        // A typing form among the bases stands for the classes it names
        // (`Stack[int]` is Stack; `Generic[T]` and `Protocol` add none) and
        // may make the class generic, recorded as `__parameters__`.
        var typeParams: MutableList<Any?>? = null
        fun addBase(v: Any?) {
            baseValues.add(v)
            if (v is BoaTypeForm && v.buildsClass) builder = builder ?: v
            if (v !is BoaTypeForm) return run { bases.add(asBase(v)) }
            bases.addAll(v.classBases() ?: throw TypeError("Cannot subclass ${v.reprText}"))
            v.typeParameters()?.let { ps ->
                val all = typeParams ?: ArrayList<Any?>().also { typeParams = it }
                for (p in ps) if (all.none { it === p }) all.add(p)
            }
        }
        for (b in stmt.bases) {
            if (b is Starred) {
                val it = Py.iterator(evaluator.eval(b.value))
                while (it.hasNext()) addBase(it.next())
            } else {
                addBase(evaluator.eval(b))
            }
        }
        for (i in bases.indices) for (j in i + 1 until bases.size) {
            if (bases[i] === bases[j])
                throw TypeError("duplicate base class ${bases[j].name}")
        }

        // Class keywords, after the bases as CPython evaluates them: `metaclass=`
        // chooses the metaclass, the rest go to it and to `__init_subclass__`.
        var metaclass: Any? = null
        var hasMetaclass = false
        val keywords = LinkedHashMap<String, Any?>()
        fun keyword(name: String, value: Any?) {
            if (name == "metaclass") {
                metaclass = value
                hasMetaclass = true
            } else {
                if (keywords.containsKey(name)) throw TypeError("__build_class__() got multiple values for keyword argument '$name'")
                keywords[name] = value
            }
        }
        for (k in stmt.keywords) {
            val v = evaluator.eval(k.value)
            if (k.name != null) keyword(k.name, v)
            else {
                val m = v as? BoaDict
                    ?: throw TypeError("__build_class__() argument after ** must be a mapping, not ${Py.typeName(v)}")
                for ((key, x) in m.entries()) keyword(
                    key as? String ?: throw TypeError("keywords must be strings"), x
                )
            }
        }
        // The metaclass gets the bases as written (none for `class A:`); `type.__new__` adds `object`.
        // A base that builds the class itself takes every keyword, `metaclass` included.
        val builds = builder
        if (builds != null && hasMetaclass) keywords["metaclass"] = metaclass
        val prepared = if (builds != null) ClassMachinery.Prepared(BoaClass.TYPE, null)
        else ClassMachinery.prepare(metaclass, hasMetaclass, stmt.name, bases, keywords, evaluator.callHook)

        val prefix = env.qualnameFor(stmt.name)
        val frame = Environment(
            this, env,
            opaqueToClosures = !capabilities.has(BoaFeature.CLASS_SCOPE),
            qualnamePrefix = prefix
        )
        // As in CPython, the namespace starts with the module's name, the
        // qualified name and the docstring, then what `__prepare__` gave.
        val ns = frame.varsMap()
        prepared.namespace?.let { for ((k, v) in it.entries()) if (k is String) ns[k] = v }
        frame.namespaceHook = prepared.hook
        frame.assign("__module__", env.moduleVar("__name__") ?: "__main__")
        frame.assign("__qualname__", prefix)
        ((stmt.body.firstOrNull() as? ExprStmt)?.expr as? Literal)?.value?.let { if (it is String) frame.assign("__doc__", it) }
        val saved = env
        env = frame
        try {
            execStmts(stmt.body) { }  // class bodies never echo
        } finally {
            env = saved
        }

        builds?.let { b ->
            val namespace = LinkedHashMap(ns).also { it.remove("__qualname__") }
            return b.buildClass(stmt.name, baseValues, namespace, keywords, evaluator.callHook)
        }
        typeParams?.let { ns.putIfAbsent("__parameters__", BoaTuple(it)) }
        return ClassMachinery.finish(
            prepared, stmt.name, bases, ns, keywords, frame.classBodyFunctions!!, evaluator.callHook
        )
    }

    /**
     * Validates one evaluated base expression.
     *
     * Two documented deviations, both trading CPython's *behavior* for a
     * message the user can act on: CPython allows subclassing builtin types
     * (`class MyList(list)`), which Boa defers to a later slice, and for a
     * non-type base CPython wanders into metaclass resolution and reports
     * the baffling `'int' object is not callable`.
     */
    private fun asBase(v: Any?): BoaClass = when (v) {
        is BoaClass -> v
        is BoaType -> BuiltinBases.classFor(v) ?: throw TypeError(
            "inheriting from builtin type '${v.name}' is not supported"
        )
        else -> throw TypeError("base must be a class, not '${Py.typeName(v)}'")
    }

    internal companion object {
        /** The key a frame running `exec`'d source in place records its traceback entry under. */
        private val EXEC_FRAME = Any()

        const val RECURSION_LIMIT = 1000
    }

    /**
     * Augmented assignment. Python dispatches to the in-place operator
     * (`__iadd__`, `__ior__`, ...) first, which for the mutable builtins
     * mutates the receiver *in place* — observable through aliases — and only
     * falls back to the binary op (and a rebind) for everything else:
     *
     *  - `list += iterable` extends in place, accepting any iterable — unlike
     *    binary `+`, which requires a list; `list *= n` repeats in place.
     *  - set `|=` / `&=` / `-=` / `^=` mutate in place and require a set
     *    operand, raising with the *augmented* symbol (`unsupported operand
     *    type(s) for |=: 'set' and 'list'`, oracle-pinned) — CPython's real
     *    asymmetry: the named methods (`update`, `intersection_update`, ...)
     *    accept any iterable, the operators do not.
     *  - dict `|=` mutates in place and accepts everything `update` accepts —
     *    a mapping, a view, or an iterable of pairs (PEP 584) — via
     *    [Methods.dictMergeFrom], so the operator and the method can never
     *    drift. Errors are `update`'s own, propagated: CPython's `__ior__`
     *    does not fall back to the operator protocol, so `d |= 5` raises
     *    `'int' object is not iterable` rather than an unsupported-operand
     *    error (oracle-pinned, 3.12.3).
     *
     * Every other type/operator combination falls through to the binary op,
     * which is correct CPython behavior for the immutables: tuple and str
     * `+=` rebind the target to a new object.
     *
     * When either operand is an instance of a script's class, CPython's
     * in-place protocol runs first ([SpecialMethods.inPlace]): the left
     * operand's `__iadd__`, then `__add__` / `__radd__`. Only what those
     * leave reaches the built-in rules: a dict's `|=` (which takes anything,
     * before any method), a list's in-place `+=` and `*=`, a str, tuple or
     * bytes `+` and `*`, and str `%` formatting; anything else is CPython's
     * error naming the augmented operator (`for +=:`).
     */
    private fun augmented(op: TokenType, current: Any?, value: Any?): Any? {
        // A Kotlin type's own in-place operator: `deque += iterable`, `Counter |= c`.
        if (current is PyObject) current.pyInPlace(op, value).let { if (it !== PyObject.NO_ATTR) return it }
        // `list += iterable` extends in place; `list *= n` repeats in place.
        fun listInPlace(list: MutableList<Any?>): Any? {
            if (op == TokenType.PLUS) {
                val it = Py.iterator(value)
                while (it.hasNext()) list.add(it.next())
                return list
            }
            // An instance as n has had its `__rmul__` asked; here only its `__index__` counts.
            val times = if (value is BoaInstance) Ops.repeatCount(value)
            else (Py.asBigInt(value) ?: return Ops.binary(op, current, value)).toInt()
            if (times <= 0) list.clear()
            else {
                val snapshot = ArrayList(list)
                for (k in 1 until times) list.addAll(snapshot)
            }
            return list
        }

        @Suppress("UNCHECKED_CAST")
        val list = if (current is MutableList<*> && (op == TokenType.PLUS || op == TokenType.STAR))
            current as MutableList<Any?> else null
        if ((current is BoaInstance || value is BoaInstance) && !(current is BoaDict && op == TokenType.PIPE)) {
            val v = SpecialMethods.inPlace(op, current, value)
            if (v !== BoaNotImplemented) return v
            val sequence = current is String || current is BoaTuple || current is BoaBytes
            return when {
                list != null -> listInPlace(list)
                sequence && (op == TokenType.PLUS || op == TokenType.STAR) -> Ops.builtinBinary(op, current, value)
                (current is String || current is BoaBytes) && op == TokenType.PERCENT -> Ops.builtinBinary(op, current, value)
                else -> throw SpecialMethods.inPlaceError(op, current, value)
            }
        }
        if (list != null) return listInPlace(list)
        if (current is BoaSet && !current.frozen) {
            val sym = setAugSymbol(op)
            if (sym != null) {
                if (value !is BoaSet) throw TypeError(
                    "unsupported operand type(s) for $sym: 'set' and '${Py.typeName(value)}'"
                )
                when (op) {
                    TokenType.PIPE ->                 // s |= t → update in place
                        for (item in value.items()) current.add(item)
                    TokenType.AMP -> {                // s &= t → keep the intersection
                        val keep = current.items().filter { value.contains(it) }
                        current.clear()
                        for (item in keep) current.add(item)
                    }
                    TokenType.MINUS ->                // s -= t → remove t's items
                        for (item in value.items()) current.removeItem(item)
                    TokenType.CARET -> {              // s ^= t → symmetric difference
                        // Both snapshots are taken before either mutation, so
                        // aliased operands resolve correctly: `s ^= s` finds
                        // toRemove = everything, toAdd = nothing → empty set.
                        val toRemove = current.items().filter { value.contains(it) }
                        val toAdd = value.items().filter { !current.contains(it) }
                        for (item in toRemove) current.removeItem(item)
                        for (item in toAdd) current.add(item)
                    }
                    else -> {}
                }
                return current
            }
        }
        if (current is BoaDict && op == TokenType.PIPE) {
            Methods.dictMergeFrom(current, value)
            return current
        }
        return Ops.binary(op, current, value)
    }

    /**
     * The augmented spelling of a set's in-place operator, or null when [op]
     * has no in-place set form. [AugAssign.op] carries the *base* operator,
     * but CPython's error for a failed in-place op names the augmented symbol
     * — the distinction the oracle pinned (`for |=:`, not `for |:`).
     */
    private fun setAugSymbol(op: TokenType): String? = when (op) {
        TokenType.PIPE -> "|="
        TokenType.AMP -> "&="
        TokenType.MINUS -> "-="
        TokenType.CARET -> "^="
        else -> null
    }

    internal fun assignTo(target: Node, value: Any?) {
        when (target) {
            is Name -> env.assign(target.id, value)
            is Subscript -> {
                val container = evaluator.eval(target.target)
                val index = evaluator.evalIndex(target.index)
                Ops.setItem(container, index, value)
            }
            // Instance writes land in the instance dict, class writes in the
            // class dict; builtin receivers keep their two read-only /
            // no-attribute errors, now raised inside setAttr's fallthrough.
            is Attribute ->
                Methods.setAttr(evaluator.eval(target.target), target.name, value)

            // Sequence unpacking. Both bracket styles behave identically, as
            // in CPython, so `a, b = pair` and `[a, b] = pair` are the same.
            is TupleLit -> unpackTo(target.items, value)
            is ListLit -> unpackTo(target.items, value)

            else -> throw SyntaxError("cannot assign to expression")
        }
    }

    /**
     * Binds a sequence of targets from one iterable value.
     *
     * The value is fully evaluated before any target is bound, which is what
     * makes the swap idiom work: in `a, b = b, a + b` the right-hand tuple is
     * built from the old bindings, so neither name is clobbered while the
     * other is still being read.
     *
     * Targets bind recursively through [assignTo], so nested forms such as
     * `a, (b, c) = 1, (2, 3)` work, and each element may itself be a name, a
     * subscript, or another sequence.
     *
     * Without a starred target the counts must match exactly. One starred
     * target (`head, *tail = xs`, `*init, last = xs`) takes what the others
     * leave, as a list, possibly empty; the others then need at least their
     * own count. CPython's messages for both shapes.
     */
    private fun unpackTo(targets: List<Node>, value: Any?) {
        val iterator = try {
            Py.iterator(value)
        } catch (e: TypeError) {
            // CPython reports unpacking failures differently from a plain
            // "not iterable", and this is the message a user sees for
            // `a, b = 5`.
            throw TypeError("cannot unpack non-iterable ${Py.typeName(value)} object")
        }

        val star = targets.indexOfFirst { it is Starred }
        if (star >= 0) {
            val items = ArrayList<Any?>()
            while (iterator.hasNext()) items.add(iterator.next())
            val fixed = targets.size - 1
            if (items.size < fixed) throw ValueError(
                "not enough values to unpack (expected at least $fixed, got ${items.size})"
            )
            val after = targets.size - star - 1
            for (k in 0 until star) assignTo(targets[k], items[k])
            assignTo((targets[star] as Starred).value, ArrayList(items.subList(star, items.size - after)))
            for (k in 0 until after) assignTo(targets[star + 1 + k], items[items.size - after + k])
            return
        }

        val items = ArrayList<Any?>(targets.size)
        while (iterator.hasNext()) {
            if (items.size == targets.size) throw ValueError(
                "too many values to unpack (expected ${targets.size})"
            )
            items.add(iterator.next())
        }
        if (items.size < targets.size) throw ValueError(
            "not enough values to unpack (expected ${targets.size}, got ${items.size})"
        )

        for (k in targets.indices) assignTo(targets[k], items[k])
    }

    // ── Kotlin interop ──────────────────────────────────────────────────────

    /** Sets a variable from Kotlin; the value is converted with [Interop.toBoa]. */
    operator fun set(name: String, value: Any?) {
        globals.setRaw(name, Interop.toBoa(value))
    }

    /** Gets a variable's raw Boa value (BigInteger, Double, BoaTuple, ...). */
    operator fun get(name: String): Any? = globals.getRaw(name)

    /** Gets a variable converted to idiomatic Kotlin ([Interop.toKotlin]). */
    fun getKotlin(name: String): Any? = Interop.toKotlin(globals.getRaw(name))
}

/** A Python name, as a folder must be to take part in a module's dotted name. */
private val IDENTIFIER = Regex("""[\p{L}_][\p{L}\p{N}_]*""")
