package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files

/**
 * `json` (CHANGELOG, "re, json and csv"): what the CPython cross-check
 * (`json_cases.txt`) cannot show. That is Boa's own values (quantities,
 * `Dec`), which are not JSON types, Boa's documented deviations, and depths
 * past the JVM's stack.
 */
class JsonModuleSpec : FunSpec({

    fun error(src: String): String = shouldThrow<BoaError> { runBoa(src) }.render()

    context("Boa's own values") {
        test("quantities and Dec are not JSON types: CPython's TypeError") {
            error("import json\njson.dumps({'vol': 5mL})") shouldBe "TypeError: Object of type Quantity is not JSON serializable"
            error("import json\njson.dumps([Dec('1.50')])") shouldBe "TypeError: Object of type Dec is not JSON serializable"
        }

        test("default turns them into JSON values") {
            runBoa("import json\njson.dumps({'vol': 5mL, 'conc': Dec('1.50')}, default=str, ensure_ascii=False)") shouldBe
                "'{\"vol\": \"5mℓ\", \"conc\": \"1.50\"}'"
            runBoa("import json\njson.dumps({'conc': Dec('1.50')}, default=float)") shouldBe "'{\"conc\": 1.5}'"
        }

        test("parse_float=Dec reads numbers exactly") {
            runBoa("import json\njson.loads('{\"od\": 0.1, \"n\": 3}', parse_float=Dec)") shouldBe "{'od': Dec('0.1'), 'n': 3}"
        }

        test("an encoder class for lab values") {
            runBoa(
                """
                import json
                class LabEncoder(json.JSONEncoder):
                    def default(self, o):
                        if isinstance(o, Quantity):
                            return {'value': str(o.value), 'unit': o.unit}
                        if isinstance(o, Dec):
                            return str(o)
                        return super().default(o)

                json.dumps({'sample': 'S1', 'volume': 250uL, 'conc': Dec('0.50')}, cls=LabEncoder)
                """.trimIndent()
            ) shouldBe "'{\"sample\": \"S1\", \"volume\": {\"value\": \"250\", \"unit\": \"\\\\u00b5\\\\u2113\"}, \"conc\": \"0.50\"}'"
        }
    }

    context("files") {
        test("dump and load round-trip a plate through a file") {
            val dir = Files.createTempDirectory("boa-json-")
            val boa = Interpreter()
            boa.workingDirectory = dir
            boa.execProgram(
                """
                import json
                plate = {'id': 'P07', 'wells': {'A1': 0.048, 'A2': 0.512}, 'read_at': None}
                with open('plate.json', 'w') as f:
                    json.dump(plate, f, indent=2, sort_keys=True)
                with open('plate.json') as f:
                    same = json.load(f) == plate
                """.trimIndent()
            )
            boa["same"] shouldBe true
            Files.readString(dir.resolve("plate.json")) shouldBe
                "{\n  \"id\": \"P07\",\n  \"read_at\": null,\n  \"wells\": {\n    \"A1\": 0.048,\n    \"A2\": 0.512\n  }\n}"
        }
    }

    context("documented deviations") {
        test("JSONDecodeError takes its arguments by position only, as Boa's built-in exceptions do") {
            error("import json\njson.JSONDecodeError(msg='x', doc='y', pos=0)") shouldBe
                "TypeError: JSONDecodeError() takes no keyword arguments"
            runBoa("import json\nstr(json.JSONDecodeError('x', 'y', 0))") shouldBe "'x: line 1 column 1 (char 0)'"
        }

        test("the classes are shared by every interpreter, so they are immutable") {
            error("import json\njson.JSONEncoder.indent = 2") shouldBe
                "TypeError: cannot set 'indent' attribute of immutable type 'JSONEncoder'"
        }

        test("a cls with its own __init__ is called without keywords, so options other than the defaults are refused") {
            val mine = """
                import json
                class Mine(json.JSONEncoder):
                    def __init__(self, **kw):
                        super().__init__(**kw)
                        self.calls = 0
                    def default(self, o):
                        self.calls += 1
                        return sorted(o)

            """.trimIndent()
            runBoa(mine + "\njson.dumps([{2, 1}], cls=Mine)") shouldBe "'[[1, 2]]'"
            error(mine + "\njson.dumps([1], cls=Mine, indent=2)") shouldBe
                "NotImplementedError: options (indent) for cls=Mine, whose own __init__ cannot receive them; set them in its __init__"
        }

        test("nesting past the JVM's stack is a RecursionError") {
            error("import json\njson.loads('[' * 200000 + ']' * 200000)") shouldBe
                "RecursionError: maximum recursion depth exceeded while decoding a JSON document"
            error("import json\nl = []\nfor i in range(200000):\n    l = [l]\n\njson.dumps(l)") shouldBe
                "RecursionError: maximum recursion depth exceeded while encoding a JSON object"
        }
    }
})
