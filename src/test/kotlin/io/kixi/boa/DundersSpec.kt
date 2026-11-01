package io.kixi.boa

import io.kixi.boa.expr.AttributeError
import io.kixi.boa.expr.BoaInstance
import io.kixi.boa.expr.BoaRaise
import io.kixi.boa.expr.Builtins
import io.kixi.boa.expr.IndexError
import io.kixi.boa.expr.Methods
import io.kixi.boa.expr.Ops
import io.kixi.boa.expr.OverflowError
import io.kixi.boa.expr.Py
import io.kixi.boa.expr.TypeError
import io.kixi.boa.expr.ValueError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.math.BigInteger

/**
 * Special methods ("dunders") on a script's classes: operators with
 * `NotImplemented` and reflection, in-place operators, rich comparisons,
 * hashing, truth, length, subscripts, membership, iteration, calls, the
 * numeric conversions and `__getattr__`, with CPython 3.12's rules and
 * messages (each verified against CPython 3.12.3). `__repr__`, `__str__`
 * and `__format__` are in the cross-check corpus `dunders_cases.txt`, which
 * also covers these protocols case by case.
 */
class DundersSpec : FunSpec({

    val vector = """
        class Vector:
            def __init__(self, x, y):
                self.x, self.y = x, y
            def __repr__(self):
                return f"Vector({self.x}, {self.y})"
            def __add__(self, other):
                if not isinstance(other, Vector):
                    return NotImplemented
                return Vector(self.x + other.x, self.y + other.y)
            def __mul__(self, k):
                if isinstance(k, (int, float)):
                    return Vector(self.x * k, self.y * k)
                return NotImplemented
            def __rmul__(self, k):
                return self * k
            def __eq__(self, other):
                return isinstance(other, Vector) and (self.x, self.y) == (other.x, other.y)
            def __hash__(self):
                return hash((self.x, self.y))
    """.trimIndent()

    context("Binary and unary operators") {

        test("a lab vector adds, scales from either side and negates") {
            runBoa(vector + "\n" + """
                v = Vector(3, 4)
                say v + Vector(1, 1)
                say v * 2
                say 2 * v
                say 0.5 * v
            """.trimIndent()) shouldBe "Vector(4, 5)\nVector(6, 8)\nVector(6, 8)\nVector(1.5, 2.0)"
        }

        test("NotImplemented from both sides is CPython's unsupported-operand error, in both orders") {
            shouldThrow<TypeError> { runBoa("$vector\nVector(1, 2) + 1") }.render() shouldBe
                "TypeError: unsupported operand type(s) for +: 'Vector' and 'int'"
            shouldThrow<TypeError> { runBoa("$vector\n1 + Vector(1, 2)") }.render() shouldBe
                "TypeError: unsupported operand type(s) for +: 'int' and 'Vector'"
            shouldThrow<TypeError> { runBoa("$vector\nVector(1, 2) @ Vector(1, 2)") }.render() shouldBe
                "TypeError: unsupported operand type(s) for @: 'Vector' and 'Vector'"
        }

        test("a sequence repeats by an operand's __index__, after its __rmul__") {
            runBoa("""
                class N:
                    def __index__(self):
                        return 3
                class R:
                    def __rmul__(self, other):
                        return "rmul"
                    def __index__(self):
                        return 2
                say [0] * N()
                say N() * "ab"
                say [0] * R()
            """.trimIndent()) shouldBe "[0, 0, 0]\nababab\nrmul"
        }

        test("a subclass that overrides the reflected method is asked first") {
            runBoa("""
                class A:
                    def __add__(self, other):
                        return "A.add"
                class B(A):
                    def __radd__(self, other):
                        return "B.radd"
                class C(A):
                    pass
                say A() + B()
                say B() + A()
                say A() + C()
            """.trimIndent()) shouldBe "B.radd\nA.add\nA.add"
        }

        test("unary operators and abs") {
            runBoa("""
                class U:
                    def __neg__(self): return "neg"
                    def __pos__(self): return "pos"
                    def __invert__(self): return "inv"
                    def __abs__(self): return "abs"
                say (-U(), +U(), ~U(), abs(U()))
            """.trimIndent()) shouldBe "('neg', 'pos', 'inv', 'abs')"
            shouldThrow<TypeError> { runBoa("class W: pass\n-W()") }.render() shouldBe
                "TypeError: bad operand type for unary -: 'W'"
            shouldThrow<TypeError> { runBoa("class W: pass\nabs(W())") }.render() shouldBe
                "TypeError: bad operand type for abs(): 'W'"
        }

        test("sum of objects with __add__ and __radd__ against the start 0") {
            runBoa("""
                class Mass:
                    def __init__(self, g):
                        self.g = g
                    def __add__(self, other):
                        return Mass(self.g + (other.g if isinstance(other, Mass) else other))
                    def __radd__(self, other):
                        return self + other
                say sum([Mass(1.5), Mass(2), Mass(0.5)]).g
            """.trimIndent()) shouldBe "4.0"
        }
    }

    context("In-place operators") {

        test("__iadd__ mutates in place, seen through an alias") {
            runBoa("""
                class Log:
                    def __init__(self):
                        self.items = []
                    def __iadd__(self, item):
                        self.items.append(item)
                        return self
                a = Log()
                b = a
                a += "mixed"
                a += "spun"
                say (b.items, a is b)
            """.trimIndent()) shouldBe "(['mixed', 'spun'], True)"
        }

        test("without __iadd__ the binary protocol runs and rebinds") {
            runBoa(vector + "\n" + """
                v = Vector(1, 1)
                w = v
                v += Vector(1, 0)
                say (v, w, v is w)
                k = 3
                k *= Vector(1, 2)
                say k
            """.trimIndent()) shouldBe "(Vector(2, 1), Vector(1, 1), False)\nVector(3, 6)"
        }

        test("a builtin left operand asks the instance's reflected method before its own in-place rule") {
            runBoa("""
                class R:
                    def __radd__(self, other):
                        return "radd"
                    def __ror__(self, other):
                        return "ror"
                xs = [0]
                xs += R()
                say xs
                s = {1}
                s |= R()
                say s
            """.trimIndent()) shouldBe "radd\nror"
        }

        test("unhandled in-place operators name the augmented symbol") {
            shouldThrow<TypeError> { runBoa("class W: pass\nx = W()\nx += 1") }.render() shouldBe
                "TypeError: unsupported operand type(s) for +=: 'W' and 'int'"
            shouldThrow<TypeError> { runBoa("class W: pass\nx = 1\nx **= W()") }.render() shouldBe
                "TypeError: unsupported operand type(s) for **=: 'int' and 'W'"
            shouldThrow<TypeError> { runBoa("class W: pass\nx = W()\nx @= 1") }.render() shouldBe
                "TypeError: unsupported operand type(s) for @=: 'W' and 'int'"
            shouldThrow<TypeError> { runBoa("class W: pass\nx = [1]\nx *= W()") }.render() shouldBe
                "TypeError: can't multiply sequence by non-int of type 'W'"
            shouldThrow<TypeError> { runBoa("class W: pass\nx = [1]\nx += W()") }.render() shouldBe
                "TypeError: 'W' object is not iterable"
        }
    }

    context("Rich comparisons") {

        test("__eq__ decides == and !=, and == falls back to identity") {
            runBoa(vector + "\n" + """
                say (Vector(1, 2) == Vector(1, 2), Vector(1, 2) != Vector(1, 2), Vector(1, 2) == (1, 2))
                class Plain:
                    pass
                p = Plain()
                say (p == p, p == Plain(), p != Plain())
            """.trimIndent()) shouldBe "(True, False, False)\n(True, False, True)"
        }

        test("a comparison method's own result is the value of the expression") {
            runBoa("""
                class Odd:
                    def __eq__(self, other):
                        return "yes"
                    def __lt__(self, other):
                        return "less"
                say (Odd() == 1, 1 == Odd(), Odd() != 1, Odd() < 1, 1 > Odd(), (Odd(), 1) < (Odd(), 2))
            """.trimIndent()) shouldBe "('yes', 'yes', False, 'less', 'less', True)"
        }

        test("samples sort, min and max by __lt__, stable for equal keys") {
            runBoa("""
                class Sample:
                    def __init__(self, name, conc):
                        self.name, self.conc = name, conc
                    def __repr__(self):
                        return self.name
                    def __lt__(self, other):
                        return self.conc < other.conc
                xs = [Sample("s3", 2.5), Sample("s1", 0.7), Sample("s2", 1.9), Sample("s4", 0.7)]
                say sorted(xs)
                say sorted(xs, reverse=True)
                say (min(xs), max(xs))
                xs.sort()
                say xs
                say sorted([(Sample("x", 2), 1), (Sample("y", 1), 2)])
            """.trimIndent()) shouldBe "[s1, s4, s2, s3]\n[s3, s2, s1, s4]\n(s1, s3)\n[s1, s4, s2, s3]\n[(y, 2), (x, 1)]"
        }

        test("an ordering no side supports is CPython's TypeError, with the operator") {
            shouldThrow<TypeError> { runBoa("class P: pass\nP() < P()") }.render() shouldBe
                "TypeError: '<' not supported between instances of 'P' and 'P'"
            shouldThrow<TypeError> { runBoa("class P: pass\n1 >= P()") }.render() shouldBe
                "TypeError: '>=' not supported between instances of 'int' and 'P'"
            shouldThrow<TypeError> { runBoa("[1] <= ['a']") }.render() shouldBe
                "TypeError: '<=' not supported between instances of 'int' and 'str'"
        }

        test("containers compare an element to itself as equal, whatever its __eq__ says") {
            runBoa("""
                class Never:
                    def __eq__(self, other):
                        return False
                    __hash__ = object.__hash__
                n = Never()
                say (n == n, n in [n], [n].count(n), [n].index(n), [n] == [n], {1: n} == {1: n}, n in {n})
            """.trimIndent()) shouldBe "(False, True, 1, 0, True, True, True)"
        }

        test("object's comparison methods, through super() and directly") {
            runBoa("""
                class P:
                    def __eq__(self, other):
                        return super().__eq__(other)
                p = P()
                say (p == p, p == P(), p.__lt__(1), object.__eq__(p, p))
            """.trimIndent()) shouldBe "(True, False, NotImplemented, True)"
        }
    }

    context("Hashing") {

        test("defining __eq__ without __hash__ makes a class unhashable, as in CPython") {
            runBoa("""
                class P:
                    def __eq__(self, other):
                        return True
                say P.__hash__
            """.trimIndent()) shouldBe "None"
            shouldThrow<TypeError> { runBoa("class P:\n    def __eq__(self, o): return True\n{P()}") }.render() shouldBe
                "TypeError: unhashable type: 'P'"
        }

        test("instances with __eq__ and __hash__ are dict keys and set members") {
            runBoa(vector + "\n" + """
                say len({Vector(1, 2), Vector(1, 2), Vector(2, 1)})
                say ({Vector(1, 2): "a"}[Vector(1, 2)], Vector(2, 1) in {Vector(1, 2)})
            """.trimIndent()) shouldBe "2\n('a', False)"
        }

        test("hash() gives what __hash__ returns, reduced as CPython reduces a big int") {
            runBoa("""
                class H:
                    def __init__(self, h):
                        self.h = h
                    def __hash__(self):
                        return self.h
                say (hash(H(42)), hash(H(-1)), hash(H(True)), hash(H(2 ** 64)), hash(H(-2 ** 64 - 5)), hash(H(2 ** 63)))
            """.trimIndent()) shouldBe "(42, -2, 1, 8, -13, 4)"
            shouldThrow<TypeError> {
                runBoa("class H:\n    def __hash__(self): return 1.5\nhash(H())")
            }.render() shouldBe "TypeError: __hash__ method should return an integer"
        }
    }

    context("Truth and length") {

        test("__bool__, then __len__, then true") {
            runBoa("""
                class B:
                    def __bool__(self):
                        return False
                class L:
                    def __init__(self, n):
                        self.n = n
                    def __len__(self):
                        return self.n
                class Plain:
                    pass
                say (bool(B()), bool(L(0)), bool(L(3)), len(L(3)), bool(Plain()), "full" if L(1) else "empty")
            """.trimIndent()) shouldBe "(False, False, True, 3, True, 'full')"
        }

        test("CPython's errors for a bad __bool__ or __len__ result") {
            shouldThrow<TypeError> { runBoa("class B:\n    def __bool__(self): return 1\nbool(B())") }.render() shouldBe
                "TypeError: __bool__ should return bool, returned int"
            shouldThrow<ValueError> { runBoa("class L:\n    def __len__(self): return -1\nlen(L())") }.render() shouldBe
                "ValueError: __len__() should return >= 0"
            shouldThrow<TypeError> { runBoa("class L:\n    def __len__(self): return 2.0\nlen(L())") }.render() shouldBe
                "TypeError: 'float' object cannot be interpreted as an integer"
            shouldThrow<OverflowError> { runBoa("class L:\n    def __len__(self): return 2 ** 64\nbool(L())") }.render() shouldBe
                "OverflowError: cannot fit 'int' into an index-sized integer"
            shouldThrow<TypeError> { runBoa("class P: pass\nlen(P())") }.render() shouldBe
                "TypeError: object of type 'P' has no len()"
        }

        test("special methods are looked up on the class, never the instance") {
            runBoa("""
                class L:
                    def __len__(self):
                        return 2
                x = L()
                x.__len__ = lambda: 99
                say len(x)
                L.__len__ = lambda self: 7
                say len(x)
            """.trimIndent()) shouldBe "2\n7"
        }
    }

    context("Containers") {

        val plate = """
            class Plate:
                def __init__(self, wells):
                    self.wells = dict(wells)
                def __len__(self):
                    return len(self.wells)
                def __getitem__(self, key):
                    if isinstance(key, slice):
                        return [self.wells[w] for w in sorted(self.wells) if key.start <= w < key.stop]
                    return self.wells[key]
                def __setitem__(self, key, value):
                    self.wells[key] = value
                def __delitem__(self, key):
                    del self.wells[key]
                def __iter__(self):
                    return iter(sorted(self.wells))
                def __contains__(self, well):
                    return well in self.wells
        """.trimIndent()

        test("a plate reads, writes, deletes, iterates and answers `in` by its methods") {
            runBoa(plate + "\n" + """
                p = Plate({"A1": 0.12, "A2": 0.45, "B1": 0.33})
                say (p["A2"], p["A1":"B0"], len(p))
                p["C1"] = 0.9
                del p["A1"]
                say (list(p), "C1" in p, "A1" in p, "A1" not in p)
                say [w for w in p if p[w] > 0.4]
            """.trimIndent()) shouldBe "(0.45, [0.12, 0.45], 3)\n(['A2', 'B1', 'C1'], True, False, True)\n['A2', 'C1']"
        }

        test("a slice reaches __getitem__ as a slice object, its bounds as written") {
            runBoa("""
                class Echo:
                    def __getitem__(self, key):
                        return key
                e = Echo()
                say (e[1:2], e["A":"C"], e[::-1], e[1, 2], type(e[:]).__name__)
            """.trimIndent()) shouldBe
                "(slice(1, 2, None), slice('A', 'C', None), slice(None, None, -1), (1, 2), 'slice')"
        }

        test("Ops.delItem reaches __delitem__, with CPython's errors without it") {
            val interp = Interpreter()
            interp.load("""
                class Rack:
                    def __init__(self):
                        self.removed = []
                    def __delitem__(self, key):
                        self.removed.append(key)
                class ReadOnly:
                    def __getitem__(self, key):
                        return key
                class SetOnly:
                    def __setitem__(self, key, value):
                        pass
                rack = Rack()
                ro = ReadOnly()
                so = SetOnly()
            """.trimIndent())
            Ops.delItem(interp["rack"], "A1")
            Py.repr(Methods.getAttr(interp["rack"], "removed")) shouldBe "['A1']"
            shouldThrow<TypeError> { Ops.delItem(interp["ro"], BigInteger.ZERO) }.detail shouldBe
                "'ReadOnly' object doesn't support item deletion"
            shouldThrow<TypeError> { Ops.delItem(interp["ro"], "k") }.detail shouldBe
                "'ReadOnly' object does not support item deletion"
            shouldThrow<AttributeError> { Ops.delItem(interp["so"], "k") }.detail shouldBe "__delitem__"
            shouldThrow<IndexError> { Ops.delItem(interp["ro"], BigInteger.TWO.pow(100)) }.detail shouldBe
                "cannot fit 'int' into an index-sized integer"
        }

        test("membership falls back to iteration, then to __getitem__") {
            runBoa("""
                class Iter:
                    def __iter__(self):
                        return iter([1, 2, 3])
                class Squares:
                    def __getitem__(self, i):
                        if i >= 4:
                            raise IndexError(i)
                        return i * i
                say (2 in Iter(), 5 in Iter(), 9 in Squares(), 10 in Squares(), list(Squares()))
            """.trimIndent()) shouldBe "(True, False, True, False, [0, 1, 4, 9])"
            shouldThrow<TypeError> { runBoa("class P: pass\n1 in P()") }.render() shouldBe
                "TypeError: argument of type 'P' is not iterable"
        }

        test("__iter__ and __next__, StopIteration, next() with and without a default") {
            runBoa("""
                class Countdown:
                    def __init__(self, n):
                        self.n = n
                    def __iter__(self):
                        return self
                    def __next__(self):
                        if self.n <= 0:
                            raise StopIteration
                        self.n -= 1
                        return self.n + 1
                c = Countdown(3)
                say (list(c), list(c))
                it = iter(Countdown(1))
                say (next(it), next(it, "done"))
                a, b = Countdown(2)
                say (a, b, sum(Countdown(4)), [x * 10 for x in Countdown(2)])
            """.trimIndent()) shouldBe "([3, 2, 1], [])\n(1, 'done')\n(2, 1, 10, [20, 10])"
        }

        test("iter() must get an iterator back") {
            shouldThrow<TypeError> {
                runBoa("class Bad:\n    def __iter__(self): return [1]\nlist(Bad())")
            }.render() shouldBe "TypeError: iter() returned non-iterator of type 'list'"
            shouldThrow<TypeError> { runBoa("class P: pass\nnext(P())") }.render() shouldBe
                "TypeError: 'P' object is not an iterator"
        }

        test("reversed() by __reversed__, or by __len__ and __getitem__") {
            runBoa("""
                class Seq:
                    def __init__(self, *items):
                        self.items = items
                    def __len__(self):
                        return len(self.items)
                    def __getitem__(self, i):
                        return self.items[i]
                class Rev:
                    def __reversed__(self):
                        return iter("zyx")
                say (list(reversed(Seq("a", "b", "c"))), type(reversed(Seq())).__name__, list(reversed(Rev())))
            """.trimIndent()) shouldBe "(['c', 'b', 'a'], 'reversed', ['z', 'y', 'x'])"
        }
    }

    context("Calls, indexes and conversions") {

        test("__call__ gets positional and keyword arguments") {
            runBoa("""
                class Dose:
                    def __init__(self, factor):
                        self.factor = factor
                    def __call__(self, mg, *, unit="mg"):
                        return (mg * self.factor, unit)
                d = Dose(2)
                say (d(5), d(5, unit="ug"), callable(d), list(map(d, [1, 2])))
            """.trimIndent()) shouldBe "((10, 'mg'), (10, 'ug'), True, [(2, 'mg'), (4, 'mg')])"
            shouldThrow<TypeError> { runBoa("class P: pass\nP()(1)") }.render() shouldBe
                "TypeError: 'P' object is not callable"
        }

        test("__index__ wherever an int is needed") {
            runBoa("""
                class Idx:
                    def __init__(self, n):
                        self.n = n
                    def __index__(self):
                        return self.n
                i = Idx(2)
                say ([10, 20, 30][i], "abc"[i], list(range(Idx(3))), [1, 2, 3, 4][Idx(1):Idx(3)])
                say (bin(Idx(5)), hex(Idx(255)), oct(Idx(8)), chr(Idx(65)), int(Idx(9)), float(Idx(2)))
            """.trimIndent()) shouldBe "(30, 'c', [0, 1, 2], [2, 3])\n('0b101', '0xff', '0o10', 'A', 9, 2.0)"
            shouldThrow<TypeError> {
                runBoa("class Bad:\n    def __index__(self): return 'x'\n[1][Bad()]")
            }.render() shouldBe "TypeError: __index__ returned non-int (type str)"
        }

        test("__int__, __float__ and __round__, with CPython's checks") {
            runBoa("""
                class F:
                    def __int__(self):
                        return 7
                    def __float__(self):
                        return 2.5
                    def __round__(self, n=None):
                        return ("round", n)
                say (int(F()), float(F()), round(F()), round(F(), 2), round(F(), None))
            """.trimIndent()) shouldBe "(7, 2.5, ('round', None), ('round', 2), ('round', None))"
            shouldThrow<TypeError> {
                runBoa("class F:\n    def __float__(self): return 2\nfloat(F())")
            }.render() shouldBe "TypeError: F.__float__ returned non-float (type int)"
            shouldThrow<TypeError> { runBoa("class P: pass\nround(P())") }.render() shouldBe
                "TypeError: type P doesn't define __round__ method"
        }
    }

    context("__getattr__") {

        test("it answers only when normal lookup fails, and hasattr and getattr respect it") {
            runBoa("""
                class Record:
                    kind = "assay"
                    def __init__(self, **fields):
                        self._fields = fields
                    def __getattr__(self, name):
                        if name in self._fields:
                            return self._fields[name]
                        raise AttributeError(f"no field {name!r}")
                r = Record(well="B3", od=0.42)
                say (r.well, r.od, r.kind, hasattr(r, "od"), hasattr(r, "nope"), getattr(r, "nope", "-"))
            """.trimIndent()) shouldBe "('B3', 0.42, 'assay', True, False, '-')"
            shouldThrow<BoaRaise> {
                runBoa("class R:\n    def __getattr__(self, n): raise AttributeError(n)\nR().missing")
            }.render() shouldBe "AttributeError: missing"
        }

        test("an AttributeError from a property's getter reaches it too; implicit lookups never do") {
            runBoa("""
                class Any:
                    def __getattr__(self, name):
                        return "ga:" + name
                    @property
                    def broken(self):
                        raise AttributeError("inner")
                say (Any().broken, Any().x)
            """.trimIndent()) shouldBe "('ga:broken', 'ga:x')"
            shouldThrow<TypeError> {
                runBoa("class Any:\n    def __getattr__(self, n): return 1\nlen(Any())")
            }.render() shouldBe "TypeError: object of type 'Any' has no len()"
        }
    }

    context("NotImplemented and errors") {

        test("NotImplemented is a singleton builtin of type NotImplementedType") {
            runBoa("""
                say (NotImplemented, type(NotImplemented), type(NotImplemented)() is NotImplemented)
            """.trimIndent()) shouldBe "(NotImplemented, <class 'NotImplementedType'>, True)"
            Builtins.python["NotImplemented"] shouldBeSameInstanceAs Interpreter().evalExpr("NotImplemented")
        }

        test("an exception raised inside a special method propagates unchanged") {
            runBoa("""
                class Errs:
                    def __add__(self, other):
                        raise ArithmeticError("no add")
                try:
                    Errs() + 1
                except ArithmeticError as err:
                    say "caught " + str(err)
            """.trimIndent()) shouldBe "caught no add"
            shouldThrow<BoaRaise> {
                runBoa("class E:\n    def __len__(self): raise RuntimeError('no len')\nbool(E())")
            }.render() shouldBe "RuntimeError: no len"
        }
    }

    context("From the host") {

        test("Kotlin sees a class's equality, hash, truth and iteration after the script has run") {
            val interp = Interpreter()
            interp.load(vector + "\n" + """
                class Bag:
                    def __init__(self, *items):
                        self.items = items
                    def __len__(self):
                        return len(self.items)
                    def __iter__(self):
                        return iter(self.items)
                a = Vector(1, 2)
                b = Vector(1, 2)
                bag = Bag(1, 2, 3)
                empty = Bag()
            """.trimIndent())
            val a = interp["a"] as BoaInstance
            Py.eq(a, interp["b"]) shouldBe true
            Py.hash(a) shouldBe Py.hash(interp["b"])
            Py.truthy(interp["bag"]) shouldBe true
            Py.truthy(interp["empty"]) shouldBe false
            Py.iterator(interp["bag"]).asSequence().toList() shouldBe listOf(BigInteger.ONE, BigInteger.TWO, BigInteger.valueOf(3))
        }
    }
})

/** Runs [src] in this interpreter as the file runner does, chunk by chunk. */
private fun Interpreter.load(src: String) {
    for (chunk in Input.fileChunks(src.split("\n"))) exec(chunk) { }
}
