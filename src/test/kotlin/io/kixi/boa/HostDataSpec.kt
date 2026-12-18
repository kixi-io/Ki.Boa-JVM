package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.KeyError
import io.kixi.boa.expr.TypeError
import io.kixi.kd.KD
import io.kixi.kd.Tag
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.nio.file.Files

/**
 * What a host's data looks like in Boa (`docs/BoaRevDB-design.md`): KD tags
 * through Python members ([io.kixi.boa.expr.BoaTag]), query rows
 * ([Interop.row]), objects a host binds ([BoaHostObject]), and `ki.kd` /
 * `ki.io.read_kd` / `write_kd`. LabNexus's `db` is built from these; its own
 * tests run the RevDB lessons against a real database.
 */
class HostDataSpec : FunSpec({

    fun run(interp: Interpreter, src: String): List<String> = interp.execProgram(src)

    test("a KD tag in Boa: name, values, attributes, children, KD text") {
        val i = Interpreter()
        i["t"] = KD.read("compound \"aspirin\" mw=180.16Da logP=1.2bd chem:smiles=\"CC(=O)O\" {\n    well \"A1\"\n    well \"B2\"\n}")
        run(i, "t.name, t.value, t.values") shouldBe listOf("('compound', 'aspirin', ['aspirin'])")
        run(i, "t['mw'], t['chem:smiles'], t.get('none', 0), 'logP' in t, 'x' in t") shouldBe
                listOf("(180.16Da, 'CC(=O)O', 0, True, False)")
        run(i, "len(t), [c.value for c in t], t.child('well').value, len(t.children_named('well'))") shouldBe
                listOf("(2, ['A1', 'B2'], 'A1', 2)")
        run(i, "type(t).__name__, str(t.child('well'))") shouldBe listOf("('Tag', 'well \"A1\"')")
        shouldThrow<KeyError> { run(i, "t['missing']") }
    }

    test("changes made in Boa change the host's tag itself") {
        val i = Interpreter()
        val tag = KD.read("sample \"S1\"")
        i["t"] = tag
        run(i, "from ki.kd import Tag\nt['conc'] = 5\nt.value = 'S2'\nt.add(Tag('note', 'checked'))\ndel t['conc']\nt['vol'] = 2")
        (i.getKotlin("t") as Tag) shouldBeSameInstanceAs tag
        tag.toString() shouldBe KD.read("sample \"S2\" vol=2 {\n    note \"checked\"\n}").toString()
        run(i, "t is t, t.child('note') is t.child('note')") shouldBe listOf("(True, True)")
    }

    test("ki.kd reads and writes KD; ki.io reads and writes KD files") {
        val dir = Files.createTempDirectory("boa-kd")
        val i = Interpreter()
        i.workingDirectory = dir
        run(i, "from ki.kd import Tag, read, read_all\nt = Tag('plate', 'P1', wells=96, reader='M1000')\nstr(t)") shouldBe
                listOf("'plate \"P1\" wells=96 reader=\"M1000\"'")
        run(i, "import ki.io\nki.io.write_kd(t, 'p.kd')\nki.io.read_kd('p.kd')['wells']") shouldBe listOf("96")
        run(i, "[x.name for x in read_all('a 1\\nb 2')]") shouldBe listOf("['a', 'b']")
        shouldThrow<BoaError> { run(i, "read('a = = 1')") }.kind shouldBe "ValueError"
    }

    test("a query row: by column, by position, by attribute, unpacked, as a dict") {
        val i = Interpreter()
        i["rows"] = listOf(Interop.row(listOf("name", "mw"), listOf("aspirin", io.kixi.uom.Quantity.parse("180.16Da"))))
        run(i, "r = rows[0]\nr['name'], r[1], r.name, r[-1], len(r), r.keys()") shouldBe
                listOf("('aspirin', 180.16Da, 'aspirin', 180.16Da, 2, ['name', 'mw'])")
        run(i, "for name, mw in rows:\n    name\n") shouldBe listOf("'aspirin'")
        run(i, "dict(r), r, r[0:1]") shouldBe listOf("({'name': 'aspirin', 'mw': 180.16Da}, Row(name='aspirin', mw=180.16Da), ('aspirin',))")
        shouldThrow<BoaError> { run(i, "r['x']") }.render() shouldBe "IndexError: No item with that key"
        shouldThrow<BoaError> { run(i, "r.x") }.render() shouldBe "AttributeError: 'Row' object has no attribute 'x'"
    }

    test("a host object: methods with Python's argument binding, properties, type and errors") {
        class Lab : BoaHostObject("Lab") {
            var last: Map<String, Any?> = emptyMap()
            init {
                property("label") { "bench 3" }
                method("weigh", "sample", "unit?") { a -> "${a.string("sample")} in ${a["unit"] ?: "mg"}" }
                method("query", "text", keywords = true) { a -> last = a.keywords; a.keywords.size }
                method("fail") { throw hostError("LabError", "the balance is offline") }
            }
        }
        val lab = Lab()
        val i = Interpreter()
        i["lab"] = lab
        run(i, "lab.label, lab.weigh('S1'), lab.weigh(unit='g', sample='S2')") shouldBe listOf("('bench 3', 'S1 in mg', 'S2 in g')")
        run(i, "lab.query('x', n=5, conc=2.5mM)") shouldBe listOf("2")
        lab.last["n"] shouldBe 5L
        run(i, "type(lab).__name__, type(lab) is type(lab), repr(lab)") shouldBe listOf("('Lab', True, '<Lab object>')")
        shouldThrow<TypeError> { run(i, "lab.weigh()") }.detail shouldBe "weigh() missing required argument 'sample' (pos 1)"
        shouldThrow<BoaError> { run(i, "lab.nothing") }.render() shouldBe "AttributeError: 'Lab' object has no attribute 'nothing'"
        run(i, "try:\n    lab.fail()\nexcept Exception as e:\n    type(e).__name__, str(e)\n") shouldBe
                listOf("('LabError', 'the balance is offline')")
        shouldThrow<BoaError> { run(i, "lab.fail()") }.render() shouldStartWith "LabError: the balance"
    }

    test("a host binds its error's class so scripts catch it by name") {
        class Lab : BoaHostObject("Lab") {
            init { method("fail") { throw hostError("BenchError", "the balance is offline") } }
        }
        val i = Interpreter()
        i["lab"] = Lab()
        i["BenchError"] = BoaHostObject.errorType("BenchError")
        run(i, "try:\n    lab.fail()\nexcept BenchError as e:\n    str(e), isinstance(e, Exception), type(e) is BenchError\n") shouldBe
                listOf("('the balance is offline', True, True)")
        // Another kind is not caught by it, and a second interpreter sees the same class.
        run(i, "try:\n    1 / 0\nexcept BenchError:\n    'wrong'\nexcept ZeroDivisionError:\n    'right'\n") shouldBe listOf("'right'")
        BoaHostObject.errorType("BenchError") shouldBeSameInstanceAs BoaHostObject.errorType("BenchError")
    }
})
