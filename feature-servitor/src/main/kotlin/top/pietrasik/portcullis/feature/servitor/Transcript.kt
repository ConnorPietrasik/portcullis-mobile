package top.pietrasik.portcullis.feature.servitor

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.network.StreamUpdate
import top.pietrasik.portcullis.core.network.apiJson
import top.pietrasik.portcullis.feature.servitor.models.Msg
import top.pietrasik.portcullis.feature.servitor.models.MsgBlock
import top.pietrasik.portcullis.feature.servitor.models.SessionRow
import top.pietrasik.portcullis.feature.servitor.models.ToolCall

/** What a row draws, in the order its parts arrived: prose, reasoning, or a call and its output. */
internal enum class PartKind { Prose, Reasoning, Call }

/** One content part. Withheld bodies arrive empty, size in [bodyChars]. */
internal data class Part(
    val kind: PartKind,
    val body: String = "",
    val bodyChars: Int? = null,
    val toolCallId: String? = null,
    val toolName: String? = null,
    val arguments: String = "",
    val argumentsChars: Int? = null,
    val result: Output? = null,
)

/** One row of the transcript. [minted] rows are the phone's own: the wire names none of them yet. [live] is the message still being written. */
internal data class Row(val id: String, val role: Msg.Role, val parts: List<Part>, val minted: Boolean = false, val live: Boolean = false)

/** What the screen draws, and whether a run is in flight. */
internal data class Transcript(val rows: List<Row>, val running: Boolean)

/** Snapshot + tail state. A live message has no id until pi appends it; [transcript] is state
 * because the composer writes between frames. */
internal class Fold {
    private val settled = mutableListOf<Row>()
    private var live: Live? = null
    // Said rows made while a message is being written: drawn after it, and settled with it.
    private val trailing = mutableListOf<Row>()
    private var minted = 0

    private val _transcript = mutableStateOf(Transcript(emptyList(), false))

    /** What the screen draws: what settled, then the message being written. */
    val transcript: State<Transcript> = _transcript

    /** Run in flight, seeded from row `busy` (its frames predate the cursor). */
    var running: Boolean = false
        internal set(value) {
            field = value
            publish()
        }

    private fun publish() {
        _transcript.value = Transcript(settled + listOfNotNull(live?.row()) + trailing, running)
    }

    /** Human's message, minted; the next snapshot replaces it. Returns its id, so a send that
     * does not land can take it back with [retract]. */
    fun say(text: String): String {
        val id = addUser(text)
        publish()
        return id
    }

    /** Take back a [say] that did not land. No-op once a snapshot has named the row instead. */
    fun retract(id: String) {
        if (settled.removeAll { it.id == id } || trailing.removeAll { it.id == id }) publish()
    }

    // A user row behind a live message: the steer lands in its turn.
    private fun addUser(text: String): String {
        val said = Row("said-${minted++}", Msg.Role.user, listOf(Part(kind = PartKind.Prose, body = text)), minted = true)
        if (live == null) settled += said else trailing += said
        return said.id
    }

    /** Replace settled rows. Keep live/trailing unless [keepLive] is false (settled re-read).
     * Drop live only when a new assistant row covers it; drop a steer only if it follows it.
     * Minted rows the snapshot does not carry yet, and bodies it withholds that were held, are kept. */
    fun snapshot(messages: List<Msg>, keepLive: Boolean = true) {
        val previous = settled.filter { !it.minted }.associateBy { it.id }
        val incoming = rowsOf(messages).map { mergeHeld(previous[it.id], it) }.toMutableList()
        if (keepLive) {
            // A synthetic call row the snapshot now carries is that row's call, not a second one.
            settled.filter(::isCallRow).forEach { syntheticRow ->
                val synthetic = syntheticRow.parts.single()
                val at = incoming.indexOfFirst { row ->
                    row.parts.any { it.kind == PartKind.Call && it.toolCallId == synthetic.toolCallId }
                }
                if (at >= 0) incoming[at] = mergeCallPartIntoRow(incoming[at], synthetic)
            }
        }
        val preserved = if (keepLive) preservedMinted(incoming) else emptyList()
        val settledAssistants = settled.count { it.role == Msg.Role.assistant && !it.id.startsWith("call-") }
        val writing = if (keepLive) live?.row() else null
        if (writing != null) {
            var assistantOrdinal = 0
            val covering = incoming.indexOfFirst { row ->
                if (row.role != Msg.Role.assistant) return@indexOfFirst false
                val ordinal = assistantOrdinal++
                ordinal >= settledAssistants && covers(writing, row)
            }
            if (covering >= 0) {
                live = null
                // Synthetic call rows behind the live message for calls the covering row carries.
                val merged = absorbFrom(trailing, incoming[covering].parts)
                incoming[covering] = incoming[covering].copy(parts = merged.first)
                val persisted = incoming.drop(covering + 1)
                    .filter { it.role == Msg.Role.user }
                    .mapNotNull { it.parts.firstOrNull()?.body }
                    .toMutableList()
                trailing.removeAll { said ->
                    val text = said.parts.firstOrNull()?.body
                    text != null && persisted.remove(text)
                }
            }
        }
        settled.clear()
        settled.addAll(incoming)
        settled.addAll(preserved)
        if (!keepLive) {
            live = null
            trailing.clear()
        }
        publish()
    }

