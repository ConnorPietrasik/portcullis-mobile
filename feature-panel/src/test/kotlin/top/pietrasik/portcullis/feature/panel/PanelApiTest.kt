package top.pietrasik.portcullis.feature.panel

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.junit5.StartStop
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.ApiClient
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.PollFailure
import top.pietrasik.portcullis.core.network.isSessionGone
import top.pietrasik.portcullis.feature.panel.models.GenActiveJob
import top.pietrasik.portcullis.feature.panel.models.GenAutotag
import top.pietrasik.portcullis.feature.panel.models.GenBatchResult
import top.pietrasik.portcullis.feature.panel.models.GenJob
import top.pietrasik.portcullis.feature.panel.models.GenJobBody
import top.pietrasik.portcullis.feature.panel.models.GenJobCard
import top.pietrasik.portcullis.feature.panel.models.GenSlot
import top.pietrasik.portcullis.feature.panel.models.GenSweepBody
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.ByteArrayOutputStream
import java.math.BigDecimal

private const val Chunk = 8192

/** The panel's endpoints against the payloads it actually answers with. */
class PanelApiTest {

    // The extension starts whatever this holds; it never constructs one.
    @StartStop
    private val server = MockWebServer()

    private lateinit var api: PanelApi

    @BeforeEach
    fun setUp() {
        api = PanelApi(ApiClient(OkHttpClient.Builder().build()), server.url("/api/"))
    }

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/panel/$name.json")).readBytes().decodeToString()

    private fun serve(name: String) {
        server.enqueue(MockResponse.Builder().body(fixture(name)).build())
    }

    private fun answer(json: String, code: Int = 200, etag: String? = null) {
        server.enqueue(
            MockResponse.Builder().code(code).apply { etag?.let { addHeader("ETag", it) } }.body(json).build(),
        )
    }

    /** Asserts what one mutation put on the wire: the method, the route and the encoded body. */
    private suspend fun posts(target: String, body: String?, call: suspend () -> Poll<*>) {
        call()
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals(target, request.target)
        assertEquals(body, request.body?.utf8())
    }

    @Test
    fun `a poll opens on the body it kept`() = runTest {
        serve("metrics")
        val first = api.metrics().first().body

        val second = api.metrics().first().body

        assertNotNull(second)
        assertEquals(first, second)
    }

    @Test
    fun `gen lands on its endpoint and decodes`() = runTest {
        serve("gen")

        val overview = api.gen().first().body

        assertEquals("/api/gen", server.takeRequest().target)
        assertEquals(3, overview?.slots?.size)
        // A slot's models are an object of name to class on the wire, which the generator
        // collapses to its value type unless the repair retypes it — and a field that
        // decodes to nothing takes the whole overview with it.
        assertEquals(listOf("Krea2", "Moss", "NoctQ-V4"), overview?.slots?.first()?.models?.keys?.sorted())
        assertEquals(GenSlot.Models.image, overview?.slots?.first()?.models?.get("NoctQ-V4"))
        // The spec lets a model's kind be null, and one null on the wire must not throw.
        assertNull(overview?.slots?.get(2)?.models?.get("Krea2"))
        assertEquals(1, overview?.counts?.failed)
    }

    @Test
    fun `gen sends the etag of the body already on screen`() = runTest {
        answer(fixture("gen"), etag = "\"gen-1\"")
        answer("", code = 304)

        val ticks = api.gen(60_000).take(2).toList()

        assertNull(server.takeRequest().headers["If-None-Match"])
        assertEquals("\"gen-1\"", server.takeRequest().headers["If-None-Match"])
        // The 304 carries no body, so the one on screen stands and nothing is marked stale by it.
        assertEquals(ticks.first().body, ticks.last().body)
        assertNull(ticks.last().failure)
    }

    @Test
    fun `gen opens on the body it kept and asks with the etag it kept`() = runTest {
        answer(fixture("gen"), etag = "\"gen-1\"")
        answer("", code = 304)
        answer("", code = 304)

        api.gen().take(2).toList()
        val second = api.gen().take(2).toList()

        assertNotNull(second.first().body)
        assertEquals(second.first().body, second.last().body)
        server.takeRequest() // the first visit's first tick
        server.takeRequest() // the first visit's revalidation
        assertEquals("\"gen-1\"", server.takeRequest().headers["If-None-Match"]) // the second visit's
    }

