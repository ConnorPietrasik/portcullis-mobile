package top.pietrasik.portcullis.core.network

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.modules.SerializersModule
import java.math.BigDecimal

/**
 * Untyped `number` fields generate as `@Contextual BigDecimal`, which needs a serializer here or
 * fails on the first poll. [BigDecimal.toPlainString] keeps the exponent off the wire.
 */
internal object BigDecimalSerializer : KSerializer<BigDecimal> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("java.math.BigDecimal", PrimitiveKind.DOUBLE)

    override fun deserialize(decoder: Decoder): BigDecimal {
        val json = decoder as? JsonDecoder
            ?: throw SerializationException("BigDecimal is supported over JSON only")
        val content = (json.decodeJsonElement() as? JsonPrimitive)?.contentOrNull
            ?: throw SerializationException("expected a JSON number where a BigDecimal was expected")
        return content.toBigDecimalOrNull()
            ?: throw SerializationException("'$content' is not a number")
    }

    override fun serialize(encoder: Encoder, value: BigDecimal) {
        (encoder as JsonEncoder).encodeJsonElement(JsonUnquotedLiteral(value.toPlainString()))
    }
}

val apiJson: Json = Json {
    // The servers add fields; a newer server must not break an older app.
    ignoreUnknownKeys = true
    serializersModule = SerializersModule { contextual(BigDecimal::class, BigDecimalSerializer) }
}