    /** Minted settled rows the snapshot does not carry yet: kept until it does. */
    private fun preservedMinted(incoming: List<Row>): List<Row> {
        val userTexts = incoming.filter { it.role == Msg.Role.user }
            .mapNotNull { it.parts.firstOrNull()?.body }.toMutableList()
        return settled.filter { it.minted }.filterNot { row ->
            when (row.role) {
                Msg.Role.user -> {
                    val text = row.parts.firstOrNull()?.body
                    text != null && userTexts.remove(text)
                }
                Msg.Role.assistant -> {
                    val synthetic = row.takeIf(::isCallRow)?.parts?.single()
                    if (synthetic != null) {
                        // A synthetic call row is the call itself, wherever the row carries it.
                        incoming.any { candidate ->
                            candidate.parts.any { it.kind == PartKind.Call && it.toolCallId == synthetic.toolCallId }
                        }
                    } else {
                        incoming.any { candidate ->
                            candidate.role == Msg.Role.assistant &&
                                (candidate.parts == row.parts || covers(row, candidate))
                        }
                    }
                }
                Msg.Role.compaction -> incoming.any { candidate ->
                    candidate.role == Msg.Role.compaction &&
                        candidate.parts.firstOrNull()?.let { part ->
                            val held = row.parts.firstOrNull() ?: return@let false
                            if (held.body.isNotEmpty()) part.body == held.body
                            else held.bodyChars != null && part.body.isEmpty() && part.bodyChars == held.bodyChars
                        } == true
                }
                else -> false
            }
        }
    }

    /** A re-read that withholds a body already held keeps the held body. */
    private fun mergeHeld(previous: Row?, incoming: Row): Row {
        if (previous == null || previous.parts.size != incoming.parts.size) return incoming
        val parts = incoming.parts.mapIndexed { at, part ->
            val held = previous.parts[at]
            if (held.kind != part.kind) part else when (part.kind) {
                PartKind.Prose, PartKind.Reasoning ->
                    if (part.body.isEmpty() && part.bodyChars != null && held.body.isNotEmpty()) held else part
                PartKind.Call -> heldCall(held, part)
            }
        }
        return if (parts == incoming.parts) incoming else incoming.copy(parts = parts)
    }

    private fun heldCall(held: Part, incoming: Part): Part {
        var merged = incoming
        if (incoming.arguments.isEmpty() && incoming.argumentsChars != null && held.arguments.isNotEmpty()) {
            merged = merged.copy(arguments = held.arguments, argumentsChars = held.argumentsChars)
        }
        val result = incoming.result
        val heldResult = held.result
        val withheld = result != null && result.text.isEmpty() &&
            (result.chars != null || (result.images.isNotEmpty() && result.images.all { it.data == null }))
        if (withheld && heldResult != null &&
            (heldResult.text.isNotEmpty() || heldResult.images.any { it.data != null })) {
            merged = merged.copy(result = heldResult)
        }
        return merged
    }

    /** Whether [candidate] is the completed form of the message [writing] is still building. */
    private fun covers(writing: Row, candidate: Row): Boolean {
        if (candidate.role != Msg.Role.assistant || writing.parts.size > candidate.parts.size) return false
        return writing.parts.indices.all { at ->
            val heldPart = writing.parts[at]
            val settledPart = candidate.parts[at]
            when (heldPart.kind) {
                PartKind.Prose -> settledPart.kind == PartKind.Prose && settledPart.body.startsWith(heldPart.body)
                PartKind.Reasoning -> settledPart.kind == PartKind.Reasoning && (
                    settledPart.body.startsWith(heldPart.body) ||
                        (settledPart.body.isEmpty() && (settledPart.bodyChars ?: 0) >= heldPart.body.length)
                )
                PartKind.Call -> settledPart.kind == PartKind.Call &&
                    (heldPart.toolCallId == null || heldPart.toolCallId == settledPart.toolCallId) &&
                    (heldPart.toolName == null || settledPart.toolName == null || heldPart.toolName == settledPart.toolName)
            }
        }
    }

