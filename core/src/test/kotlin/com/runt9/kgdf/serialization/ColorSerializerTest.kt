package com.runt9.kgdf.serialization

import com.badlogic.gdx.graphics.Color
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json

class ColorSerializerTest : FunSpec({
    // Four different channels, so that none can stand in for another.
    val color = Color(1f, 0.4f, 0.2f, 0.6f)
    val json = "\"ff663399\""

    test("a color is written as its red, green, blue and alpha in hex digits") {
        Json.encodeToString(ColorSerializer, color) shouldBe json
    }

    test("the hex digits are read back as the same color") {
        Json.decodeFromString(ColorSerializer, json) shouldBe color
    }
})
