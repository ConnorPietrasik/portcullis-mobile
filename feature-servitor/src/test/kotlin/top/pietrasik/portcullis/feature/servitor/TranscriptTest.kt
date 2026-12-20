package top.pietrasik.portcullis.feature.servitor

import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.feature.servitor.models.Msg
import top.pietrasik.portcullis.feature.servitor.models.MsgBlock
import top.pietrasik.portcullis.feature.servitor.models.ToolCall

/** The fold: what a snapshot says, and what a frame does to it. */
class TranscriptTest {

    // A result and the call it answers are one panel, so the row it arrived in is not drawn twice.
    @Test
    fun `a tool result folds into the call it answers`() {
        val rows = rowsOf(
            listOf(
                msg("m1", Msg.Role.assistant, toolCalls = listOf(call("c1", "bash"))),
                msg("r1", Msg.Role.tool_result, toolCallId = "c1", result = "ok"),
            ),
        )

        assertEquals(listOf("m1"), rows.map { it.id })
        assertEquals("ok", rows.single().parts.single().result?.text)
    }

    // A result whose call is not in the snapshot still has to be drawn, or the output vanishes.
    @Test
    fun `a result with no call to answer stands as a row`() {
        val rows = rowsOf(listOf(msg("r1", Msg.Role.tool_result, toolCallId = "c1", result = "ok")))

        assertEquals(listOf("r1"), rows.map { it.id })
        assertEquals("ok", rows.single().parts.single().result?.text)
    }

    // The manifest is the message's real order, so a call between two paragraphs is drawn between them.
    @Test
    fun `the manifest slices a message's parts in its own order`() {
        val rows = rowsOf(
            listOf(
                msg(
                    "m1",
                    Msg.Role.assistant,
                    text = "firstsecond",
                    toolCalls = listOf(call("c1", "bash")),
                    blocks = listOf(
                        MsgBlock(kind = MsgBlock.Kind.text, chars = 5),
                        MsgBlock(kind = MsgBlock.Kind.tool),
                        MsgBlock(kind = MsgBlock.Kind.text, chars = 6),
                    ),
                ),
            ),
        )

        assertEquals(
            listOf(PartKind.Prose, PartKind.Call, PartKind.Prose),
            rows.single().parts.map { it.kind },
        )
        assertEquals(listOf("first", "second"), rows.single().parts.filter { it.kind == PartKind.Prose }.map { it.body })
    }

    // Withheld thinking is sized per block; a present body carries no withheld size.
    @Test
    fun `a withheld manifest thinking block keeps its own size`() {
        val withheld = rowsOf(
            listOf(
                msg(
                    "m1",
                    Msg.Role.assistant,
                    thinking = "",
                    thinkingChars = 900,
                    thinkingOmitted = true,
                    blocks = listOf(
                        MsgBlock(kind = MsgBlock.Kind.thinking, chars = 400),
                        MsgBlock(kind = MsgBlock.Kind.thinking, chars = 500),
                    ),
                ),
            ),
        )
        assertEquals(listOf(400, 500), withheld.single().parts.map { it.bodyChars })

        val present = rowsOf(
            listOf(
                msg(
                    "m1",
                    Msg.Role.assistant,
                    thinking = "firstsecond",
                    blocks = listOf(
                        MsgBlock(kind = MsgBlock.Kind.thinking, chars = 5),
                        MsgBlock(kind = MsgBlock.Kind.thinking, chars = 6),
                    ),
                ),
            ),
        )
        assertEquals(listOf("first", "second"), present.single().parts.map { it.body })
        assertEquals(listOf(null, null), present.single().parts.map { it.bodyChars })
    }

    // Spare tool block still covers; the extra block names no call and is dropped.
    @Test
    fun `a manifest with an extra tool block still covers`() {
        val rows = rowsOf(
            listOf(
                msg(
                    "m1",
                    Msg.Role.assistant,
                    text = "firstsecond",
                    toolCalls = listOf(call("c1", "bash")),
                    blocks = listOf(
                        MsgBlock(kind = MsgBlock.Kind.text, chars = 5),
                        MsgBlock(kind = MsgBlock.Kind.tool),
                        MsgBlock(kind = MsgBlock.Kind.tool),
                        MsgBlock(kind = MsgBlock.Kind.text, chars = 6),
                    ),
                ),
            ),
        )

        assertEquals(
            listOf(PartKind.Prose, PartKind.Call, PartKind.Prose),
            rows.single().parts.map { it.kind },
        )
    }

