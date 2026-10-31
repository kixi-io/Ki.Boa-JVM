# Boa: your own modules and crates

Built 2026-10-31 (decided with Dan on 2026-10-30 and 31; the notes are in the
Boa project docs, `claude/Crate-Design-Notes-2026-10-31.md`). KS has the same
crates (Ki.KS-JVM, `KS-Language-Manual.md`, section 28). A Boa crate is used
from Boa and a KS crate from KS; crates that mix languages may come later.

## 1. Where Boa looks

`import` finds built-in modules first (`math`, `pathlib`, `ki.sci`, ...), so a
file never shadows one. Then it searches the folders of
`Interpreter.importPath`, Python's `sys.path`; empty (the default) means the
working directory. RevNexus runs Boa scripts in the Boa scripts folder
(`Documents/LabNexus/scripts/Boa`), so that folder is where a script's modules
and crates live, with nothing to set. With `fileAccess` off (RevGrid
formulas) no files are imported.

For `import a.b`, below the first name the search is inside the parent's
folder, and in each folder it takes the first of:

1. **a crate**: a folder `a/b/` with `crate a.b` files or a `crate-info.boa`;
2. **a package**: a folder `a/b/` with `__init__.boa` (a folder may not be
   both a crate and a package);
3. **a module**: a file `a/b.boa`;
4. **a namespace package**: a plain folder `a/b/`.

Every interpreter loads its own copies, so a fresh run (the Scripts app runs
each script in a new interpreter) sees the files as they are now. There is
no reload.

## 2. Python modules and packages

As in CPython: a module file runs once, on first import, in its own
namespace, with `__name__` (its dotted name), `__file__`, `__package__` and
`__doc__`. The program being run is `__main__`, so the
`if __name__ == "__main__":` guard works. A package's `__init__.boa` runs as
the package. Relative imports (`from . import x`, `from ..units import y`)
resolve against the module's package. An import loop between modules sees
the partly run module, as in Python, and a module that fails to load is
forgotten so a later import tries again. `from m import *` binds `__all__`
when the module has one. Messages and reprs are CPython 3.12's
(`<module 'helpers' from '...'>`, `cannot import name 'x' from 'helpers'
(path)`, `attempted relative import beyond top-level package`), checked
against CPython. A syntax error in a module names the file and the line.

## 3. Crates

A crate is Kotlin's package in Boa: a folder of files that work as one.

* **The crate line.** A file whose first statement (after an optional
  docstring) is `crate lab.assays` belongs to crate `lab.assays`. The path
  names the crate: its files are in `lab/assays/` under an import folder, and
  a crate line that disagrees with its folder is an error. `crate` is a soft
  keyword (Ki syntax only): only a statement-initial `crate` followed by a
  name is the crate line, so `crate = 3` stays Python.
* **One namespace.** Every file of the crate adds to it, and every file sees
  what the others declare without importing. A script imports from the crate
  as a whole: `from lab.assays import protein_conc`, whichever file defines
  it.
* **Declarations only.** A crate file holds `def`, `class`, constants
  (`NAME = value`, `NAME: type = value`), imports, `pass` and docstrings.
  Anything that does something (`print`, a loop, an `if`) is a SyntaxError
  naming the file and line; it belongs in a script. Loading a crate therefore
  runs no statements of the user's, and a crate file needs no `__main__`
  guard. Run as a script, a crate file says it holds declarations for scripts
  to import.
* **Imports are per file**, as in Kotlin: a file's imports are visible to
  that file only, never to the crate's other files and never importable from
  the crate. A name a file both imports and declares is an error.
