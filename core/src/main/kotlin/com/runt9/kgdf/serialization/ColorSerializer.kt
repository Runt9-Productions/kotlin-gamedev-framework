package com.runt9.kgdf.serialization

import com.badlogic.gdx.graphics.Color
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** As hex digits, red first and alpha last: `ff69b4ff`. Each channel is rounded down to one of 256 steps. */
object ColorSerializer : KSerializer<Color> {
    override val descriptor = PrimitiveSerialDescriptor("Color", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Color) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): Color = Color.valueOf(decoder.decodeString())
}