    @Test
    fun `the job list lands on its route with the filter and a page`() = runTest {
        serve("gen-jobs")

        val page = api.genJobs(GenFilter.Failed, 0).first().body

        assertEquals("/api/gen/jobs?limit=${PanelApi.JOB_PAGE}&filter=failed", server.takeRequest().target)
        assertEquals(3, page?.jobs?.size)
    }

    // A window is part of the question, so it goes out on the wire and names its own entry beside
    // the filter's. No window sends nothing at all rather than a zero the route would read as an
    // instant.
    @Test
    fun `a recency window goes on the wire and keys its own entry`() = runTest {
        answer(fixture("gen-jobs"), etag = "\"day\"")
        answer(fixture("gen-jobs"), etag = "\"all\"")
        answer("", code = 304)

        api.genJobs(GenFilter.All, 1_764_913_600).first()
        api.genJobs(GenFilter.All, 0).first()
        val revisited = api.genJobs(GenFilter.All, 1_764_913_600).take(2).toList()

        assertEquals("/api/gen/jobs?limit=${PanelApi.JOB_PAGE}&filter=all&since=1764913600",
            server.takeRequest().target)
        assertEquals("/api/gen/jobs?limit=${PanelApi.JOB_PAGE}&filter=all", server.takeRequest().target)
        assertEquals("\"day\"", server.takeRequest().headers["If-None-Match"])
        assertEquals(revisited.first().body, revisited.last().body)
        assertNull(revisited.last().failure)
    }

    // A page of the walk is part of the question too: the newest page keeps its own entry, so
    // stepping back up onto it revalidates rather than downloading it a second time. No page but the
    // newest sends nothing at all, which is what the route reads as the start of the history.
    @Test
    fun `a page of the walk goes on the wire and keys its own entry`() = runTest {
        answer(fixture("gen-jobs"), etag = "\"newest\"")
        answer(fixture("gen-jobs"), etag = "\"older\"")
        answer("", code = 304)

        api.genJobs(GenFilter.All, 0).first()
        api.genJobs(GenFilter.All, 0, cursor = 121).first()
        val revisited = api.genJobs(GenFilter.All, 0).take(2).toList()

        assertEquals("/api/gen/jobs?limit=${PanelApi.JOB_PAGE}&filter=all", server.takeRequest().target)
        assertEquals("/api/gen/jobs?limit=${PanelApi.JOB_PAGE}&filter=all&cursor=121", server.takeRequest().target)
        assertEquals("\"newest\"", server.takeRequest().headers["If-None-Match"])
        assertEquals(revisited.first().body, revisited.last().body)
        assertNull(revisited.last().failure)
    }

    // The query language's own characters are the ones a query string cannot carry raw, and a search
    // that arrives mangled is a 400 naming the position rather than a page of the wrong pictures.
    @Test
    fun `a search goes on the wire escaped`() = runTest {
        serve("gen-jobs")

        api.genJobs(GenFilter.All, 0, q = "\"a red fox\" | cat -night").first()

        assertEquals(
            "/api/gen/jobs?limit=${PanelApi.JOB_PAGE}&filter=all&q=%22a%20red%20fox%22%20%7C%20cat%20-night",
            server.takeRequest().target,
        )
    }

    // The card projection is what the route answers with: no params, no progress, and the
    // enhanced rewrites gone.
    @Test
    fun `a job card decodes without the fields the page does not carry`() = runTest {
        serve("gen-jobs")

        val cards = api.genJobs(GenFilter.All, 0).first().body!!.jobs

        assertNull(cards.first().params)
        assertNull(cards.first().enhancedPrompt)
        // The card carries no progress, so a render's ticks leave the page's etag standing — which
        // is what makes the overview the gallery's only source of the percentage.
        assertNull(cards.first().progress)
        assertEquals(GenJobCard.State.running, cards[0].state)
        assertEquals(GenJobCard.Kind.image, cards[0].kind)
        assertEquals("gentp1a", cards[0].slot)
        assertEquals("blurry, extra fingers", cards[1].negativePrompt)
        assertEquals(2097152, cards[2].artifact?.propertySize)
        assertEquals("/gen/job-000121-thumb.webp", cards[2].artifact?.thumb)
        // A finished job's state is the one the card colours, and the reason is the server's.
        assertEquals(GenJobCard.State.failed, cards[1].state)
        assertEquals("radiance refused the size", cards[1].error)
    }

