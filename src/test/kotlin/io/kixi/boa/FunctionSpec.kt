package io.kixi.boa

import io.kixi.boa.expr.RecursionError
import io.kixi.boa.expr.SyntaxError
import io.kixi.boa.expr.TypeError
import io.kixi.boa.expr.UnboundLocalError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * Functions (`def`) — CPython semantics: binding, defaults evaluated once,
 * star-args and kwargs, keyword calls and unpacking, LEGB scoping, closures,
 * global/nonlocal, recursion, and CPython's exact error messages.
 */
class FunctionSpec : FunSpec({

    context("Definition and calling") {

        test("define, call, return") {
            runBoa("""
                def add(a, b):
                    return a + b
                say add(2, 3)
            """.trimIndent()) shouldBe "5"
        }

        test("no return means None (call echoes nothing)") {
            runBoa("""
                def noop(x):
                    x + 1
                noop(1)
                say "after"
            """.trimIndent()) shouldBe "after"
        }

        test("bare return returns None") {
            runBoa("""
                def f():
                    return
                say f()
            """.trimIndent()) shouldBe "None"
        }

        test("expression statements inside a body never echo") {
            runBoa("""
                def f():
                    42
                    "loud"
                    return 1
                f()
            """.trimIndent()) shouldBe "1"
        }

        test("recursion: fib") {
            runBoa("""
                def fib(n):
                    if n < 2:
                        return n
                    return fib(n - 1) + fib(n - 2)
                say fib(10)
            """.trimIndent()) shouldBe "55"
        }

        test("functions are first-class values") {
            runBoa("""
                def double(x):
                    return x * 2
                twice = double
                say twice(21)
            """.trimIndent()) shouldBe "42"
        }

        test("type and repr") {
            runBoa("""
                def f():
                    return 1
                say type(f)
            """.trimIndent()) shouldBe "<class 'function'>"
            runBoa("""
                def f():
                    return 1
                say str(f)[0:10]
            """.trimIndent()) shouldBe "<function "
        }

        test("when structures work inside functions") {
            runBoa("""
                def grade(score):
                    return when score:
                        in 90..100: "A"
                        in 80..89: "B"
                        else: "F"
                say grade(85)
            """.trimIndent()) shouldBe "B"
        }

        test("return inside a loop exits the function") {
            runBoa("""
                def first_even(xs):
                    for x in xs:
                        if x % 2 == 0:
                            return x
                    return None
                say first_even([3, 7, 8, 9])
            """.trimIndent()) shouldBe "8"
        }
    }

    context("Defaults") {

        test("defaults fill missing arguments") {
            runBoa("""
                def greet(name, greeting="hi"):
                    return greeting + " " + name
                say greet("dan")
                say greet("dan", "yo")
            """.trimIndent()) shouldBe "hi dan\nyo dan"
        }

        test("defaults evaluate once, at def time") {
            runBoa("""
                n = 10
                def f(x=n):
                    return x
                n = 99
                say f()
            """.trimIndent()) shouldBe "10"
        }

        test("the mutable default gotcha, faithfully reproduced") {
            runBoa("""
                def append(x=[]):
                    x += [1]
                    return x
                say append()
                say append()
            """.trimIndent()) shouldBe "[1]\n[1, 1]"
        }

        test("non-default after default is a SyntaxError") {
            val e = shouldThrow<SyntaxError> {
                runBoa("""
                    def f(a=1, b):
                        return a
                """.trimIndent())
            }
            e.detail shouldBe "parameter without a default follows parameter with a default"
        }
    }

    context("*args, **kwargs, keyword calls") {

        test("*args collects extras as a tuple") {
            runBoa("""
                def f(first, *rest):
                    return [first, rest]
                say f(1, 2, 3)
            """.trimIndent()) shouldBe "[1, (2, 3)]"
        }

        test("*args empty when no extras") {
            runBoa("""
                def f(*args):
                    return args
                say f()
            """.trimIndent()) shouldBe "()"
        }

        test("**kwargs collects unknown keywords") {
            runBoa("""
                def f(a, **kw):
                    return [a, kw]
                say f(1, x=2, y=3)
            """.trimIndent()) shouldBe "[1, {'x': 2, 'y': 3}]"
        }

        test("keyword arguments bind by name") {
            runBoa("""
                def sub(a, b):
                    return a - b
                say sub(b=1, a=10)
            """.trimIndent()) shouldBe "9"
        }

        test("keyword-only parameters after *") {
            runBoa("""
                def f(a, *, b):
                    return a + b
                say f(1, b=2)
            """.trimIndent()) shouldBe "3"
        }

        test("* unpacking at the call site") {
            runBoa("""
                def add3(a, b, c):
                    return a + b + c
                args = [1, 2, 3]
                say add3(*args)
            """.trimIndent()) shouldBe "6"
        }

        test("** unpacking at the call site") {
            runBoa("""
                def f(a, b):
                    return a * b
                d = {"a": 6, "b": 7}
                say f(**d)
            """.trimIndent()) shouldBe "42"
        }

        test("mixed positional, *, keyword, **") {
            runBoa("""
                def f(a, b, c, d):
                    return [a, b, c, d]
                say f(1, *[2], c=3, **{"d": 4})
            """.trimIndent()) shouldBe "[1, 2, 3, 4]"
        }
    }

    context("Calling errors — CPython messages") {

        test("too many positional arguments") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def f(a, b):
                        return a
                    f(1, 2, 3)
                """.trimIndent())
            }
            e.detail shouldBe "f() takes 2 positional arguments but 3 were given"
        }

        test("too many positional with defaults — from/to form") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def f(a, b=1):
                        return a
                    f(1, 2, 3)
                """.trimIndent())
            }
            e.detail shouldBe "f() takes from 1 to 2 positional arguments but 3 were given"
        }

        test("missing one required positional argument") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def f(a, b):
                        return a
                    f(1)
                """.trimIndent())
            }
            e.detail shouldBe "f() missing 1 required positional argument: 'b'"
        }

        test("missing two required positional arguments") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def f(a, b):
                        return a
                    f()
                """.trimIndent())
            }
            e.detail shouldBe "f() missing 2 required positional arguments: 'a' and 'b'"
        }

        test("unexpected keyword argument") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def f(a):
                        return a
                    f(a=1, z=2)
                """.trimIndent())
            }
            e.detail shouldBe "f() got an unexpected keyword argument 'z'"
        }

        test("multiple values for an argument") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def f(a):
                        return a
                    f(1, a=2)
                """.trimIndent())
            }
            e.detail shouldBe "f() got multiple values for argument 'a'"
        }

        test("missing keyword-only argument") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    def f(*, b):
                        return b
                    f()
                """.trimIndent())
            }
            e.detail shouldBe "f() missing 1 required keyword-only argument: 'b'"
        }

        test("builtins reject keyword arguments") {
            shouldThrow<TypeError> { runBoa("len(obj=[1])") }
        }

        test("calling a non-callable") {
            val e = shouldThrow<TypeError> { runBoa("x = 5; x()") }
            e.detail shouldBe "'int' object is not callable"
        }

        test("duplicate keyword argument is a parse error") {
            val e = shouldThrow<SyntaxError> {
                runBoa("""
                    def f(a):
                        return a
                    f(a=1, a=2)
                """.trimIndent())
            }
            e.detail shouldBe "keyword argument repeated: a"
        }

        test("positional after keyword is a parse error") {
            val e = shouldThrow<SyntaxError> {
                runBoa("""
                    def f(a, b):
                        return a
                    f(a=1, 2)
                """.trimIndent())
            }
            e.detail shouldBe "positional argument follows keyword argument"
        }
    }

    context("Scoping — LEGB, global, nonlocal") {

        test("assignment in a function creates a local, leaving globals alone") {
            runBoa("""
                x = 1
                def f():
                    x = 2
                    return x
                say f()
                say x
            """.trimIndent()) shouldBe "2\n1"
        }

        test("reading a global without assignment works") {
            runBoa("""
                x = 10
                def f():
                    return x + 1
                say f()
            """.trimIndent()) shouldBe "11"
        }

        test("UnboundLocalError — assigned later in the body makes it local") {
            val e = shouldThrow<UnboundLocalError> {
                runBoa("""
                    x = 1
                    def f():
                        y = x
                        x = 2
                        return y
                    f()
                """.trimIndent())
            }
            e.detail shouldBe
                    "cannot access local variable 'x' where it is not associated with a value"
        }

        test("global declaration writes through to module scope") {
            runBoa("""
                count = 0
                def bump():
                    global count
                    count += 1
                bump()
                bump()
                say count
            """.trimIndent()) shouldBe "2"
        }

        test("closures read the enclosing frame — late binding") {
            runBoa("""
                def outer():
                    x = 1
                    def inner():
                        return x
                    x = 2
                    return inner()
                say outer()
            """.trimIndent()) shouldBe "2"
        }

        test("nonlocal mutates the enclosing frame — the counter idiom") {
            runBoa("""
                def counter():
                    n = 0
                    def inc():
                        nonlocal n
                        n += 1
                        return n
                    return inc
                c = counter()
                say c()
                say c()
                say c()
            """.trimIndent()) shouldBe "1\n2\n3"
        }

        test("two counters are independent frames") {
            runBoa("""
                def counter():
                    n = 0
                    def inc():
                        nonlocal n
                        n += 1
                        return n
                    return inc
                a = counter()
                b = counter()
                a()
                a()
                say a()
                say b()
            """.trimIndent()) shouldBe "1\n2\n3\n1"
        }

        test("loop variables in a function body are local") {
            runBoa("""
                i = "untouched"
                def f():
                    total = 0
                    for i in 1..3:
                        total += i
                    return total
                say f()
                say i
            """.trimIndent()) shouldBe "6\nuntouched"
        }

        test("parameters shadow globals") {
            runBoa("""
                x = "global"
                def f(x):
                    return x
                say f("param")
                say x
            """.trimIndent()) shouldBe "param\nglobal"
        }
    }

    context("Scoping errors — parse/def time") {

        test("'return' outside function") {
            val e = shouldThrow<SyntaxError> { runBoa("return 1") }
            e.detail shouldBe "'return' outside function"
        }

        test("nonlocal at module level") {
            val e = shouldThrow<SyntaxError> { runBoa("nonlocal x") }
            e.detail shouldBe "nonlocal declaration not allowed at module level"
        }

        test("no binding for nonlocal") {
            val e = shouldThrow<SyntaxError> {
                runBoa("""
                    def f():
                        nonlocal missing
                        missing = 1
                    f()
                """.trimIndent())
            }
            e.detail shouldBe "no binding for nonlocal 'missing' found"
        }

        test("parameter declared global") {
            val e = shouldThrow<SyntaxError> {
                runBoa("""
                    def f(x):
                        global x
                """.trimIndent())
            }
            e.detail shouldBe "name 'x' is parameter and global"
        }

        test("duplicate parameter name") {
            val e = shouldThrow<SyntaxError> {
                runBoa("""
                    def f(a, a):
                        return a
                """.trimIndent())
            }
            e.detail shouldBe "duplicate argument 'a' in function definition"
        }

        test("'break' inside a def is not inside an enclosing loop") {
            shouldThrow<SyntaxError> {
                runBoa("""
                    for i in 1..3:
                        def f():
                            break
                """.trimIndent())
            }
        }
    }

    context("Annotations (types enforced in full mode)") {

        test("param and return annotations parse and run") {
            runBoa("""
                def area(r: float) -> float:
                    return 3.14 * r * r
                say area(2.0)
            """.trimIndent()) shouldBe "12.56"
        }

        test("rule-style annotations parse and enforce") {
            // The rule's arrival. This test used to pin the interim rejection
            // ("annotations must be types, not 'bool'") from before the
            // feature was designed; `int in 0..150` now parses as a TypeRule
            // and enforces as a BoaRule. Deliberately detail-agnostic on the
            // violation: the exact message wording belongs to
            // ParamEnforcementSpec, and asserting only the error class keeps
            // this test green across the message rework.
            runBoa("""
                def set_age(age: int in 0..150):
                    return age
                say set_age(30)
            """.trimIndent()) shouldBe "30"
            shouldThrow<TypeError> {
                runBoa("""
                    def set_age(age: int in 0..150):
                        return age
                    set_age(200)
                """.trimIndent())
            }
        }
    }

    context("Recursion limit") {

        test("infinite recursion raises RecursionError, not a crash") {
            val e = shouldThrow<RecursionError> {
                runBoa("""
                    def loop():
                        return loop()
                    loop()
                """.trimIndent())
            }
            e.detail shouldBe "maximum recursion depth exceeded"
        }
    }
})