    /** A row [editCall] made for a call no row held yet: one Call part, named for the call. */
    private fun isCallRow(row: Row): Boolean {
        val part = row.parts.singleOrNull() ?: return false
        return row.minted && part.kind == PartKind.Call && part.toolCallId != null &&
            row.id == "call-" + part.toolCallId
    }

    /** A synthetic call row's state into the real row's Call part: the real row wins where it holds one. */
    private fun mergeCallPart(part: Part, synthetic: Part): Part {
        if (part.kind != PartKind.Call || part.toolCallId != synthetic.toolCallId) return part
        val tookSynthetic = part.arguments.isEmpty() && synthetic.arguments.isNotEmpty()
        return part.copy(
            toolName = part.toolName ?: synthetic.toolName,
            arguments = if (tookSynthetic) synthetic.arguments else part.arguments,
            argumentsChars = if (tookSynthetic) synthetic.argumentsChars ?: part.argumentsChars
                else part.argumentsChars ?: synthetic.argumentsChars,
            result = part.result ?: synthetic.result,
        )
    }

    private fun mergeCallPartIntoRow(row: Row, synthetic: Part): Row =
        row.copy(parts = row.parts.map { part -> mergeCallPart(part, synthetic) })

    /** Remove synthetic call rows from [rows] whose call [parts] already carries, folding their state in. */
    private fun absorbFrom(rows: MutableList<Row>, parts: List<Part>): Pair<List<Part>, Boolean> {
        var merged = parts
        var removed = false
        val iterator = rows.iterator()
        while (iterator.hasNext()) {
            val row = iterator.next()
            if (!isCallRow(row)) continue
            val synthetic = row.parts.single()
            if (merged.any { it.kind == PartKind.Call && it.toolCallId == synthetic.toolCallId }) {
                merged = merged.map { part -> mergeCallPart(part, synthetic) }
                iterator.remove()
                removed = true
            }
        }
        return merged to removed
    }

    /** A live message that has just gained a call absorbs any synthetic row made for it. */
    private fun absorbTrailingCallIntoLive(writing: Live) {
        val iterator = trailing.iterator()
        while (iterator.hasNext()) {
            val row = iterator.next()
            if (!isCallRow(row)) continue
            val synthetic = row.parts.single()
            val position = writing.parts.indexOfFirst { it.kind == PartKind.Call && it.toolCallId == synthetic.toolCallId }
            if (position >= 0) {
                writing.parts[position] = mergeCallPart(writing.parts[position], synthetic)
                iterator.remove()
            }
        }
    }

    /** One frame, and whether it moved anything worth drawing. */
    fun frame(event: String, data: String): Boolean {
        val moved = apply(event, data)
        if (moved) publish()
        return moved
    }

    private fun apply(event: String, data: String): Boolean = when (event) {
        MessageStart -> messageStart(data)
        MessageUpdate -> deltas(data)
        MessageEnd -> messageEnd(data)
        CompactionEnd -> compactionEnd(data)

        ToolStart -> execution(data) { part, frame ->
            part.copy(
                toolName = frame.str("toolName") ?: part.toolName,
                // Omitted preserves what streamed; a present `args` is carried even when empty.
                arguments = if (frame.flag("args_omitted") == true) part.arguments
                    else frame.member("args")?.let { args -> arguments(args) } ?: part.arguments,
                argumentsChars = frame.num("args_chars") ?: part.argumentsChars,
            )
        }

        ToolUpdate -> execution(data) { part, frame -> part.copy(result = frameOutput(frame, "partialResult")) }

        ToolEnd -> execution(data) { part, frame ->
            part.copy(result = frameOutput(frame, "result").copy(error = frame.flag("isError") == true))
        }

        AgentStart -> {
            running = true
            true
        }

        Settled -> {
            // Only `agent_settled` clears running: `agent_end` closes the low-level run, and a
            // tool-using run goes on after it.
            running = false
            true
        }

        else -> false
    }

    /** A message opening: a user row shows at once, an assistant one only opens the live slot. */
    private fun messageStart(data: String): Boolean {
        val message = data.bodyOrNull()?.member("message") ?: return false
        return when (message.str("role")) {
            "assistant" -> {
                // The deltas follow this slot; opening it here only fixes its id.
                if (live == null) live = Live("live-${minted++}")
                false
            }
            "user" -> {
                val text = userText(message)
                if (text.isNullOrEmpty()) return false
                // A message this phone already said shows once, not twice.
                if ((settled + trailing).any {
                        it.minted && it.role == Msg.Role.user && it.parts.firstOrNull()?.body == text
                    }) return false
                addUser(text)
                true
            }
            else -> false
        }
    }

