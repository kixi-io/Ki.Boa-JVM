package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import java.nio.file.Files
import java.nio.file.Path

/**
 * The user's own modules and crates (`docs/BoaCrates-design.md`): Python
 * modules and packages imported from files, as CPython imports them, and
 * crates, Kotlin's packages in Boa: the `crate a.b` files of one folder,
 * one namespace, declarations only, imports per file, `_name` internal.
 */
class CratesSpec : FunSpec({

    /** A fresh folder holding [files] (relative path to text). */
    fun folder(vararg files: Pair<String, String>): Path {
        val dir = Files.createTempDirectory("boa-crates-")
        for ((rel, text) in files) {
            val p = dir.resolve(rel)
            Files.createDirectories(p.parent)
            Files.writeString(p, text.trimIndent() + "\n")
        }
        return dir
    }

    /** Runs [src] in [dir] (its working directory, so its import folder); printed lines, then echoes. */
    fun run(dir: Path, src: String, setup: Interpreter.() -> Unit = {}): String {
        val boa = Interpreter()
        boa.workingDirectory = dir
        boa.setup()
        val printed = StringBuilder()
        boa.printOut = { printed.append(it) }
        val echoes = boa.execProgram(src.trimIndent())
        return (printed.toString().trimEnd('\n').split("\n").filter { it.isNotEmpty() } + echoes).joinToString("\n")
    }

    fun err(dir: Path, src: String, setup: Interpreter.() -> Unit = {}): String =
        shouldThrow<BoaError> { run(dir, src, setup) }.render()

    context("Python modules and packages, as CPython imports them") {
        test("a module file runs once, on first import, with its own __name__") {
            val d = folder(
                "helpers.boa" to """
                    print("loading helpers as", __name__)
                    def dilute(c, factor):
                        return c / factor
                    if __name__ == "__main__":
                        print("run directly")
                """
            )
            run(d, """
                import helpers
                import helpers
                from helpers import dilute
                print(__name__, dilute(10, 4), helpers.dilute is dilute)
            """) shouldBe "loading helpers as helpers\n__main__ 2.5 True"
            run(d, "import helpers as h\nh.__name__, h.__file__.endswith('helpers.boa'), str(h).startswith(\"<module 'helpers' from\")") shouldBe
                "loading helpers as helpers\n('helpers', True, True)"
        }

        test("a package with __init__.boa, a namespace folder, relative imports") {
            val d = folder(
                "tools/__init__.boa" to "from .units import to_ml\nVERSION = 2",
                "tools/units.boa" to "def to_ml(liters):\n    return liters * 1000",
                "tools/stats/mean.boa" to "from ..units import to_ml\ndef mean(xs):\n    return sum(xs) / len(xs)\ndef mean_ml(xs):\n    return to_ml(mean(xs))"
            )
            run(d, "import tools\ntools.VERSION, tools.to_ml(2)") shouldBe "(2, 2000)"
            run(d, "from tools.stats.mean import mean_ml\nmean_ml([1, 2])") shouldBe "1500.0"
            run(d, "import tools.stats.mean\ntools.stats.mean.mean([2, 4])") shouldBe "3.0"
            // CPython's rule in Python mode; with Ki syntax a script counts from its folder (see below).
            err(d, "# boa: python\nfrom . import x") shouldBe "ImportError: attempted relative import with no known parent package"
        }

        test("a missing module, a built-in that a file cannot shadow, a failed module that is retried") {
            val d = folder("math.boa" to "pi = 3", "broken.boa" to "x = 1 / 0")
            err(d, "import nothing_here") shouldBe "ModuleNotFoundError: No module named 'nothing_here'"
            run(d, "import math\nmath.pi > 3.1") shouldBe "True"
            err(d, "import broken") shouldBe "ZeroDivisionError: division by zero"
            run(d, "try:\n    import broken\nexcept ZeroDivisionError:\n    pass\nFiles = 'retried'\ntry:\n    import broken\nexcept ZeroDivisionError as e:\n    print('again:', e)") shouldBe
                "again: division by zero"
        }

        test("a syntax error in a module names its file and line") {
            val d = folder("bad.boa" to "x = 1\ndef f(:\n    pass")
            err(d, "import bad") shouldStartWith "SyntaxError: bad.boa, line 2:"
        }

        test("import loops between Python modules keep Python's rule: the partly run module") {
            val d = folder("ping.boa" to "import pong\nNAME = 'ping'", "pong.boa" to "import ping\ndef other():\n    return ping.NAME")
            run(d, "import pong, ping\npong.other()") shouldBe "'ping'"
        }

        test("with file access off no files are imported") {
            val d = folder("helpers.boa" to "X = 1")
            err(d, "import helpers") { fileAccess = false } shouldBe "ModuleNotFoundError: No module named 'helpers'"
        }
    }

    context("crates") {
        val assays = arrayOf(
            "lab/assays/crate-info.boa" to "crate lab.assays\n\"\"\"Protein quantitation for the plate reader.\"\"\"",
            "lab/assays/protein.boa" to """
                ""${'"'}Bradford protein assay.""${'"'}
                crate lab.assays

                def protein_conc(absorbance, slope=SLOPE):
                    ""${'"'}mg/mL of protein from a Bradford read at 595 nm.""${'"'}
                    return round((absorbance - BLANK) / slope, 4)

                class BradfordPlate(Plate):
                    kind = "Bradford"
            """,
            "lab/assays/fit.boa" to """
                crate lab.assays
                from math import sqrt

                SLOPE = _fit_line()
                BLANK = 0.02

                def _fit_line():
                    return 0.95

                class Plate:
                    kind = "plain"
                    def rms(self, xs):
                        return sqrt(sum([x * x for x in xs]) / len(xs))
            """
        )

        test("the files of a crate share one namespace, in any order") {
            val d = folder(*assays)
            run(d, """
                from lab.assays import protein_conc, BradfordPlate, Plate
                print(protein_conc(0.512), BradfordPlate.kind, issubclass(BradfordPlate, Plate))
            """) shouldBe "0.5179 Bradford True"
            run(d, "import lab.assays\nlab.assays.protein_conc(0.97), lab.assays.__doc__") shouldBe
                "(1.0, 'Protein quantitation for the plate reader.')"
            run(d, "import lab.assays\nstr(lab.assays).startswith(\"<module 'lab.assays' (crate) from\")") shouldBe "True"
        }

        test("use: names, aliases, siblings, *, and a module") {
            val d = folder(*assays)
            run(d, "use lab.assays.protein_conc\nprotein_conc(0.97)") shouldBe "1.0"
            run(d, "use lab.assays.protein_conc as pc, Plate\npc(0.97), Plate.kind") shouldBe "(1.0, 'plain')"
            run(d, "use lab.assays.*\nprotein_conc(0.97), BLANK") shouldBe "(1.0, 0.02)"
            run(d, "use lab.assays\nassays.BLANK") shouldBe "0.02"
            run(d, "use lab\ntype(lab).__name__") shouldBe "'module'"     // as `import lab`: lab.assays not loaded
            run(d, "use lab.assays.Plate.kind\nkind") shouldBe "'plain'"
        }

        test("a file's imports are its own: not the crate's, not other files'") {
            val d = folder(*assays, "lab/assays/extra.boa" to "crate lab.assays\ndef root(x):\n    return sqrt(x)")
            run(d, "from lab.assays import Plate\nPlate().rms([3, 4, 0, 0])") shouldBe "2.5"
            err(d, "from lab.assays import root\nroot(4)") shouldBe "NameError: name 'sqrt' is not defined"
            err(d, "from lab.assays import sqrt") shouldStartWith "ImportError: cannot import name 'sqrt' from 'lab.assays'"
        }

        test("_names are internal to the crate; * skips them and honors __all__") {
            val d = folder(*assays)
            err(d, "from lab.assays import _fit_line") shouldBe
                "ImportError: cannot import name '_fit_line' from 'lab.assays': it is internal to the crate"
            err(d, "import lab.assays\nlab.assays._fit_line") shouldBe
                "AttributeError: module 'lab.assays' has no attribute '_fit_line' visible outside it: it is internal to the crate"
            err(d, "use lab.assays._fit_line") shouldBe
                "ImportError: cannot import name '_fit_line' from 'lab.assays': it is internal to the crate"
            err(d, "from lab.assays import *\n_fit_line") shouldBe "NameError: name '_fit_line' is not defined"
            val e = folder(*assays, "lab/assays/public.boa" to "crate lab.assays\n__all__ = ['protein_conc']")
            run(e, "from lab.assays import *\nprotein_conc(0.97)") shouldBe "1.0"
            err(e, "from lab.assays import *\nPlate") shouldBe "NameError: name 'Plate' is not defined"
        }

        test("crate_path finds files shipped beside the crate, whatever the working directory") {
            val d = folder(
                "lab/assays/bsa-standards.csv" to "mg_per_ml,absorbance\n0,0.02\n1,0.97",
                "lab/assays/curve.boa" to """
                    crate lab.assays
                    def bsa_curve():
                        rows = crate_path("bsa-standards.csv").read_text().splitlines()[1:]
                        return [[float(x) for x in row.split(",")] for row in rows]
                """
            )
            val elsewhere = Files.createTempDirectory("boa-elsewhere-")
            run(elsewhere, "from lab.assays import bsa_curve\nbsa_curve()") { importPath.add(d) } shouldBe "[[0.0, 0.02], [1.0, 0.97]]"
            err(d, "from lab.assays import crate_path") shouldStartWith "ImportError: cannot import name 'crate_path'"   // each file's own
        }

        test("a crate file holds declarations only; the crate line comes first and matches the folder") {
            err(folder("lab/a/x.boa" to "crate lab.a\nprint('hi')"), "import lab.a") shouldBe
                "SyntaxError: lab/a/x.boa, line 2: a crate file holds declarations only (def, class, constants, imports); put statements that do something in a script"
            err(folder("lab/a/x.boa" to "crate lab.b\nX = 1"), "import lab.a") shouldBe
                "ImportError: lab/a/x.boa says crate lab.b, but its folder makes it crate lab.a"
            err(folder("lab/a/x.boa" to "crate lab.a\nfor i in range(3):\n    pass"), "import lab.a") shouldStartWith
                "SyntaxError: lab/a/x.boa, line 2: a crate file holds declarations only"
            err(folder("lab/a/x.boa" to "crate lab.a\ncrate lab.a"), "import lab.a") shouldBe
                "SyntaxError: lab/a/x.boa, line 2: a crate file has one crate line"
            err(folder("lab/a/x.boa" to "crate lab.a\na, b = 1, 2"), "import lab.a") shouldBe
                "SyntaxError: lab/a/x.boa, line 2: a crate file's assignment names its constants (NAME = value)"
            err(folder("lab/a/x.boa" to "crate lab.a\nfrom math import pi\npi = 3"), "import lab.a") shouldBe
                "SyntaxError: 'pi' is both imported into this crate file and declared in it; rename one"
        }

        test("crate-info.boa holds the crate line and a docstring only") {
            err(folder("lab/a/crate-info.boa" to "crate lab.a\nX = 1"), "import lab.a") shouldBe
                "SyntaxError: lab/a/crate-info.boa, line 2: crate-info.boa describes the crate (its crate line and a docstring); declarations go in the crate's other files"
            err(folder("lab/a/crate-info.boa" to "\"\"\"Doc.\"\"\""), "import lab.a") shouldBe
                "SyntaxError: lab/a/crate-info.boa: crate-info.boa needs the crate line (crate lab.a)"
            run(folder("lab/a/crate-info.boa" to "crate lab.a\n\"\"\"An empty crate.\"\"\""), "import lab.a\nlab.a.__doc__") shouldBe
                "'An empty crate.'"
        }

        test("declarations that each need the other first are an error naming them") {
            val d = folder("c/one.boa" to "crate c\nA = B + 1", "c/two.boa" to "crate c\nB = A + 1")
            err(d, "import c") shouldBe
                "ImportError: crate c: these declarations each need another first: A (c/one.boa, line 2) needs B; B (c/two.boa, line 2) needs A"
        }

        test("crates may not import each other in a loop") {
            val d = folder(
                "lab/assays/a.boa" to "crate lab.assays\nfrom lab.units import ML",
                "lab/units/u.boa" to "crate lab.units\nfrom lab.assays import X\nML = 1"
            )
            err(d, "import lab.assays") shouldBe
                "ImportError: crates can't import each other in a loop: lab.assays -> lab.units -> lab.assays"
        }

        test("a crate file run as a script says it holds declarations") {
            err(folder(), "crate lab.assays\nX = 1") shouldBe
                "SyntaxError: this is a crate file (crate lab.assays): it holds declarations for scripts to import (from lab.assays import ...), so there is nothing to run"
        }

        test("a crate file is not a module, and a plain module may sit beside the crate") {
            val d = folder(*assays, "lab/assays/notes.boa" to "TEXT = 'plain module'")
            err(d, "import lab.assays.fit") shouldBe
                "ModuleNotFoundError: No module named 'lab.assays.fit': lab/assays/fit.boa is part of crate lab.assays, so import from lab.assays"
            run(d, "from lab.assays import notes\nnotes.TEXT") shouldBe "'plain module'"
            run(d, "import lab.assays.notes\nlab.assays.notes.TEXT") shouldBe "'plain module'"
        }

        test("a crate's name and a module below it may not clash") {
            val d = folder("lab/top.boa" to "crate lab\nassays = 3", *assays)
            err(d, "import lab.assays") shouldBe
                "ImportError: 'assays' is both a name in crate lab and the module lab.assays; rename one"
        }

        test("use a.** brings in every crate below; one name in two crates is an error") {
            val d = folder(*assays, "lab/units/u.boa" to "crate lab.units\nML = 0.001")
            run(d, "use lab.**\nprotein_conc(0.97), ML") shouldBe "(1.0, 0.001)"
            val e = folder(*assays, "lab/units/u.boa" to "crate lab.units\nBLANK = 0")
            err(e, "use lab.**") shouldBe "ImportError: 'BLANK' is in both lab.assays and lab.units; import it by name"
        }

        test("crate and use are soft keywords, and Ki syntax only") {
            run(folder(), "use = 5\ncrate = 3\nuse + crate") shouldBe "8"
            err(folder(*assays), "# boa: python\nuse lab.assays.BLANK") shouldBe "SyntaxError: invalid syntax"
        }
    }
    context("relative use, and the script's own folder") {
        /** A lab's scripts: crates, a plain module, and scripts in project folders. */
        val project = arrayOf(
            "lab/units/units.boa" to "crate lab.units\nML = 0.001",
            "helpers.boa" to "WHERE = 'the scripts folder'",
            "projects/shared/plates.boa" to """
                crate projects.shared
                class Plate:
                    wells = 96
                def read_plate(name):
                    return name.upper()
            """,
            "projects/elisa/curve.boa" to "crate projects.elisa\ndef standard_curve():\n    return 'curve'",
            "projects/elisa/helpers.boa" to """
                WHERE = 'beside the ELISA scripts'
                def dilute(c, factor):
                    return c / factor
                if __name__ == "__main__":
                    print("self-check")
            """,
            "projects/elisa/plates/maps.boa" to """
                crate projects.elisa.plates
                use ../../shared/Plate
                class PlateMap(Plate):
                    pass
            """
        )

        /** Runs [src] as the script at [script] (relative to [dir]), which is also the import folder. */
        fun runAt(dir: Path, script: String?, src: String) =
            run(dir, src) { scriptPath = script?.let { dir.resolve(it) } }

        fun errAt(dir: Path, script: String?, src: String) =
            err(dir, src) { scriptPath = script?.let { dir.resolve(it) } }

        test("./ is the script's folder, ../ its parent; folders go down by /") {
            val d = folder(*project)
            runAt(d, "projects/elisa/run.boa", """
                use ./standard_curve
                use ./helpers/dilute
                use ./plates/PlateMap
                use ../shared/Plate, read_plate
                from lab.units import ML
                print(standard_curve(), dilute(10, 4), PlateMap.__name__, Plate.wells, read_plate('p1'), ML)
            """) shouldBe "curve 2.5 PlateMap 96 P1 0.001"
            runAt(d, "projects/elisa/runs/day1.boa", """
                use ../standard_curve
                use ../../shared/Plate as P
                from ..helpers import dilute
                print(standard_curve(), P.wells, dilute(9, 3))
            """) shouldBe "curve 96 3.0"
        }

        test("a crate file counts from its crate's folder") {
            val d = folder(*project)
            runAt(d, "projects/elisa/run.boa", "use ./plates/PlateMap\nuse ../shared/Plate\nissubclass(PlateMap, Plate)") shouldBe "True"
        }

        test("the script's folder is searched first, as in Python; one file is one module") {
            val d = folder(*project)
            runAt(d, "projects/elisa/run.boa", """
                import helpers
                use ./helpers as h
                print(helpers.WHERE, helpers.__name__, h is helpers)
            """) shouldBe "beside the ELISA scripts projects.elisa.helpers True"
            runAt(d, "run.boa", "import helpers\nhelpers.WHERE") shouldBe "'the scripts folder'"
            runAt(d, null, "use ./helpers\nhelpers.WHERE") shouldBe "'the scripts folder'"     // unsaved: the scripts folder
        }

        test("a crate never looks beside the script that uses it") {
            val d = folder(*project, "lab/where/w.boa" to "crate lab.where\nfrom helpers import WHERE\ndef where():\n    return WHERE")
            runAt(d, "projects/elisa/run.boa", "from lab.where import where\nwhere()") shouldBe "'the scripts folder'"
        }

        test("a script outside the import folder, or in a folder that is not a valid name, starts from its own folder") {
            val d = folder(*project, "projects/2026-10/near.boa" to "X = 'near'")
            runAt(d, "projects/2026-10/run.boa", "import near\nuse ./near as n\nnear.X, n is near") shouldBe "('near', True)"
            errAt(d, "projects/2026-10/run.boa", "use ../shared/Plate") shouldBe
                "ImportError: use ../shared/Plate: ../ goes above the scripts folder"
            val elsewhere = folder("near.boa" to "X = 'elsewhere'")
            run(d, "import near\nnear.X") { scriptPath = elsewhere.resolve("run.boa") } shouldBe "'elsewhere'"
        }

        test("errors say what went wrong in the path's own terms") {
            val d = folder(*project)
            errAt(d, "projects/elisa/run.boa", "use ../../../x") shouldBe
                "ImportError: use ../../../x: ../ goes above the scripts folder"
            errAt(d, "projects/elisa/run.boa", "use ./nothing/X") shouldBe
                "ModuleNotFoundError: use ./nothing/X: there is no module or crate at ./nothing"
            errAt(d, "projects/elisa/run.boa", "use ./nothing") shouldBe
                "ImportError: use ./nothing: ./ has no module, crate or name 'nothing'"
            errAt(d, "projects/elisa/run.boa", "use ../shared.Plate") shouldBe
                "SyntaxError: a relative use separates folders with /, never dots: use ../shared/Plate"
            errAt(d, "run.boa", "use ./*") shouldBe            // in the scripts folder itself there is no crate to name
                "ImportError: use ./* names no folder; name one, as in use ./plates/*"
            errAt(d, "projects/elisa/run.boa", "# boa: python\nfrom ..shared import Plate") shouldBe
                "ImportError: attempted relative import with no known parent package"
        }

        test("wildcards after a path") {
            val d = folder(*project)
            runAt(d, "projects/elisa/run.boa", "use ../shared/*\nPlate.wells, read_plate('x')") shouldBe "(96, 'X')"
            runAt(d, "projects/elisa/run.boa", "use ./*\nstandard_curve()") shouldBe "'curve'"    // the crate in this folder
        }

        test("additive: use ..x, without the slash, is still a range") {
            run(folder(), "use = 1\nx = 3\nlist(use ..x)") shouldBe "[1, 2, 3]"
        }
    }
})