    // A record names its files from the root while the API hangs off /api/, so a thumb resolved
    // against the base's path would ask for /api/gen/… and 404 every picture in the gallery.
    @Test
    fun `a stored file resolves on the panel's host and not under the api`() {
        val panel = PanelApi(ApiClient(OkHttpClient.Builder().build()), "https://panel.test/api/".toHttpUrl())

        assertEquals("https://panel.test/gen/job-7-thumb.webp", panel.mediaUrl("/gen/job-7-thumb.webp"))
    }

    // The other half of the same decision: the in-flight record is full, so the percentage the
    // cards draw is here and nowhere on the page.
    @Test
    fun `the in-flight set carries the percentage the card does not`() = runTest {
        serve("gen")

        val inFlight = api.gen().first().body!!.active.single()

        assertEquals(GenActiveJob.State.running, inFlight.state)
        assertEquals(BigDecimal("62.5"), inFlight.progress)
        assertEquals("job-000123", inFlight.id)
        // The estimate is derived and rides these rows only, so an image — nothing to stand a rate
        // on — answers with none rather than a zero.
        assertNull(inFlight.etaS)
    }

    // The two revalidating routes share the held map, and a filter is a different question from the
    // one beside it — so one filter's etag must not go out for another's.
    @Test
    fun `each filter keeps its own etag`() = runTest {
        answer(fixture("gen-jobs"), etag = "\"all\"")
        answer(fixture("gen-jobs"), etag = "\"failed\"")
        answer("", code = 304)

        api.genJobs(GenFilter.All, 0).first()
        api.genJobs(GenFilter.Failed, 0).first()
        val revisited = api.genJobs(GenFilter.All, 0).take(2).toList()

        assertNull(server.takeRequest().headers["If-None-Match"])
        assertNull(server.takeRequest().headers["If-None-Match"])
        assertEquals("\"all\"", server.takeRequest().headers["If-None-Match"])
        // The 304 leaves the list it was asked about standing.
        assertEquals(revisited.first().body, revisited.last().body)
        assertNull(revisited.last().failure)
    }

    @Test
    fun `a filter's list opens on the body it kept`() = runTest {
        answer(fixture("gen-jobs"), etag = "\"all\"")
        answer("", code = 304)

        api.genJobs(GenFilter.All, 0).first()
        val kept = api.genJobs(GenFilter.All, 0).first().body

        assertNotNull(kept)
        assertEquals(3, kept?.jobs?.size)
    }

    @Test
    fun `metrics lands on the metrics endpoint and decodes`() = runTest {
        serve("metrics")

        val metrics = api.metrics().first().body

        assertEquals("/api/metrics", server.takeRequest().target)
        assertEquals(48, metrics?.cpu?.cores)
        assertEquals("omnissiah", metrics?.host?.hostname)
        // Seven cards on the box the snapshot came from: a list that decoded to one element
        // would still pass a check on its first entry.
        assertEquals(7, metrics?.gpus?.size)
        assertEquals("k10temp", metrics?.sensors?.single()?.chip)
    }

    @Test
    fun `containers lands on the containers endpoint and decodes`() = runTest {
        serve("containers")

        val containers = api.containers().first().body

        assertEquals("/api/containers", server.takeRequest().target)
        assertTrue(containers!!.containers.isNotEmpty())
    }

    @Test
    fun `procs lands on the procs endpoint and decodes`() = runTest {
        serve("procs")

        val procs = api.procs().first().body

        assertEquals("/api/procs", server.takeRequest().target)
        assertTrue(procs!!.procs.isNotEmpty())
    }

    // A path with a slash in it must not be resolved against the base's last segment.
    @Test
    fun `the nested update routes keep their shape`() = runTest {
        serve("update")
        serve("update-preview")

        assertEquals("/api/update", api.update().first().body?.let { server.takeRequest().target })
        assertEquals("/api/update/preview", api.updatePreview().first().body?.let { server.takeRequest().target })
    }

