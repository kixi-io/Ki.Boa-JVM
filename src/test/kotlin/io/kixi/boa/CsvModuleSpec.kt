package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files

/**
 * `csv` (CHANGELOG, "re, json and csv"): what the CPython cross-check
 * (`csv_cases.txt`) cannot show. That is Boa's own values in rows, the
 * module state each interpreter keeps for itself (CPython's is one per
 * process), files read through the host's working directory, and Boa's
 * documented deviations.
 */
class CsvModuleSpec : FunSpec({

    fun error(src: String): String = shouldThrow<BoaError> { runBoa(src) }.render()

    context("Boa's own values in rows") {
        test("quantities and Dec are written as str() writes them") {
            runBoa(
                """
                import csv, io
                s = io.StringIO()
                n = csv.writer(s).writerow(['A1', 250uL, Dec('0.50'), 0.1])
                s.getvalue(), n
                """.trimIndent()
            ) shouldBe "('A1,250µℓ,0.50,0.1\\r\\n', 19)"
        }

        test("QUOTE_NONNUMERIC leaves Dec unquoted and quotes a quantity, which is not a plain number") {
            runBoa(
                """
                import csv, io
                s = io.StringIO()
                n = csv.writer(s, quoting=csv.QUOTE_NONNUMERIC).writerow([Dec('1.5'), 5mL, 2])
                s.getvalue()
                """.trimIndent()
            ) shouldBe "'1.5,\"5mℓ\",2\\r\\n'"
        }
    }

    context("each interpreter keeps its own module state") {
        test("registered dialects and the field size limit stay in the interpreter that set them") {
            val a = Interpreter()
            val b = Interpreter()
            a.execProgram("import csv\ncsv.register_dialect('semi', delimiter=';')\ncsv.field_size_limit(10)\nnames = csv.list_dialects()")
            b.execProgram("import csv\nnames = csv.list_dialects()\nlimit = csv.field_size_limit()")
            a["names"] shouldBe listOf("excel", "excel-tab", "unix", "semi")
            b["names"] shouldBe listOf("excel", "excel-tab", "unix")
            b["limit"].toString() shouldBe "131072"
        }
    }

    context("files") {
        test("a plate-reader export read with DictReader from the working directory") {
            val dir = Files.createTempDirectory("boa-csv-")
            Files.writeString(
                dir.resolve("plate.csv"),
                "Well,Sample,OD600\r\nA1,blank,0.048\r\nA2,\"BSA, 1 mg/mL\",0.512\r\nA3,\"BSA, 2 mg/mL\",0.991\r\n"
            )
            val boa = Interpreter()
            boa.workingDirectory = dir
            boa.execProgram(
                """
                import csv
                with open('plate.csv', newline='') as f:
                    rows = list(csv.DictReader(f))
                blank = float(rows[0]['OD600'])
                corrected = {r['Sample']: round(float(r['OD600']) - blank, 3) for r in rows[1:]}
                with open('corrected.csv', 'w', newline='') as f:
                    w = csv.writer(f)
                    w.writerow(['Sample', 'OD600'])
                    w.writerows(corrected.items())
                """.trimIndent()
            )
            boa["corrected"].toString() shouldBe "{'BSA, 1 mg/mL': 0.464, 'BSA, 2 mg/mL': 0.943}"
            Files.readString(dir.resolve("corrected.csv")) shouldBe
                "Sample,OD600\r\n\"BSA, 1 mg/mL\",0.464\r\n\"BSA, 2 mg/mL\",0.943\r\n"
        }
    }

    context("documented deviations") {
        test("DictWriter lists unknown fields in the dict's order (CPython's set order varies by run)") {
            error("import csv, io\ncsv.DictWriter(io.StringIO(), ['well']).writerow({'b': 1, 'well': 'A1', 'a': 2})") shouldBe
                "ValueError: dict contains fields not in fieldnames: 'b', 'a'"
        }

        test("csv.Error is shared by every interpreter, so it is immutable") {
            error("import csv\ncsv.Error.note = 1") shouldBe "TypeError: cannot set 'note' attribute of immutable type 'Error'"
        }

        test("a dialect object's attributes are read-only, as in CPython") {
            error("import csv\ncsv.get_dialect('excel').delimiter = ';'") shouldBe
                "AttributeError: attribute 'delimiter' of '_csv.Dialect' objects is not writable"
        }
    }
})
