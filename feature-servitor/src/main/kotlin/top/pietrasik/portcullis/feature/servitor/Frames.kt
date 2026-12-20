package top.pietrasik.portcullis.feature.servitor

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import top.pietrasik.portcullis.core.network.apiJson
import top.pietrasik.portcullis.feature.servitor.models.ToolImage

internal fun String.bodyOrNull(): JsonObject? =
    runCatching { apiJson.parseToJsonElement(this) }.getOrNull() as? JsonObject

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.num(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

internal fun JsonObject.flag(key: String): Boolean? = (this[key] as? JsonPrimitive)?.boolOrNull

internal fun JsonObject.member(key: String): JsonObject? = this[key] as? JsonObject

/** Non-empty body, or null when withheld (empty, with its size beside it). */
internal fun JsonObject.carried(key: String): JsonObject? = member(key)?.takeIf { it.isNotEmpty() }

/** [carried] for a string body. */
internal fun JsonObject.carriedText(key: String): String? = str(key)?.takeIf(String::isNotEmpty)

private val JsonPrimitive.intOrNull: Int? get() = content.toIntOrNull()

private val JsonPrimitive.boolOrNull: Boolean? get() = contentOrNull?.toBooleanStrictOrNull()

/** One tool output: its text, the pictures it carried, and what a withheld body left of its size. */
internal data class Output(
    val text: String,
    val images: List<ToolImage>,
    val chars: Int?,
    val error: Boolean = false,
) {
    companion object {
        /** Body under [key]; a withheld key goes empty with `x_chars`/`x_omitted` beside it. */
        fun of(holder: JsonObject?, key: String): Output {
            val content = holder?.get(key)
            val parts = when (content) {
                is JsonArray -> content.mapNotNull { it as? JsonObject }
                is JsonObject -> listOf(content)
                else -> emptyList()
            }
            val text = (content as? JsonPrimitive)?.contentOrNull
                ?: parts.filter { it.str("type") == "text" }.mapNotNull { it.str("text") }.joinToString("")
            val carried = parts.mapNotNull { part ->
                val data = part.takeIf { it.str("type") == "image" }?.str("data") ?: return@mapNotNull null
                ToolImage(
                    mime = part.str("mimeType") ?: "application/octet-stream",
                    bytes = decodedSize(data),
                    data = data,
                )
            }
            return Output(
                text = text,
                images = carried.ifEmpty { holder?.let { meters(it) } ?: emptyList() },
                chars = holder?.num("${key}_chars"),
            )
        }

        /** The body a snapshot row carries whole, with the size the projection left beside it. */
        fun ofMessage(text: String?, images: List<ToolImage>, chars: Int?, error: Boolean = false): Output =
            Output(text.orEmpty(), images, chars, error)

        /** The meters the projection leaves where pictures were: mime and decoded size, no bytes. */
        internal fun meters(container: JsonObject): List<ToolImage> =
            (container[IMAGES] as? JsonArray)?.mapNotNull { meter ->
                (meter as? JsonObject)?.let {
                    ToolImage(
                        mime = it.str("mime") ?: "application/octet-stream",
                        bytes = it.num("bytes") ?: 0,
                        data = null,
                    )
                }
            } ?: emptyList()
    }
}

private const val IMAGES = "images"

/** Output under [key]; size and meters ride the envelope or the frame, whichever went. */
internal fun frameOutput(frame: JsonObject, key: String): Output {
    val envelope = frame.member(key) ?: return Output("", emptyList(), null)
    val content = Output.of(envelope, "content")
    return if (content.chars == null) {
        // Envelope went: size and meters ride the frame.
        content.copy(
            chars = frame.num("${key}_chars"),
            images = content.images.ifEmpty { Output.meters(frame) },
        )
    } else {
        content
    }
}

/** Decoded size of a base64 body from its length, padding dropped. */
internal fun decodedSize(data: String): Int = (data.trimEnd('=').length * 3) / 4
