package io.kixi.boa

import io.kixi.boa.expr.AttributeError
import io.kixi.boa.expr.SyntaxError
import io.kixi.boa.expr.TypeError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * Classes (C1) — definition, instances, `__init__`, attribute protocol,
 * multiple inheritance with C3 linearization, bound methods, qualnames,
 * `CLASS_SCOPE`, the attribute/identity builtins, and CPython's exact error
 * messages. Later slices (dunders, `super()`, decorators, descriptors,
 * attribute hooks) get their own specs when they land.
 */
class ClassesSpec : FunSpec({

    context("Definition and reprs") {

        test("a class is a type; its repr names it") {
            runBoa("""
                class Person:
                    pass
                say Person
                say type(Person)
            """.trimIndent()) shouldBe "<class 'Person'>\n<class 'type'>"
        }

        test("inline one-liner form") {
            runBoa("""
                class A: pass
                say A
            """.trimIndent()) shouldBe "<class 'A'>"
        }

        test("class attributes bind in the class body, invisible outside it") {
            runBoa("""
                class Config:
                    retries = 3
                    timeout = retries * 10
                say Config.timeout
            """.trimIndent()) shouldBe "30"
        }

        test("classes are first-class values") {
            runBoa("""
                class Person:
                    pass
                P = Person
                say P
            """.trimIndent()) shouldBe "<class 'Person'>"
        }

        test("instance repr and type") {
            runBoa("""
                class Person:
                    pass
                p = Person()
                say str(p)[0:18]
                say type(p)
            """.trimIndent()) shouldBe "<Person object at \n<class 'Person'>"
        }

        test("class bodies never echo") {
            runBoa("""
                class A:
                    42
                    "loud"
                say "after"
            """.trimIndent()) shouldBe "after"
        }
    }

    context("Instances and attributes") {

        test("__init__ sets instance attributes") {
            runBoa("""
                class Person:
                    def __init__(self, name):
                        self.name = name
                alice = Person("Alice")
                say alice.name
            """.trimIndent()) shouldBe "Alice"
        }

        test("instance attributes shadow class attributes per instance") {
            runBoa("""
                class Counter:
                    count = 0
                a = Counter()
                b = Counter()
                a.count = 5
                say a.count
                say b.count
                say Counter.count
            """.trimIndent()) shouldBe "5\n0\n0"
        }

        test("class attribute writes propagate to instances without their own") {
            runBoa("""
                class Counter:
                    count = 0
                a = Counter()
                Counter.count = 7
                say a.count
            """.trimIndent()) shouldBe "7"
        }

        test("augmented assignment on an instance attribute") {
            runBoa("""
                class Counter:
                    def __init__(self):
                        self.n = 0
                    def bump(self):
                        self.n += 1
                c = Counter()
                c.bump()
                c.bump()
                say c.n
            """.trimIndent()) shouldBe "2"
        }

        test("missing instance attribute names the class") {
            val e = shouldThrow<AttributeError> {
                runBoa("""
                    class Person:
                        def __init__(self):
                            self.name = "Alice"
                    Person().nam
                """.trimIndent())
            }
            e.detail shouldBe "'Person' object has no attribute 'nam'"
        }

        test("missing class attribute uses the type-object shape") {
            val e = shouldThrow<AttributeError> {
                runBoa("""
                    class Person:
                        pass
                    Person.nope
                """.trimIndent())
            }
            e.detail shouldBe "type object 'Person' has no attribute 'nope'"
        }

        test("builtin receivers still reject attribute assignment") {
            val e = shouldThrow<AttributeError> {
                runBoa("""
                    xs = []
                    xs.append = 5
                """.trimIndent())
            }
            e.detail shouldBe "'list' object attribute 'append' is read-only"
        }
    }

    context("__init__ calling") {

        test("positional and keyword arguments both reach __init__") {
            runBoa("""
                class Point:
                    def __init__(self, x, y):
                        self.x = x
                        self.y = y
                a = Point(1, 2)
                b = Point(y=4, x=3)
                say [a.x, a.y, b.x, b.y]
            """.trimIndent()) shouldBe "[1, 2, 3, 4]"
        }

        test("defaults work in __init__") {
            runBoa("""
                class Greeter:
                    def __init__(self, name="Kai"):
                        self.name = name
                say Greeter().name
                say Greeter("Joe").name
            """.trimIndent()) shouldBe "Kai\nJoe"
        }

        test("missing argument reports the qualified name") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    class Person:
                        def __init__(self, name):
                            self.name = name
                    Person()
                """.trimIndent())
            }
            e.detail shouldBe
                    "Person.__init__() missing 1 required positional argument: 'name'"
        }

        test("unexpected keyword reports the qualified name") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    class Person:
                        def __init__(self, name):
                            self.name = name
                    Person("Alice", nope=1)
                """.trimIndent())
            }
            e.detail shouldBe
                    "Person.__init__() got an unexpected keyword argument 'nope'"
        }

        test("a class without __init__ takes no arguments") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    class Empty:
                        pass
                    Empty(1)
                """.trimIndent())
            }
            e.detail shouldBe "Empty() takes no arguments"
        }

        test("__init__ returning a value is a TypeError") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    class Bad:
                        def __init__(self):
                            return 1
                    Bad()
                """.trimIndent())
            }
            e.detail shouldBe "__init__() should return None, not 'int'"
        }
    }

    context("Methods and binding") {

        test("bound method call") {
            runBoa("""
                class Person:
                    def __init__(self, name):
                        self.name = name
                    def greet(self):
                        return "Hi, I'm " + self.name
                say Person("Alice").greet()
            """.trimIndent()) shouldBe "Hi, I'm Alice"
        }

        test("unbound call through the class") {
            runBoa("""
                class Person:
                    def __init__(self, name):
                        self.name = name
                    def greet(self):
                        return "Hi, I'm " + self.name
                alice = Person("Alice")
                say Person.greet(alice)
            """.trimIndent()) shouldBe "Hi, I'm Alice"
        }

        test("methods call other methods through self") {
            runBoa("""
                class Calc:
                    def double(self, x):
                        return x * 2
                    def quad(self, x):
                        return self.double(self.double(x))
                say Calc().quad(3)
            """.trimIndent()) shouldBe "12"
        }

        test("bound methods are equal but never identical") {
            runBoa("""
                class Person:
                    def greet(self):
                        return "hi"
                p = Person()
                say p.greet == p.greet
                say p.greet is p.greet
            """.trimIndent()) shouldBe "True\nFalse"
        }

        test("type of a bound method") {
            runBoa("""
                class Person:
                    def greet(self):
                        return "hi"
                say type(Person().greet)
            """.trimIndent()) shouldBe "<class 'method'>"
        }

        test("bound method repr carries the defining class") {
            runBoa("""
                class Person:
                    def greet(self):
                        return "hi"
                say Person().greet
            """.trimIndent()) shouldContain "<bound method Person.greet of <Person object at "
        }
    }

    context("Inheritance and MRO") {

        test("inherited methods and overrides") {
            runBoa("""
                class Animal:
                    def speak(self):
                        return "..."
                    def name(self):
                        return "animal"
                class Dog(Animal):
                    def speak(self):
                        return "woof"
                d = Dog()
                say d.speak()
                say d.name()
            """.trimIndent()) shouldBe "woof\nanimal"
        }

        test("an inherited method reports its defining class") {
            runBoa("""
                class Animal:
                    def speak(self):
                        return "..."
                class Dog(Animal):
                    pass
                say Dog().speak
            """.trimIndent()) shouldContain "<bound method Animal.speak of <Dog object at "
        }

        test("isinstance walks the MRO; object matches everything") {
            runBoa("""
                class Person:
                    pass
                class Student(Person):
                    pass
                s = Student()
                say isinstance(s, Student)
                say isinstance(s, Person)
                say isinstance(Person(), Student)
                say isinstance(s, object)
                say isinstance(5, object)
            """.trimIndent()) shouldBe "True\nTrue\nFalse\nTrue\nTrue"
        }

        test("diamond resolves in C3 order, not depth-first") {
            // Depth-first from D(B, C) finds A's who() via B before ever
            // reaching C; C3 yields [D, B, C, A] and finds C's. A suite that
            // passes with a naive DFS cannot pass here.
            runBoa("""
                class A:
                    def who(self):
                        return "A"
                class B(A):
                    pass
                class C(A):
                    def who(self):
                        return "C"
                class D(B, C):
                    pass
                say D().who()
            """.trimIndent()) shouldBe "C"
        }

        test("an inconsistent hierarchy fails at class creation") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    class A:
                        pass
                    class B(A):
                        pass
                    class X(A, B):
                        pass
                """.trimIndent())
            }
            e.detail shouldContain "consistent method resolution\norder"
        }

        test("duplicate base class") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    class A:
                        pass
                    class X(A, A):
                        pass
                """.trimIndent())
            }
            e.detail shouldBe "duplicate base class A"
        }

        test("a non-class base is rejected clearly") {
            val e = shouldThrow<TypeError> {
                runBoa("class X(5): pass")
            }
            e.detail shouldBe "base must be a class, not 'int'"
        }

        test("builtin type bases are deferred, with a clear message") {
            val e = shouldThrow<TypeError> {
                runBoa("class MyList(list): pass")
            }
            e.detail shouldBe "inheriting from builtin type 'list' is not supported"
        }

        test("a metaclass keyword picks the metaclass") {
            runBoa("""
                class A:
                    pass
                class X(A, metaclass=type):
                    pass
                class Meta(type):
                    pass
                class Y(A, metaclass=Meta):
                    pass
                (type(X).__name__, type(Y).__name__, Y.__bases__ == (A,), isinstance(Y, Meta))
            """.trimIndent()) shouldBe "('type', 'Meta', True, True)"
        }
    }

    context("Class body scope and CLASS_SCOPE") {

        test("full mode: methods read class attributes as bare names") {
            runBoa("""
                limit = 100
                class Gauge:
                    limit = 10
                    def check(self):
                        return limit
                say Gauge().check()
            """.trimIndent()) shouldBe "10"
        }

        test("full mode: the class dict is the live scope — later writes are seen") {
            runBoa("""
                class Gauge:
                    limit = 10
                    def check(self):
                        return limit
                g = Gauge()
                Gauge.limit = 20
                say g.check()
            """.trimIndent()) shouldBe "20"
        }

        test("python subset: method name resolution is CPython-exact") {
            // `say` is a KI_SYNTAX extension, so the strict subset is driven
            // through the Interpreter directly and asserted via getKotlin.
            val boa = Interpreter(Capabilities.PYTHON)
            boa.execProgram("""
                limit = 100
                class Gauge:
                    limit = 10
                    def check(self):
                        return limit
                result = Gauge().check()
            """.trimIndent())
            boa.getKotlin("result") shouldBe 100L
        }

        test("'return' directly in a class body is a SyntaxError") {
            val e = shouldThrow<SyntaxError> {
                runBoa("""
                    class A:
                        return 1
                """.trimIndent())
            }
            e.detail shouldBe "'return' outside function"
        }

        test("'break' in a class body is not inside an enclosing loop") {
            shouldThrow<SyntaxError> {
                runBoa("""
                    for i in 1..3:
                        class A:
                            break
                """.trimIndent())
            }
        }

        test("a class defined in a function is local to it") {
            runBoa("""
                def make():
                    class Point:
                        def __init__(self, x):
                            self.x = x
                    return Point(9)
                say make().x
            """.trimIndent()) shouldBe "9"
        }
    }

    context("Qualnames") {

        test("methods repr with their dotted path") {
            runBoa("""
                class Person:
                    def greet(self):
                        return "hi"
                say Person.greet
            """.trimIndent()) shouldContain "<function Person.greet at "
        }

        test("plain functions keep plain names") {
            runBoa("""
                def f():
                    return 1
                say f
            """.trimIndent()) shouldContain "<function f at "
        }

        test("nested classes chain the prefix") {
            runBoa("""
                class A:
                    class B:
                        def m(self):
                            return 1
                say A.B.m
            """.trimIndent()) shouldContain "<function A.B.m at "
        }
    }

    context("Builtins: getattr, setattr, hasattr, delattr, callable, id, object") {

        test("getattr reads through the same path as the dot") {
            runBoa("""
                class Person:
                    species = "human"
                    def __init__(self):
                        self.name = "Alice"
                p = Person()
                say getattr(p, "name")
                say getattr(p, "species")
                say getattr(p, "missing", "fallback")
            """.trimIndent()) shouldBe "Alice\nhuman\nfallback"
        }

        test("getattr without a default raises") {
            val e = shouldThrow<AttributeError> {
                runBoa("""
                    class Person:
                        pass
                    getattr(Person(), "missing")
                """.trimIndent())
            }
            e.detail shouldBe "'Person' object has no attribute 'missing'"
        }

        test("getattr rejects a non-string name") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    class Person:
                        pass
                    getattr(Person(), 5)
                """.trimIndent())
            }
            e.detail shouldBe "attribute name must be string, not 'int'"
        }

        test("setattr writes; hasattr sees instance and class attributes") {
            runBoa("""
                class Person:
                    species = "human"
                p = Person()
                setattr(p, "name", "Alice")
                say p.name
                say hasattr(p, "name")
                say hasattr(p, "species")
                say hasattr(p, "missing")
            """.trimIndent()) shouldBe "Alice\nTrue\nTrue\nFalse"
        }

        test("delattr removes instance attributes, uncovering class attributes") {
            runBoa("""
                class Counter:
                    count = 0
                c = Counter()
                c.count = 9
                delattr(c, "count")
                say c.count
            """.trimIndent()) shouldBe "0"
        }

        test("delattr through an instance cannot delete class attributes") {
            val e = shouldThrow<AttributeError> {
                runBoa("""
                    class Counter:
                        count = 0
                    delattr(Counter(), "count")
                """.trimIndent())
            }
            e.detail shouldBe "'Counter' object has no attribute 'count'"
        }

        test("callable: classes, methods and builtins yes; instances and ints no") {
            runBoa("""
                class Person:
                    def greet(self):
                        return "hi"
                p = Person()
                say callable(Person)
                say callable(p.greet)
                say callable(len)
                say callable(p)
                say callable(5)
            """.trimIndent()) shouldBe "True\nTrue\nTrue\nFalse\nFalse"
        }

        test("id is a stable int per object") {
            runBoa("""
                class Person:
                    pass
                p = Person()
                say type(id(p))
                say id(p) == id(p)
            """.trimIndent()) shouldBe "<class 'int'>\nTrue"
        }

        test("object is immutable") {
            val e = shouldThrow<TypeError> {
                runBoa("setattr(object, 'x', 5)")
            }
            e.detail shouldBe "cannot set 'x' attribute of immutable type 'object'"
        }
    }

    context("Type names in error messages") {

        // Pinned against CPython 3.12.3. `Py.typeName` is interpolated by
        // every error site in Ops, Builtins, Interpreter and Methods, so
        // these cases guard far more surface than they touch: before the
        // polish landed each one read a JVM class name (`'BoaInstance'`,
        // `'BoaMethod'`).

        test("an instance is named by its class") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    class Person:
                        pass
                    Person()()
                """.trimIndent())
            }
            e.detail shouldBe "'Person' object is not callable"
        }

        test("a nested class reports its own plain name, not a dotted path") {
            // CPython's error path reads tp_name, which is unqualified — the
            // dotted form belongs to reprs. A qualname-based implementation
            // would say 'A.B' and fail here.
            val e = shouldThrow<TypeError> {
                runBoa("""
                    class A:
                        class B:
                            pass
                    A.B()()
                """.trimIndent())
            }
            e.detail shouldBe "'B' object is not callable"
        }

        test("instances in operator position") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    class Person:
                        pass
                    Person() + 1
                """.trimIndent())
            }
            e.detail shouldBe "unsupported operand type(s) for +: 'Person' and 'int'"
        }

        test("len and iteration name the class") {
            val len = shouldThrow<TypeError> {
                runBoa("""
                    class Person:
                        pass
                    len(Person())
                """.trimIndent())
            }
            len.detail shouldBe "object of type 'Person' has no len()"

            val iter = shouldThrow<TypeError> {
                runBoa("""
                    class Person:
                        pass
                    for x in Person():
                        pass
                """.trimIndent())
            }
            iter.detail shouldBe "'Person' object is not iterable"
        }

        test("unpacking a non-iterable instance names the class") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    class Person:
                        pass
                    a, b = Person()
                """.trimIndent())
            }
            e.detail shouldBe "cannot unpack non-iterable Person object"
        }

        test("a class in value position is still 'type'") {
            // A BoaClass is a BoaType, and `type(Person)` is `type` until
            // metaclasses exist — so typeName deliberately has no BoaClass arm.
            val e = shouldThrow<TypeError> {
                runBoa("""
                    class Person:
                        pass
                    Person + 1
                """.trimIndent())
            }
            e.detail shouldBe "unsupported operand type(s) for +: 'type' and 'int'"
        }

        test("a bound method is named 'method'") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    class Person:
                        def greet(self):
                            return 1
                    Person().greet + 1
                """.trimIndent())
            }
            e.detail shouldBe "unsupported operand type(s) for +: 'method' and 'int'"
        }

        test("bound-method attribute reads proxy to the function") {
            // CPython's method objects delegate reads to __func__, so a miss
            // reports 'function', not 'method'. Guards the delegation line in
            // Methods.getAttr — remove it and this reads 'method'.
            val e = shouldThrow<AttributeError> {
                runBoa("""
                    class Person:
                        def greet(self):
                            return 1
                    Person().greet.foo
                """.trimIndent())
            }
            e.detail shouldBe "'function' object has no attribute 'foo'"
        }

        test("bound-method attribute writes report the method") {
            // The read/write asymmetry is CPython's, not Boa's.
            val e = shouldThrow<AttributeError> {
                runBoa("""
                    class Person:
                        def greet(self):
                            return 1
                    setattr(Person().greet, 'x', 1)
                """.trimIndent())
            }
            e.detail shouldBe "'method' object has no attribute 'x'"
        }

        test("a non-class base names the class") {
            // Boa's documented deviation: CPython raises a metaclass-conflict
            // message here. Naming the class is what made the deviation worth
            // taking, and it only reads correctly once typeName is right.
            val e = shouldThrow<TypeError> {
                runBoa("""
                    class Person:
                        pass
                    p = Person()
                    class X(p):
                        pass
                """.trimIndent())
            }
            e.detail shouldBe "base must be a class, not 'Person'"
        }

        test("enforcement messages name user classes") {
            val e = shouldThrow<TypeError> {
                runBoa("""
                    class Animal:
                        pass
                    class Person:
                        pass
                    def feed(a: Animal):
                        return a
                    feed(Person())
                """.trimIndent())
            }
            e.detail shouldBe
                    "can't pass value of type 'Person' to param 'a: Animal' of feed()"
        }
    }
})