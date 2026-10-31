package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kixi.boa.expr.SyntaxError
import io.kixi.boa.expr.TypeError
import io.kixi.boa.expr.ValueError
import io.kixi.boa.expr.ZeroDivisionError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Quantities, currencies and measures (`docs/BoaUnits-design.md`): Ki.Core's
 * units with Python-facing rules. Transcript style: each expected string is
 * what the REPL echoes. Python has no units, so these are Boa-defined
 * semantics (KS-identical where KS has an answer), not CPython oracle pins;
 * the CPython 3.12.3 facts they rely on (every new form is a SyntaxError
 * there) are pinned in the "Python safety" context.
 */
class QuantitySpec : FunSpec({

    fun run(src: String): List<String> = Interpreter().execProgram(src)
    fun run1(src: String): String = run(src).last()
    fun err(src: String): String = shouldThrow<BoaError> { run(src) }.render()

    context("literals") {
        test("unit suffixes; every literal amount is an exact Dec, as in KS") {
            run1("23cm") shouldBe "23cm"
            run1("2.5cm") shouldBe "2.5cm"
            run1("(23cm).value") shouldBe "Dec('23')"
            run1("(2.5cm).value") shouldBe "Dec('2.5')"
            run1("(0.1cm + 0.2cm) == 0.3cm") shouldBe "True"
            run1("(23cm).unit") shouldBe "'cm'"
            run1("23cm.unit") shouldBe "'cm'"     // the suffix ends at the dot
        }

        test("exponents: Python's form and KS's three forms") {
            run1("5.5e-7m") shouldBe "0.00000055m"
            run1("5.5e(8)km") shouldBe "550000000km"
            run1("5.5e(-7)m") shouldBe "0.00000055m"
            run1("5.5en7m") shouldBe "0.00000055m"
            run1("5.5ep8km") shouldBe "550000000km"
        }

        test("a liter is written 1.L, as in KS and KD (L after a number is a Long's suffix in Ki)") {
            run1("1.L") shouldBe "1ℓ"
            run1("2.5.L, 1_000.L, 1e3.L, 5.5e(2).L, -0.5.L") shouldBe "(2.5ℓ, 1000ℓ, 1000ℓ, 550ℓ, -0.5ℓ)"
            run1("1.L + 500mL, 1.L == 1000mL, 1.5M * 2.L, (2.L).value") shouldBe "(1500mℓ, True, 3mol, Dec('2'))"
            run1("1.L.unit") shouldBe "'ℓ'"
            run1("1±0.1.L") shouldBe "1±0.1ℓ"
            run1("L = 3\nlist(1..L)") shouldBe "[1, 2, 3]"           // .. stays a range
            run1("Quantity('1.L')") shouldBe "1ℓ"
            err("# boa: python\n1.L") shouldBe "SyntaxError: invalid syntax"
        }

        test("a unit named on its own may be a plain L: as L, .to('L'), Quantity(5, 'L')") {
            run1("2500mL as L") shouldBe "2.5ℓ"
            run1("(1.L + 500mL) as L, 2.L as mL") shouldBe "(1.5ℓ, 2000mℓ)"
            run1("(750mL).to('L'), Quantity(5, 'L')") shouldBe "(0.75ℓ, 5ℓ)"
            run1("(500±5mL).to('L')") shouldBe "0.5±0.005ℓ"
            run1("L = 'L'\n(250mL).to(L)") shouldBe "0.25ℓ"       // a unit held in a variable
            err("1L") shouldBe err("1Lx")                         // after a number, L is still no unit
            err("2h as L") shouldBe "TypeError: can't convert h (Time) to ℓ (Volume)"
        }

        test("symbols with ° ² ³ µ ℓ, and their ASCII aliases") {
            run1("25°C") shouldBe "25°C"
            run1("25dC") shouldBe "25°C"
            run1("51.4m²") shouldBe "51.4m²"
            run1("51.4m2") shouldBe "51.4m²"
            run1("150µM") shouldBe "150µM"
            run1("150uM") shouldBe "150µM"
            run1("2ℓ") shouldBe "2ℓ"
        }

        test("currencies: prefix symbols and ISO suffixes") {
            run1("\$8.02") shouldBe "\$8.02"
            run1("€50.25") shouldBe "€50.25"
            run1("100USD") shouldBe "\$100"
            run1("2.5ETH") shouldBe "2.5ETH"
            run1("-\$5") shouldBe "-\$5"
        }

        test("reprs read back as the same quantity") {
            for (src in listOf("23cm", "2.5cm", "5.5e-7m", "25°C", "51.4m²", "\$8.02", "-\$5", "-3mm", "2.5ETH"))
                run1("eval_me = $src\nrepr(eval_me)").trim('\'').let { shown ->
                    run1("$shown == $src") shouldBe "True"
                }
        }
    }

    context("Python safety") {
        test("every unit form is rejected under # boa: python, as CPython rejects it") {
            for (src in listOf("23cm", "\$5", "5±1", "4 ⚭ 3", "5cm as mm"))
                shouldThrow<SyntaxError> { run("# boa: python\nx = $src") }.detail shouldBe "invalid syntax"
        }

        test("a keyword is never a unit: number-keyword adjacency keeps Python's meaning") {
            run1("1if True else 2") shouldBe "1"
            run1("[x for x in [1, 2]if x > 1]") shouldBe "[2]"
            run1("1in [1]") shouldBe "True"
            run1("1or 2") shouldBe "1"
        }

        test("Ξ stays an identifier start (KS's ether prefix is not read)") {
            run1("Ξ2 = 5\nΞ2 + 1") shouldBe "6"
        }

        test("as is a hard keyword, as in Python") {
            shouldThrow<SyntaxError> { run("as = 5") }
        }

        test("based ints and unknown suffixes lex as before") {
            run1("0x1F") shouldBe "31"
            run1("1_000") shouldBe "1000"
            shouldThrow<SyntaxError> { run("5zz") }
        }
    }

    context("arithmetic") {
        test("same dimension: converted to the smaller unit (Ki.Core)") {
            run1("10cm + 5mm") shouldBe "105mm"
            run1("1kg - 200g") shouldBe "800g"
        }

        test("a plain number is an amount in the quantity's unit, on either side") {
            run1("10cm + 5") shouldBe "15cm"
            run1("5 + 10cm") shouldBe "15cm"
            run1("10cm - 5") shouldBe "5cm"
            run1("5 - 10cm") shouldBe "-5cm"
            run1("sum([1cm, 2cm, 3mm])") shouldBe "33mm"
        }

        test("scaling") {
            run1("10cm * 2") shouldBe "20cm"
            run1("2 * 10cm") shouldBe "20cm"
            run1("10cm / 4") shouldBe "2.5cm"
            run1("10cm % 3") shouldBe "1cm"
            run1("2.5 * 4cm") shouldBe "10cm"           // a float scalar counts as the decimal it prints as
            run1("3 * Dec('0.5') * 2cm") shouldBe "3cm"
        }

        test("across dimensions through UnitAlgebra; ⚭ is KS's spelling of the product") {
            run1("150mM * 1ℓ") shouldBe "150mmol"
            run1("150mmol / 1ℓ") shouldBe "150mM"
            run1("4cm * 3cm") shouldBe "12cm²"
            run1("4cm ⚭ 3cm") shouldBe "12cm²"
        }

        test("same-dimension division is a plain number") {
            run1("300mm / 1m") shouldBe "Dec('0.3')"
            run1("2m / 1m") shouldBe "Dec('2')"
        }

        test("unary operators, abs, augmented assignment") {
            run1("-5cm") shouldBe "-5cm"
            run1("+5cm") shouldBe "5cm"
            run1("abs(-5cm)") shouldBe "5cm"
            run1("r = 5cm\nr += 5mm\nr") shouldBe "55mm"
        }

        test("unit mismatches are TypeErrors naming both units") {
            err("10cm + 5g") shouldBe "TypeError: incompatible units for +: cm (Length) and g (Mass)"
            err("\$1 + €1") shouldBe "TypeError: incompatible units for +: USD and EUR"
        }

        test("unsupported pairings keep Python's message shape") {
            err("'a' + 5cm") shouldBe "TypeError: can only concatenate str (not \"Quantity\") to str"
            err("5 / 10cm") shouldBe "TypeError: unsupported operand type(s) for /: 'int' and 'Quantity'"
            err("10cm // 3") shouldBe "TypeError: unsupported operand type(s) for //: 'Quantity' and 'int'"
            err("10cm ** 2") shouldBe "TypeError: unsupported operand type(s) for ** or pow(): 'Quantity' and 'int'"
            err("4 ⚭ 3") shouldBe "TypeError: unsupported operand type(s) for ⚭: 'int' and 'int'"
        }

        test("division by zero") {
            shouldThrow<ZeroDivisionError> { run("10cm / 0") }.render() shouldBe
                    "ZeroDivisionError: division by zero"
            shouldThrow<ZeroDivisionError> { run("10cm / 0cm") }
        }
    }

    context("conversion") {
        test("as takes a unit symbol; it binds below arithmetic, above comparison") {
            run1("1500mm as m") shouldBe "1.5m"
            run1("10cm + 4mm as mm") shouldBe "104mm"
            run1("100°C as K") shouldBe "373.15K"
            run1("100°C as °F") shouldBe "212°F"
            run1("51.4m² as cm²") shouldBe "514000cm²"
            run1("1m as cm == 100cm") shouldBe "True"
            run1("20°C as K as °C") shouldBe "20°C"
        }

        test(".to() takes the target as a value") {
            run1("(2.5cm).to('mm')") shouldBe "25mm"
            run1("target = 'mm'\n(1m).to(target)") shouldBe "1000mm"
        }

        test("conversion errors") {
            err("5cm as g") shouldBe "TypeError: can't convert cm (Length) to g (Mass)"
            err("5cm as zz") shouldBe "ValueError: unknown unit 'zz'"
            err("5 as cm") shouldBe "TypeError: can't convert 'int' to cm: only a Quantity or Measure has a unit"
            err("(5cm).to(5)") shouldBe "TypeError: Quantity.to() argument must be str, not 'int'"
        }
    }

    context("equality, hashing, order, truth") {
        test("== is by amount; mismatches are False, never errors") {
            run("10cm == 100mm\n0°C == 273.15K\n10cm == 10g\n10cm == 10\n\$1 == 1USD\n\$1 == €1") shouldBe
                    listOf("True", "True", "False", "False", "True", "False")
        }

        test("equal amounts hash alike, so they share dict and set slots") {
            run1("{10cm: 'a'}[100mm]") shouldBe "'a'"
            run1("len({1m, 100cm, 1000mm})") shouldBe "1"
            run1("hash(0°C) == hash(273.15K)") shouldBe "True"
        }

        test("ordering within a dimension; across dimensions a TypeError") {
            run1("sorted([1m, 5cm, 20mm])") shouldBe "[20mm, 5cm, 1m]"
            run1("min([3cm, 2mm])") shouldBe "2mm"
            run1("1kg > 999g") shouldBe "True"
            err("1cm < 1g") shouldBe "TypeError: can't compare cm (Length) with g (Mass)"
            err("1cm < 1") shouldBe "TypeError: '<' not supported between instances of 'Quantity' and 'int'"
        }

        test("a quantity is falsy when its amount is zero") {
            run("bool(0cm)\nbool(1cm)\nbool(0.0kg)") shouldBe listOf("False", "True", "False")
        }
    }

    context("types and construction") {
        test("Quantity and Measure are Ki builtins") {
            run1("type(23cm)") shouldBe "<class 'Quantity'>"
            run1("isinstance(5cm, Quantity)") shouldBe "True"
            run1("isinstance(5, Quantity)") shouldBe "False"
            shouldThrow<BoaError> { run("# boa: python\nQuantity") }
        }

        test("constructors read Boa's own literal grammar") {
            run("Quantity('5cm')\nQuantity(5, 'cm')\nQuantity('\$8.02')\nQuantity('-3mm')") shouldBe
                    listOf("5cm", "5cm", "\$8.02", "-3mm")
            err("Quantity('5 cm')") shouldBe "ValueError: invalid quantity literal: '5 cm'"
            err("Quantity(5, 'zz')") shouldBe "ValueError: unknown unit 'zz'"
        }

        test("annotations, parameters and when matchers") {
            run1("x: Quantity = 5mg\nx") shouldBe "5mg"
            shouldThrow<TypeError> { run("x: Quantity = 5") }
            run1("def dose(m: Quantity) -> Quantity:\n    return m * 2\ndose(250mg)") shouldBe "500mg"
            runBoa("when 5cm:\n    is Quantity: say \"quantity\"\n    else: say \"other\"") shouldBe "quantity"
        }

        test("data attributes are read-only") {
            err("q = 5cm\nq.value = 3") shouldBe "AttributeError: 'Quantity' object attribute 'value' is read-only"
            err("(5cm).nope") shouldBe "AttributeError: 'Quantity' object has no attribute 'nope'"
        }

        test("str, f-strings and containers show the repr") {
            run1("str(23cm)") shouldBe "'23cm'"
            run1("f'{10cm} and {\$8.02}'") shouldBe "'10cm and \$8.02'"
            run1("[1cm, 2mm]") shouldBe "[1cm, 2mm]"
        }
    }

    context("measures") {
        test("literals: the unit written once applies to both") {
            run1("0.0042±0.0006µM") shouldBe "0.0042±0.0006µM"
            run1("5±1") shouldBe "5±1"
            run1("type(5±1)") shouldBe "<class 'Measure'>"
        }

        test("± binds tighter than * and looser than unary minus") {
            run1("2 * 5±1") shouldBe "10.0±2.0"
            run1("-5±1") shouldBe "-5±1"
            shouldThrow<SyntaxError> { run("5±1±2") }.detail shouldBe
                    "a measure has one uncertainty: write (a ± b) ± c to combine two"
        }

        test("propagation (Ki.Core: quadrature for + and -, relative for * and /)") {
            run1("(10±3) + (20±4)") shouldBe "30.0±5.0"
            run1("(4±0.3) * 2") shouldBe "8.0±0.6"
        }

        test("members and conversion") {
            run("(20±0.5°C).value\n(20±0.5°C).uncertainty\n(10±0.5).relative\n(5±1cm).unit\n(20±0.5°C).to('°F')") shouldBe
                    listOf("20°C", "0.5°C", "0.05", "'cm'", "68±0.9°F")
            run1("(20±0.5°C) as °F") shouldBe "68±0.9°F"
        }

        test("equality by amount, consistent hash, order among measures only") {
            run1("(1±0.1cm) == (10±1mm)") shouldBe "True"
            run1("len({1±0.1cm, 10±1mm})") shouldBe "1"
            run1("(5±1) < (5±2)") shouldBe "True"
            run1("(5±1) == 5") shouldBe "False"
            err("(5±1) < 5") shouldBe "TypeError: '<' not supported between instances of 'Measure' and 'int'"
        }

        test("construction and errors") {
            run("Measure(5, 1)\nMeasure('0.512±0.008')") shouldBe listOf("5±1", "0.512±0.008")
            shouldThrow<ValueError> { run("5 ± -1") }
            shouldThrow<TypeError> { run("'a' ± 1") }
        }
    }
})
