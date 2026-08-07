package io.kixi.boa

import io.kixi.boa.expr.TypeError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Parameter and return annotation enforcement — the `TYPE_ENFORCEMENT`
 * extension completed from variables (`x: int = 5`, already covered
 * elsewhere) to signatures (`def f(x: int) -> str`).
 *
 * The contract under test: annotations are captured at the *def site* under
 * enforcement — entry values checked at call time with a parameter-specific
 * message, defaults checked at def time, annotated parameters armed for body
 * reassignment through the same machinery as annotated variables, and return
 * annotations checked on every exit including the implicit `None`. `*args` /
 * `**kwargs` annotations and the strict Python subset stay
 * evaluated-and-discarded, exactly CPython.
 */
class ParamEnforcementSpec : FunSpec({

    context("Entry checks") {

        test("well-typed calls pass — positional, keyword, and default fill") {
            runBoa("""
                def clamp(v: int, lo: int = 0) -> int:
                    return lo if v < lo else v
                say clamp(5)
                say clamp(-3)
                say clamp(-3, lo=-10)
            """.trimIndent()) shouldBe "5\n0\n-3"
        }

        test("a wrong positional argument names the parameter and function") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def double(x: int) -> int:
                        return x * 2
                    double("no")
                """.trimIndent())
            }
            e.detail shouldBe
                    "cannot pass value of type 'str' to parameter 'x: int' of double()"
        }

        test("a wrong keyword argument is checked the same way") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def scale(v: int, factor: float = 1.0):
                        return v * factor
                    scale(3, factor="big")
                """.trimIndent())
            }
            e.detail shouldBe
                    "cannot pass value of type 'str' to parameter 'factor: float' of scale()"
        }

        test("keyword-only parameters are enforced") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def f(*, k: int):
                        return k
                    f(k="s")
                """.trimIndent())
            }
            e.detail shouldBe
                    "cannot pass value of type 'str' to parameter 'k: int' of f()"
        }

        test("methods report their qualified name") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    class Person:
                        def __init__(self, name: str):
                            self.name = name
                    Person(42)
                """.trimIndent())
            }
            e.detail shouldBe
                    "cannot pass value of type 'int' to parameter 'name: str' of Person.__init__()"
        }

        test("unannotated parameters stay unchecked beside annotated ones") {
            runBoa("""
                def mix(a, b: int, c):
                    return [a, b, c]
                say mix("x", 2, None)
            """.trimIndent()) shouldBe "['x', 2, None]"
        }
    }

    context("Def-time checks") {

        test("a default violating its annotation fails at the def") {
            val e = shouldThrow<TypeError> {
                runBoa("""def f(x: int = "oops"): pass""")
            }
            e.detail shouldBe
                    "default value of type 'str' does not satisfy parameter 'x: int' of f()"
        }

        test("a non-type parameter annotation is rejected") {
            val e = shouldThrow<TypeError> {
                runBoa("""def f(x: "hint"): pass""")
            }
            e.detail shouldBe "annotations must be types, not 'str'"
        }

        test("a non-type return annotation is rejected") {
            val e = shouldThrow<TypeError> {
                runBoa("""def f() -> 5: pass""")
            }
            e.detail shouldBe "annotations must be types, not 'int'"
        }
    }

    context("Body reassignment") {

        test("an annotated parameter is armed like an annotated variable") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def f(x: int):
                        x = "drift"
                        return x
                    f(1)
                """.trimIndent())
            }
            e.detail shouldBe
                    "cannot assign value of type 'str' to variable 'x: int'"
        }

        test("well-typed reassignment is fine") {
            runBoa("""
                def f(x: int):
                    x = x + 1
                    return x
                say f(1)
            """.trimIndent()) shouldBe "2"
        }
    }

    context("Return checks") {

        test("an explicit return violating -> fails") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def f() -> int:
                        return "s"
                    f()
                """.trimIndent())
            }
            e.detail shouldBe "cannot return value of type 'str' from f() -> int"
        }

        test("falling off the end of -> int is an implicit None violation") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def f() -> int:
                        pass
                    f()
                """.trimIndent())
            }
            e.detail shouldBe "cannot return value of type 'NoneType' from f() -> int"
        }

        test("a method's return check reports the qualified name") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    class Person:
                        def age(self) -> int:
                            return "old"
                    Person().age()
                """.trimIndent())
            }
            e.detail shouldBe
                    "cannot return value of type 'str' from Person.age() -> int"
        }
    }

    context("What stays unenforced") {

        test("*args and **kwargs annotations are evaluated and discarded") {
            runBoa("""
                def f(*args: int, **kwargs: int):
                    return len(args) + len(kwargs)
                say f("a", "b", c="d")
            """.trimIndent()) shouldBe "3"
        }

        test("lambdas cannot carry annotations and are unaffected") {
            runBoa("""
                g = lambda x: x * 2
                say g("ab")
            """.trimIndent()) shouldBe "abab"
        }

        test("the strict Python subset evaluates and discards, exactly CPython") {
            val boa = Interpreter(Capabilities.PYTHON)
            boa.execProgram("""
                def double(x: int) -> int:
                    return x * 2
                result = double("no")
            """.trimIndent())
            boa.getKotlin("result") shouldBe "nono"
        }
    }
})