    /** A user message's text: a bare string, or the text parts of its content. */
    private fun userText(message: JsonObject): String? = when (val content = message["content"]) {
        is kotlinx.serialization.json.JsonPrimitive -> content.contentOrNull
        is JsonArray -> content.mapNotNull { block ->
            (block as? JsonObject)?.takeIf { it.str("type") == "text" }?.str("text")
        }.joinToString("")
        else -> null
    }

    /** Settle live message from the complete frame; no message settles it as-is. */
    private fun messageEnd(data: String): Boolean {
        val message = data.bodyOrNull()?.member("message")
        if (message == null) return settleLive()
        return when (message.str("role")) {
            "assistant" -> {
                val parts = completeAssistant(message)
                if (parts == null) return settleLive()
                val hadLive = live != null
                val liveId = live?.id ?: "live-${minted++}"
                // Synthetic call rows for calls this message carries are this message, not extra rows.
                val (merged, absorbedTrailing) = absorbFrom(trailing, parts)
                val (finalParts, absorbedSettled) = absorbFrom(settled, merged)
                live = null
                // A redelivery after the row already settled is the same parts, not a second row.
                if (!hadLive && settled.any { it.role == Msg.Role.assistant && it.parts == finalParts }) {
                    return absorbedTrailing || absorbedSettled
                }
                settled += Row(liveId, Msg.Role.assistant, finalParts, minted = true)
                flushTrailing()
                true
            }

            "toolResult" -> toolResultEnd(message)
            else -> false
        }
    }

    private fun settleLive(): Boolean {
        val writing = live ?: return false
        settled += writing.row().copy(live = false)
        live = null
        flushTrailing()
        return true
    }

    private fun flushTrailing() {
        settled.addAll(trailing)
        trailing.clear()
    }

    /** Complete assistant message as parts, in content order. */
    private fun completeAssistant(message: JsonObject): List<Part>? = when (val content = message["content"]) {
        is kotlinx.serialization.json.JsonPrimitive -> listOf(Part(kind = PartKind.Prose, body = content.contentOrNull ?: ""))
        is JsonArray -> content.mapNotNull { part ->
            val block = part as? JsonObject ?: return@mapNotNull null
            when (block.str("type")) {
                "text" -> block.str("text")?.let { Part(kind = PartKind.Prose, body = it) }
                "thinking" -> block.str("thinking")?.let {
                    Part(
                        kind = PartKind.Reasoning,
                        body = it,
                        bodyChars = if (it.isEmpty()) block.num("thinking_chars") else null,
                    )
                }
                "toolCall" -> Part(
                    kind = PartKind.Call,
                    toolCallId = block.str("id"),
                    toolName = block.str("name"),
                    // Omitted is the withholding signal; a present `arguments` is carried even when empty.
                    arguments = if (block.flag("arguments_omitted") == true) ""
                        else block.member("arguments")?.let { arguments(it) } ?: "",
                    argumentsChars = block.num("arguments_chars"),
                )
                else -> null
            }
        }
        else -> null
    }

    /** Tool result folded into the call it answers. */
    private fun toolResultEnd(message: JsonObject): Boolean {
        val toolCallId = message.str("toolCallId") ?: return false
        val output = Output.of(message, "content").copy(error = message.flag("isError") == true)
        return editCall(toolCallId) { part ->
            part.copy(toolName = message.str("toolName") ?: part.toolName, result = output)
        }
    }

    /** Live compaction marker: summary, or size when withheld. */
    private fun compactionEnd(data: String): Boolean {
        val result = data.bodyOrNull()?.member("result") ?: return false
        val summary = result.str("summary") ?: ""
        val summaryChars = result.num("summary_chars")
        val duplicate = settled.any { row ->
            row.role == Msg.Role.compaction && row.parts.firstOrNull()?.let { part ->
                if (summary.isNotEmpty()) part.body == summary
                else summaryChars != null && part.bodyChars == summaryChars
            } == true
        }
        if (duplicate) return false
        settled += Row(
            "compact-${minted++}",
            Msg.Role.compaction,
            listOf(Part(kind = PartKind.Prose, body = summary, bodyChars = summaryChars)),
            minted = true,
        )
        return true
    }