* **Order does not matter.** The files' imports run first, then their
  declarations in file-name and line order; a declaration that needs a name
  another declaration has not defined yet (a base class, a default, a
  constant's value) waits for it and runs on a later pass. Declarations that
  each need the other first are an error naming them. Constants are computed
  when the crate first loads (not on first use; that can come later if a
  crate's load time ever matters).
* **Internal names.** A name with a leading underscore (`_fit`) is internal:
  every file of the crate uses it, nothing outside may import or read it
  (`ImportError: cannot import name '_fit' from 'lab.assays': it is internal
  to the crate`; the AttributeError for `lab.assays._fit` says the same).
  Python only advises; a crate enforces. Dunder names are not internal. `*`
  binds the public names, or `__all__`.
* **`crate-info.boa`**, optional, describes the crate, as Java's
  `package-info.java` describes a package: its crate line and a docstring,
  which becomes the crate's `__doc__`. Anything else in it is an error.
* **`crate_path(*parts)`**, in a crate's files, is a `pathlib.Path` in the
  crate's own folder: `crate_path("bsa-standards.csv")`. A crate finds the
  files shipped beside it whatever folder the script runs in. With no
  arguments, the folder. Each file has its own, so it is not part of the
  crate's names.
* **Loops between crates are refused**: a crate imported, directly or
  through others, while it is still loading is
  `ImportError: crates can't import each other in a loop: lab.assays ->
  lab.units -> lab.assays`. Files of one crate refer to each other freely.
* **Crates, modules and names in one folder.** A crate's folder may also
  hold plain modules (files without a crate line), imported as
  `lab.assays.notes`. A crate's name and a module below it may not clash
  (`lab` declaring `assays` beside a crate `lab.assays`). `import
  lab.assays.fit`, where `fit.boa` is a crate file, says so.
* The repr is `<module 'lab.assays' (crate) from '/path/lab/assays'>`.

## 4. `use`

KS's spelling of an import, with Python's meaning (Ki syntax only; a soft
keyword like `crate`), so the same line works in KS and Boa. The Python form
stays canonical in Boa's docs and examples.

| `use` | Python |
|---|---|
| `use lab.assays.protein_conc` | `from lab.assays import protein_conc` |
| `use lab.assays.protein_conc as pc, bsa_curve` | `from lab.assays import protein_conc as pc, bsa_curve` |
| `use lab.assays.*` | `from lab.assays import *` |
| `use lab.assays` | `from lab import assays` |
| `use lab` | `import lab` |

Two forms Python's grammar has no room for: `use lab.**` binds the public
names of `lab` and of every crate in the folders below it (one name in two
crates is an error naming both), and a path that runs past a module into a
class imports the class's member (`use lab.assays.Plate.from_csv`). The path
is read as the longest prefix that is a module, then members.

## 5. Paths from a file's own folder

Decided 2026-10-31 (Dan proposed the slashes). A `use` may name what it
wants by where it is from the file's own folder:

```python
# projects/elisa/run.boa
use ./plates/PlateMap           # ./ is this folder; plates is below it
use ../shared/Plate, read_plate # ../ is the parent folder; shared is in it
use ../../assays/protein_conc   # two folders up, then into assays
```

* **The path.** `./` once, or one `../` per folder up, then folder names
  separated by `/`, then the name (or `*`, `**`), with `as` and sibling
  names as in a dotted `use`. Full names keep dots (`use lab.units.ML`); one
  `use` never mixes the two (`use ../shared.Plate` is a SyntaxError that
  says so).
* **What the parts are.** The folders are crates, packages or plain
  folders, and a part may be a module file (`use ./helpers/dilute`); the
  last part is a name in the last one (a crate's declaration, from whichever
  file holds it) or a module (`use ./helpers`). A relative path is turned
  into the full name it stands for, so a file is one module however it is
  reached.
* **Every file counts from its own folder**: a crate file from its crate's
  folder, a module from its folder, a package's `__init__.boa` from the
  package, and the script being run from its folder. The host says where
  the script is (`Interpreter.scriptPath`; the Scripts app passes the saved
  file, and an unsaved script counts from the import folder). `../` may not
  climb above the import folder (`use ../../../x: ../ goes above the
  scripts folder`). A script in a folder whose name cannot be part of a
  module name (`projects/2026-10/`), or outside every import folder, counts
  from its own folder as if it were one.
* **The script's folder is searched first** for its plain imports and those
  of the modules it imports, Python's `sys.path[0]` rule: `import helpers`
  in `projects/elisa/run.boa` finds `projects/elisa/helpers.boa`, which is
  `projects.elisa.helpers` by its full name. Built-in modules still come
  first, and a crate's files never look beside the script: a crate means the
  same thing whoever uses it. This changed what a plain import finds when a
  name is both beside the script and in the import folder (the nearer file
  now wins), which only behavior shipped the same day could notice.
* **Python's dots** (`from ..shared import Plate`) mean the same, and a
  script being run counts from its folder there too with Ki syntax on. In
  Python mode (`# boa: python`) a script keeps CPython's rule: no relative
  imports, since a script being run has no package.
* **Additive.** `use ./x` and `use ../x` are syntax errors in Python and in
  Boa before; `use ..x` without the slash stays what it was, a range from a
  variable `use`.

## 6. Not done

Relative imports came with Python packages and work in crate files and,
with paths, everywhere (section 5). A crate
manifest for sharing (name, version, dependencies, in KD like a plugin's
`meta.kd`) and finding crates beyond the import folders are for later.
