package io.kixi.boa

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * `Input.locatedChunks` — the E1 enabler. Chunk *content* has long been pinned
 * indirectly by every spec that runs multi-chunk programs; these tests pin the
 * 1-based start lines and the guarantee that [Input.fileChunks] is exactly
 * `locatedChunks(...).map { it.src }`.
 *
 * The helper renders results as `"line: first-source-line"` so a failure shows
 * the whole shape at once instead of one index.
 */
class LocatedChunksSpec : FunSpec({

    // "startLine: <first line of chunk src>" per chunk — compact and readable
    // in Kotest's diff when something drifts.
    fun locate(src: String): List<String> =
        Input.locatedChunks(src.split("\n"))
            .map { "${it.startLine}: ${it.src.lineSequence().first()}" }

    context("Start lines") {

        test("simple statements, one per line") {
            locate("""
                a = 1
                b = 2
                c = 3
            """.trimIndent()) shouldBe listOf("1: a = 1", "2: b = 2", "3: c = 3")
        }

        test("blank lines advance the count without producing chunks") {
            locate("""
                a = 1


                b = 2
            """.trimIndent()) shouldBe listOf("1: a = 1", "4: b = 2")
        }

        test("leading blank lines") {
            locate("\n\nx = 1") shouldBe listOf("3: x = 1")
        }

        test("a block chunk starts at its header line") {
            locate("""
                x = 1

                def f():
                    return x

                y = f()
            """.trimIndent()) shouldBe listOf("1: x = 1", "3: def f():", "6: y = f()")
        }

        test("a class with methods is one chunk at the class line") {
            locate("""
                class Person:
                    def __init__(self, name):
                        self.name = name

                    def greet(self):
                        return self.name

                p = Person("Ada")
            """.trimIndent()) shouldBe listOf("1: class Person:", "8: p = Person(\"Ada\")")
        }

        test("elif and else attach to the prior chunk") {
            locate("""
                if a:
                    x = 1
                elif b:
                    x = 2
                else:
                    x = 3
                done = True
            """.trimIndent()) shouldBe listOf("1: if a:", "7: done = True")
        }
    }

    context("Trivia handling") {

        test("a comment between top-level statements is its own chunk, at its line") {
            locate("""
                a = 1
                # boa: python
                b = 2
            """.trimIndent()) shouldBe listOf("1: a = 1", "2: # boa: python", "3: b = 2")
        }

        test("a comment inside a continuing block stays in the block's chunk") {
            val chunks = Input.locatedChunks(
                """
                def f():
                    a = 1
                    # inner comment
                    return a

                x = f()
                """.trimIndent().split("\n")
            )
            chunks.map { it.startLine } shouldBe listOf(1, 6)
            chunks[0].src shouldBe "def f():\n    a = 1\n    # inner comment\n    return a"
        }

        test("a comment after a block, before a top-level statement, is its own chunk") {
            locate("""
                def f():
                    return 1
                # between
                x = f()
            """.trimIndent()) shouldBe listOf("1: def f():", "3: # between", "4: x = f()")
        }
    }

    context("Continuations") {

        test("bracketed continuation spans lines; the next chunk's line is right") {
            locate("""
                xs = [
                    1,
                    2,
                ]
                y = 5
            """.trimIndent()) shouldBe listOf("1: xs = [", "5: y = 5")
        }

        test("backslash continuation joins lines") {
            locate("a = 1 + \\\n    2\nb = 3") shouldBe listOf("1: a = 1 + \\", "3: b = 3")
        }
    }

    context("Equivalence") {

        test("fileChunks is exactly the located chunks' sources") {
            val src = """
                # boa: full
                x = 1

                class A:
                    limit = 10
                    # inner
                    def m(self):
                        return limit

                ys = [
                    1,
                    2,
                ]
                # trailing comment
                z = A().m()
            """.trimIndent().split("\n")

            Input.fileChunks(src) shouldBe Input.locatedChunks(src).map { it.src }
        }
    }
})