    @Test
    fun `a base without a trailing slash keeps its last segment`() = runTest {
        serve("metrics")
        val noSlash = PanelApi(ApiClient(OkHttpClient.Builder().build()), server.url("/api"))

        noSlash.metrics().first()

        assertEquals("/api/metrics", server.takeRequest().target)
    }

    @Test
    fun `llm settings lands on its endpoint and decodes`() = runTest {
        serve("llm-settings")

        val settings = api.llmSettings().first().body

        assertEquals("/api/settings/llm", server.takeRequest().target)
        assertTrue(settings!!.fleet.isNotEmpty())
    }

    @Test
    fun `stack services lands on its endpoint and decodes`() = runTest {
        serve("stack-services")

        val services = api.stackServices().first().body

        assertEquals("/api/stack-services", server.takeRequest().target)
        assertEquals(14, services!!.services.size)
        assertEquals("LLM TP2", services.services.first { it.name == "gpu-tp2" }.display)
    }

    @Test
    fun `a refusal from the edge is a failure, not a crash`() = runTest {
        server.enqueue(MockResponse.Builder().code(401).body("""{"detail":"not authenticated"}""").build())

        val failure = api.metrics().first().failure

        assertEquals(PollFailure.Refused(401, "not authenticated"), failure)
    }

    @Test
    fun `the actions registry decodes, and carries the flag that asks first`() = runTest {
        serve("actions")

        val actions = api.actions().first().body

        assertEquals("/api/actions", server.takeRequest().target)
        assertEquals(23, actions!!.actions.size)
        assertFalse(actions.actions.single { it.name == "start-container" }.confirm)
        assertTrue(actions.actions.single { it.name == "stop-container" }.confirm)
    }

    @Test
    fun `a container verb posts to the container's own route, with no body`() = runTest {
        answer("""{"ok":true}""")

        val ok = api.containerAction("0123456789ab", "restart").body

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/containers/0123456789ab/restart", request.target)
        assertEquals(0L, request.bodySize)
        assertTrue(ok!!.ok)
    }

    @Test
    fun `the generic action posts its arguments to the action's route`() = runTest {
        answer("""{"ok":true,"exit_code":0,"stdout":"","stderr":""}""")

        posts("/api/action/start-service", """{"args":["portfolio"]}""") { api.runAction("start-service", "portfolio") }
    }

    // `gpus` and `note` are dropped when they hold the server's own default, which is the same
    // thing the server would have filled in.
    @Test
    fun `the GPU mutations post to the pool's routes`() = runTest {
        repeat(6) { serve("gpus") }

        posts("/api/gpus/assign", """{"service":"gpu-tp2","gpus":"0,1"}""") { api.gpuAssign("gpu-tp2", "0,1") }
        posts("/api/gpus/assign", """{"service":"gpu-tp2"}""") { api.gpuAssign("gpu-tp2") }
        posts("/api/gpus/start", """{"service":"gpu-tp2"}""") { api.gpuStart("gpu-tp2") }
        posts("/api/gpus/stop", """{"service":"gpu-tp2"}""") { api.gpuStop("gpu-tp2") }
        posts("/api/gpus/autostart", """{"service":"gpu-tp2","enabled":true}""") {
            api.gpuAutostart("gpu-tp2", true)
        }
        posts("/api/gpus/reserve", """{"card":3,"for":"gpu-tp4"}""") { api.gpuReserve(3, "gpu-tp4") }
    }

    @Test
    fun `unreserve posts the card alone`() = runTest {
        serve("gpus")

        posts("/api/gpus/unreserve", """{"card":3}""") { api.gpuUnreserve(3) }
    }

    // A field the body leaves out is untouched, so this is also the proof that a patch carries only
    // the keys it means to change.
    @Test
    fun `the settings PATCH goes to its own route with only what changed`() = runTest {
        answer(fixture("gen-settings-saved"))

        val patch = buildJsonObject { put("purposes", buildJsonObject { put("image", JsonPrimitive("NoctQ-V4")) }) }
        val saved = api.patchGenSettings(patch)

        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/api/gen/settings", request.target)
        assertEquals("""{"purposes":{"image":"NoctQ-V4"}}""", request.body?.utf8())
        assertEquals(14, saved.body?.settings?.gcDays)
    }

