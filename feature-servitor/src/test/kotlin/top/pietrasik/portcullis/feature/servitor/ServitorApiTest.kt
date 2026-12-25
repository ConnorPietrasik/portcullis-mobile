package top.pietrasik.portcullis.feature.servitor

import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import mockwebserver3.junit5.StartStop
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.ApiClient
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.feature.servitor.models.BrowserResizeBody
import top.pietrasik.portcullis.feature.servitor.models.DialogAnswerBody
import top.pietrasik.portcullis.feature.servitor.models.Learning
import top.pietrasik.portcullis.feature.servitor.models.Disposition
import top.pietrasik.portcullis.feature.servitor.models.PresetBody
import top.pietrasik.portcullis.feature.servitor.models.StartBody
import top.pietrasik.portcullis.feature.servitor.models.Released
import top.pietrasik.portcullis.feature.servitor.models.SessionRow

/** The servitor's endpoints against the payload shape it actually answers with. */
class ServitorApiTest {

    @StartStop
    private val server = MockWebServer()

    private lateinit var api: ServitorApi

    private lateinit var thumbs: ThumbFetcher

    @BeforeEach
    fun setUp() {
        thumbs = ThumbFetcher(OkHttpClient.Builder().build(), server.url("/"))
        api = ServitorApi(ApiClient(OkHttpClient.Builder().build()), server.url("/"), thumbs)
    }

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/servitor/$name.json")).readBytes().decodeToString()

    @Test
    fun `the path states the version, because the host carries no api prefix`() = runTest {
        server.enqueue(MockResponse.Builder().body(fixture("sessions")).build())

        api.sessions()

        assertEquals("/api/v1/sessions", server.takeRequest().target)
    }

    @Test
    fun `sessions decode, and a row that has not come up keeps its nulls`() = runTest {
        server.enqueue(MockResponse.Builder().body(fixture("sessions")).build())

        val sessions = requireNotNull(api.sessions().body).sessions
        assertEquals(listOf("5f4e7017-2b93-4c1e-8f31-0a6d5c47b219", "c1a90d34-77e5-4b8a-9c02-5e8f1a2b6d47"), sessions.map { it.id })
        val live = sessions[0]
        assertEquals("tidy the migrate script", live.displayName)
        assertEquals("slot1", live.slot)
        assertTrue(live.named)
        assertEquals(SessionRow.State.live, live.state)
        assertEquals(1, live.dialogsPending)
        // last_activity is an untyped number, so it arrives as a contextual BigDecimal.
        assertEquals("1797051234.5", live.lastActivity.toPlainString())
        assertEquals("claude-sonnet-4-6", live.model?.modelId)
        assertEquals("v7", live.configVersion)
        // A create inserts the row before the version and the session file are stamped on it.
        val allocated = sessions[1]
        assertEquals(SessionRow.State.allocated, allocated.state)
        assertNull(allocated.sessionFile)
        assertNull(allocated.configVersion)
        assertNull(allocated.model)
        // Unnamed, the server puts the id's first eight characters in display_name.
        assertEquals("c1a90d34", allocated.displayName)
        assertFalse(allocated.named)
    }

    @Test
    fun `a refusal is a value, not a throw`() = runTest {
        server.enqueue(MockResponse.Builder().code(403).body("""{"detail":"admins only"}""").build())

        val answer = api.sessions()

        assertEquals(PollFailure.Refused(403, "admins only"), answer.failure)
    }

    // The listing revalidates, so an unchanged one costs headers rather than rows.
    @Test
    fun `the listing revalidates, and a 304 leaves the list standing`() = runTest {
        server.enqueue(
            MockResponse.Builder().addHeader("ETag", "\"rows-7\"").body(fixture("sessions")).build(),
        )
        server.enqueue(MockResponse.Builder().code(304).build())

        val first = api.sessions()
        val second = api.sessions()

        assertNull(server.takeRequest().headers["If-None-Match"])
        assertEquals("\"rows-7\"", server.takeRequest().headers["If-None-Match"])
        assertNull(second.failure)
        assertEquals(first.body, second.body)
    }