    // Under-covering manifest cannot say where a part ends, so fixed order stands.
    @Test
    fun `a manifest that does not cover the accumulators falls back to a fixed order`() {
        val rows = rowsOf(
            listOf(
                msg(
                    "m1",
                    Msg.Role.assistant,
                    text = "spoken",
                    thinking = "hidden",
                    thinkingChars = 400,
                    thinkingOmitted = true,
                    toolCalls = listOf(call("c1", "bash")),
                    blocks = listOf(MsgBlock(kind = MsgBlock.Kind.tool)),
                ),
            ),
        )

        assertEquals(
            listOf(PartKind.Reasoning, PartKind.Prose, PartKind.Call),
            rows.single().parts.map { it.kind },
        )
        assertEquals(400, rows.single().parts.first().bodyChars)
    }

    // Deltas carry a content index, not a message.
    @Test
    fun `deltas land in the part their content index names`() {
        val fold = Fold()

        assertTrue(fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"one "}""")))
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"two"}"""))
        fold.frame(Update, delta("""{"type":"toolcall_start","contentIndex":1}"""))
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":2,"delta":"three"}"""))

        val parts = fold.transcript.value.rows.single().parts
        assertEquals(listOf(PartKind.Prose, PartKind.Call, PartKind.Prose), parts.map { it.kind })
        assertEquals(listOf("one two", "three"), parts.filter { it.kind == PartKind.Prose }.map { it.body })
    }

    // Live message has no id yet, so the next one opens a new row.
    @Test
    fun `message end settles the message being written`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"first"}"""))
        fold.frame(MessageEnd, """{"role":"assistant"}""")
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"second"}"""))

        val rows = fold.transcript.value.rows
        assertEquals(listOf("first", "second"), rows.map { it.parts.single().body })
        assertEquals(listOf(true, true), rows.map { it.minted })
    }

    // End frame carries the complete message, including dropped deltas.
    @Test
    fun `message end replaces the live row with the complete message`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":1,"delta":"one"}"""))

        assertTrue(
            fold.frame(
                MessageEnd,
                """{"message":{"role":"assistant","content":[{"type":"thinking","thinking":"thought"},{"type":"text","text":"one"},{"type":"toolCall","id":"c1","name":"bash","arguments":{"cmd":"ls"}}]}}""",
            ),
        )

        val row = fold.transcript.value.rows.single()
        assertEquals(listOf(PartKind.Reasoning, PartKind.Prose, PartKind.Call), row.parts.map { it.kind })
        assertEquals("thought", row.parts[0].body)
        assertEquals("c1", row.parts[2].toolCallId)
        assertEquals("""{"cmd":"ls"}""", row.parts[2].arguments)
        assertTrue(row.minted)

        assertFalse(
            fold.frame(
                MessageEnd,
                """{"message":{"role":"assistant","content":[{"type":"thinking","thinking":"thought"},{"type":"text","text":"one"},{"type":"toolCall","id":"c1","name":"bash","arguments":{"cmd":"ls"}}]}}""",
            ),
        )
        assertEquals(1, fold.transcript.value.rows.size)
    }

    // An end frame's empty arguments object is a call with no arguments, not a withheld body.
    @Test
    fun `a message end carries an empty arguments object as a literal`() {
        val fold = Fold()

        fold.frame(
            MessageEnd,
            """{"message":{"role":"assistant","content":[{"type":"toolCall","id":"c1","name":"bash","arguments":{}}]}}""",
        )

        assertEquals("{}", fold.transcript.value.rows.single().parts.single().arguments)
    }

    @Test
    fun `a toolcall end carries an empty arguments object as a literal`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"toolcall_start","contentIndex":0,"id":"c1","toolName":"bash"}"""))

        fold.frame(
            Update,
            delta("""{"type":"toolcall_end","contentIndex":0,"toolCall":{"id":"c1","name":"bash","arguments":{}}}"""),
        )

        assertEquals("{}", fold.transcript.value.rows.single().parts.single().arguments)
    }

    // A tool result's end frame folds into the call the deltas opened, with the complete output.
    @Test
    fun `a tool result end folds into the call`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"toolcall_start","contentIndex":0,"id":"c1","toolName":"bash"}"""))
        fold.frame(MessageEnd, """{"message":{"role":"assistant","content":[{"type":"toolCall","id":"c1","name":"bash","arguments":{}}]}}""")

        assertTrue(
            fold.frame(
                MessageEnd,
                """{"message":{"role":"toolResult","toolCallId":"c1","toolName":"bash","isError":false,"content":[{"type":"text","text":"done"}]}}""",
            ),
        )

        val rows = fold.transcript.value.rows
        assertEquals(1, rows.size)
        assertEquals("done", rows.single().parts.single().result?.text)
    }

    // A compaction marker arrives live, sized when withheld, and a redelivery adds no second row.
    @Test
    fun `compaction end appends a marker`() {
        val fold = Fold()

        assertTrue(
            fold.frame(
                CompactionEnd,
                """{"result":{"summary":"","summary_chars":1200,"summary_omitted":true,"tokensBefore":50000}}""",
            ),
        )
        val row = fold.transcript.value.rows.single()
        assertEquals(Msg.Role.compaction, row.role)
        assertEquals("", row.parts.single().body)
        assertEquals(1200, row.parts.single().bodyChars)

        assertFalse(
            fold.frame(
                CompactionEnd,
                """{"result":{"summary":"","summary_chars":1200,"summary_omitted":true,"tokensBefore":50000}}""",
            ),
        )
        assertEquals(1, fold.transcript.value.rows.size)
    }

    // Tool frames name the call by id, as `tool:` asks do.
    @Test
    fun `a tool's frames attach their output to the call`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"toolcall_start","contentIndex":0}"""))
        fold.frame(Update, delta("""{"type":"toolcall_delta","contentIndex":0,"delta":"{\"cmd\":"}"""))
        fold.frame(Update, delta("""{"type":"toolcall_end","contentIndex":0,"toolCall":{"id":"c1","name":"bash","arguments":{"cmd":"ls"}}}"""))

        val call = fold.transcript.value.rows.single().parts.single()
        assertEquals("c1", call.toolCallId)
        assertEquals("bash", call.toolName)
        assertEquals("""{"cmd":"ls"}""", call.arguments)

        fold.frame(ToolEnd, """{"toolCallId":"c1","toolName":"bash","result":{"content":[{"type":"text","text":"done"}]},"isError":false}""")
        assertEquals("done", fold.transcript.value.rows.single().parts.single().result?.text)
    }

    // A withheld body arrives empty with its size beside it, and a picture leaves a meter of its own.
    @Test
    fun `a withheld output keeps the size and the meters it left`() {
        val fold = Fold()
        fold.frame(ToolStart, """{"toolCallId":"c1","toolName":"read","args":{}}""")

        fold.frame(ToolEnd, """{"toolCallId":"c1","result":{"content_chars":900,"content_omitted":true,"images":[{"mime":"image/png","bytes":2048}]}}""")

        val result = requireNotNull(fold.transcript.value.rows.single().parts.single().result)
        assertEquals("", result.text)
        assertEquals(900, result.chars)
        assertEquals(listOf("image/png"), result.images.map { it.mime })
        assertNull(result.images.single().data)
    }

    // pi names the call on its opening frame.
    @Test
    fun `a call is named by the frame that opens it`() {
        val fold = Fold()

        fold.frame(Update, delta("""{"type":"toolcall_start","contentIndex":0,"id":"c1","toolName":"bash"}"""))
        fold.frame(Update, delta("""{"type":"toolcall_delta","contentIndex":0,"delta":"{\"cmd\":"}"""))

        val call = fold.transcript.value.rows.single().parts.single()
        assertEquals("c1", call.toolCallId)
        assertEquals("bash", call.toolName)
        assertEquals("{\"cmd\":", call.arguments)
    }

    // End frame's emptied arguments must not replace what streamed.
    @Test
    fun `a withheld body does not take the arguments that streamed`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"toolcall_start","contentIndex":0,"id":"c1","toolName":"bash"}"""))
        fold.frame(Update, delta("""{"type":"toolcall_delta","contentIndex":0,"delta":"{\"cmd\":\"ls\"}"}"""))

        fold.frame(
            Update,
            delta(
                """{"type":"toolcall_end","contentIndex":0,"toolCall":{"id":"c1","name":"bash","arguments":{},"arguments_chars":688,"arguments_omitted":true}}""",
            ),
        )
        val ended = fold.transcript.value.rows.single().parts.single()
        assertEquals("""{"cmd":"ls"}""", ended.arguments)
        assertEquals(688, ended.argumentsChars)

        fold.frame(ToolStart, """{"toolCallId":"c1","toolName":"bash","args":{},"args_chars":688,"args_omitted":true}""")

        val called = fold.transcript.value.rows.single().parts.single()
        assertEquals("""{"cmd":"ls"}""", called.arguments)
        assertEquals(688, called.argumentsChars)
    }

    // Withheld reasoning: empty body is the size stand-in, streamed body stands.
    @Test
    fun `a withheld reasoning body keeps what streamed and the size the frame left`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"thinking_start","contentIndex":0}"""))
        fold.frame(Update, delta("""{"type":"thinking_delta","contentIndex":0,"delta":"thinking"}"""))

        fold.frame(
            Update,
            delta("""{"type":"thinking_end","contentIndex":0,"content":"","content_chars":1200,"content_omitted":true}"""),
        )

        val part = fold.transcript.value.rows.single().parts.single()
        assertEquals("thinking", part.body)
        assertEquals(1200, part.bodyChars)
    }

    // Size can ride the result object or its content, whichever went.
    @Test
    fun `a size left on the frame is read too`() {
        val fold = Fold()
        fold.frame(ToolStart, """{"toolCallId":"c1","toolName":"read","args":{}}""")

        fold.frame(ToolEnd, """{"toolCallId":"c1","result":{},"result_chars":900,"result_omitted":true}""")

        val result = requireNotNull(fold.transcript.value.rows.single().parts.single().result)
        assertEquals(900, result.chars)
    }

    // Only `agent_settled` clears running; `agent_end` does not.
    @Test
    fun `the run's frames move running`() {
        val fold = Fold()
        assertFalse(fold.running)
        fold.frame(AgentStart, "{}")
        assertTrue(fold.running)
        fold.frame("agent_end", "{}")
        assertTrue(fold.running)
        fold.frame(Settled, "{}")
        assertFalse(fold.running)
    }

    // A frame that says nothing about the transcript costs no redrawing.
    @Test
    fun `a frame the transcript does not read moves nothing`() {
        val fold = Fold()
        assertFalse(fold.frame("files_changed", """{"path":"a"}"""))
        assertFalse(fold.frame(Update, "{}"))
        assertEquals(emptyList<Row>(), fold.transcript.value.rows)
    }

    // Sent words show at once; the next snapshot replaces them.
    @Test
    fun `what the human sent stands until the snapshot replaces it`() {
        val fold = Fold()
        fold.say("tidy the migrate script")
        assertEquals("tidy the migrate script", fold.transcript.value.rows.single().parts.single().body)

        fold.snapshot(listOf(msg("m1", Msg.Role.user, text = "tidy the migrate script")))
        assertEquals(listOf("m1"), fold.transcript.value.rows.map { it.id })
    }

    // A re-read before the server appends the sent message keeps it.
    @Test
    fun `a snapshot keeps a sent message it does not carry yet`() {
        val fold = Fold()
        fold.say("tidy the migrate script")

        fold.snapshot(listOf(msg("m1", Msg.Role.user, text = "hello")))

        assertEquals(listOf("m1", "said-0"), fold.transcript.value.rows.map { it.id })
        assertEquals("tidy the migrate script", fold.transcript.value.rows.last().parts.single().body)
    }

    // A settled live message the snapshot does not carry yet is kept too.
    @Test
    fun `a snapshot keeps a settled message it does not carry yet`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"half"}"""))
        fold.frame(
            MessageEnd,
            """{"message":{"role":"assistant","content":[{"type":"text","text":"done"}]}}""",
        )

        fold.snapshot(listOf(msg("m1", Msg.Role.user, text = "hello")))

        assertEquals(listOf("m1", "live-0"), fold.transcript.value.rows.map { it.id })
        assertEquals("done", fold.transcript.value.rows.last().parts.single().body)
    }

    // A re-read that withholds a body already held keeps the held body.
    @Test
    fun `a snapshot keeps a body it withholds that a previous snapshot held`() {
        val fold = Fold()
        fold.snapshot(listOf(msg("m1", Msg.Role.assistant, thinking = "thinking")))

        fold.snapshot(
            listOf(msg("m1", Msg.Role.assistant, thinking = "", thinkingChars = 900, thinkingOmitted = true)),
        )

        assertEquals("thinking", fold.transcript.value.rows.single().parts.single().body)
    }

    @Test
    fun `a snapshot keeps arguments it withholds that a previous snapshot held`() {
        val fold = Fold()
        fold.snapshot(listOf(msg("m1", Msg.Role.assistant, toolCalls = listOf(call("c1", "bash")))))

        fold.snapshot(
            listOf(
                msg(
                    "m1", Msg.Role.assistant,
                    toolCalls = listOf(
                        ToolCall(id = "c1", name = "bash", arguments = emptyMap(), argumentsChars = 688, argumentsOmitted = true),
                    ),
                ),
            ),
        )

        assertEquals("""{"cmd":"ls"}""", fold.transcript.value.rows.single().parts.single().arguments)
    }

    @Test
    fun `a snapshot keeps a result it withholds that a previous snapshot held`() {
        val fold = Fold()
        fold.snapshot(
            listOf(
                msg("m1", Msg.Role.assistant, toolCalls = listOf(call("c1", "bash"))),
                msg("r1", Msg.Role.tool_result, toolCallId = "c1", result = "ok"),
            ),
        )

        fold.snapshot(
            listOf(
                msg("m1", Msg.Role.assistant, toolCalls = listOf(call("c1", "bash"))),
                msg("r1", Msg.Role.tool_result, toolCallId = "c1", result = "", resultChars = 900),
            ),
        )

        assertEquals("ok", fold.transcript.value.rows.single().parts.single().result?.text)
    }

    // Re-attach keeps live deltas: the tail resumes from the cursor.
    @Test
    fun `a snapshot replaces settled rows but keeps the message being written`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"half a sentence"}"""))

        fold.snapshot(listOf(msg("m1", Msg.Role.user, text = "hello")))

        assertEquals(listOf("m1", "live-0"), fold.transcript.value.rows.map { it.id })
        assertEquals("half a sentence", fold.transcript.value.rows.last().parts.single().body)
    }

    // A settled run's re-read is authoritative: the live row and the steer behind it go with the rest.
    @Test
    fun `a settled snapshot drops the message being written`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"half a sentence"}"""))
        fold.say("steer this")

        fold.snapshot(listOf(msg("m1", Msg.Role.user, text = "hello")), keepLive = false)

        assertEquals(listOf("m1"), fold.transcript.value.rows.map { it.id })
    }

    // A steer lands in the turn being written, so it draws after it rather than ahead of it.
    @Test
    fun `a message sent while one is being written draws after it`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"half a sentence"}"""))

        fold.say("steer this")

        assertEquals(listOf("live-0", "said-1"), fold.transcript.value.rows.map { it.id })
        assertEquals(listOf(Msg.Role.assistant, Msg.Role.user), fold.transcript.value.rows.map { it.role })
    }

    // Settling the message being written settles the steer behind it, in the same order.
    @Test
    fun `a message sent while one is being written settles after it`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"half a sentence"}"""))
        fold.say("steer this")

        fold.frame(
            MessageEnd,
            """{"message":{"role":"assistant","content":[{"type":"text","text":"done"}]}}""",
        )

        assertEquals(listOf("live-0", "said-1"), fold.transcript.value.rows.map { it.id })
        assertEquals(listOf(Msg.Role.assistant, Msg.Role.user), fold.transcript.value.rows.map { it.role })
    }

    // Re-attach keeps live message and steer behind it.
    @Test
    fun `a snapshot keeps the message being written and a message sent during it`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"half a sentence"}"""))
        fold.say("steer this")

        fold.snapshot(listOf(msg("m1", Msg.Role.user, text = "hello")))

        assertEquals(listOf("m1", "live-0", "said-1"), fold.transcript.value.rows.map { it.id })
    }

    // Snapshot may already carry the completed live message.
    @Test
    fun `a snapshot drops the message being written when it already carries it`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"half a sentence"}"""))

        fold.snapshot(
            listOf(
                msg("m1", Msg.Role.user, text = "hello"),
                msg("m2", Msg.Role.assistant, text = "half a sentence and more"),
            ),
        )

        assertEquals(listOf("m1", "m2"), fold.transcript.value.rows.map { it.id })
    }

    // Snapshot call covers live call by id, whatever the arguments look like.
    @Test
    fun `a snapshot drops a live call the snapshot already carries`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"toolcall_start","contentIndex":0,"id":"c1","toolName":"bash"}"""))
        fold.frame(Update, delta("""{"type":"toolcall_delta","contentIndex":0,"delta":"{\"cmd\":"}"""))

        fold.snapshot(listOf(msg("m1", Msg.Role.assistant, toolCalls = listOf(call("c1", "bash")))))

        assertEquals(listOf("m1"), fold.transcript.value.rows.map { it.id })
    }

    // Steer dropped only when the snapshot has it after the covering row.
    @Test
    fun `a snapshot drops a steer it already carries after the covering message`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"half a sentence"}"""))
        fold.say("steer this")

        fold.snapshot(
            listOf(
                msg("m1", Msg.Role.user, text = "hello"),
                msg("m2", Msg.Role.assistant, text = "half a sentence and more"),
                msg("m3", Msg.Role.user, text = "steer this"),
            ),
        )

        assertEquals(listOf("m1", "m2", "m3"), fold.transcript.value.rows.map { it.id })
    }

    @Test
    fun `a snapshot keeps a steer whose text only appears before the covering message`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"half a sentence"}"""))
        fold.say("steer this")

        fold.snapshot(
            listOf(
                msg("m1", Msg.Role.user, text = "steer this"),
                msg("m2", Msg.Role.assistant, text = "half a sentence and more"),
            ),
        )

        assertEquals(listOf("m1", "m2", "said-1"), fold.transcript.value.rows.map { it.id })
    }

    // Covering row must be at or after the settled assistants.
    @Test
    fun `a snapshot keeps the message being written behind an older alike message`() {
        val fold = Fold()
        fold.snapshot(listOf(msg("m1", Msg.Role.assistant, text = "half a sentence")))
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"half a sentence"}"""))

        fold.snapshot(listOf(msg("m1", Msg.Role.assistant, text = "half a sentence")))

        assertEquals(listOf("m1", "live-0"), fold.transcript.value.rows.map { it.id })
    }

    // Withheld call: empty map plus size, not a literal `{}`.
    @Test
    fun `a withheld call's arguments are empty with their size`() {
        val rows = rowsOf(
            listOf(
                msg(
                    "m1",
                    Msg.Role.assistant,
                    toolCalls = listOf(
                        ToolCall(id = "c1", name = "bash", arguments = emptyMap(), argumentsChars = 688, argumentsOmitted = true),
                    ),
                ),
            ),
        )

        val part = rows.single().parts.single()
        assertEquals("", part.arguments)
        assertEquals(688, part.argumentsChars)
    }

    // An empty map with no omission flag is a call with no arguments, not a withheld body.
    @Test
    fun `an empty arguments map is a literal empty object when not omitted`() {
        val rows = rowsOf(
            listOf(
                msg(
                    "m1",
                    Msg.Role.assistant,
                    toolCalls = listOf(
                        ToolCall(id = "c1", name = "bash", arguments = emptyMap(), argumentsOmitted = false),
                        ToolCall(id = "c2", name = "bash", arguments = emptyMap()),
                    ),
                ),
            ),
        )

        assertEquals(listOf("{}", "{}"), rows.single().parts.map { it.arguments })
    }

    // Size beside a present body is not a withholding.
    @Test
    fun `a call's arguments are kept when a size rides beside them`() {
        val rows = rowsOf(
            listOf(
                msg(
                    "m1",
                    Msg.Role.assistant,
                    toolCalls = listOf(call("c1", "bash", argumentsChars = 688)),
                ),
            ),
        )

        val part = rows.single().parts.single()
        assertEquals("""{"cmd":"ls"}""", part.arguments)
        assertEquals(688, part.argumentsChars)
    }

    // A withheld compaction summary arrives empty with its size: the size is what the row shows.
    @Test
    fun `a withheld compaction keeps its size`() {
        val rows = rowsOf(
            listOf(msg("c1", Msg.Role.compaction, summary = "", summaryChars = 1200, summaryOmitted = true)),
        )

        val part = rows.single().parts.single()
        assertEquals("", part.body)
        assertEquals(1200, part.bodyChars)
    }

    private fun call(
        id: String,
        name: String,
        argumentsChars: Int? = null,
        argumentsOmitted: Boolean? = null,
    ) = ToolCall(
        id = id,
        name = name,
        arguments = mapOf("cmd" to JsonPrimitive("ls")),
        argumentsChars = argumentsChars,
        argumentsOmitted = argumentsOmitted,
    )

    private fun msg(
        id: String,
        role: Msg.Role,
        text: String = "",
        thinking: String = "",
        thinkingChars: Int? = null,
        thinkingOmitted: Boolean? = null,
        toolCallId: String? = null,
        result: String? = null,
        resultChars: Int? = null,
        toolCalls: List<ToolCall> = emptyList(),
        blocks: List<MsgBlock>? = null,
        summary: String? = null,
        summaryChars: Int? = null,
        summaryOmitted: Boolean? = null,
    ) = Msg(
        id = id,
        parentId = null,
        timestamp = null,
        role = role,
        text = text,
        thinking = thinking,
        thinkingSignature = "",
        toolCalls = toolCalls,
        thinkingChars = thinkingChars,
        thinkingOmitted = thinkingOmitted,
        blocks = blocks,
        toolCallId = toolCallId,
        result = result,
        resultChars = resultChars,
        summary = summary,
        summaryChars = summaryChars,
        summaryOmitted = summaryOmitted,
    )

    // Fold is state, so a send shows before the next frame.
    @Test
    fun `what a human said is on screen before the run answers`() {
        val fold = Fold()
        assertEquals(emptyList<Row>(), fold.transcript.value.rows)

        fold.say("what is the largest moon?")

        val said = fold.transcript.value.rows.single()
        assertEquals("what is the largest moon?", said.parts.single().body)
        assertEquals(Msg.Role.user, said.role)
        // Minted, because the phone wrote it and pi has not appended its entry yet.
        assertTrue(said.minted)
    }

    // A send that does not land takes its optimistic row back, by the id `say` returned.
    @Test
    fun `retract takes back a said row`() {
        val fold = Fold()
        val id = fold.say("hello")
        fold.say("again")

        fold.retract(id)

        assertEquals(listOf("again"), fold.transcript.value.rows.map { it.parts.single().body })
    }

    // A steer behind a live message is in `trailing`, not `settled`: retract reaches it too.
    @Test
    fun `retract takes back a steer behind a live message`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"half"}"""))
        val id = fold.say("steer this")

        fold.retract(id)

        assertEquals(listOf("live-0"), fold.transcript.value.rows.map { it.id })
    }

    // A snapshot may already have named the row by the time the answer comes back: retract is then a no-op.
    @Test
    fun `retract of a row a snapshot already replaced does nothing`() {
        val fold = Fold()
        val id = fold.say("hello")
        fold.snapshot(listOf(msg("m1", Msg.Role.user, text = "hello")))

        fold.retract(id)

        assertEquals(listOf("m1"), fold.transcript.value.rows.map { it.id })
    }

    // `running` lives where the composer and frames both look.
    @Test
    fun `a run in flight is what the screen is told about`() {
        val fold = Fold()
        assertFalse(fold.transcript.value.running)

        fold.running = true
        assertTrue(fold.transcript.value.running)

        fold.frame(Settled, "{}")
        assertFalse(fold.transcript.value.running)
    }

    // A call that arrives while a message is being written draws behind it, not ahead of it.
    @Test
    fun `an unknown call waits behind the message being written`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"half"}"""))

        fold.frame(ToolEnd, """{"toolCallId":"c1","toolName":"bash","result":{"content":[{"type":"text","text":"done"}]}}""")

        val rows = fold.transcript.value.rows
        assertEquals(listOf("live-0", "call-c1"), rows.map { it.id })
        assertTrue(rows.first().live)
        // Later frames for the same call update the trailing row, not a second one.
        fold.frame(ToolEnd, """{"toolCallId":"c1","toolName":"bash","result":{"content":[{"type":"text","text":"done again"}]}}""")
        assertEquals(2, fold.transcript.value.rows.size)
        assertEquals("done again", fold.transcript.value.rows.last().parts.single().result?.text)

        fold.frame(MessageEnd, """{"message":{"role":"assistant","content":[{"type":"text","text":"half"}]}}""")
        assertEquals(listOf("live-0", "call-c1"), fold.transcript.value.rows.map { it.id })
        assertFalse(fold.transcript.value.rows.first().live)
    }

    // A naming read that carries the settled row hands back its server id.
    @Test
    fun `a snapshot names the settled row it covers`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"done"}"""))
        fold.frame(MessageEnd, """{"message":{"role":"assistant","content":[{"type":"text","text":"done"}]}}""")
        val minted = fold.transcript.value.rows.single()
        assertTrue(minted.minted)
        assertFalse(minted.live)
        val beforeIds = fold.transcript.value.rows.map { it.id }.toSet()

        fold.snapshot(listOf(msg("m1", Msg.Role.assistant, text = "done")))

        assertEquals("m1", fold.namedFor(minted, beforeIds)?.id)
    }

    // Output for a call nothing holds must not be dropped.
    @Test
    fun `an output naming a call nothing holds is not dropped`() {
        val fold = Fold()

        fold.frame(ToolEnd, """{"toolCallId":"c1","toolName":"bash","result":{"content":[{"type":"text","text":"done"}]}}""")

        val row = fold.transcript.value.rows.single()
        assertEquals("call-c1", row.id)
        assertEquals("done", row.parts.single().result?.text)
        assertEquals("c1", row.parts.single().toolCallId)
    }

    // A tool frame ahead of the message that carries the call: the message absorbs the
    // synthetic row, and the result it already holds rides into the message's call part.
    @Test
    fun `a message end absorbs a call row made for its own call`() {
        val fold = Fold()
        fold.frame(ToolEnd, """{"toolCallId":"c1","toolName":"bash","result":{"content":[{"type":"text","text":"done"}]},"isError":false}""")

        fold.frame(
            MessageEnd,
            """{"message":{"role":"assistant","content":[{"type":"text","text":"hi"},{"type":"toolCall","id":"c1","name":"bash","arguments":{"cmd":"ls"}}]}""",
        )

        val rows = fold.transcript.value.rows
        assertEquals(1, rows.size)
        val call = rows.single().parts.filter { it.kind == PartKind.Call }.single()
        assertEquals("done", call.result?.text)
    }

    // Same, but the tool frame landed while the message was being written, so the
    // synthetic row waits behind it rather than in settled.
    @Test
    fun `a message end absorbs a call row made behind the message being written`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"hi"}"""))
        fold.frame(ToolEnd, """{"toolCallId":"c1","toolName":"bash","result":{"content":[{"type":"text","text":"done"}]},"isError":false}""")

        fold.frame(
            MessageEnd,
            """{"message":{"role":"assistant","content":[{"type":"text","text":"hi"},{"type":"toolCall","id":"c1","name":"bash","arguments":{"cmd":"ls"}}]}}""",
        )

        val rows = fold.transcript.value.rows
        assertEquals(1, rows.size)
        val call = rows.single().parts.filter { it.kind == PartKind.Call }.single()
        assertEquals("done", call.result?.text)
    }

    // The call row is a synthetic stand-in, wherever the snapshot carries the call.
    @Test
    fun `a snapshot absorbs a call row whose call is not the row's first part`() {
        val fold = Fold()
        fold.frame(ToolEnd, """{"toolCallId":"c1","toolName":"bash","result":{"content":[{"type":"text","text":"done"}]},"isError":false}""")

        fold.snapshot(listOf(msg("m1", Msg.Role.assistant, text = "hi", toolCalls = listOf(call("c1", "bash")))))

        val rows = fold.transcript.value.rows
        assertEquals(listOf("m1"), rows.map { it.id })
        val call = rows.single().parts.filter { it.kind == PartKind.Call }.single()
        assertEquals("done", call.result?.text)
    }

    // A live message that gains the call absorbs the synthetic row made for it.
    @Test
    fun `a live message absorbs a call row made for the call it gains`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"hi"}"""))
        fold.frame(ToolEnd, """{"toolCallId":"c1","toolName":"bash","result":{"content":[{"type":"text","text":"done"}]},"isError":false}""")
        assertEquals(2, fold.transcript.value.rows.size)

        fold.frame(Update, delta("""{"type":"toolcall_start","contentIndex":1,"id":"c1","toolName":"bash"}"""))

        val rows = fold.transcript.value.rows
        assertEquals(1, rows.size)
        val call = rows.single().parts.filter { it.kind == PartKind.Call }.single()
        assertEquals("done", call.result?.text)
    }

    // A user message from another client shows at once, not at the next settle.
    @Test
    fun `a message start shows a user message at once`() {
        val fold = Fold()

        assertTrue(
            fold.frame(
                MessageStart,
                """{"message":{"role":"user","content":"from the web"}}""",
            ),
        )

        val row = fold.transcript.value.rows.single()
        assertEquals(Msg.Role.user, row.role)
        assertEquals("from the web", row.parts.single().body)
        assertTrue(row.minted)
    }

    @Test
    fun `a message start joins a user message's text parts`() {
        val fold = Fold()

        fold.frame(
            MessageStart,
            """{"message":{"role":"user","content":[{"type":"text","text":"one "},{"type":"image","data":"AA=="},{"type":"text","text":"two"}]}}""",
        )

        assertEquals("one two", fold.transcript.value.rows.single().parts.single().body)
    }

    // The phone's own send already shows; the echo of it is the same row.
    @Test
    fun `a message start does not double a message this phone already said`() {
        val fold = Fold()
        fold.say("hello")

        assertFalse(
            fold.frame(MessageStart, """{"message":{"role":"user","content":"hello"}}"""),
        )
        assertEquals(1, fold.transcript.value.rows.size)
    }

    // Behind a live message, a started user row draws after it, like a steer.
    @Test
    fun `a message start behind a live message draws after it`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"half"}"""))

        fold.frame(MessageStart, """{"message":{"role":"user","content":"steer this"}}""")

        assertEquals(listOf("live-0", "said-1"), fold.transcript.value.rows.map { it.id })
    }

    // The snapshot names the row a message start showed, and the minted copy goes.
    @Test
    fun `a snapshot replaces a user message a message start showed`() {
        val fold = Fold()
        fold.frame(MessageStart, """{"message":{"role":"user","content":"hello"}}""")

        fold.snapshot(listOf(msg("m1", Msg.Role.user, text = "hello")))

        assertEquals(listOf("m1"), fold.transcript.value.rows.map { it.id })
    }

    // The start only fixes the live slot's id; the deltas still land in it.
    @Test
    fun `a message start opens the live message its deltas follow`() {
        val fold = Fold()
        fold.frame(MessageStart, """{"message":{"role":"assistant","content":""}}""")

        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"hi"}"""))

        val row = fold.transcript.value.rows.single()
        assertEquals("live-0", row.id)
        assertEquals("hi", row.parts.single().body)
    }

    // A redelivery is the same parts, wherever the row settled — not only at the tail.
    @Test
    fun `a redelivered message end does not duplicate behind an intervening call row`() {
        val fold = Fold()
        val message =
            """{"message":{"role":"assistant","content":[{"type":"toolCall","id":"c1","name":"bash","arguments":{"cmd":"ls"}}]}}"""
        fold.frame(MessageEnd, message)
        // An intervening synthetic call row, for a call no settled row carries.
        fold.frame(ToolEnd, """{"toolCallId":"c2","toolName":"bash","result":{"content":[{"type":"text","text":"done"}]}}""")
        assertEquals(listOf("live-0", "call-c2"), fold.transcript.value.rows.map { it.id })

        assertFalse(fold.frame(MessageEnd, message))
        assertEquals(listOf("live-0", "call-c2"), fold.transcript.value.rows.map { it.id })
    }

    // A delta whose start was lost must not write into the part already at its index.
    @Test
    fun `a delta for the wrong kind does not write into the part at its index`() {
        val fold = Fold()
        fold.frame(Update, delta("""{"type":"text_delta","contentIndex":0,"delta":"one"}"""))

        fold.frame(Update, delta("""{"type":"thinking_delta","contentIndex":0,"delta":"hidden"}"""))

        val parts = fold.transcript.value.rows.single().parts
        assertEquals(listOf(PartKind.Prose), parts.map { it.kind })
        assertEquals("one", parts.single().body)
    }

    /** One `message_update`, whose body is the event under test. */
    private fun delta(event: String) = """{"assistantMessageEvent":$event}"""
}

private const val MessageStart = "message_start"
private const val CompactionEnd = "compaction_end"
private const val Update = "message_update"
private const val MessageEnd = "message_end"
private const val ToolStart = "tool_execution_start"
private const val ToolEnd = "tool_execution_end"
private const val AgentStart = "agent_start"
private const val Settled = "agent_settled"