    // A null in the body is the merge's way of deleting a key.
    @Test
    fun `a patch deletes a key with a null`() = runTest {
        answer(fixture("gen-settings-saved"))

        api.patchGenSettings(buildJsonObject { put("purposes", buildJsonObject { put("video", JsonNull) }) })

        assertEquals("""{"purposes":{"video":null}}""", server.takeRequest().body?.utf8())
    }

    @Test
    fun `settings the route refuses come back as a 400 with its words`() = runTest {
        answer("""{"detail":"purposes.edit: 'Krea2' refuses /v1/images/edits"}""", code = 400)

        val answer = api.patchGenSettings(buildJsonObject { put("purposes", JsonPrimitive("nope")) })

        assertNull(answer.body)
        assertEquals(PollFailure.Refused(400, "purposes.edit: 'Krea2' refuses /v1/images/edits"), answer.failure)
    }

    // The composer's whole contract in one call: the body it builds, and the record the route makes
    // from it, which is how the screen names what it queued.
    @Test
    fun `the composer posts its body to the jobs route and lands on the record`() = runTest {
        answer(
            """{"id":"job-000124","model":"NoctQ-V4","kind":"image","prompt":"a red fox in fresh snow","enhance":true,"params":{"size":"1344x768","seed":-1},"state":"queued","created_at":1765000000}""",
            code = 201,
        )

        val queued = api.createGenJob(
            GenJobBody(
                model = "NoctQ-V4",
                prompt = "a red fox in fresh snow",
                params = mapOf("size" to JsonPrimitive("1344x768"), "seed" to JsonPrimitive(-1L)),
            ),
        )

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/gen/jobs", request.target)
        assertEquals(
            """{"model":"NoctQ-V4","prompt":"a red fox in fresh snow","params":{"size":"1344x768","seed":-1}}""",
            request.body?.utf8(),
        )
        assertEquals("job-000124", queued.body?.id)
        assertEquals(GenJob.State.queued, queued.body?.state)
    }

    // The sweep's own route, and the shape of its answer: one row per (model, shot) — the server
    // fans out models × shots — where a refused shot is a row inside the 200, not a refusal of the
    // whole call.
    @Test
    fun `the sweep posts to its own route and lands on a row per model and shot`() = runTest {
        answer(
            """{"sweep":"1a2b3c4d","models":["NoctQ-V4","Krea2"],"shots":2,"results":[
               {"model":"NoctQ-V4","ok":true,"job":{"id":"job-124","model":"NoctQ-V4","kind":"image",
                 "prompt":"a red fox in fresh snow","enhance":false,"params":{"size":"1024x1024"},
                 "state":"queued","created_at":1765000000,
                 "sweep":{"id":"1a2b3c4d","models":["NoctQ-V4","Krea2"],"shots":2,"idx":1,"n":4}}},
               {"model":"NoctQ-V4","ok":true,"job":{"id":"job-125","model":"NoctQ-V4","kind":"image",
                 "prompt":"a red fox in fresh snow","enhance":false,"params":{"size":"1024x1024"},
                 "state":"queued","created_at":1765000001,
                 "sweep":{"id":"1a2b3c4d","models":["NoctQ-V4","Krea2"],"shots":2,"idx":2,"n":4}}},
               {"model":"Krea2","ok":false,"error":"'Krea2' reads no pictures"},
               {"model":"Krea2","ok":false,"error":"'Krea2' reads no pictures"}]}""",
            code = 201,
        )

        val swept = api.sweep(
            GenSweepBody(
                prompt = "a red fox in fresh snow",
                params = mapOf("size" to JsonPrimitive("1024x1024")),
                shots = 3,
            ),
        )

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/gen/sweep", request.target)
        // Two samples would be left off the body as the route's own default; three is a departure.
        assertEquals(
            """{"prompt":"a red fox in fresh snow","params":{"size":"1024x1024"},"shots":3}""",
            request.body?.utf8(),
        )
        assertEquals("1a2b3c4d", swept.body?.sweep)
        assertEquals(listOf(true, true, false, false), swept.body?.results?.map { it.ok })
        assertEquals("'Krea2' reads no pictures", swept.body?.results?.last()?.error)
        // The queued rows carry the block that ties them to the rest of the fan-out, one row per shot.
        assertEquals(1, swept.body?.results?.first()?.job?.sweep?.idx)
        assertEquals(2, swept.body?.results?.get(1)?.job?.sweep?.idx)
        assertEquals(4, swept.body?.results?.first()?.job?.sweep?.n)
    }