    /** Deltas of the live message, by content index. */
    private fun deltas(data: String): Boolean {
        val event = data.bodyOrNull()?.member("assistantMessageEvent") ?: return false
        val at = event.num("contentIndex") ?: 0
        val writing = live ?: Live("live-${minted++}").also { live = it }
        return when (event.str("type")) {
            "text_start" -> {
                writing.slot(at, PartKind.Prose)
                true
            }

            "text_delta" -> {
                writing.edit(at, PartKind.Prose) { it.copy(body = it.body + (event.str("delta") ?: "")) }
                true
            }

            "text_end" -> {
                writing.edit(at, PartKind.Prose) { it.copy(body = event.str("content") ?: it.body) }
                true
            }

            "thinking_start" -> {
                writing.slot(at, PartKind.Reasoning)
                true
            }

            "thinking_delta" -> {
                writing.edit(at, PartKind.Reasoning) { it.copy(body = it.body + (event.str("delta") ?: "")) }
                true
            }

            // Size rides the end frame; never drop streamed body for an empty one.
            "thinking_end" -> {
                writing.edit(at, PartKind.Reasoning) {
                    it.copy(
                        body = event.carriedText("content") ?: it.body,
                        bodyChars = event.num("content_chars") ?: it.bodyChars,
                    )
                }
                true
            }

            // pi names the call on the opening frame.
            "toolcall_start" -> {
                writing.edit(at, PartKind.Call) {
                    it.copy(
                        toolCallId = event.str("id") ?: it.toolCallId,
                        toolName = event.str("toolName") ?: it.toolName,
                    )
                }
                absorbTrailingCallIntoLive(writing)
                true
            }

            "toolcall_delta" -> {
                writing.edit(at, PartKind.Call) { it.copy(arguments = it.arguments + (event.str("delta") ?: "")) }
                true
            }

            "toolcall_end" -> {
                val call = event.member("toolCall") ?: return false
                writing.edit(at, PartKind.Call) {
                    it.copy(
                        toolCallId = call.str("id") ?: it.toolCallId,
                        toolName = call.str("name") ?: it.toolName,
                        // Omitted preserves what streamed; a present `arguments` is carried even when empty.
                        arguments = if (call.flag("arguments_omitted") == true) it.arguments
                            else call.member("arguments")?.let { args -> arguments(args) } ?: it.arguments,
                        argumentsChars = call.num("arguments_chars") ?: it.argumentsChars,
                    )
                }
                absorbTrailingCallIntoLive(writing)
                true
            }

            else -> false
        }
    }

    /** Tool frames, named by call id. */
    private fun execution(data: String, change: (Part, JsonObject) -> Part): Boolean {
        val frame = data.bodyOrNull() ?: return false
        val toolCallId = frame.str("toolCallId") ?: return false
        return editCall(toolCallId) { part -> change(part, frame) }
    }

    /** Call by id, live first then settled then trailing; unknown calls become their own row,
     * behind a message still being written rather than ahead of it. */
    private fun editCall(toolCallId: String, change: (Part) -> Part): Boolean {
        live?.let { writing ->
            val position = writing.parts.indexOfFirst { it.toolCallId == toolCallId }
            if (position >= 0) {
                writing.parts[position] = writing.parts[position].let(change)
                return true
            }
        }
        for (list in listOf(settled, trailing)) {
            for (row in list.indices.reversed()) {
                val position = list[row].parts.indexOfFirst { it.toolCallId == toolCallId }
                if (position >= 0) {
                    val parts = list[row].parts.toMutableList()
                    parts[position] = parts[position].let(change)
                    list[row] = list[row].copy(parts = parts)
                    return true
                }
            }
        }
        val callRow = Row(
            "call-$toolCallId",
            Msg.Role.assistant,
            listOf(change(Part(kind = PartKind.Call, toolCallId = toolCallId))),
            minted = true,
        )
        if (live != null) trailing += callRow else settled += callRow
        return true
    }

    /** The server row a snapshot has named for [minted], if it covers it and was not already on screen. */
    fun namedFor(minted: Row, beforeIds: Set<String>): Row? =
        transcript.value.rows.firstOrNull {
            !it.minted && it.role == Msg.Role.assistant && it.id !in beforeIds && covers(minted, it)
        }

    /** Message being written, parts by content index. */
    private class Live(val id: String) {
        val parts = mutableListOf<Part>()
        private val at = mutableMapOf<Int, Int>()

        fun row() = Row(id, Msg.Role.assistant, parts.toList(), minted = true, live = true)

        /** Part for [index], opened on first sight; a different kind opens its own. */
        fun slot(index: Int, kind: PartKind): Int {
            at[index]?.let { if (parts[it].kind == kind) return it }
            parts += Part(kind = kind)
            return (parts.size - 1).also { at[index] = it }
        }

        // A delta for a part of another kind is dropped, never written into it.
        fun edit(index: Int, kind: PartKind, change: (Part) -> Part) {
            val existing = at[index]
            if (existing != null) {
                if (parts[existing].kind != kind) return
                parts[existing] = parts[existing].let(change)
                return
            }
            val position = slot(index, kind)
            parts[position] = parts[position].let(change)
        }
    }
}