    // The listing revalidates, so an unchanged one costs headers rather than rows.
    @Test
    fun `the file listing revalidates, and a 304 leaves it standing`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"files-7\"").body(fixture("files")).build())
        server.enqueue(MockResponse.Builder().code(304).build())

        val first = api.files("s1")
        val second = api.files("s1")

        assertEquals("/api/v1/sessions/s1/files", server.takeRequest().target)
        assertEquals("\"files-7\"", server.takeRequest().headers["If-None-Match"])
        assertNull(second.failure)
        assertEquals(first.body, second.body)
        assertEquals(listOf("notes/report.md", "a.md"), requireNotNull(first.body).outbox.map { it.path })
        assertEquals(listOf("shot.png"), requireNotNull(first.body).uploads.map { it.name })
    }

    // A delta touches outbox only, keyed by path: added and changed upsert, removed deletes.
    @Test
    fun `a files_changed delta updates the held outbox and leaves uploads alone`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"files-7\"").body(fixture("files")).build())
        api.files("s1")

        val delta = api.applyFilesDelta(
            "s1",
            """{"added":[{"path":"new.md","size":2,"mtime":1797051235.0,"sha256":null,"mime":"text/markdown","stable":false}],"changed":[{"path":"a.md","size":9,"mtime":1797051235.0,"sha256":"zzz","mime":"text/markdown","stable":true}],"removed":["notes/report.md"],"at":1797051235.0}""",
        )

        val listing = requireNotNull(delta)
        assertEquals(listOf("a.md", "new.md"), listing.outbox.map { it.path })
        assertEquals(9, listing.outbox.first().propertySize)
        assertEquals(listOf("shot.png"), listing.uploads.map { it.name })
    }

    // A delta with nothing held is dropped: the next fetch is authoritative.
    @Test
    fun `a delta before any listing is dropped`() {
        assertNull(api.applyFilesDelta("s1", """{"added":[],"changed":[],"removed":[],"at":1.0}"""))
    }

    // Nothing moved, so the pair and its validator stand: the next fetch still revalidates.
    @Test
    fun `an empty delta leaves the held listing and its validator alone`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"files-7\"").body(fixture("files")).build())
        val first = api.files("s1")
        server.takeRequest()

        assertNull(api.applyFilesDelta("s1", """{"added":[],"changed":[],"removed":[],"at":1.0}"""))

        server.enqueue(MockResponse.Builder().code(304).build())
        val second = api.files("s1")

        assertEquals("\"files-7\"", server.takeRequest().headers["If-None-Match"])
        assertNull(second.failure)
        assertEquals(first.body, second.body)
    }

    // A frame that does not parse leaves the held pair alone, removals included.
    @Test
    fun `a malformed delta leaves the held listing alone`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"files-7\"").body(fixture("files")).build())
        val first = api.files("s1")
        server.takeRequest()

        assertNull(api.applyFilesDelta("s1", """{"added":[],"changed":[],"removed":"a.md","at":1.0}"""))
        assertNull(api.applyFilesDelta("s1", """{"added":"a.md","changed":[],"removed":[],"at":1.0}"""))
        assertNull(api.applyFilesDelta("s1", """{"added":[],"changed":[],"removed":[1],"at":1.0}"""))

        server.enqueue(MockResponse.Builder().code(304).build())
        val second = api.files("s1")

        assertEquals("\"files-7\"", server.takeRequest().headers["If-None-Match"])
        assertNull(second.failure)
        assertEquals(first.body, second.body)
    }

    // A 304 after a delta names the pre-delta body, so the held pair drops and the fetch re-runs unconditional.
    @Test
    fun `a 304 after a delta re-fetches without the validator`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"files-7\"").body(fixture("files")).build())
        api.files("s1")
        server.takeRequest()
        api.applyFilesDelta("s1", """{"added":[],"changed":[],"removed":["a.md"],"at":1.0}""")
        server.enqueue(MockResponse.Builder().code(304).build())
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"files-8\"").body(fixture("files")).build())

        val refetched = api.files("s1")

        assertEquals("\"files-7\"", server.takeRequest().headers["If-None-Match"])
        assertNull(server.takeRequest().headers["If-None-Match"])
        assertEquals(listOf("notes/report.md", "a.md"), requireNotNull(refetched.body).outbox.map { it.path })
    }

    @Test
    fun `a download streams the addressed file into the caller's stream`() = runTest {
        val bytes = ByteArray(3 * 8192) { it.toByte() }
        server.enqueue(MockResponse.Builder().body(okio.Buffer().write(bytes)).build())

        val written = java.io.ByteArrayOutputStream()
        val answer = api.downloadFile("s1", "outbox/notes/report.md", written)

        assertEquals("/api/v1/sessions/s1/files/outbox/notes/report.md", server.takeRequest().target)
        assertNull(answer.failure)
        assertArrayEquals(bytes, written.toByteArray())
    }

    @Test
    fun `an archive sends one path parameter per addressed entry`() = runTest {
        server.enqueue(MockResponse.Builder().body("zip").build())

        val written = java.io.ByteArrayOutputStream()
        val answer = api.downloadArchive("s1", listOf("outbox/a.md", "uploads/shot.png"), written)

        val target = server.takeRequest().target
        assertTrue(target.startsWith("/api/v1/sessions/s1/files/archive?"), target)
        assertTrue(target.contains("path=outbox%2Fa.md"), target)
        assertTrue(target.contains("path=uploads%2Fshot.png"), target)
        assertNull(answer.failure)
        assertEquals("zip", written.toString())
    }

    @Test
    fun `a rename patches the addressed file with the area-prefixed new path`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"from":"notes/report.md","to":"notes/report-v2.md","size":5}""").build())
        server.enqueue(MockResponse.Builder().body("""{"from":"shot.png","to":"shot-2.png","size":42}""").build())

        val outbox = requireNotNull(api.renameFile("s1", "outbox/notes/report.md", "notes/report-v2.md").body)
        val inbox = requireNotNull(api.renameFile("s1", "uploads/shot.png", "shot-2.png").body)

        val first = server.takeRequest()
        assertEquals("PATCH", first.method)
        assertEquals("/api/v1/sessions/s1/files/outbox/notes/report.md", first.target)
        assertEquals("""{"to":"outbox/notes/report-v2.md"}""", requireNotNull(first.body).utf8())
        assertEquals("notes/report-v2.md", outbox.to)
        assertEquals("/api/v1/sessions/s1/files/uploads/shot.png", server.takeRequest().target)
        assertEquals("shot-2.png", inbox.to)
    }

    // A rename's `to` is trimmed, leading slashes dropped, and prefixed with the source's own
    // area, so a padded or cross-area spelling lands inside the area instead of 404ing.
    @Test
    fun `a rename normalizes a padded or cross-area new path into the source area`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"from":"notes/report.md","to":"v2/report-v2.md","size":5}""").build())
        server.enqueue(MockResponse.Builder().body("""{"from":"shot.png","to":"shot-2.png","size":42}""").build())
        server.enqueue(MockResponse.Builder().body("""{"from":"a.md","to":"uploads/a.md","size":1}""").build())

        api.renameFile("s1", "outbox/notes/report.md", "  v2/report-v2.md  ")
        api.renameFile("s1", "uploads/shot.png", "/shot-2.png")
        api.renameFile("s1", "outbox/a.md", "uploads/a.md")

        assertEquals("""{"to":"outbox/v2/report-v2.md"}""", requireNotNull(server.takeRequest().body).utf8())
        assertEquals("""{"to":"uploads/shot-2.png"}""", requireNotNull(server.takeRequest().body).utf8())
        assertEquals("""{"to":"outbox/uploads/a.md"}""", requireNotNull(server.takeRequest().body).utf8())
    }

    // Only a 404 naming the session itself means the session is gone; a file-level 404 must not eject the screen.
    @Test
    fun `a 404 is a gone session only when it names the session`() {
        assertTrue(PollFailure.Refused(404, "no such session").isNoSuchSession)
        assertFalse(PollFailure.Refused(404, "no such file").isNoSuchSession)
        assertFalse(PollFailure.Refused(404, "outbox/a.md already exists").isNoSuchSession)
        assertFalse(PollFailure.Refused(404, null).isNoSuchSession)
        assertFalse(PollFailure.Refused(401, "no such session").isNoSuchSession)
    }

    @Test
    fun `a delete removes the addressed file and reads the answer back`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"deleted":"outbox/a.md","size":1}""").build())

        val removed = requireNotNull(api.deleteFile("s1", "outbox/a.md").body)

        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/sessions/s1/files/outbox/a.md", request.target)
        assertEquals("outbox/a.md", removed.deleted)
    }

    @Test
    fun `a bulk delete removes each addressed file, in order`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"deleted":"outbox/a.md","size":1}""").build())
        server.enqueue(MockResponse.Builder().body("""{"deleted":"uploads/shot.png","size":42}""").build())

        val answer = api.deleteFiles("s1", listOf("outbox/a.md", "uploads/shot.png"))

        assertNull(answer.failure)
        val first = server.takeRequest()
        assertEquals("DELETE", first.method)
        assertEquals("/api/v1/sessions/s1/files/outbox/a.md", first.target)
        assertEquals("/api/v1/sessions/s1/files/uploads/shot.png", server.takeRequest().target)
    }

    @Test
    fun `a bulk delete tries the rest past a file-level refusal and reports the first`() = runTest {
        server.enqueue(MockResponse.Builder().code(404).body("""{"detail":"no such file"}""").build())
        server.enqueue(MockResponse.Builder().body("""{"deleted":"uploads/shot.png","size":42}""").build())

        val answer = api.deleteFiles("s1", listOf("outbox/gone.md", "uploads/shot.png"))

        assertEquals(PollFailure.Refused(404, "no such file"), answer.failure)
        assertEquals("/api/v1/sessions/s1/files/outbox/gone.md", server.takeRequest().target)
        assertEquals("/api/v1/sessions/s1/files/uploads/shot.png", server.takeRequest().target)
    }

    @Test
    fun `a bulk delete stops at a session-level refusal`() = runTest {
        server.enqueue(MockResponse.Builder().code(404).body("""{"detail":"no such session"}""").build())
        server.enqueue(MockResponse.Builder().body("""{"deleted":"uploads/shot.png","size":42}""").build())

        val answer = api.deleteFiles("s1", listOf("outbox/a.md", "uploads/shot.png"))

        assertTrue(answer.failure.isNoSuchSession)
        assertEquals(1, server.requestCount)
    }

    // The keep shelf revalidates like the file listing, and a 304 leaves it standing.
    @Test
    fun `the keep shelf revalidates, and a 304 leaves it standing`() = runTest {
        server.enqueue(
            MockResponse.Builder().addHeader("ETag", "\"keep-7\"").body(
                """{"keep":[{"path":"notes/report.md","size":5,"mtime":1797051234.5,"sha256":"abc","mime":"text/markdown"}]}"""
            ).build(),
        )
        server.enqueue(MockResponse.Builder().code(304).build())

        val first = api.kept()
        val second = api.kept()

        assertEquals("/api/v1/files", server.takeRequest().target)
        assertEquals("\"keep-7\"", server.takeRequest().headers["If-None-Match"])
        assertNull(second.failure)
        assertEquals(first.body, second.body)
        assertEquals(listOf("notes/report.md"), requireNotNull(first.body).keep.map { it.path })
    }

    // The library shelf revalidates on its own Held, apart from the keep shelf's.
    @Test
    fun `the lib shelf revalidates, and a 304 leaves it standing`() = runTest {
        server.enqueue(
            MockResponse.Builder().addHeader("ETag", "\"lib-7\"").body(
                """{"lib":[{"path":"photos/a.jpg","size":42,"mtime":1797051234.5,"sha256":"def","mime":"image/jpeg"}]}"""
            ).build(),
        )
        server.enqueue(MockResponse.Builder().code(304).build())

        val first = api.lib()
        val second = api.lib()

        assertEquals("/api/v1/files/lib", server.takeRequest().target)
        assertEquals("\"lib-7\"", server.takeRequest().headers["If-None-Match"])
        assertNull(second.failure)
        assertEquals(first.body, second.body)
        assertEquals(listOf("photos/a.jpg"), requireNotNull(first.body).lib.map { it.path })
    }

    // A keep or a save sends the addressed path, and `as_name` rides only when one was typed.
    @Test
    fun `a keep and a save post the addressed path, with as_name only when given`() = runTest {
        server.enqueue(MockResponse.Builder().code(201).body("""{"path":"s1/a.md","sha256":"abc","size":5,"mtime":1797051234.5,"mime":"text/markdown","ts":1797051234.5}""").build())
        server.enqueue(MockResponse.Builder().code(201).body("""{"path":"s1/final-report.md","sha256":"abc","size":5,"mtime":1797051234.5,"mime":"text/markdown","ts":1797051234.5}""").build())
        server.enqueue(MockResponse.Builder().code(201).body("""{"path":"shot.png","sha256":"def","size":42,"mtime":1797051234.5,"mime":"image/png","ts":1797051234.5}""").build())

        assertEquals("s1/a.md", requireNotNull(api.keepFile("s1", "outbox/a.md").body).path)
        assertEquals("s1/final-report.md", requireNotNull(api.keepFile("s1", "outbox/notes/report.md", "final-report.md").body).path)
        assertEquals("shot.png", requireNotNull(api.saveToLib("s1", "uploads/shot.png").body).path)

        val keep = server.takeRequest()
        assertEquals("POST", keep.method)
        assertEquals("/api/v1/sessions/s1/files/keep", keep.target)
        assertEquals("""{"path":"outbox/a.md"}""", requireNotNull(keep.body).utf8())
        val renamed = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/files/keep", renamed.target)
        assertEquals("""{"path":"outbox/notes/report.md","as_name":"final-report.md"}""", requireNotNull(renamed.body).utf8())
        val saved = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/files/lib", saved.target)
        assertEquals("""{"path":"uploads/shot.png"}""", requireNotNull(saved.body).utf8())
    }

    // A shelf row's `path` is used as-is, under its shelf, for download and delete alike.
    @Test
    fun `a shelf download and delete address the row's path as-is`() = runTest {
        server.enqueue(MockResponse.Builder().body("kept-bytes").build())
        server.enqueue(MockResponse.Builder().body("lib-bytes").build())
        server.enqueue(MockResponse.Builder().body("""{"deleted":"keep/notes/report.md","size":5}""").build())
        server.enqueue(MockResponse.Builder().body("""{"deleted":"lib/photos/a.jpg","size":42}""").build())

        val kept = java.io.ByteArrayOutputStream()
        assertNull(api.downloadKept("notes/report.md", kept).failure)
        val lib = java.io.ByteArrayOutputStream()
        assertNull(api.downloadLib("photos/a.jpg", lib).failure)
        assertEquals("keep/notes/report.md", requireNotNull(api.deleteKept("notes/report.md").body).deleted)
        assertEquals("lib/photos/a.jpg", requireNotNull(api.deleteLib("photos/a.jpg").body).deleted)

        assertEquals("/api/v1/files/keep/notes/report.md", server.takeRequest().target)
        assertEquals("kept-bytes", kept.toString())
        assertEquals("/api/v1/files/lib/photos/a.jpg", server.takeRequest().target)
        assertEquals("lib-bytes", lib.toString())
        val unkeep = server.takeRequest()
        assertEquals("DELETE", unkeep.method)
        assertEquals("/api/v1/files/keep/notes/report.md", unkeep.target)
        assertEquals("/api/v1/files/lib/photos/a.jpg", server.takeRequest().target)
    }

    @Test
    fun `the stream is opened at the head`() = runTest {
        server.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body("id: 41\nevent: started\ndata: {}\n\n").build(),
        )

        api.events(NEVER_SILENT_MILLIS).take(1).toList()

        val request = server.takeRequest()
        assertEquals("/api/v1/events?head=1", request.target)
        assertEquals("text/event-stream", request.headers["Accept"])
    }

    @Test
    fun `a connect that carries no frame re-attaches without the head`() = runTest {
        server.enqueue(MockResponse.Builder().code(503).build())
        server.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body("id: 41\nevent: started\ndata: {}\n\n").build(),
        )

        api.events(NEVER_SILENT_MILLIS).take(3).toList()

        assertEquals("/api/v1/events?head=1", server.takeRequest().target)
        assertEquals("/api/v1/events", server.takeRequest().target)
    }

    // `?after=` rides every connect until a frame names a position for the header.
    @Test
    fun `a reattached tail keeps the position and resumes by header once a frame names one`() = runTest {
        server.enqueue(MockResponse.Builder().code(503).build())
        server.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body("id: 77\nevent: agent_settled\ndata: {}\n\n").build(),
        )
        server.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body("id: 78\nevent: agent_settled\ndata: {}\n\n").build(),
        )

        api.tail("s1", 41, emptyList()).take(5).toList()

        val first = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/events?after=41", first.target)
        assertNull(first.headers["Last-Event-ID"])
        val second = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/events?after=41", second.target)
        assertNull(second.headers["Last-Event-ID"])
        val third = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/events?after=41", third.target)
        assertEquals("77", third.headers["Last-Event-ID"])
    }

    // No position means a connect from the ring's top.
    @Test
    fun `a tail with no cursor asks for nothing`() = runTest {
        server.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body("id: 1\nevent: agent_settled\ndata: {}\n\n").build(),
        )

        api.tail("s1", null, listOf("tools", "thinking")).take(1).toList()

        assertEquals("/api/v1/sessions/s1/events?want=tools&want=thinking", server.takeRequest().target)
    }

    // A write is the text and the disposition: three routes, one queue in pi told apart by behaviour.
    @Test
    fun `a write posts the text and reads the disposition back`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"disposition":"started"}""").build())
        server.enqueue(MockResponse.Builder().body("""{"disposition":"queued"}""").build())

        assertEquals("started", requireNotNull(api.prompt("s1", "tidy it").body).disposition)
        assertEquals("queued", requireNotNull(api.followUp("s1", "then test it").body).disposition)

        val prompt = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/prompt", prompt.target)
        assertEquals("""{"text":"tidy it"}""", requireNotNull(prompt.body).utf8())
        assertEquals("/api/v1/sessions/s1/follow-up", server.takeRequest().target)
    }

    // The pending set carries the full record; the SSE event is only the notification.
    @Test
    fun `dialogs decode the pending set`() = runTest {
        server.enqueue(
            MockResponse.Builder().body(
                """{"dialogs":[{"id":"d-1","method":"select","title":"Pick one","options":["Allow","Deny"],"prefill":null,"placeholder":null,"timeout":30000}]} """
            ).build(),
        )

        val dialogs = requireNotNull(api.dialogs("s1").body).dialogs
        assertEquals(1, dialogs.size)
        assertEquals("d-1", dialogs.single().id)
        assertEquals(listOf("Allow", "Deny"), dialogs.single().options)
        assertEquals("/api/v1/sessions/s1/dialogs", server.takeRequest().target)
    }

    // An answer is `value` for select/input/editor, `confirmed` for confirm, `cancelled` for Cancel;
    // nothing else rides.
    @Test
    fun `an answer posts only what the method takes`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"ok":true}""").build())
        server.enqueue(MockResponse.Builder().body("""{"ok":true}""").build())
        server.enqueue(MockResponse.Builder().body("""{"ok":true}""").build())

        assertTrue(requireNotNull(api.answerDialog("s1", "d-1", DialogAnswerBody(value = "Allow")).body).ok)
        assertTrue(requireNotNull(api.answerDialog("s1", "d-1", DialogAnswerBody(confirmed = false)).body).ok)
        assertTrue(requireNotNull(api.answerDialog("s1", "d-1", DialogAnswerBody(cancelled = true)).body).ok)

        val value = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/dialogs/d-1/answer", value.target)
        assertEquals("""{"value":"Allow"}""", requireNotNull(value.body).utf8())
        assertEquals("""{"confirmed":false}""", requireNotNull(server.takeRequest().body).utf8())
        assertEquals("""{"cancelled":true}""", requireNotNull(server.takeRequest().body).utf8())
    }

    // Nothing in flight takes a prompt, so the screen picks the route; the server does not refuse the
    // wrong one.
    @Test
    fun `a steer goes to its own route`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"disposition":"handled"}""").build())

        assertEquals("handled", requireNotNull(api.steer("s1", "left a little").body).disposition)
        assertEquals("/api/v1/sessions/s1/steer", server.takeRequest().target)
    }

    // A fork rewinds the session in place; the answer carries pi's record verbatim, so extra fields land ignored.
    @Test
    fun `a fork posts the entry id and reads the verdict back`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"forked":true,"cancelled":false,"text":"tidy it"}""").build())
        server.enqueue(MockResponse.Builder().body("""{"forked":false,"cancelled":true}""").build())

        val forked = requireNotNull(api.fork("s1", "e42").body)
        assertTrue(forked.forked)
        assertFalse(requireNotNull(forked.cancelled))
        val cancelled = requireNotNull(api.fork("s1", "e42").body)
        assertFalse(cancelled.forked)
        assertTrue(requireNotNull(cancelled.cancelled))

        val request = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/fork", request.target)
        assertEquals("""{"entry_id":"e42"}""", requireNotNull(request.body).utf8())
        val second = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/fork", second.target)
        assertEquals("""{"entry_id":"e42"}""", requireNotNull(second.body).utf8())
    }

    @Test
    fun `an abort carries no body`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"ok":true}""").build())
        server.enqueue(MockResponse.Builder().body("""{"released":true,"quarantined":false,"errors":[],"config_pruned":[]}""").build())

        assertTrue(requireNotNull(api.abort("s1").body).ok)
        val abort = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/abort", abort.target)
        assertEquals("", requireNotNull(abort.body).utf8())

        assertTrue(requireNotNull(api.release("s1", "closed from the phone").body).released)
        val release = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/release", release.target)
        assertEquals("""{"reason":"closed from the phone"}""", requireNotNull(release.body).utf8())
    }

    // Only the two values that started nothing are quiet.
    @Test
    fun `only a value that started nothing is quiet`() {
        assertTrue(Disposition("started").started)
        assertTrue(Disposition("queued").started)
        assertFalse(Disposition("handled").started)
        assertTrue(Disposition("idle_no_transcript").nothing)
        assertFalse(Disposition("handled").nothing)
        // A value this app has never seen is treated as a run that is coming, which the frames correct.
        assertTrue(Disposition("something new").started)
    }

    // A release that is done, or that names the session gone, drops the held listing: the next
    // fetch is unconditional either way.
    @Test
    fun `a release drops the held file listing`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"files-7\"").body(fixture("files")).build())
        api.files("s1")
        server.takeRequest()
        server.enqueue(MockResponse.Builder().code(404).body("""{"detail":"no such session"}""").build())
        api.release("s1", "closed from the phone")
        server.takeRequest()
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"files-8\"").body(fixture("files")).build())
        api.files("s1")
        assertNull(server.takeRequest().headers["If-None-Match"])

        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"files-7\"").body(fixture("files")).build())
        api.files("s2")
        server.takeRequest()
        server.enqueue(MockResponse.Builder().body("""{"released":true,"quarantined":false,"errors":[],"config_pruned":[]}""").build())
        api.release("s2", "closed from the phone")
        server.takeRequest()
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"files-8\"").body(fixture("files")).build())
        api.files("s2")
        assertNull(server.takeRequest().headers["If-None-Match"])
    }

    // A release that is done evicts the session's thumbs; one that is not leaves them standing.
    @Test
    fun `a release that is done evicts the session's thumbs`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"t1\"").body("jpeg").build())
        thumbs.fetchBytes(ThumbRequest("s1", "outbox/a.png", "v1"))
        server.takeRequest()
        server.enqueue(MockResponse.Builder().body("""{"released":true,"quarantined":false,"errors":[],"config_pruned":[]}""").build())
        api.release("s1", "closed from the phone")
        server.takeRequest()
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"t2\"").body("jpeg-two").build())
        thumbs.fetchBytes(ThumbRequest("s1", "outbox/a.png", "v1"))
        assertNull(server.takeRequest().headers["If-None-Match"])

        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"t3\"").body("jpeg").build())
        thumbs.fetchBytes(ThumbRequest("s2", "outbox/a.png", "v1"))
        server.takeRequest()
        server.enqueue(MockResponse.Builder().body("""{"released":false,"quarantined":true,"errors":["sweep not verified clean"],"config_pruned":[]}""").build())
        api.release("s2", "closed from the phone")
        server.takeRequest()
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"t4\"").body("jpeg-two").build())
        thumbs.fetchBytes(ThumbRequest("s2", "outbox/a.png", "v1"))
        assertEquals("\"t3\"", server.takeRequest().headers["If-None-Match"])
    }

    // A listing that names the session gone evicts its thumbs, as a release does.
    @Test
    fun `a gone session's listing evicts its thumbs`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"t1\"").body("jpeg").build())
        thumbs.fetchBytes(ThumbRequest("s1", "outbox/a.png", "v1"))
        server.takeRequest()
        server.enqueue(MockResponse.Builder().code(404).body("""{"detail":"no such session"}""").build())
        api.files("s1")
        server.takeRequest()
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"t2\"").body("jpeg-two").build())
        thumbs.fetchBytes(ThumbRequest("s1", "outbox/a.png", "v1"))
        assertNull(server.takeRequest().headers["If-None-Match"])
    }

    // A rename or delete that lands evicts the old addressed thumb, not the session's.
    @Test
    fun `a rename or delete that lands evicts the old thumb`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"t1\"").body("jpeg").build())
        thumbs.fetchBytes(ThumbRequest("s1", "outbox/a.png", "v1"))
        server.takeRequest()
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"t2\"").body("jpeg").build())
        thumbs.fetchBytes(ThumbRequest("s1", "outbox/b.png", "v1"))
        server.takeRequest()
        server.enqueue(MockResponse.Builder().body("""{"from":"a.png","to":"a2.png","size":1}""").build())
        api.renameFile("s1", "outbox/a.png", "a2.png")
        server.takeRequest()
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"t3\"").body("jpeg-two").build())
        thumbs.fetchBytes(ThumbRequest("s1", "outbox/a.png", "v1"))
        assertNull(server.takeRequest().headers["If-None-Match"])
        server.enqueue(MockResponse.Builder().body("""{"deleted":"outbox/b.png","size":1}""").build())
        api.deleteFile("s1", "outbox/b.png")
        server.takeRequest()
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"t4\"").body("jpeg-two").build())
        thumbs.fetchBytes(ThumbRequest("s1", "outbox/b.png", "v1"))
        assertNull(server.takeRequest().headers["If-None-Match"])
    }

    // Already-free release is the server's no-op, and still done.
    @Test
    fun `a release that is done is released, or already free`() {
        assertTrue(Released(true, false, emptyList(), emptyList()).done)
        assertTrue(Released(false, false, emptyList(), emptyList()).done)
        assertFalse(Released(false, true, listOf("sweep not verified clean"), emptyList()).done)
        assertFalse(Released(false, false, listOf("not released"), emptyList()).done)
    }

    @Test
    fun `a staged upload opens, chunks at offsets, and completes`() = runTest {
        val data = ByteArray(2 * 1024 * 1024 + 512) { (it % 251).toByte() }
        server.enqueue(MockResponse.Builder().code(201).body("""{"upload_id":"abc","offset":0}""").build())
        server.enqueue(MockResponse.Builder().body("""{"offset":1048576}""").build())
        server.enqueue(MockResponse.Builder().body("""{"offset":2097152}""").build())
        server.enqueue(MockResponse.Builder().body("""{"offset":2097664}""").build())
        server.enqueue(MockResponse.Builder().code(201).body("""{"name":"a.bin","sha256":"x","size":2097664,"mime":"application/octet-stream"}""").build())
        val landed = mutableListOf<Long>()
        val answer = api.uploadFile("s1", "a.bin", BytesUploadSource(data)) { sent, _ -> landed += sent }
        assertEquals("a.bin", requireNotNull(answer.body).name)
        assertEquals(listOf(1048576L, 2097152L, 2097664L), landed)
        val open = server.takeRequest()
        assertEquals("POST", open.method)
        assertEquals("/api/v1/sessions/s1/staged?name=a.bin", open.target)
        val first = server.takeRequest()
        assertEquals("PUT", first.method)
        assertEquals("/api/v1/sessions/s1/staged/abc/chunk?offset=0", first.target)
        assertEquals(1048576, requireNotNull(first.body).size)
        assertEquals("/api/v1/sessions/s1/staged/abc/chunk?offset=1048576", server.takeRequest().target)
        val last = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/staged/abc/chunk?offset=2097152", last.target)
        assertEquals(512, requireNotNull(last.body).size)
        val complete = server.takeRequest()
        assertEquals("POST", complete.method)
        assertEquals("/api/v1/sessions/s1/staged/abc/complete", complete.target)
    }

    @Test
    fun `a 409 resumes from the server offset instead of re-sending`() = runTest {
        val data = ByteArray(2 * 1024 * 1024) { it.toByte() }
        server.enqueue(MockResponse.Builder().code(201).body("""{"upload_id":"abc","offset":0}""").build())
        server.enqueue(MockResponse.Builder().code(409).body("""{"offset":1048576}""").build())
        server.enqueue(MockResponse.Builder().body("""{"offset":2097152}""").build())
        server.enqueue(MockResponse.Builder().code(201).body("""{"name":"a.bin","sha256":"x","size":2097152,"mime":"application/octet-stream"}""").build())
        val answer = api.uploadFile("s1", "a.bin", BytesUploadSource(data))
        assertNull(answer.failure)
        server.takeRequest()
        server.takeRequest()
        val resumed = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/staged/abc/chunk?offset=1048576", resumed.target)
        assertArrayEquals(data.copyOfRange(1048576, data.size), requireNotNull(resumed.body).toByteArray())
        server.takeRequest()
    }

    @Test
    fun `an empty upload completes without a chunk`() = runTest {
        server.enqueue(MockResponse.Builder().code(201).body("""{"upload_id":"abc","offset":0}""").build())
        server.enqueue(MockResponse.Builder().code(201).body("""{"name":"empty","sha256":"x","size":0,"mime":"application/octet-stream"}""").build())
        val answer = api.uploadFile("s1", "empty", BytesUploadSource(ByteArray(0)))
        assertNull(answer.failure)
        assertEquals("/api/v1/sessions/s1/staged?name=empty", server.takeRequest().target)
        assertEquals("/api/v1/sessions/s1/staged/abc/complete", server.takeRequest().target)
    }

    @Test
    fun `a refused staged open answers with the refusal`() = runTest {
        server.enqueue(MockResponse.Builder().code(400).body("""{"detail":"unsafe name"}""").build())
        val answer = api.uploadFile("s1", "...", BytesUploadSource(byteArrayOf(1)))
        assertEquals(PollFailure.Refused(400, "unsafe name"), answer.failure)
    }

    @Test
    fun `a source that will not open answers unreachable and cancels the staged upload`() = runTest {
        server.enqueue(MockResponse.Builder().code(201).body("""{"upload_id":"abc","offset":0}""").build())
        server.enqueue(MockResponse.Builder().body("""{"cancelled":"abc"}""").build())
        val source = object : UploadSource {
            override val size: Long get() = 10L
            override suspend fun openAt(offset: Long): InputStream = throw IOException("gone")
        }
        val answer = api.uploadFile("s1", "a.bin", source)
        assertTrue(answer.failure is PollFailure.Unreachable)
        server.takeRequest()
        val cancelled = server.takeRequest()
        assertEquals("DELETE", cancelled.method)
        assertEquals("/api/v1/sessions/s1/staged/abc", cancelled.target)
    }

    @Test
    fun `a source ending before its size fails instead of completing a short file`() = runTest {
        server.enqueue(MockResponse.Builder().code(201).body("""{"upload_id":"abc","offset":0}""").build())
        server.enqueue(MockResponse.Builder().body("""{"offset":2}""").build())
        server.enqueue(MockResponse.Builder().body("""{"cancelled":"abc"}""").build())
        val source = object : UploadSource {
            override val size: Long get() = 5L
            override suspend fun openAt(offset: Long): InputStream = ByteArrayInputStream(byteArrayOf(1, 2))
        }
        val answer = api.uploadFile("s1", "a.bin", source)
        assertTrue(answer.failure is PollFailure.Unreachable)
        server.takeRequest()
        server.takeRequest()
        assertEquals("/api/v1/sessions/s1/staged/abc", server.takeRequest().target)
    }

    @Test
    fun `a source that outgrows its reported size still lands whole`() = runTest {
        server.enqueue(MockResponse.Builder().code(201).body("""{"upload_id":"abc","offset":0}""").build())
        server.enqueue(MockResponse.Builder().body("""{"offset":4}""").build())
        server.enqueue(MockResponse.Builder().code(201).body("""{"name":"a.bin","sha256":"x","size":4,"mime":"application/octet-stream"}""").build())
        val bytes = byteArrayOf(1, 2, 3, 4)
        val source = object : UploadSource {
            override val size: Long get() = 2L
            override suspend fun openAt(offset: Long): InputStream =
                ByteArrayInputStream(bytes, offset.toInt(), bytes.size - offset.toInt())
        }
        val answer = api.uploadFile("s1", "a.bin", source)
        assertNull(answer.failure)
        server.takeRequest()
        val chunk = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/staged/abc/chunk?offset=0", chunk.target)
        assertArrayEquals(bytes, requireNotNull(chunk.body).toByteArray())
        assertEquals("/api/v1/sessions/s1/staged/abc/complete", server.takeRequest().target)
    }

    @Test
    fun `a 499 resumes from the server offset`() = runTest {
        val data = ByteArray(2 * 1024 * 1024) { it.toByte() }
        server.enqueue(MockResponse.Builder().code(201).body("""{"upload_id":"abc","offset":0}""").build())
        server.enqueue(MockResponse.Builder().code(499).body("""{"detail":"dropped","upload_id":"abc","offset":1048576,"resume":"x"}""").build())
        server.enqueue(MockResponse.Builder().body("""{"offset":2097152}""").build())
        server.enqueue(MockResponse.Builder().code(201).body("""{"name":"a.bin","sha256":"x","size":2097152,"mime":"application/octet-stream"}""").build())
        val answer = api.uploadFile("s1", "a.bin", BytesUploadSource(data))
        assertNull(answer.failure)
        server.takeRequest()
        server.takeRequest()
        val resumed = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/staged/abc/chunk?offset=1048576", resumed.target)
        assertArrayEquals(data.copyOfRange(1048576, data.size), requireNotNull(resumed.body).toByteArray())
        server.takeRequest()
    }

    @Test
    fun `a refused chunk cancels the staged upload`() = runTest {
        server.enqueue(MockResponse.Builder().code(201).body("""{"upload_id":"abc","offset":0}""").build())
        server.enqueue(MockResponse.Builder().code(400).body("""{"detail":"bad chunk"}""").build())
        server.enqueue(MockResponse.Builder().body("""{"cancelled":"abc"}""").build())
        val answer = api.uploadFile("s1", "a.bin", BytesUploadSource(byteArrayOf(1)))
        assertEquals(PollFailure.Refused(400, "bad chunk"), answer.failure)
        server.takeRequest()
        server.takeRequest()
        val cancelled = server.takeRequest()
        assertEquals("DELETE", cancelled.method)
        assertEquals("/api/v1/sessions/s1/staged/abc", cancelled.target)
    }

    @Test
    fun `a dropped chunk resumes from the staged list`() = runTest {
        val data = ByteArray(2 * 1024 * 1024) { it.toByte() }
        server.enqueue(MockResponse.Builder().code(201).body("""{"upload_id":"abc","offset":0}""").build())
        server.enqueue(MockResponse.Builder().body("""{"offset":1048576}""").onResponseBody(SocketEffect.CloseSocket()).build())
        server.enqueue(MockResponse.Builder().body("""{"staged":[{"upload_id":"abc","name":"a.bin","created":0,"updated":0,"size":1048576}]}""").build())
        server.enqueue(MockResponse.Builder().body("""{"offset":2097152}""").build())
        server.enqueue(MockResponse.Builder().code(201).body("""{"name":"a.bin","sha256":"x","size":2097152,"mime":"application/octet-stream"}""").build())
        val answer = api.uploadFile("s1", "a.bin", BytesUploadSource(data))
        assertNull(answer.failure)
        server.takeRequest()
        server.takeRequest()
        assertEquals("/api/v1/sessions/s1/staged", server.takeRequest().target)
        val resumed = server.takeRequest()
        assertEquals("/api/v1/sessions/s1/staged/abc/chunk?offset=1048576", resumed.target)
        assertArrayEquals(data.copyOfRange(1048576, data.size), requireNotNull(resumed.body).toByteArray())
        server.takeRequest()
    }

    @Test
    fun `a chunk that never advances gives up instead of looping`() = runTest {
        server.enqueue(MockResponse.Builder().code(201).body("""{"upload_id":"abc","offset":0}""").build())
        repeat(5) { server.enqueue(MockResponse.Builder().code(409).body("""{"offset":0}""").build()) }
        server.enqueue(MockResponse.Builder().body("""{"cancelled":"abc"}""").build())
        val answer = api.uploadFile("s1", "a.bin", BytesUploadSource(byteArrayOf(1)))
        assertTrue(answer.failure is PollFailure.Unreachable)
        assertEquals(7, server.requestCount)
        repeat(6) { server.takeRequest() }
        assertEquals("DELETE", server.takeRequest().method)
    }

    @Test
    fun `a complete whose response is lost is retried and lands`() = runTest {
        server.enqueue(MockResponse.Builder().code(201).body("""{"upload_id":"abc","offset":0}""").build())
        server.enqueue(MockResponse.Builder().body("""{"offset":1}""").build())
        server.enqueue(MockResponse.Builder().code(201).body("""{"name":"a.bin","sha256":"x","size":1,"mime":"application/octet-stream"}""").onResponseBody(SocketEffect.CloseSocket()).build())
        server.enqueue(MockResponse.Builder().code(201).body("""{"name":"a.bin","sha256":"x","size":1,"mime":"application/octet-stream"}""").build())
        val answer = api.uploadFile("s1", "a.bin", BytesUploadSource(byteArrayOf(1)))
        assertNull(answer.failure)
        assertEquals("a.bin", requireNotNull(answer.body).name)
        assertEquals(4, server.requestCount)
        repeat(3) { server.takeRequest() }
        assertEquals("/api/v1/sessions/s1/staged/abc/complete", server.takeRequest().target)
    }

    @Test
    fun `a complete retried after a lost response answers 404 when the first delivered`() = runTest {
        server.enqueue(MockResponse.Builder().code(201).body("""{"upload_id":"abc","offset":0}""").build())
        server.enqueue(MockResponse.Builder().body("""{"offset":1}""").build())
        server.enqueue(MockResponse.Builder().code(201).body("""{"name":"a.bin","sha256":"x","size":1,"mime":"application/octet-stream"}""").onResponseBody(SocketEffect.CloseSocket()).build())
        server.enqueue(MockResponse.Builder().code(404).body("""{"detail":"no such staged upload"}""").build())
        val answer = api.uploadFile("s1", "a.bin", BytesUploadSource(byteArrayOf(1)))
        // Delivered by the first complete; only its body was lost.
        assertNull(answer.body)
        assertNull(answer.failure)
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `a complete whose answers are all lost is delivered when the part is gone`() = runTest {
        server.enqueue(MockResponse.Builder().code(201).body("""{"upload_id":"abc","offset":0}""").build())
        server.enqueue(MockResponse.Builder().body("""{"offset":1}""").build())
        server.enqueue(MockResponse.Builder().code(201).body("""{"name":"a.bin","sha256":"x","size":1,"mime":"application/octet-stream"}""").onResponseBody(SocketEffect.CloseSocket()).build())
        server.enqueue(MockResponse.Builder().code(201).body("""{"name":"a.bin","sha256":"x","size":1,"mime":"application/octet-stream"}""").onResponseBody(SocketEffect.CloseSocket()).build())
        server.enqueue(MockResponse.Builder().body("""{"staged":[]}""").build())
        val answer = api.uploadFile("s1", "a.bin", BytesUploadSource(byteArrayOf(1)))
        assertNull(answer.body)
        assertNull(answer.failure)
        assertEquals(5, server.requestCount)
    }

    @Test
    fun `a complete whose answers are all lost still fails when the part is staged`() = runTest {
        server.enqueue(MockResponse.Builder().code(201).body("""{"upload_id":"abc","offset":0}""").build())
        server.enqueue(MockResponse.Builder().body("""{"offset":1}""").build())
        server.enqueue(MockResponse.Builder().code(201).body("""{"name":"a.bin","sha256":"x","size":1,"mime":"application/octet-stream"}""").onResponseBody(SocketEffect.CloseSocket()).build())
        server.enqueue(MockResponse.Builder().code(201).body("""{"name":"a.bin","sha256":"x","size":1,"mime":"application/octet-stream"}""").onResponseBody(SocketEffect.CloseSocket()).build())
        server.enqueue(MockResponse.Builder().body("""{"staged":[{"upload_id":"abc","name":"a.bin","created":0,"updated":0,"size":1}]}""").build())
        server.enqueue(MockResponse.Builder().body("""{"cancelled":"abc"}""").build())
        val answer = api.uploadFile("s1", "a.bin", BytesUploadSource(byteArrayOf(1)))
        assertTrue(answer.failure is PollFailure.Unreachable)
        assertEquals(6, server.requestCount)
        repeat(5) { server.takeRequest() }
        assertEquals("DELETE", server.takeRequest().method)
    }

    @Test
    fun `the source stream stays open across chunks`() = runTest {
        val inner = BytesUploadSource(ByteArray(2 * 1024 * 1024 + 512) { (it % 251).toByte() })
        var opens = 0
        val counting = object : UploadSource {
            override val size: Long get() = inner.size
            override suspend fun openAt(offset: Long): InputStream { opens++; return inner.openAt(offset) }
        }
        server.enqueue(MockResponse.Builder().code(201).body("""{"upload_id":"abc","offset":0}""").build())
        server.enqueue(MockResponse.Builder().body("""{"offset":1048576}""").build())
        server.enqueue(MockResponse.Builder().body("""{"offset":2097152}""").build())
        server.enqueue(MockResponse.Builder().body("""{"offset":2097664}""").build())
        server.enqueue(MockResponse.Builder().code(201).body("""{"name":"a.bin","sha256":"x","size":2097664,"mime":"application/octet-stream"}""").build())
        assertNull(api.uploadFile("s1", "a.bin", counting).failure)
        assertEquals(1, opens)
    }

    @Test
    fun `a bytes source refuses an offset past its end`() = runTest {
        assertTrue(runCatching { BytesUploadSource(byteArrayOf(1, 2)).openAt(3) }.exceptionOrNull() is IllegalArgumentException)
    }

    // The catalog is the session's own config version's, held per session: a 304 leaves it standing.
    @Test
    fun `the session's model catalog revalidates, and a 304 leaves it standing`() = runTest {
        server.enqueue(
            MockResponse.Builder().addHeader("ETag", "\"models-7\"").body(
                """{"version":"v7","default":{"provider":"anthropic","id":"claude-sonnet-4-6","name":"Sonnet","input":["text"],"contextWindow":200000,"maxTokens":32000},"models":[{"provider":"anthropic","id":"claude-sonnet-4-6","name":"Sonnet","input":["text"],"contextWindow":200000,"maxTokens":32000},{"provider":"openai","id":"gpt-5","name":"GPT-5","input":["text","image"],"contextWindow":400000,"maxTokens":128000}]} """.trim(),
            ).build(),
        )
        server.enqueue(MockResponse.Builder().code(304).build())

        val first = api.models("s1")
        val second = api.models("s1")

        assertEquals("/api/v1/sessions/s1/models", server.takeRequest().target)
        assertEquals("\"models-7\"", server.takeRequest().headers["If-None-Match"])
        assertNull(second.failure)
        assertEquals(first.body, second.body)
        assertEquals("v7", requireNotNull(first.body).version)
        assertEquals(listOf("claude-sonnet-4-6", "gpt-5"), requireNotNull(first.body).models.map { it.id })
    }

    @Test
    fun `switching posts provider and modelId and the answer carries the new model`() = runTest {
        server.enqueue(
            MockResponse.Builder().body("""{"model":{"provider":"openai","modelId":"gpt-5","name":"GPT-5"}} """).build(),
        )

        val switched = api.switchModel("s1", "openai", "gpt-5")

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/sessions/s1/model", request.target)
        assertEquals("""{"provider":"openai","modelId":"gpt-5"}""", requireNotNull(request.body).utf8())
        val model = requireNotNull(switched.body).model
        assertEquals("openai", model.provider)
        assertEquals("gpt-5", model.modelId)
        assertEquals("GPT-5", model.name)
    }

    @Test
    fun `renaming posts the name and the answer carries the settled display name`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"display_name":"tidy the migrate script","named":true}""").build())

        val renamed = api.rename("s1", "tidy the migrate script")

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/sessions/s1/name", request.target)
        assertEquals("""{"name":"tidy the migrate script"}""", requireNotNull(request.body).utf8())
        assertEquals("tidy the migrate script", requireNotNull(renamed.body).displayName)
        assertTrue(requireNotNull(renamed.body).named)
    }

    @Test
    fun `pinning posts the stable flag and answers only Ok`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"ok":true}""").build())

        assertTrue(requireNotNull(api.setStable("s1", false).body).ok)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/sessions/s1/stable", request.target)
        assertEquals("""{"stable":false}""", requireNotNull(request.body).utf8())
    }

    @Test
    fun `capabilities decode the picker, fresh every time`() = runTest {
        server.enqueue(MockResponse.Builder().body(fixture("capabilities")).build())
        server.enqueue(MockResponse.Builder().body(fixture("capabilities")).build())

        val caps = requireNotNull(api.capabilities().body)
        requireNotNull(api.capabilities().body)
        assertEquals("read", caps.defaultPreset)
        assertEquals(listOf("REVIEW.md", "WIDE.md"), caps.prompts)
        val web = caps.groups.flatMap { it.capabilities }.first { it.id == "web" }
        assertEquals(listOf("shell"), web.requires)
        assertEquals(listOf("builtin:mcp"), web.extensions)
        assertTrue(web.browser)
        assertEquals(2, caps.presets.size)
        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals("/api/v1/capabilities", first.target)
        assertEquals("/api/v1/capabilities", second.target)
        assertNull(first.headers["If-None-Match"])
        assertNull(second.headers["If-None-Match"])
    }

    @Test
    fun `a create sends only what was chosen, never a null or a default`() = runTest {
        server.enqueue(
            MockResponse.Builder().body(
                """{"session_id":"s1","slot":"slot1","session_file":null,"config_version":"v7","capabilities":{"capabilities":["read"],"tools":null,"prompt":"REVIEW.md","browser":false,"lib":false,"preset":"read","catalogue_sha":"abc"},"browser":false}""",
            ).build(),
        )

        val created = api.createSession(StartBody(preset = "read"))

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/sessions", request.target)
        assertEquals("""{"preset":"read"}""", requireNotNull(request.body).utf8())
        assertEquals("s1", requireNotNull(created.body).sessionId)
    }

    @Test
    fun `a preset save omits doc and tools and sends the prompt only when given`() = runTest {
        val saved = """{"id":"mine","title":"Mine","doc":"Mine","tools":null,"capabilities":["shell"],"prompt":null,"origin":"human","sha":"x2"}"""
        server.enqueue(MockResponse.Builder().body(saved).build())
        server.enqueue(MockResponse.Builder().body(saved).build())

        api.savePreset(PresetBody(id = "mine", title = "Mine", capabilities = listOf("shell")))
        api.savePreset(PresetBody(id = "mine", title = "Mine", capabilities = listOf("shell"), prompt = "REVIEW.md"))

        assertEquals(
            """{"id":"mine","title":"Mine","capabilities":["shell"]}""",
            requireNotNull(server.takeRequest().body).utf8(),
        )
        assertEquals(
            """{"id":"mine","title":"Mine","capabilities":["shell"],"prompt":"REVIEW.md"}""",
            requireNotNull(server.takeRequest().body).utf8(),
        )
    }

    @Test
    fun `a preset delete addresses the id and reads the answer back`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"deleted":"mine"}""").build())

        assertEquals("mine", requireNotNull(api.deletePreset("mine").body).deleted)

        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/presets/mine", request.target)
    }

    @Test
    fun `a session's launched-with set decodes`() = runTest {
        server.enqueue(
            MockResponse.Builder().body(
                """{"session_id":"s1","preset":"read","sha":"x1","catalogue_sha":"abc","capabilities":[{"id":"read","title":"Read","group":"reach","doc":"Read files."}],"tools":{"mode":"allowlist","declared":["read"],"granted_but_not_declared":[]},"extensions":[],"skills":[],"prompt":"REVIEW.md","env":[],"browser":false,"lib":true,"mcp":true,"missing_extensions":[],"argv":null}""",
            ).build(),
        )

        val launched = requireNotNull(api.sessionCapabilities("s1").body)
        assertEquals("read", launched.preset)
        assertEquals(listOf("read"), launched.capabilities.map { it.id })
        assertEquals("allowlist", launched.tools.mode.value)
        assertTrue(launched.lib)

        assertEquals("/api/v1/sessions/s1/capabilities", server.takeRequest().target)
    }

    @Test
    fun `learnings filter by status and carry the installed ledgers unfiltered`() = runTest {
        server.enqueue(MockResponse.Builder().body(fixture("learnings")).build())

        val answer = requireNotNull(api.learnings(Learning.Status.pending).body)

        assertEquals("/api/v1/learnings?status=pending", server.takeRequest().target)
        assertEquals(2, answer.learnings.size)
        assertEquals(listOf("a1b2c3d4e5f6"), answer.installed["jobs.example.com"]?.map { it.id })
        assertEquals(1, answer.counts.pending)
        assertEquals(1, answer.counts.accepted)
    }

    @Test
    fun `learnings revalidate per status, each filter holding its own validator`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"pending-7\"").body(fixture("learnings")).build())
        server.enqueue(MockResponse.Builder().code(304).build())
        server.enqueue(MockResponse.Builder().body(fixture("learnings")).build())

        val first = api.learnings(Learning.Status.pending)
        val second = api.learnings(Learning.Status.pending)
        val other = api.learnings(Learning.Status.accepted)

        assertNull(server.takeRequest().headers["If-None-Match"])
        assertEquals("\"pending-7\"", server.takeRequest().headers["If-None-Match"])
        assertEquals(first.body, second.body)
        // A different filter has no validator yet, so it asks unconditionally.
        val otherRequest = server.takeRequest()
        assertNull(otherRequest.headers["If-None-Match"])
        assertEquals("/api/v1/learnings?status=accepted", otherRequest.target)
        assertNotNull(other.body)
    }

    @Test
    fun `the unfiltered listing revalidates too, under its own Held`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"all-7\"").body(fixture("learnings")).build())
        server.enqueue(MockResponse.Builder().code(304).build())

        val first = api.learnings()
        val second = api.learnings()

        assertEquals("/api/v1/learnings", server.takeRequest().target)
        assertEquals("\"all-7\"", server.takeRequest().headers["If-None-Match"])
        assertEquals(first.body, second.body)
    }

    @Test
    fun `accepting sends the ids and one retargeting host, a blank host goes as none`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"accepted":["a1b2c3d4e5f6"],"counts":{"pending":0,"accepted":1,"rejected":0}} """).build())
        server.enqueue(MockResponse.Builder().body("""{"accepted":["a1b2c3d4e5f6"],"counts":{"pending":0,"accepted":1,"rejected":0}} """).build())

        val moved = requireNotNull(api.acceptLearnings(listOf("a1b2c3d4e5f6"), "boards.example.com").body)
        assertEquals(listOf("a1b2c3d4e5f6"), moved.accepted)
        val retargeted = server.takeRequest()
        assertEquals("/api/v1/learnings/accept", retargeted.target)
        assertEquals("""{"ids":["a1b2c3d4e5f6"],"host":"boards.example.com"}""", retargeted.body?.utf8())

        api.acceptLearnings(listOf("a1b2c3d4e5f6"), "  ")
        assertEquals("""{"ids":["a1b2c3d4e5f6"]}""", server.takeRequest().body?.utf8())
    }

    @Test
    fun `reject and restore answer with the rows that moved`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"rejected":["a1b2c3d4e5f6"],"counts":{"pending":0,"accepted":0,"rejected":1}} """).build())
        server.enqueue(MockResponse.Builder().body("""{"pending":["a1b2c3d4e5f6"],"counts":{"pending":1,"accepted":0,"rejected":0}} """).build())

        val refused = requireNotNull(api.rejectLearnings(listOf("a1b2c3d4e5f6")).body)
        assertEquals(listOf("a1b2c3d4e5f6"), refused.rejected)
        assertEquals("/api/v1/learnings/reject", server.takeRequest().target)

        val restored = requireNotNull(api.restoreLearnings(listOf("a1b2c3d4e5f6")).body)
        assertEquals(listOf("a1b2c3d4e5f6"), restored.pending)
        assertEquals("/api/v1/learnings/restore", server.takeRequest().target)
    }

    @Test
    fun `pruning an installed fact deletes by host and id`() = runTest {
        server.enqueue(
            MockResponse.Builder().body("""{"path":"lib/jobs/apply/learnings/jobs.example.com.jsonl","entries":0,"wrote":true,"freed":1,"pruned":1,"answered":true} """).build(),
        )

        val pruned = requireNotNull(api.pruneInstalled("jobs.example.com", "a1b2c3d4e5f6").body)

        assertEquals(1, pruned.pruned)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/learnings/installed/jobs.example.com/a1b2c3d4e5f6", request.target)
    }

    @Test
    fun `browser status decodes, fresh every time`() = runTest {
        server.enqueue(MockResponse.Builder().body(browserStatus).build())
        server.enqueue(MockResponse.Builder().body(browserStatus).build())

        val status = requireNotNull(api.browserStatus("s1").body)
        requireNotNull(api.browserStatus("s1").body)
        assertTrue(status.up)
        assertTrue(status.cdp.answering)
        assertEquals(1440, status.window?.width)
        assertEquals(900, status.screen?.height)
        assertFalse(status.watching)
        assertNull(status.subject)
        assertNull(server.takeRequest().headers["If-None-Match"])
        assertEquals("/api/v1/sessions/s1/browser", server.takeRequest().target)
    }

    @Test
    fun `browser resize posts a size and a fill, reading the answer back`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"width":800,"height":600,"windowState":"normal","screen":{"width":1440,"height":900},"restarted":false}""").build())
        server.enqueue(MockResponse.Builder().body("""{"width":1440,"height":900,"windowState":"maximized","screen":{"width":1440,"height":900},"restarted":false}""").build())

        val resized = requireNotNull(api.browserResize("s1", BrowserResizeBody(800, 600)).body)
        assertEquals(800, resized.width)
        assertFalse(resized.restarted)
        val filled = requireNotNull(api.browserResize("s1", BrowserResizeBody(maximized = true)).body)
        assertEquals("maximized", filled.windowState)

        val sizeRequest = server.takeRequest()
        assertEquals("POST", sizeRequest.method)
        assertEquals("/api/v1/sessions/s1/browser/resize", sizeRequest.target)
        assertEquals("""{"width":800,"height":600}""", requireNotNull(sizeRequest.body).utf8())
        assertEquals("""{"maximized":true}""", requireNotNull(server.takeRequest().body).utf8())
    }

    @Test
    fun `browser watch sends the ask and reads the answer back`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"watching":true,"subject":{"targetId":"t1","url":"https://example.test","title":"Example"}} """).build())
        server.enqueue(MockResponse.Builder().body("""{"watching":false,"subject":null} """).build())

        val answer = requireNotNull(api.browserWatch("s1", true).body)
        assertTrue(answer.watching)
        assertEquals("t1", answer.subject?.targetId)
        assertFalse(requireNotNull(api.browserWatch("s1", false).body).watching)

        val onRequest = server.takeRequest()
        assertEquals("POST", onRequest.method)
        assertEquals("/api/v1/sessions/s1/browser/watch", onRequest.target)
        // `on` defaults to true server-side, so an on ask omits it; an off ask must say so.
        assertEquals("{}", requireNotNull(onRequest.body).utf8())
        assertEquals("""{"on":false}""", requireNotNull(server.takeRequest().body).utf8())
    }

    @Test
    fun `a browser frame returns its bytes by seq`() = runTest {
        val bytes = byteArrayOf(1, 2, 3, 4)
        server.enqueue(MockResponse.Builder().body(okio.Buffer().write(bytes)).build())

        assertArrayEquals(bytes, requireNotNull(api.browserFrame("s1", 7).body))
        assertEquals("/api/v1/sessions/s1/browser/frame/7", server.takeRequest().target)
    }

    @Test
    fun `the viewer socket rides the ws scheme of the base on the browser route`() {
        assertEquals("ws://localhost:${server.port}/api/v1/sessions/s1/browser/ws", api.browserWsUrl("s1"))
    }

    @Test
    fun `browser ensure posts no body and reads the start back`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"started":true,"already":false}""").build())

        val answer = requireNotNull(api.browserEnsure("s1").body)
        assertTrue(answer.started)
        assertFalse(answer.already)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/sessions/s1/browser", request.target)
        assertEquals("", requireNotNull(request.body).utf8())
    }

    @Test
    fun `browser stop posts to the stop route`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"stopped":2}""").build())

        assertEquals(2, requireNotNull(api.browserStop("s1").body).stopped)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/sessions/s1/browser/stop", request.target)
        assertEquals("", requireNotNull(request.body).utf8())
    }

    @Test
    fun `browser wipe posts to the wipe route`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"wiped":true,"files":10,"bytes":1024,"path":"/profile","stopped":1}""").build())

        val answer = requireNotNull(api.browserWipe("s1").body)
        assertTrue(answer.wiped)
        assertEquals(10, answer.files)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/sessions/s1/browser/wipe", request.target)
        assertEquals("", requireNotNull(request.body).utf8())
    }

    @Test
    fun `clearing a handoff omits the note`() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"handoff":null}""").build())

        assertNull(requireNotNull(api.browserClearHandoff("s1").body).handoff)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/sessions/s1/browser/handoff", request.target)
        // A null note is the default, so it is omitted: the server reads a missing note as null and clears.
        assertEquals("{}", requireNotNull(request.body).utf8())
    }

    @Test
    fun `a rolled-over frame is a 404, not a crash`() = runTest {
        server.enqueue(MockResponse.Builder().code(404).body("""{"detail":"frame gone"}""").build())

        val answer = api.browserFrame("s1", 3)
        assertNull(answer.body)
        assertEquals(PollFailure.Refused(404, "frame gone"), answer.failure)
    }

    private companion object {
        val browserStatus = """{"session_id":"s1","wanted":true,"up":true,"slot":"slot1","display":1,"cdp_port":9222,"vnc_port":5901,"cdp_url":"http://127.0.0.1:9222","cdp":{"answering":true,"browser":"chrome"},"window":{"width":1440,"height":900,"windowState":"normal"},"screen":{"width":1440,"height":900},"vnc_port_open":true,"xvfb_socket":true,"processes":3,"profile":{"path":"/profile","exists":true,"files":10,"bytes":1024,"age_days":1.5,"durable":true},"golden":{"path":"/golden","exists":false,"entries":0,"mode":null,"owner":null},"log":"","handoff":null,"watching":false,"subject":null,"problems":[]} """

        /** Not the feed's silence budget: nothing here waits on one, so the read timeout never fires. */
        const val NEVER_SILENT_MILLIS = 3_600_000L
    }
}