    // A sweep that queued nothing answers 400 rather than a 201 with no rows in it, so the reason is
    // the call's refusal like any other.
    @Test
    fun `a sweep that queued nothing is a refusal`() = runTest {
        answer("""{"detail":"'Krea2' reads no pictures"}""", code = 400)

        val swept = api.sweep(GenSweepBody(prompt = "p"))

        assertNull(swept.body)
        assertEquals(PollFailure.Refused(400, "'Krea2' reads no pictures"), swept.failure)
    }

    // The three curation batches, each carrying the single id the sheet curates.
    @Test
    fun `the curation batches post to their own routes`() = runTest {
        repeat(4) { answer(fixture("gen-curated")) }

        // Pinning names nothing: `saved` is the route's own default and a field holding its default is
        // left off the body. Unpinning is the departure, so it rides.
        posts("/api/gen/jobs/save", """{"ids":["job-000121"]}""") {
            api.saveGenJobs(listOf("job-000121"), true)
        }
        posts("/api/gen/jobs/save", """{"ids":["job-000121"],"saved":false}""") {
            api.saveGenJobs(listOf("job-000121"), false)
        }
        posts("/api/gen/jobs/tags", """{"ids":["job-000121"],"add":["fox"],"remove":[]}""") {
            api.tagGenJobs(listOf("job-000121"), listOf("fox"), emptyList())
        }
        posts("/api/gen/jobs/autotag", """{"ids":["job-000121"]}""") {
            api.autotagGenJobs(listOf("job-000121"))
        }
    }

    // Each answer carries the mark the record now has, which is what lets the card re-render without
    // a second read of the page.
    @Test
    fun `a curation answer carries the mark the record now has`() = runTest {
        answer(fixture("gen-curated"))
        answer(fixture("gen-curated"))
        answer(fixture("gen-curated"))

        assertTrue(api.saveGenJobs(listOf("job-000121"), true).body!!.results.single().saved!!)
        assertEquals(
            listOf("fox", "snow"),
            api.tagGenJobs(listOf("job-000121"), listOf("fox"), emptyList()).body!!.results.single().tags,
        )
        assertEquals(
            GenAutotag.State.pending,
            api.autotagGenJobs(listOf("job-000121")).body!!.results.single().autotag?.state,
        )
    }

    // A batch answers per id, so a job the route refuses comes back inside a 200 with its own words
    // rather than as a failure of the call.
    @Test
    fun `a job a batch refuses comes back with its own words`() = runTest {
        answer(
            """{"results":[{"id":"job-9","ok":false,"error":"autotag: 'Krea2' is a video model"}]}""",
        )

        val marked = api.autotagGenJobs(listOf("job-9"))

        assertNull(marked.failure)
        val one = marked.body!!.results.single()
        assertFalse(one.ok)
        assertEquals("autotag: 'Krea2' is a video model", one.error)
    }

    // A refusal at create is the server's own words about the frame, and they are worth showing
    // rather than a summary of the status.
    @Test
    fun `a job the route refuses comes back with its words`() = runTest {
        answer("""{"detail":"'Minimax-H3-T2V' is a video model"}""", code = 400)

        val answer = api.createGenJob(GenJobBody(model = "Minimax-H3-T2V", prompt = "p"))

        assertNull(answer.body)
        assertEquals(PollFailure.Refused(400, "'Minimax-H3-T2V' is a video model"), answer.failure)
    }

    // The page is the phone's own choice, so it goes out on the wire and keys its own entry.
    @Test
    fun `the gallery asks for the page the phone chose`() = runTest {
        serve("gen-jobs")

        api.genJobs(GenFilter.All, 0, limit = 100).first()

        assertEquals("/api/gen/jobs?limit=100&filter=all", server.takeRequest().target)
    }

