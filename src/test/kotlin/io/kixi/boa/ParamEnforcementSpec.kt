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
 *
 * Also under test: rule-style annotations (`age: int in 0..150`) at every
 * enforcement point, with the two message families the interpreter selects
 * between — the constraint wording (`200 violates param '…'`) when the
 * rule's base type accepted the value, the type wording (`can't pass …`)
 * when it didn't. Boa's own messages speak in contractions (`can't`,
 * `doesn't`) and say `param`; messages with CPython counterparts stay
 * byte-exact elsewhere. Do not normalize either register into the other.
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
                    "can't pass value of type 'str' to param 'x: int' of double()"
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
                    "can't pass value of type 'str' to param 'factor: float' of scale()"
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
                    "can't pass value of type 'str' to param 'k: int' of f()"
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
                    "can't pass value of type 'int' to param 'name: str' of Person.__init__()"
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
                    "default value of type 'str' doesn't satisfy param 'x: int' of f()"
        }

        test("a non-type parameter annotation is rejected") {
            val e = shouldThrow<TypeError> {
                runBoa("""def f(x: 3.5): pass""")
            }
            e.detail shouldBe "annotations must be types, not 'float'"
        }

        test("a string annotation is a forward reference, looked up at the first call") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def f(x: "Plate") -> "Plate": return x
                    class Plate: pass
                    f(Plate())
                    f(3)
                """.trimIndent())
            }
            e.detail shouldBe "can't pass value of type 'int' to param 'x: Plate' of f()"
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
                    "can't assign value of type 'str' to variable 'x: int'"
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
            e.detail shouldBe "can't return value of type 'str' from f() -> int"
        }

        test("falling off the end of -> int is an implicit None violation") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def f() -> int:
                        pass
                    f()
                """.trimIndent())
            }
            e.detail shouldBe "can't return value of type 'NoneType' from f() -> int"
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
                    "can't return value of type 'str' from Person.age() -> int"
        }
    }

    context("Rule constraints") {

        test("a value satisfying base and constraint flows through") {
            runBoa("""
                def set_age(age: int in 0..150) -> int:
                    return age
                say set_age(150)
            """.trimIndent()) shouldBe "150"
        }

        test("a constraint violation names the value, the rule, and the function") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def set_age(age: int in 0..150):
                        return age
                    set_age(200)
                """.trimIndent())
            }
            e.detail shouldBe "200 violates param 'age: int in 0..150' of set_age()"
        }

        test("a base-type failure on a rule speaks the type wording") {
            // The discriminator: base checked before constraint, and a base
            // miss is a *type* failure even when the annotation is a rule.
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def set_age(age: int in 0..150):
                        return age
                    set_age("old")
                """.trimIndent())
            }
            e.detail shouldBe
                    "can't pass value of type 'str' to param 'age: int in 0..150' of set_age()"
        }

        test("an exclusive range renders inclusively: 0..<150 shows as 0..149") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def f(x: int in 0..<150):
                        return x
                    f(150)
                """.trimIndent())
            }
            e.detail shouldBe "150 violates param 'x: int in 0..149' of f()"
        }

        test("matches constrains str params; values and patterns repr quoted") {
            runBoa("""
                def tag(name: str matches r"[a-z]+"):
                    return name
                say tag("abc")
            """.trimIndent()) shouldBe "abc"
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def tag(name: str matches r"[a-z]+"):
                        return name
                    tag("ABC")
                """.trimIndent())
            }
            e.detail shouldBe "'ABC' violates param 'name: str matches '[a-z]+'' of tag()"
        }

        test("comparison constraints carry their operator") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def root(n: int >= 0):
                        return n
                    root(-4)
                """.trimIndent())
            }
            e.detail shouldBe "-4 violates param 'n: int >= 0' of root()"
        }

        test("a default violating its constraint fails at the def") {
            val e = shouldThrow<TypeError> {
                runBoa("""def f(age: int in 0..150 = 200): pass""")
            }
            e.detail shouldBe "default 200 violates param 'age: int in 0..150' of f()"
        }

        test("body reassignment of a rule param uses the variable wording") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def f(age: int in 0..150):
                        age = 200
                    f(30)
                """.trimIndent())
            }
            e.detail shouldBe "200 violates 'age: int in 0..150'"
        }

        test("return constraints check the returned value") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def double_age(a: int) -> int in 0..150:
                        return a * 2
                    double_age(100)
                """.trimIndent())
            }
            e.detail shouldBe
                    "200 violates return constraint: double_age() -> int in 0..150"
        }

        test("early binding: the rule holds the operand's value at annotation time") {
            // Rebinding `allowed` later must not move the rule — and the
            // message renders the *evaluated* operand, so it shows the list
            // actually checked, not the name it was written against.
            val e = shouldThrow<TypeError> {
                runBoa("""
                    allowed = ["a", "b"]
                    def f(x: str in allowed):
                        return x
                    allowed = ["a", "b", "c"]
                    f("c")
                """.trimIndent())
            }
            e.detail shouldBe "'c' violates param 'x: str in ['a', 'b']' of f()"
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