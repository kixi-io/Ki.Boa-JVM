package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * `random` (`expr/RandomModule.kt`): what the CPython cross-check
 * (`random_module_cases.txt`) cannot pin, because it is unseeded or about
 * interpreters, plus reference draws pinned against CPython 3.12.3 for a
 * lab's typical uses (a randomized plate layout, simulated replicates).
 */
class RandomModuleSpec : FunSpec({

    context("CPython's numbers for a seeded script") {
        test("the first draws after seed(42), seed(2026) and seed('plate-P1')") {
            runBoa("import random\nrandom.seed(42)\nrandom.random(), random.random()") shouldBe
                "(0.6394267984578837, 0.025010755222666936)"
            runBoa("import random\nrandom.seed(2026)\n[random.randint(1, 96) for _ in range(6)]") shouldBe
                "[16, 41, 65, 66, 83, 14]"
            runBoa("import random\nrandom.seed('plate-P1')\nrandom.getrandbits(64)") shouldBe "9042148120168849189"
        }

        test("a randomized 96-well layout is CPython's") {
            runBoa(
                """
                import random
                random.seed(7)
                wells = [r + str(c) for r in 'ABCDEFGH' for c in range(1, 13)]
                samples = ['blank'] * 8 + ['std'] * 16 + ['unknown'] * 72
                random.shuffle(samples)
                [w for w, s in zip(wells, samples) if s == 'blank']
                """.trimIndent()
            ) shouldBe "['A8', 'A9', 'C2', 'D7', 'F6', 'G11', 'H2', 'H8']"
        }

        test("simulated replicates are CPython's") {
            runBoa("import random\nrandom.seed(1)\n[round(random.gauss(0.5, 0.02), 6) for _ in range(4)]") shouldBe
                "[0.525764, 0.528989, 0.501327, 0.484709]"
        }
    }

    context("generators") {
        test("an unseeded generator draws from the system's entropy") {
            val draws = (1..4).map { runBoa("import random\nrandom.random()") }.toSet()
            draws.size shouldBe 4
            runBoa("import random\nrandom.Random().random() != random.Random().random()") shouldBe "True"
        }

        test("each interpreter has its own module generator") {
            val a = Interpreter()
            val b = Interpreter()
            a.exec("import random")
            b.exec("import random")
            a.exec("random.seed(5)")
            b.exec("random.seed(5)")
            val first = a.evalExpr("random.random()")
            a.evalExpr("random.random()")
            b.evalExpr("random.random()") shouldBe first
        }

        test("Random instances do not share state with the module or each other") {
            runBoa(
                "import random\nrandom.seed(3)\nr = random.Random(3)\nx = r.random()\nrandom.random() == x, r.random() != x"
            ) shouldBe "(True, True)"
        }

        test("SystemRandom draws from the system and has no state") {
            runBoa("import random\nr = random.SystemRandom()\n0 <= r.random() < 1, 1 <= r.randint(1, 6) <= 6, r.getrandbits(70) < 2**70") shouldBe
                "(True, True, True)"
            runBoa("import random\nrandom.SystemRandom(1).seed(5)") shouldBe ""
            shouldThrow<BoaError> { runBoa("import random\nrandom.SystemRandom().getstate()") }.render() shouldBe
                "NotImplementedError: System entropy source does not have state."
        }

        test("the constructor's messages, and binomialvariate is not provided") {
            shouldThrow<BoaError> { runBoa("import random\nrandom.Random(1, 2)") }.render() shouldBe
                "TypeError: Random.__init__() takes from 1 to 2 positional arguments but 3 were given"
            shouldThrow<BoaError> { runBoa("import random\nrandom.binomialvariate(10, 0.5)") }.render() shouldBe
                "AttributeError: module 'random' has no attribute 'binomialvariate'"
        }
    }

    context("in Boa's own syntax") {
        test("a range literal is a population") {
            runBoa("import random\nrandom.seed(4)\nrandom.sample(1..96, 3), random.choice(1..<10)") shouldBe
                runBoa("import random\nrandom.seed(4)\nrandom.sample(range(1, 97), 3), random.choice(range(1, 10))")
        }

        test("uniform with Ki's Dec raises as Python's Decimal does") {
            shouldThrow<BoaError> { runBoa("import random\nrandom.uniform(Dec('1.0'), Dec('2.0'))") }.render() shouldBe
                "TypeError: unsupported operand type(s) for *: 'Dec' and 'float'"
        }
    }

    test("state round-trips through getstate and setstate across generators") {
        runBoa(
            "import random\na = random.Random(9)\nb = random.Random()\nb.setstate(a.getstate())\n[a.random() for _ in range(3)] == [b.random() for _ in range(3)]"
        ) shouldBe "True"
        runBoa("import random\nrandom.seed(1)\nrandom.getstate() == random.Random(1).getstate()") shouldBe "True"
        runBoa("import random\nrandom.seed(1)\nrandom.getstate() != random.Random(2).getstate()") shouldBe "True"
    }
})