    // The viewer's whole reason to ask by id: the record it carries is the one place the enhanced
    // rewrite exists, and the params the card's projection drops.
    @Test
    fun `a record read by id carries what the card leaves off`() = runTest {
        serve("gen-job")

        val record = api.genJob("job-000121")

        assertEquals("/api/gen/jobs/job-000121", server.takeRequest().target)
        assertEquals("a portrait in low light, rembrandt lighting, 85mm, shallow depth of field",
            record.body?.enhancedPrompt)
        assertEquals("blurry, extra fingers, jpeg artifacts", record.body?.enhancedNegative)
        assertEquals(JsonPrimitive("1344x768"), record.body?.params?.get("size"))
        assertEquals("/gen/job-000121.png", record.body?.artifact?.url)

        // Nothing is held for it: a second read asks the route again, not the cache.
        serve("gen-job")
        api.genJob("job-000121")
        assertEquals("/api/gen/jobs/job-000121", server.takeRequest().target)
    }

    // A record the store has since lost is a 404 rather than a failure of the call, and the viewer
    // says so instead of showing a clipped prompt forever.
    @Test
    fun `a record the store has lost comes back as a 404`() = runTest {
        answer("""{"detail":"no such job"}""", code = 404)

        val record = api.genJob("job-9")

        assertNull(record.body)
        assertEquals(PollFailure.Refused(404, "no such job"), record.failure)
    }

    // The removal answers per id, and the answer says which of the two it was: a cancel leaves the
    // record as history and a deletion takes it.
    @Test
    fun `the removal posts its ids and answers what it did to each`() = runTest {
        answer("""{"results":[{"id":"job-1","ok":true,"action":"deleted"},
                   {"id":"job-2","ok":true,"action":"canceled"}]}""")

        val removed = api.removeGenJobs(listOf("job-1", "job-2"))

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("""{"ids":["job-1","job-2"]}""", request.body?.utf8())
        assertEquals(
            listOf(GenBatchResult.Action.deleted, GenBatchResult.Action.canceled),
            removed.body?.results?.map { it.action },
        )
    }

    // The bytes are the point of the call, and a picture bigger than one read has to arrive whole.
    @Test
    fun `a stored file's bytes arrive whole in the stream the caller opens`() = runTest {
        val picture = ByteArray(3 * Chunk) { it.toByte() }
        server.enqueue(MockResponse.Builder().body(Buffer().write(picture)).build())

        val written = ByteArrayOutputStream()
        val answer = api.downloadGenFile("/gen/job-000121.png", written)

        // The artifact's own path, not the api's: the file is served beside the panel, not under it.
        assertEquals("/gen/job-000121.png", server.takeRequest().target)
        assertNull(answer.failure)
        assertArrayEquals(picture, written.toByteArray())
    }

    // A refusal writes nothing, so a caller cannot be left holding half a file it cannot name.
    @Test
    fun `a refusal on the byte path writes nothing`() = runTest {
        answer("""{"detail":"no such job"}""", code = 404)

        val written = ByteArrayOutputStream()
        val failure = api.downloadGenFile("/gen/job-9.png", written).failure

        assertEquals(PollFailure.Refused(404, "no such job"), failure)
        assertEquals(0, written.size())
    }

    @Test
    fun `a mutation that ran and failed comes back as a 502 carrying panel-do's words`() = runTest {
        answer("""{"detail":"Error: No such container"}""", code = 502)

        val answer = api.containerAction("0123456789ab", "stop")

        assertNull(answer.body)
        assertEquals(PollFailure.Refused(502, "Error: No such container"), answer.failure)
    }

    @Test
    fun `a mutation that outlived its budget is a 504`() = runTest {
        answer("""{"detail":"action timed out"}""", code = 504)

        val answer = api.gpuStart("gpu-tp2")

        assertEquals(PollFailure.Refused(504, "action timed out"), answer.failure)
    }

    // The generic action's route answers 200 for an action that failed, so the reason is in the body
    // and not in the status.
    @Test
    fun `a 200 whose action failed is not a refusal`() = runTest {
        answer("""{"ok":false,"exit_code":65,"stdout":"","stderr":"invalid args: bad arg"}""")

        val answer = api.runAction("start-service", "--nope")

        assertNull(answer.failure)
        assertFalse(answer.body!!.ok)
        assertEquals("invalid args: bad arg", answer.body!!.stderr)
    }

    @Test
    fun `a mutation's 401 is the session the edge dropped`() = runTest {
        answer("""{"detail":"not authenticated"}""", code = 401)

        val failure = api.gpuStop("gpu-tp2").failure

        assertTrue(failure?.isSessionGone == true)
    }
}
