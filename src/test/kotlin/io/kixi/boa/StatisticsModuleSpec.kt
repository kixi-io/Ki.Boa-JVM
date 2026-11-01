package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * `statistics` (`expr/StatisticsModule.kt`): what the CPython cross-check
 * (`statistics_cases.txt`) cannot cover. That is Ki's `Dec`, which takes
 * the place of Python's `Decimal` (results pinned against CPython's
 * `Decimal` for the same data), `StatisticsError` as a class each
 * interpreter owns, and replicate statistics pinned against CPython 3.12.3.
 */
class StatisticsModuleSpec : FunSpec({

    context("replicate statistics are CPython's to the last digit") {
        test("mean, stdev and CV of eight absorbance replicates") {
            val reads = "[0.512, 0.498, 0.505, 0.521, 0.489, 0.502, 0.511, 0.495]"
            runBoa("import statistics as st\nst.mean($reads), st.stdev($reads)") shouldBe "(0.504125, 0.010343217239193183)"
        }

        test("a standard curve's correlation") {
            runBoa("import statistics as st\nst.correlation([0.0, 0.5, 1.0, 2.0, 4.0], [0.052, 0.161, 0.278, 0.497, 0.951])") shouldBe
                "0.9999758592093223"
        }

        test("stdev is the correctly rounded square root of the exact variance") {
            // 0.1 + 0.2 style data whose float variance would round differently.
            runBoa("import statistics as st\nst.stdev([0.1, 0.2, 0.3]), st.pstdev([1e-300, 2e-300, 3e-300])") shouldBe
                "(0.09999999999999999, 8.164965809277262e-301)"
        }
    }

    context("Ki's Dec, as Python's Decimal") {
        test("means and variances stay Dec, to Dec's 28 digits") {
            val data = "[Dec('1.5'), Dec('2.5'), Dec('4.0')]"
            runBoa("import statistics as st\nst.mean($data)") shouldBe "Dec('2.666666666666666666666666667')"
            runBoa("import statistics as st\nst.variance($data)") shouldBe "Dec('1.583333333333333333333333333')"
            runBoa("import statistics as st\nst.stdev($data)") shouldBe "Dec('1.258305739211791616206114134')"
            runBoa("import statistics as st\nst.pstdev($data)") shouldBe "Dec('1.027402333828162741708365397')"
        }

        test("ints join Dec, floats do not") {
            runBoa("import statistics as st\nst.mean([1, Dec('0.5')]), st.mean([Dec('1'), Dec('2')]), st.median([Dec('1'), Dec('2')])") shouldBe
                "(Dec('0.75'), Dec('1.5'), Dec('1.5'))"
            shouldThrow<BoaError> { runBoa("import statistics as st\nst.mean([Dec('1'), 2.0])") }.render() shouldBe
                "TypeError: don't know how to coerce Dec and float"
        }
    }

    context("StatisticsError") {
        test("is a ValueError named for its module, raised for empty data") {
            runBoa(
                "import statistics\ntry:\n    statistics.median([])\nexcept ValueError as e:\n    type(e).__name__, str(e), isinstance(e, statistics.StatisticsError)"
            ) shouldBe "('StatisticsError', 'no median for empty data', True)"
            shouldThrow<BoaError> { runBoa("import statistics\nstatistics.mode([])") }.render() shouldBe
                "StatisticsError: no mode for empty data"
        }

        test("belongs to the interpreter that imported the module") {
            val a = Interpreter()
            val b = Interpreter()
            a.exec("import statistics")
            b.exec("import statistics")
            a.exec("statistics.StatisticsError.lab_note = 'a'")
            a.evalExpr("statistics.StatisticsError.lab_note") shouldBe "a"
            shouldThrow<BoaError> { b.evalExpr("statistics.StatisticsError.lab_note") }.render() shouldBe
                "AttributeError: type object 'StatisticsError' has no attribute 'lab_note'"
        }
    }

    test("works on Boa's ranges and generators") {
        runBoa("import statistics as st\nst.mean(1..100), st.median(x * x for x in 1..<6), st.quantiles(1..9, n=4)") shouldBe
            "(50.5, 9, [2.5, 5.0, 7.5])"
    }
})
