package com.runt9.kgdf.ext

import com.badlogic.gdx.math.Vector2
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withData
import io.kotest.matchers.shouldBe
import java.util.*

private data class AdjacencyCase(val description: String, val position: Vector2, val orthogonalOnly: Boolean, val withDiagonals: Boolean)

// The format follows the default locale, so every test pins one and the suite reads the same on any machine.
class MathExtTest : FunSpec({
    val originalLocale = Locale.getDefault()
    beforeTest { Locale.setDefault(Locale.US) }
    afterSpec { Locale.setDefault(originalLocale) }

    context("displayDecimal keeping trailing zeros") {
        test("pads to the requested places") {
            3.0.displayDecimal(2) shouldBe "3.00"
            2.2.displayDecimal(2) shouldBe "2.20"
        }

        test("is the default") {
            2.2.displayDecimal() shouldBe "2.20"
        }
    }

    context("displayDecimal trimming trailing zeros") {
        test("a whole number shows no separator") {
            3.0.displayDecimal(2, trimTrailingZeros = true) shouldBe "3"
            10.0.displayDecimal(2, trimTrailingZeros = true) shouldBe "10"
            (-3.0).displayDecimal(2, trimTrailingZeros = true) shouldBe "-3"
        }

        test("drops only the zeros after the last significant place") {
            2.2.displayDecimal(2, trimTrailingZeros = true) shouldBe "2.2"
            2.22.displayDecimal(2, trimTrailingZeros = true) shouldBe "2.22"
            100.5.displayDecimal(2, trimTrailingZeros = true) shouldBe "100.5"
        }

        test("rounds to the requested places before trimming") {
            2.999.displayDecimal(2, trimTrailingZeros = true) shouldBe "3"
            2.204.displayDecimal(2, trimTrailingZeros = true) shouldBe "2.2"
        }

        test("leaves zeros in the whole number alone when there are no decimal places") {
            10.0.displayDecimal(0, trimTrailingZeros = true) shouldBe "10"
        }

        test("drops a comma separator as well as a point") {
            Locale.setDefault(Locale.GERMANY)

            3.0.displayDecimal(2, trimTrailingZeros = true) shouldBe "3"
            2.2.displayDecimal(2, trimTrailingZeros = true) shouldBe "2,2"
        }

        test("a Float trims the same as a Double") {
            2.2f.displayDecimal(2, trimTrailingZeros = true) shouldBe "2.2"
            3f.displayDecimal(2, trimTrailingZeros = true) shouldBe "3"
        }

        test("NaN and the infinities show as themselves") {
            Double.NaN.displayDecimal(2, trimTrailingZeros = true) shouldBe "NaN"
            Double.POSITIVE_INFINITY.displayDecimal(2, trimTrailingZeros = true) shouldBe "Infinity"
            Double.NEGATIVE_INFINITY.displayDecimal(2, trimTrailingZeros = true) shouldBe "-Infinity"
        }

        test("a negative that rounds to zero shows as zero with no sign") {
            (-0.001).displayDecimal(2, trimTrailingZeros = true) shouldBe "0"
            (-0.0).displayDecimal(2, trimTrailingZeros = true) shouldBe "0"
            (-0.3).displayDecimal(0, trimTrailingZeros = true) shouldBe "0"
        }
    }

    context("isAdjacentTo, from (1,1)") {
        withData(
            nameFn = { it.description },
            AdjacencyCase("left", Vector2(0f, 1f), orthogonalOnly = true, withDiagonals = true),
            AdjacencyCase("right", Vector2(2f, 1f), orthogonalOnly = true, withDiagonals = true),
            AdjacencyCase("below", Vector2(1f, 0f), orthogonalOnly = true, withDiagonals = true),
            AdjacencyCase("above", Vector2(1f, 2f), orthogonalOnly = true, withDiagonals = true),
            AdjacencyCase("below left", Vector2(0f, 0f), orthogonalOnly = false, withDiagonals = true),
            AdjacencyCase("below right", Vector2(2f, 0f), orthogonalOnly = false, withDiagonals = true),
            AdjacencyCase("above left", Vector2(0f, 2f), orthogonalOnly = false, withDiagonals = true),
            AdjacencyCase("above right", Vector2(2f, 2f), orthogonalOnly = false, withDiagonals = true),
            AdjacencyCase("the same cell", Vector2(1f, 1f), orthogonalOnly = false, withDiagonals = false),
            AdjacencyCase("two to the right", Vector2(3f, 1f), orthogonalOnly = false, withDiagonals = false),
            AdjacencyCase("two along the diagonal", Vector2(3f, 3f), orthogonalOnly = false, withDiagonals = false),
        ) { case ->
            val origin = Vector2(1f, 1f)

            withClue("by default") { origin.isAdjacentTo(case.position) shouldBe case.orthogonalOnly }
            withClue("with diagonals") { origin.isAdjacentTo(case.position, includeDiagonals = true) shouldBe case.withDiagonals }
        }
    }
})
