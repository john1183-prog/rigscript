package com.example.engine.audio

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonPrimitive

/** [CueTime] as a bare JSON number or string. CI only: the local harness has a stand-in in tools/localjvm/stubs. */
object CueTimeSerializer : KSerializer<CueTime> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("CueTime", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: CueTime) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("a cue time is JSON only")
        val ref = value.ref
        json.encodeJsonElement(if (ref != null) JsonPrimitive(ref) else JsonPrimitive(value.sec))
    }

    override fun deserialize(decoder: Decoder): CueTime {
        val json = decoder as? JsonDecoder ?: throw SerializationException("a cue time is JSON only")
        val p = json.decodeJsonElement() as? JsonPrimitive
        if (p != null && p.isString) return CueTime(ref = p.content)
        val sec = p?.content?.toDoubleOrNull() ?: throw SerializationException("at must be a number or a marker like @intro")
        return CueTime(sec)
    }
}
