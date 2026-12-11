package top.pietrasik.portcullis.core.network

import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import java.math.BigDecimal

@Serializable
private data class Probe(val a: Int)

@Serializable
private data class Nums(
    @Contextual val created: BigDecimal,
    @Contextual val ratio: BigDecimal? = null,
)

// The shape Metrics.kt and its neighbours generate: numbers in a list, beside free-form values.
@Serializable
private data class Meters(
    val load: List<@Contextual BigDecimal>,
    val meta: JsonElement? = null,
)

class ApiJsonTest {
    @Test
    fun `unknown keys are ignored`() {
        assertEquals(1, apiJson.decodeFromString(Probe.serializer(), """{"a":1,"b":2}""").a)
    }

    @Test
    fun `contextual numbers survive a round trip through apiJson`() {
        val nums = apiJson.decodeFromString(Nums.serializer(), """{"created":63.50,"ratio":1.7e3}""")
        assertEquals("63.50", nums.created.toPlainString())
        // The exponent form flattens on the way out, and the number stays bare.
        assertEquals("""{"created":63.50,"ratio":1700}""", apiJson.encodeToString(Nums.serializer(), nums))
    }

    @Test
    fun `contextual numbers in lists and beside free-form values round trip`() {
        val meters = apiJson.decodeFromString(Meters.serializer(), """{"load":[1.50,2],"meta":{"a":1}}""")
        assertEquals(listOf("1.50", "2"), meters.load.map { it.toPlainString() })
        assertEquals(
            """{"load":[1.50,2],"meta":{"a":1}}""",
            apiJson.encodeToString(Meters.serializer(), meters),
        )
    }

    // A non-number must fail as a serialization error, not a raw cast or number-format exception.
    @Test
    fun `a non-number where a BigDecimal was expected is a serialization exception`() {
        val thrown = runCatching {
            apiJson.decodeFromString(Nums.serializer(), """{"created":"soon"}""")
        }.exceptionOrNull()
        assertInstanceOf(SerializationException::class.java, thrown)
    }
}
