package io.kixi.boa

import io.kixi.boa.expr.BoaDict
import io.kixi.boa.expr.BoaError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

/**
 * `collections`, `collections.abc`, `typing.NamedTuple` and `TypedDict`
 * (CHANGELOG, "collections"): what the CPython cross-checks
 * (`collections_cases.txt`, `namedtuple_cases.txt`,
 * `collections_abc_cases.txt`) cannot show. That is `__new__` on any
 * class, the values a Kotlin host gets back, Boa's own values as counts,
 * and the documented deviations.
 */
class CollectionsModuleSpec : FunSpec({

    fun error(src: String): String = shouldThrow<BoaError> { runBoa(src) }.render()

    context("__new__ on a script's class") {
        test("__new__ makes the object and __init__ runs on it with the same arguments") {
            runBoa(
                """
                class Tagged:
                    def __new__(cls, *args):
                        obj = super().__new__(cls)
                        obj.made = args
                        return obj
                    def __init__(self, a, b):
                        self.sum = a + b
                t = Tagged(1, 2)
                t.made, t.sum
                """.trimIndent()
            ) shouldBe "((1, 2), 3)"
        }

        test("a __new__ that returns another type's value skips __init__") {
            runBoa(
                """
                class Maybe:
                    def __new__(cls, x):
                        return None if x is None else super().__new__(cls)
                    def __init__(self, x):
                        self.x = x
                Maybe(None), Maybe(3).x
                """.trimIndent()
            ) shouldBe "(None, 3)"
        }

        test("a singleton keeps one instance") {
            runBoa(
                """
                class Registry:
                    _one = None
                    def __new__(cls):
                        if cls._one is None:
                            cls._one = super().__new__(cls)
                        return cls._one
                Registry() is Registry()
                """.trimIndent()
            ) shouldBe "True"
        }

        test("object.__new__ takes only the class") {
            error("class A:\n    def __new__(cls, x):\n        return super().__new__(cls, x)\nA(1)") shouldBe
                    "TypeError: object.__new__() takes exactly one argument (the type to instantiate)"
            error("object.__new__(int)") shouldBe "TypeError: object.__new__(int) is not safe, use int.__new__()"
        }
    }

    context("what a Kotlin host gets back") {
        test("Counter, OrderedDict and defaultdict are dicts") {
            val interp = Interpreter()
            interp.execProgram("from collections import *\nc = Counter('aab')\no = OrderedDict(a=1)\nd = defaultdict(list)")
            for (name in listOf("c", "o", "d")) interp[name].shouldBeInstanceOf<BoaDict>()
            (interp["c"] as BoaDict).getOrNull("a") shouldBe java.math.BigInteger.TWO
        }

        test("a defaultdict calls its factory in the interpreter that made it, after the script has run") {
            val interp = Interpreter()
            interp.execProgram("from collections import defaultdict\ncalls = []\ndef make():\n    calls.append(1)\n    return 0\nd = defaultdict(make)")
            val d = interp["d"] as BoaDict
            d.getItem("x") shouldBe java.math.BigInteger.ZERO
            interp.execProgram("n = len(calls)")
            interp["n"] shouldBe java.math.BigInteger.ONE
        }
    }

    context("Boa's own values") {
        test("Counter counts with Dec and quantities") {
            runBoa(
                """
                from collections import Counter
                c = Counter({'A1': Dec('0.5')})
                c.update({'A1': Dec('0.25')})
                v = Counter({'tube': 5mL, 'vial': 9mL})
                v.update({'tube': 2mL})
                c['A1'], v['tube'], v.most_common(1)
                """.trimIndent()
            ) shouldBe "(Dec('0.75'), 7mℓ, [('vial', 9mℓ)])"
        }

        test("the multiset operators compare counts with 0, which a quantity does not") {
            error("from collections import Counter\nCounter({'tube': 5mL}) + Counter({'tube': 2mL})") shouldBe
                    "TypeError: '>' not supported between instances of 'Quantity' and 'int'"
        }

        test("a namedtuple of quantities unpacks and prints") {
            runBoa(
                """
                from collections import namedtuple
                Dose = namedtuple('Dose', 'volume mass')
                d = Dose(5mL, 2mg)
                v, m = d
                d, v
                """.trimIndent()
            ) shouldBe "(Dose(volume=5mℓ, mass=2mg), 5mℓ)"
        }
    }

    context("each interpreter has its own module") {
        test("a class registered with an ABC in one interpreter is not registered in another's classes") {
            val a = Interpreter()
            val b = Interpreter()
            a.execProgram("from collections.abc import Sequence\nclass S: pass\nSequence.register(S)\nok = isinstance(S(), Sequence)")
            b.execProgram("from collections.abc import Sequence\nclass S: pass\nok = isinstance(S(), Sequence)")
            a["ok"] shouldBe true
            b["ok"] shouldBe false
        }
    }

    context("documented deviations") {
        test("the Kotlin types cannot be subclassed from Boa") {
            error("from collections import Counter\nclass C(Counter): pass") shouldBe
                    "TypeError: inheriting from builtin type 'Counter' is not supported"
            error("from collections import deque\nclass D(deque): pass") shouldBe
                    "TypeError: inheriting from builtin type 'deque' is not supported"
        }

        test("a namedtuple field cannot be assigned, as in CPython") {
            shouldThrow<BoaError> {
                runBoa("from collections import namedtuple\nP = namedtuple('P', 'x')\np = P(1)\np.x = 5")
            }.render() shouldBe "AttributeError: can't set attribute"
        }

        test("super() works in a typing.NamedTuple method, reaching tuple's (CPython 3.12 raises RuntimeError)") {
            runBoa(
                """
                from typing import NamedTuple
                class R(NamedTuple):
                    a: int
                    def __repr__(self):
                        return 'R!' + super().__repr__()
                repr(R(1))
                """.trimIndent()
            ) shouldBe "'R!(1,)'"
        }

        test("abstract methods are not enforced: a Mapping subclass missing one still instantiates") {
            runBoa("from collections.abc import Mapping\nclass M(Mapping): pass\nlen(M())") shouldBe "0"
        }

        test("a namedtuple class prints without its module, as Boa's classes do") {
            runBoa("from collections import namedtuple\nnamedtuple('Point', 'x y')") shouldBe "<class 'Point'>"
        }
    }
})