/** Snapshot rows with tool results folded into their calls. */
internal fun rowsOf(messages: List<Msg>): List<Row> {
    // Only assistant-carried calls fold; other results stand as rows.
    val answered = messages.flatMap { it.toolCalls }.mapTo(mutableSetOf()) { it.id }
    val results = messages.asSequence()
        .filter { it.role == Msg.Role.tool_result }
        .mapNotNull { msg ->
            msg.toolCallId?.let {
                it to Output.ofMessage(msg.result, msg.images.orEmpty(), msg.resultChars, msg.isError == true)
            }
        }
        .toMap()
    return messages.mapNotNull { msg ->
        when (msg.role) {
            Msg.Role.assistant -> Row(msg.id, msg.role, assistantParts(msg, results))
            Msg.Role.tool_result -> if (msg.toolCallId in answered) null else resultRow(msg, results)
            else -> Row(msg.id, msg.role, listOf(bodyPart(msg)))
        }
    }
}

/** Parts in manifest order, sliced from accumulators; non-covering manifests use [fixedOrder]. */
private fun assistantParts(msg: Msg, results: Map<String, Output>): List<Part> {
    val manifest = msg.blocks
    if (manifest == null || !covers(manifest, msg)) return fixedOrder(msg, results)
    var text = 0
    var thinking = 0
    var call = 0
    return manifest.mapIndexedNotNull { order, block ->
        when (block.kind) {
            MsgBlock.Kind.text -> {
                val end = (text + (block.chars ?: 0)).coerceAtMost(msg.text.length)
                val body = msg.text.substring(text, end).also { text = end }
                Part(kind = PartKind.Prose, body = body)
            }

            MsgBlock.Kind.thinking -> {
                val end = (thinking + (block.chars ?: 0)).coerceAtMost(msg.thinking.length)
                val body = msg.thinking.substring(thinking, end).also { thinking = end }
                Part(
                    kind = PartKind.Reasoning,
                    body = body,
                    // Per-block size, not message total.
                    bodyChars = if (body.isEmpty() && msg.thinkingChars != null) (block.chars ?: msg.thinkingChars) else null,
                )
            }

            MsgBlock.Kind.tool -> msg.toolCalls.getOrNull(call++)?.let { callPart(it, results) }
        }
    }
}

/** Manifest covers all accumulators and calls. */
private fun covers(manifest: List<MsgBlock>, msg: Msg): Boolean {
    val text = manifest.filter { it.kind == MsgBlock.Kind.text }.sumOf { it.chars ?: 0 }
    val thinking = manifest.filter { it.kind == MsgBlock.Kind.thinking }.sumOf { it.chars ?: 0 }
    return text >= msg.text.length &&
        thinking >= msg.thinking.length &&
        manifest.count { it.kind == MsgBlock.Kind.tool } >= msg.toolCalls.size
}

private fun fixedOrder(msg: Msg, results: Map<String, Output>): List<Part> = buildList {
    if (msg.thinking.isNotEmpty() || msg.thinkingChars != null) {
        add(Part(kind = PartKind.Reasoning, body = msg.thinking, bodyChars = msg.thinkingChars))
    }
    if (msg.text.isNotEmpty()) add(Part(kind = PartKind.Prose, body = msg.text))
    msg.toolCalls.forEach { add(callPart(it, results)) }
}

private fun callPart(call: ToolCall, results: Map<String, Output>) = Part(
    kind = PartKind.Call,
    toolCallId = call.id,
    toolName = call.name,
    // Omitted is the withholding signal; an empty map is a literal `{}`.
    arguments = if (call.argumentsOmitted == true) "" else arguments(call.arguments),
    argumentsChars = call.argumentsChars,
    result = results[call.id],
)

private fun resultRow(msg: Msg, results: Map<String, Output>) = Row(
    msg.id,
    msg.role,
    listOf(Part(kind = PartKind.Call, toolCallId = msg.toolCallId, toolName = msg.toolName, result = results[msg.toolCallId])),
)

/** A user's message, or a compaction marker: one body, which for a marker is its summary. */
private fun bodyPart(msg: Msg) = when (msg.role) {
    Msg.Role.compaction -> Part(
        kind = PartKind.Prose,
        body = msg.summary.orEmpty(),
        bodyChars = msg.summaryChars,
    )

    else -> Part(kind = PartKind.Prose, body = msg.text)
}

/** A call's arguments as JSON — displayed, never parsed. */
internal fun arguments(values: Map<String, JsonElement>?): String =
    values?.let { apiJson.encodeToString(JsonElement.serializer(), JsonObject(it)) }.orEmpty()

/** Snapshot, then tail from its cursor. [ask] is live: growth re-fetches the snapshot, a moved
 * stream ask re-opens the tail at the last frame, and a `think:`-only change does neither.
 * [onGap] runs on the collector. */
