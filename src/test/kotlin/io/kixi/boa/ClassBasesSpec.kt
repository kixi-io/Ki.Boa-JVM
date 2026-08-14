package io.kixi.boa

import io.kixi.boa.expr.TypeError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Cross-check suite for class base validation and C3 linearization (review
 * issue #7, `BoaClass.linearize`).
 *
 * Duplicate direct bases used to slip past the C3 merge and produce an MRO
 * containing the base twice — a silently wrong MRO rather than an error.
 * Every expected value and message below was probed against CPython 3.12.3,
 * including two subtleties: the duplicate check is by *identity* (two
 * distinct classes sharing a name are legal bases), and CPython's
 * inconsistent-MRO message really does contain an embedded newline.
 */
class ClassBasesSpec : FunSpec({

    fun run(src: String): List<String> = Interpreter().execProgram(src)

    context("duplicate direct bases raise at class creation") {
        test("the immediate duplicate") {
            shouldThrow<TypeError> {
                run(
                    """
                    class A:
                        pass
                    class C(A, A):
                        pass
                    """.trimIndent()
                )
            }.render() shouldBe "TypeError: duplicate base class A"
        }
        test("a duplicate separated by another base names the repeated class") {
            shouldThrow<TypeError> {
                run(
                    """
                    class A:
                        pass
                    class B:
                        pass
                    class C(A, B, A):
                        pass
                    """.trimIndent()
                )
            }.render() shouldBe "TypeError: duplicate base class A"
        }
        test("identity, not name: distinct same-named classes are legal bases") {
            run(
                """
                class A:
                    pass
                A1 = A
                class A:
                    pass
                class OK(A1, A):
                    pass
                isinstance(OK(), OK)
                """.trimIndent()
            ) shouldBe listOf("True")
        }
    }

    context("inconsistent hierarchies still raise, byte-exact") {
        test("a base preceding its own subclass cannot linearize") {
            shouldThrow<TypeError> {
                run(
                    """
                    class A:
                        pass
                    class B2(A):
                        pass
                    class E(A, B2):
                        pass
                    """.trimIndent()
                )
            }.render() shouldBe
                    "TypeError: Cannot create a consistent method resolution\n" +
                    "order (MRO) for bases A, B2"
        }
    }

    context("valid hierarchies are unchanged") {
        test("the diamond resolves left-first through C3") {
            run(
                """
                class A:
                    pass
                class L(A):
                    def who(self):
                        return 'L'
                class R(A):
                    def who(self):
                        return 'R'
                class D(L, R):
                    pass
                D().who()
                """.trimIndent()
            ) shouldBe listOf("'L'")
        }
        test("single inheritance and method lookup are untouched") {
            run(
                """
                class Animal:
                    def speak(self):
                        return 'generic'
                class Dog(Animal):
                    pass
                Dog().speak()
                """.trimIndent()
            ) shouldBe listOf("'generic'")
        }
    }
})