internal fun sessionDetail(
    api: ServitorApi,
    sid: String,
    ask: StateFlow<List<String>>,
    fold: Fold,
    dialogs: PendingDialogs,
    handoff: MutableState<String?>,
    files: SessionFiles = SessionFiles(),
    row: MutableState<SessionRow?>? = null,
    browser: BrowserView = BrowserView(),
    framesOn: State<Boolean> = mutableStateOf(false),
    onGap: () -> Unit,
): Flow<Poll<Transcript>> = channelFlow {
    var snapshotAsk = ask.value
    var tailAsk = snapshotAsk.filterNot(Ask::isMessage)
    var cursor: Int? = null

    suspend fun refreshDialogs(): PollFailure? {
        val result = api.dialogs(sid)
        val body = result.body
        val failure = result.failure
        when {
            body != null -> {
                dialogs.refresh(body.dialogs)
                return null
            }
            // A dead process has no parked dialogs.
            failure is PollFailure.Refused && failure.status == 409 -> {
                dialogs.refresh(emptyList())
                return null
            }
            // Any other refusal keeps the last set, but surfaces: a 404 means the session is gone.
            else -> return failure
        }
    }

    // Snapshot first: its cursor is taken before the row read, so `busy`
    // covers any run the tail would miss.
    val listed = api.messages(sid, snapshotAsk)
    val answered = api.session(sid)
    val browserCapable = answered.body?.browser == true
    fold.running = answered.body?.busy == true
    handoff.value = answered.body?.browserHandoff
    row?.let { it.value = answered.body }
    listed.body?.let { fold.snapshot(it.messages) }
    // No snapshot: no body, so the refusal shows instead of an empty session.
    send(Poll(if (listed.body == null) null else fold.transcript.value, listed.failure ?: answered.failure))
    // Entry drops what the last attach left, whatever this attach goes on to do.
    browser.clear()
    // No cursor, no tail: a positionless connect replays the ring.
    cursor = listed.body?.cursor
    if (cursor == null) {
        // No tail will refresh them, so drop what the last attach left.
        dialogs.reset()
        return@channelFlow
    }

    // Unbounded: a conflated channel could drop the settling frame.
    val signals = Channel<Tail>(Channel.UNLIMITED)
    var tailGen = 0
    var reading: Job? = null
    // The server's memory of the ask is volatile; re-tell unless this attach already told.
    fun retellBrowser() {
        if (browserCapable && framesOn.value && !browser.told) {
            val epoch = browser.beginTell() ?: return
            launch {
                if (api.browserWatch(sid, true).body != null) browser.markTold(epoch) else browser.endTell(epoch)
            }
        }
    }
    fun startTail() {
        val gen = ++tailGen
        browser.reset()
        retellBrowser()
        reading?.cancel()
        reading = launch(start = CoroutineStart.UNDISPATCHED) {
            // Frames name no message, so snapshot-only `think:` entries stay off the tail.
            api.tail(sid, cursor, tailAsk).collect { update ->
                when (update) {
                    is StreamUpdate.Frame -> {
                        update.frame.id?.toIntOrNull()?.let { cursor = it }
                        signals.trySend(Tail(update.frame.event.orEmpty(), update.frame.data))
                    }
                    is StreamUpdate.Failed -> send(Poll(fold.transcript.value, update.failure))
                    is StreamUpdate.Reconnected -> if (browserCapable) {
                        // A resume may hide a restart: the ask and the cast's gen may both be gone.
                        browser.reset()
                        browser.dropTell()
                        retellBrowser()
                    }
                }
            }
            if (gen == tailGen) signals.close()
        }
    }
    startTail()
    // The pending set and the file listing seed after the tail opens, so a slow read does not hold live frames; they queue.
    files.refresh(api.files(sid))
    if (browserCapable) browser.refreshStatus(api.browserStatus(sid))
    refreshDialogs()

    // Pointers fetch off the signals loop, one fetch at a time: a new accepted pointer cancels the last.
    // `browser_frame_off` rides the same channel so it clears in pointer order, not ahead of a queued one.
    val browserSignals = Channel<BrowserSignal>(Channel.UNLIMITED)
    val browserJob = launch {
        for (signal in browserSignals) {
            if (signal is BrowserSignal.Off) {
                browser.clear()
                continue
            }
            if (signal !is BrowserSignal.Pointer) continue
            if (!browserCapable || !framesOn.value) continue
            val pointer = parseBrowserPointer(signal.data) ?: continue
            if (!browser.accept(pointer)) continue
            browser.fetchJob?.cancel()
            val epoch = browser.beginFetch()
            browser.fetchJob = launch {
                try {
                    val bytes = api.browserFrame(sid, pointer.seq).body ?: return@launch
                    if (epoch != browser.fetchEpoch) return@launch
                    val bitmap = withContext(Dispatchers.IO) { decodeFrame(bytes) } ?: return@launch
                    if (epoch == browser.fetchEpoch) browser.show(pointer, bitmap)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                }
            }
        }
    }

    val watching = launch {
        ask.collect { newAsk ->
            val newTailAsk = newAsk.filterNot(Ask::isMessage)
            val tailMoved = newTailAsk != tailAsk
            // `snapshotAsk` is not updated on a shrink, so an ask returning to it still has to
            // re-open a tail that shrank away; only a no-op on both counts is skipped.
            if (newAsk == snapshotAsk && !tailMoved) return@collect
            val grew = newAsk.any { it !in snapshotAsk }
            if (grew) {
                // A snapshot never holds a body it was not asked for.
                val reread = api.messages(sid, newAsk)
                // Only a landed refetch counts: a failed one retries when the ask moves again.
                reread.body?.let {
                    snapshotAsk = newAsk
                    fold.snapshot(it.messages)
                    // Frames may have advanced past the snapshot's cursor while the re-fetch
                    // was in flight; re-opening at the snapshot's would replay them.
                    if (tailMoved) cursor = maxOf(cursor ?: it.cursor, it.cursor)
                }
                send(Poll(fold.transcript.value, reread.failure))
                if (tailMoved) {
                    tailAsk = newTailAsk
                    startTail()
                }
            } else if (tailMoved) {
                // The screen already holds the bodies; only the stream's ask moved.
                tailAsk = newTailAsk
                startTail()
            }
        }
    }
    try {
        while (true) {
            val signal = signals.receive()
            if (signal.event == Gap) {
                onGap()
                break
            }
            var refusal: PollFailure? = null
            when (signal.event) {
                DialogPending, DialogAnswered, DialogResolved -> refusal = refreshDialogs()
                FilesChanged -> api.applyFilesDelta(sid, signal.data)?.let(files::delta)
                FileUploaded, FileDeleted, FileRenamed -> files.refresh(api.files(sid))
                BrowserHandoff, SessionRenamed -> {
                    val read = api.session(sid)
                    read.body?.let {
                        handoff.value = it.browserHandoff
                        row?.value = it
                    }
                    if (read.body == null) refusal = read.failure
                    if (signal.event == BrowserHandoff && browserCapable) browser.refreshStatus(api.browserStatus(sid))
                }
                BrowserUp, BrowserDown -> if (browserCapable) browser.refreshStatus(api.browserStatus(sid))
                BrowserFrameOff -> if (browserCapable) {
                    browserSignals.trySend(BrowserSignal.Off)
                    browser.refreshStatus(api.browserStatus(sid))
                }
                BrowserFrame -> if (browserCapable) browserSignals.trySend(BrowserSignal.Pointer(signal.data))
            }
            // Settled: re-read puts delta-built rows right.
            if (signal.event == Settled) {
                val reread = api.messages(sid, ask.value)
                reread.body?.let { fold.snapshot(it.messages, keepLive = false) }
                refusal = reread.failure
            }
            val moved = fold.frame(signal.event, signal.data)
            if (moved || refusal != null) send(Poll(fold.transcript.value, refusal))
        }
    } catch (_: ClosedReceiveChannelException) {
    } finally {
        watching.cancel()
        reading?.cancel()
        browserJob.cancel()
        browserSignals.close()
        signals.close()
    }
}

/** A frame the fold reads, unpacked so the collector decides without holding a body. */
private data class Tail(val event: String, val data: String)

/** What the browser lane reads, in tail order. */
private sealed interface BrowserSignal {
    data class Pointer(val data: String) : BrowserSignal
    data object Off : BrowserSignal
}

private const val MessageStart = "message_start"
private const val MessageUpdate = "message_update"
private const val MessageEnd = "message_end"
private const val ToolStart = "tool_execution_start"
private const val ToolUpdate = "tool_execution_update"
private const val ToolEnd = "tool_execution_end"
private const val CompactionEnd = "compaction_end"
private const val AgentStart = "agent_start"
private const val Settled = "agent_settled"
private const val DialogPending = "extension_dialog"
private const val DialogAnswered = "extension_dialog_answered"
private const val DialogResolved = "extension_dialog_resolved"
private const val BrowserUp = "browser_up"
private const val BrowserDown = "browser_down"
private const val BrowserFrame = "browser_frame"
private const val BrowserFrameOff = "browser_frame_off"
private const val BrowserHandoff = "browser_handoff"
private const val SessionRenamed = "session_renamed"
private const val FilesChanged = "files_changed"
private const val FileUploaded = "file_uploaded"
private const val FileDeleted = "file_deleted"
private const val FileRenamed = "file_renamed"

/** The stream's own resync frame, which is not a kind. */
internal const val Gap = "gap"
