package top.pietrasik.portcullis.feature.panel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.apiJson
import top.pietrasik.portcullis.feature.panel.models.GenJobBody
import top.pietrasik.portcullis.feature.panel.models.GenModelInfo
import top.pietrasik.portcullis.feature.panel.models.GenOverview
import top.pietrasik.portcullis.feature.panel.models.GenPrompt
import top.pietrasik.portcullis.feature.panel.models.GenRowModel
import top.pietrasik.portcullis.feature.panel.models.GenSlot
import top.pietrasik.portcullis.feature.panel.models.GenSweepBody
import top.pietrasik.portcullis.feature.panel.models.GenSweepResults
import kotlinx.serialization.json.JsonPrimitive

/**
 * What the composer would queue, against the overview the route answers with.
 *
 * The pricing is the part worth pinning: it is the routing check create runs, so a frame the phone
 * has already worked out is unwinnable should not cost a slot start to learn that.
 */
class GenComposeTest {

    private val view: GenOverview = fixture("gen.json").let { apiJson.decodeFromString(GenOverview.serializer(), it) }

    // ─────────────────────────── the model ───────────────────────────

    @Test
    fun `an untouched form queues the operator's image purpose`() {
        assertEquals("NoctQ-V4", resolveModel(view, ""))
        assertEquals("Krea2", resolveModel(view, "Krea2"))
    }

    // Purposes are the operator's routing, not a model to queue on: pricing reads a named model.
    @Test
    fun `a pick no slot hosts falls back rather than naming a model the fleet dropped`() {
        assertEquals("NoctQ-V4", resolveModel(view, "Krea-Old"))
        // Nothing configured, so the first image model; nothing hosted, so nothing to queue on.
        assertEquals("Krea2", resolveModel(view.copy(purposes = emptyMap()), ""))
        val videoOnly = view.copy(
            models = view.models.filterValues { it.kind == GenModelInfo.Kind.video },
            purposes = emptyMap(),
        )
        assertEquals("Minimax-H3-T2V", resolveModel(videoOnly, ""))
        assertNull(resolveModel(view.copy(models = emptyMap(), purposes = emptyMap()), ""))
    }

    // ─────────────────────────── the body ───────────────────────────

    @Test
    fun `a blank prompt queues nothing`() {
        assertNull(bodyFor(view, Draft()))
        assertNull(bodyFor(view, Draft(prompt = "   ")))
    }

    // Everything the form leaves out is left off the body: no pictures, no mask, no conditioning
    // mode, and no negative for a model the settings do not offer one to.
    @Test
    fun `an untouched form sends the opening frame and nothing else`() {
        assertEquals(
            """{"model":"NoctQ-V4","prompt":"a red fox in fresh snow","params":{"size":"1024x1024","seed":-1}}""",
            wire(bodyFor(view, Draft(prompt = "a red fox in fresh snow"))),
        )
    }

    @Test
    fun `the negative rides only where the model is offered one`() {
        val offered = Draft(model = "Krea2", prompt = "p", negative = " blurry ")

        assertEquals("blurry", bodyFor(view, offered)?.negativePrompt)
        assertNull(bodyFor(view, offered.copy(negative = "  "))?.negativePrompt)
        // The fixture hides the negative for this one, so what was typed does not go out.
        assertNull(bodyFor(view, Draft(model = "NoctQ-V4", prompt = "p", negative = "blurry"))?.negativePrompt)

        val guides = view.copy(negative = view.negative + ("Minimax-H3-T2V" to true))
        assertEquals("blurry", bodyFor(guides, Draft(model = "Minimax-H3-T2V", prompt = "p", negative = "blurry"))
            ?.negativePrompt)
    }

    @Test
    fun `a video job carries its length and an image job does not`() {
        val video = bodyFor(
            view,
            Draft(model = "Minimax-H3-T2V", prompt = "a fox trotting", seconds = "7.5", size = "960x960"),
        )

        assertEquals(JsonPrimitive(7.5), video?.params?.get("seconds"))
        assertEquals(
            """{"model":"Minimax-H3-T2V","prompt":"a fox trotting","params":{"size":"960x960","seed":-1,"seconds":7.5}}""",
            wire(video),
        )
        assertNull(bodyFor(view, Draft(prompt = "p"))?.params?.get("seconds"))
    }

    // The enhance step's lookup is strict, so asking for a rewrite nothing is configured for is a
    // refusal: the body mirrors the toggle rather than claiming one.
    @Test
    fun `the rewrite is claimed only where a prompt is set`() {
        assertNull(bodyFor(view, Draft(prompt = "p"))?.enhance)
        assertTrue(bodyFor(view, Draft(prompt = "p", enhance = true))?.enhance == true)
        assertFalse(bodyFor(view, Draft(model = "Krea2", prompt = "p", enhance = true))?.enhance ?: true)
    }

    // A target the engine cannot reach refuses the rewrite at create — even when the settings'
    // default is what would claim it — so the body answers with a flat no rather than the refusal.
    @Test
    fun `a broken rewrite target forces the rewrite off`() {
        val broken = view.copy(
            enhanceTarget = view.enhanceTarget.copy(ok = false, reason = "gpu-writer hosts no llm model 'Writer'"),
        )

        assertTrue(bodyFor(broken, Draft(prompt = "p"))?.enhance == false)
        assertTrue(bodyFor(broken, Draft(prompt = "p", enhance = true))?.enhance == false)
        // With the target healthy the untouched form still leaves the rewrite to the settings.
        assertNull(bodyFor(view, Draft(prompt = "p"))?.enhance)
        assertTrue(enhanceOn(view, "NoctQ-V4", Draft(prompt = "p"), false, MODE_TEXT))
        assertFalse(enhanceOn(broken, "NoctQ-V4", Draft(prompt = "p"), false, MODE_TEXT))
        assertFalse(enhanceOn(view, "Krea2", Draft(prompt = "p"), false, MODE_TEXT))
        assertFalse(enhanceOn(view, "NoctQ-V4", Draft(prompt = "p", enhance = false), false, MODE_TEXT))
        assertTrue(enhanceOn(view, "NoctQ-V4", Draft(prompt = "p", enhance = true), false, MODE_TEXT))
    }

    // The pin rides only when asked for: an untouched form leaves it off the body and the record takes
    // the store's own default, so asking is the only departure the wire names.
    @Test
    fun `the pin rides only when asked for`() {
        assertEquals(
            """{"model":"NoctQ-V4","prompt":"p","params":{"size":"1024x1024","seed":-1}}""",
            wire(bodyFor(view, Draft(prompt = "p"))),
        )
        assertTrue(bodyFor(view, Draft(prompt = "p", saved = true))?.saved == true)
    }

    // Names are normalized on the way out, so the record carries the slugs the gate vouched for and a
    // blank field leaves the record untagged rather than sending an empty list.
    @Test
    fun `typed names ride normalized, and a blank field rides nothing`() {
        assertEquals(
            listOf("golden-hour", "portrait"),
            bodyFor(view, Draft(prompt = "p", tags = "Golden Hour, portrait"))?.tags,
        )
        assertNull(bodyFor(view, Draft(prompt = "p", tags = "  "))?.tags)
        // The gate is create's own, so a name it would refuse stops the queue before the request goes.
        assertNull(bodyFor(view, Draft(prompt = "p", tags = "fox, fox!!")))
    }

    // The post-pass is asked for the way the rewrite is: an ask the target cannot honour is a flat no
    // rather than a job whose pass is guaranteed to fail, and a video never asks at all — create
    // refuses an explicit true there.
    @Test
    fun `the auto-tag ask is answered with what the target can run`() {
        // Untouched leaves it to the settings' default, which the fixture ships off.
        assertNull(bodyFor(view, Draft(prompt = "p"))?.autotag)
        assertTrue(bodyFor(view, Draft(prompt = "p", autotag = true))?.autotag == true)

        val broken = view.copy(autotagTarget = view.autotagTarget.copy(ok = false, reason = "no llm entry"))
        assertTrue(bodyFor(broken, Draft(prompt = "p", autotag = true))?.autotag == false)
        // A video's ask is dropped rather than sent: create refuses it, and the settings' default must
        // not speak for a job that has no picture to read.
        val video = Draft(model = "Minimax-H3-T2V", prompt = "p", autotag = true)
        assertNull(bodyFor(view, video)?.autotag)
        assertNull(bodyFor(view, video.copy(autotag = null))?.autotag)
        assertNull(bodyFor(view, Draft(model = "Minimax-H3-T2V", prompt = "p", saved = true))?.autotag)
    }

    @Test
    fun `the settings' own set is not named on the wire`() {
        assertNull(bodyFor(view, Draft(prompt = "p", enhance = true))?.enhanceVariant)

        val sets = view.copy(
            enhance = view.enhance.copy(
                prompts = view.enhance.prompts + ("Moss" to mapOf(
                    "default" to mapOf("image" to GenPrompt("plain", false)),
                    "cold" to mapOf("image" to GenPrompt("sharper and colder", false)),
                )),
            ),
        )
        val picked = Draft(model = "Moss", prompt = "p", enhance = true, variant = "cold")

        assertEquals("cold", bodyFor(sets, picked)?.enhanceVariant)
        // Default sorts first, and an unknown pick falls to it rather than to nothing.
        assertEquals(listOf("default", "cold"), variants(sets, "Moss", "image"))
        assertEquals("default", effectiveVariant(variants(sets, "Moss", "image"), "gone"))
    }

    // A video job's prompts are looked up under the mode its conditioning names, and an image's under
    // the edit its pictures make — create reads the record the same way and 400s on a mode nothing
    // is configured for.
    @Test
    fun `the prompt set is looked up under the job's own mode`() {
        assertEquals("image", promptMode(GenModelInfo.Kind.image, false, MODE_TEXT))
        assertEquals("edit", promptMode(GenModelInfo.Kind.image, true, MODE_TEXT))
        assertEquals("video", promptMode(GenModelInfo.Kind.video, false, MODE_TEXT))
        assertEquals(MODE_V2V.slug, promptMode(GenModelInfo.Kind.video, false, MODE_V2V))
        assertTrue(promptSet(view, "NoctQ-V4", "image", ""))
        assertFalse(promptSet(view, "NoctQ-V4", "edit", ""))
        assertFalse(promptSet(view, "NoctQ-V4", "video", ""))
    }

    // A conditioned video claims the prompt set its own mode carries: t2v's is not what a v2v
    // renders under, and create looks the record's mode up the same strict way.
    @Test
    fun `a conditioned video claims the prompt set its mode carries`() {
        val clip = "data:video/mp4;base64,CC"
        val v2v = Draft(model = "Minimax-H3-T2V", prompt = "p", mode = MODE_V2V.slug, enhance = true)

        val rewriter = view.copy(
            enhance = view.enhance.copy(
                prompts = view.enhance.prompts + ("Minimax-H3-T2V" to mapOf(
                    "default" to mapOf("v2v" to GenPrompt("re-render it as documentary", false)),
                )),
            ),
        )
        assertTrue(bodyFor(rewriter, v2v, emptyList(), null, listOf(clip))?.enhance == true)

        // The same model with only t2v's set configured leaves the rewrite unclaimed.
        val t2v = view.copy(
            enhance = view.enhance.copy(
                prompts = view.enhance.prompts + ("Minimax-H3-T2V" to mapOf(
                    "default" to mapOf("video" to GenPrompt("a five second clip", false)),
                )),
            ),
        )
        assertFalse(bodyFor(t2v, v2v, emptyList(), null, listOf(clip))?.enhance ?: true)
    }

    // ─────────────────────────── the pictures ───────────────────────────

    // Pictures ride as picked; the mode rides with the media it reads, and an image model refuses one
    // outright.
    @Test
    fun `pictures ride, and the mode rides only where a video reads them`() {
        val picture = "data:image/jpeg;base64,AA"

        assertEquals(listOf(picture), bodyFor(view, Draft(prompt = "p"), listOf(picture))?.images)
        assertNull(bodyFor(view, Draft(prompt = "p"), listOf(picture))?.mode)

        val video = Draft(model = "Minimax-H3-T2V", prompt = "p", mode = MODE_FIRST.slug)
        assertEquals(MODE_FIRST.slug, bodyFor(view, video, listOf(picture))?.mode)
        // Text to video reads nothing, so a pick that says so sends no mode and no job either.
        assertNull(bodyFor(view, video.copy(mode = MODE_TEXT.slug), listOf(picture)))
        // An image model refuses a mode but t2v, so a picked mode does not ride there.
        val edit = Draft(model = "NoctQ-V4", prompt = "p", mode = MODE_REFS.slug)
        assertNull(bodyFor(view, edit, listOf(picture))?.mode)
        // No pictures, no conditioning.
        assertNull(bodyFor(view, video)?.mode)
    }

    // A mode bounds the media it reads, so a count outside it is a job create refuses on the count:
    // the body stays null rather than spending a round trip on it.
    @Test
    fun `the media aboard are the ones the mode reads`() {
        val picture = "data:image/jpeg;base64,AA"
        val clip = "data:video/mp4;base64,CC"
        val video = { slug: String -> Draft(model = "Minimax-H3-T2V", prompt = "p", mode = slug) }

        assertEquals(1, bodyFor(view, video(MODE_FIRST.slug), listOf(picture))?.images?.size)
        assertNull(bodyFor(view, video(MODE_FIRST.slug), listOf(picture, picture)))
        assertEquals(2, bodyFor(view, video(MODE_PAIR.slug), listOf(picture, picture))?.images?.size)
        assertNull(bodyFor(view, video(MODE_PAIR.slug), listOf(picture)))
        assertEquals(9, bodyFor(view, video(MODE_REFS.slug), List(9) { picture })?.images?.size)
        assertNull(bodyFor(view, video(MODE_REFS.slug)))

        // A v2v reads clips, and reference pictures with them.
        assertEquals(MODE_V2V.slug, bodyFor(view, video(MODE_V2V.slug), emptyList(), null, listOf(clip))?.mode)
        assertEquals(listOf(clip), bodyFor(view, video(MODE_V2V.slug), emptyList(), null, listOf(clip))?.clips)
        assertEquals(3, bodyFor(view, video(MODE_V2V.slug), listOf(picture), null, List(3) { clip })?.clips?.size)
        assertNull(bodyFor(view, video(MODE_V2V.slug)))
        assertNull(bodyFor(view, video(MODE_V2V.slug), emptyList(), null, List(4) { clip }))
        // A clip rides no other mode, and no image model.
        assertNull(bodyFor(view, video(MODE_REFS.slug), List(9) { picture }, null, listOf(clip))?.clips)
        assertNull(bodyFor(view, Draft(prompt = "p"), emptyList(), null, listOf(clip))?.clips)
    }

    // The pick is the operator's: nothing about the media aboard moves it, and the counts they are
    // not are the gate's to name.
    @Test
    fun `a mode's counts are the gate's, and nothing else moves the pick`() {
        assertTrue(mediaFit(MODE_FIRST, 1, 0))
        assertFalse(mediaFit(MODE_FIRST, 0, 0))
        assertTrue(mediaFit(MODE_TEXT, 0, 0))
        assertFalse(mediaFit(MODE_TEXT, 1, 0))
        assertTrue(mediaFit(MODE_V2V, 0, 1))
        assertFalse(mediaFit(MODE_V2V, 0, 0))
    }

    // ─────────────────────────── the mask ───────────────────────────

    @Test
    fun `the mask rides with the picture it belongs to`() {
        val picture = "data:image/jpeg;base64,AA"
        val mask = "data:image/png;base64,BB"

        assertEquals(mask, bodyFor(view, Draft(prompt = "p"), listOf(picture), mask)?.mask)

        val video = Draft(model = "Minimax-H3-T2V", prompt = "p")
        assertNull(bodyFor(view, video, listOf(picture), mask)?.mask)
        // A model that reads no pictures has no edit to mask, so one painted elsewhere does not ride it.
        assertNull(bodyFor(view, Draft(model = "Krea2", prompt = "p"), listOf(picture), mask)?.mask)
        assertNull(bodyFor(view, Draft(prompt = "p"), emptyList(), mask)?.mask)
        // Nothing painted leaves it off the body rather than sending an empty one.
        assertNull(bodyFor(view, Draft(prompt = "p"), listOf(picture))?.mask)
    }

    @Test
    fun `a mask rides only where an edit reads pictures`() {
        assertTrue(takesMasks(view.models.getValue("NoctQ-V4")))
        assertFalse(takesMasks(view.models.getValue("Krea2")))
        assertFalse(takesMasks(view.models.getValue("Moss")))
        assertFalse(takesMasks(view.models.getValue("Minimax-H3-T2V")))
    }

    @Test
    fun `a masked edit wants the picture's own frame back`() {
        assertTrue(stretched("1024x1024", 4032, 3024))
        // The picture's aspect at another size is only a resample, which the model does anyway.
        assertFalse(stretched("1536x1152", 4032, 3024))
        // A size that is not two sides at all is create's refusal to name, not this.
        assertFalse(stretched("fit", 4032, 3024))

        assertEquals("4032x3024", maskFrame("1024x1024", 4032, 3024))
        assertNull(maskFrame("1536x1152", 4032, 3024))
        assertNull(maskFrame("4032x3024", 4032, 3024))
        // `fit` is a size create understands and refuses with a mask aboard, so the picture's own comes back.
        assertEquals("4032x3024", maskFrame("fit", 4032, 3024))
        assertNull(maskFrame("fit", 100000, 3024))
        // A size that is no size stands as typed; create's refusal names it.
        assertNull(maskFrame("banana", 4032, 3024))
        // A picture whose own size create would refuse typed leaves the typed size standing.
        assertNull(maskFrame("1024x1024", 100000, 3024))
    }

    // The row stands only where create would take the pictures: an image model that declares it, and
    // a video under a mode that reads pictures — t2v reads none at all.
    @Test
    fun `the picture row stands only where create would take them`() {
        assertTrue(takesPictures(view.models.getValue("NoctQ-V4"), MODE_TEXT))
        assertFalse(takesPictures(view.models.getValue("Krea2"), MODE_TEXT))
        // A null flag is a model radiance has not declared; create answers 501 for it.
        assertFalse(takesPictures(view.models.getValue("Moss"), MODE_TEXT))
        assertTrue(takesPictures(view.models.getValue("Minimax-H3-T2V"), MODE_REFS))
        assertTrue(takesPictures(view.models.getValue("Minimax-H3-T2V"), MODE_V2V))
        assertFalse(takesPictures(view.models.getValue("Minimax-H3-T2V"), MODE_TEXT))
    }

    // A batch past the class's cap is create's refusal to make: the body stays null and the queue
    // goes dark rather than sending a batch that cannot ride.
    @Test
    fun `a batch past the class's cap blocks the body`() {
        val ten = List(10) { "data:image/jpeg;base64,AA" }
        assertEquals(10, bodyFor(view, Draft(prompt = "p"), ten)?.images?.size)
        assertNull(bodyFor(view, Draft(prompt = "p"), ten + "data:image/jpeg;base64,AA"))
        val video = Draft(model = "Minimax-H3-T2V", prompt = "p", mode = MODE_REFS.slug)
        assertEquals(9, bodyFor(view, video, ten.take(9))?.images?.size)
        assertNull(bodyFor(view, video, ten))
    }

    // ─────────────────────────── the sweep ───────────────────────────

    // The sweep is the same ask with the model taken off, so it stands on the form's own gates: a
    // blank prompt or a tag create would refuse stops it too.
    @Test
    fun `the sweep carries the create body's ask and no model`() {
        val sweep = sweepFor(view, Draft(prompt = "a red fox in fresh snow", sweep = true))

        // Two samples is the route's own default, so a field holding it is left off the body.
        assertEquals(
            """{"prompt":"a red fox in fresh snow","params":{"size":"1024x1024","seed":-1}}""",
            wire(sweep),
        )
        assertEquals(2, sweep?.shots)
        // A form that picked a model instead sweeps nothing, and the names it typed come along with it.
        assertNull(sweepFor(view, Draft(prompt = "p")))
        assertEquals(listOf("golden-hour"), sweepFor(view, Draft(prompt = "p", tags = "Golden Hour", sweep = true))?.tags)
    }

    // A sweep runs image models, and the draft can outlive a switch to one that is not: the class is
    // read here rather than trusted from the screen, so a stale pick queues nothing of the sort.
    @Test
    fun `a sweep is text to picture on an image model`() {
        assertNull(sweepFor(view, Draft(model = "Minimax-H3-T2V", prompt = "p", sweep = true)))
        // Pictures aboard make it an edit fanned out, which is not what the sweep is for.
        assertNull(sweepFor(view, Draft(prompt = "p", sweep = true), listOf("data:image/jpeg;base64,AA")))
        // Nor is a clip: the route fans one job's payload out to image models, and a video is not one.
        assertNull(sweepFor(view, Draft(prompt = "p", sweep = true), emptyList(), listOf("data:video/mp4;base64,CC")))
        // And it stands on the same doors as the create it came from.
        assertNull(sweepFor(view, Draft(prompt = "  ", sweep = true)))
        assertNull(sweepFor(view, Draft(prompt = "p", tags = "fox!!", sweep = true)))
    }

    // The frame is what makes the comparison honest: a typed size goes to every model as typed, and
    // the sample count is the route's own floor rather than a cap.
    @Test
    fun `the sweep's frame and sample count ride as the form holds them`() {
        val typed = sweepFor(view, Draft(prompt = "p", size = "1344x768", seed = "42", sweep = true, shots = "3"))

        assertEquals(
            """{"prompt":"p","params":{"size":"1344x768","seed":42},"shots":3}""",
            wire(typed),
        )
        // A size the gate refuses goes out as typed for the route's own refusal to name.
        assertEquals(JsonPrimitive("banana"), sweepFor(view, Draft(prompt = "p", size = "banana", sweep = true))
            ?.params?.get("size"))
    }

    // A sweep that queued some of its rows answers 201, so the confirmation counts the rows and the
    // refusals come back as lines rather than as a failure of the call. The server answers one row
    // per (model, shot), so two models at two shots come back as four rows.
    @Test
    fun `a sweep's answer counts the rows it queued and keeps the refusals`() {
        val answer = apiJson.decodeFromString(
            GenSweepResults.serializer(),
            """{"sweep":"1a2b3c4d","models":["NoctQ-V4","Krea2"],"shots":2,"results":[
               {"model":"NoctQ-V4","ok":true},
               {"model":"NoctQ-V4","ok":true},
               {"model":"Krea2","ok":false,"error":"'Krea2' reads no pictures"},
               {"model":"Krea2","ok":false,"error":"'Krea2' reads no pictures"}]}""",
        )

        val swept = answer.sent("a red fox in fresh snow") as Sent.Sweep

        assertEquals("1a2b3c4d", swept.id)
        assertEquals("a red fox in fresh snow", swept.prompt)
        assertEquals(2, swept.made)
        assertEquals(4, swept.planned)
        // Both of Krea2's shots were refused with the same words, so one line names the one model that
        // failed rather than a count that would read as two.
        assertEquals(listOf("'Krea2' reads no pictures"), swept.refused)
    }

    // The picker offers the sweep only where there is something to sweep, and reads the operator's
    // image purpose rather than whatever sorts first.
    @Test
    fun `an image model is what a sweep would queue on`() {
        assertEquals("NoctQ-V4", imageModel(view))
        val videoOnly = view.copy(
            models = view.models.filterValues { it.kind == GenModelInfo.Kind.video },
            purposes = emptyMap(),
        )
        assertNull(imageModel(videoOnly))
        assertEquals("Krea2", imageModel(view.copy(purposes = mapOf("image" to "Krea2"))))
        // A purpose naming a video model is not an image model to sweep on.
        assertEquals("Krea2", imageModel(view.copy(purposes = mapOf("image" to "Minimax-H3-T2V"))))
    }

    @Test
    fun `the sample count is gated the way the route gates it`() {
        assertTrue(shotsTyped("1"))
        assertTrue(shotsTyped("12"))
        assertFalse(shotsTyped("0"))
        assertFalse(shotsTyped("-1"))
        assertFalse(shotsTyped("1.5"))
        assertFalse(shotsTyped("abc"))
        assertFalse(shotsTyped(""))
    }

    // The model row counts the samples, so a field the route will not take has to read as a number
    // there too rather than reaching a %d as text.
    @Test
    fun `the sample count reads as a number whatever the field holds`() {
        assertEquals(2, shotsOf("2"))
        assertEquals(3, shotsOf(" 3 "))
        assertEquals(0, shotsOf("abc"))
        assertEquals(0, shotsOf(""))
        assertEquals(0, shotsOf("1.5"))
    }

    // ─────────────────────────── the frames ───────────────────────────

    // A size carried onto another class's ladder keeps its shape where that ladder has one, and the
    // closest one where it does not.
    @Test
    fun `a frame the class does not offer falls to the nearest shape it has`() {
        assertEquals("1024x1024", refit("1024x1024", GenModelInfo.Kind.image))
        // 1152x1536 is 3:4, and the video ladder spells that 864x1152.
        assertEquals("864x1152", refit("1152x1536", GenModelInfo.Kind.video))
        // The video ladder has no 3:2, so an image frame of that shape takes 4:3 rather than 16:9.
        assertEquals("1152x864", refit("1536x1024", GenModelInfo.Kind.video))
        // A video's square is the image ladder's square, spelled in its own pixels.
        assertEquals("1024x1024", refit("960x960", GenModelInfo.Kind.image))
        // A clip's own size is not a frame these models take, so the chip that offers it lands on a
        // rung: a phone's portrait clip is 9:16 by the label and 4:7 by the pixels.
        assertEquals("768x1344", refit("1080x1920", GenModelInfo.Kind.video))
        assertEquals("1344x768", refit("1920x1080", GenModelInfo.Kind.video))
        assertEquals("960x960", refit("2160x2160", GenModelInfo.Kind.video))
        // An elongated clip has no rung near it, so it takes the landscape one rather than off-grid.
        assertEquals("1344x768", refit("2560x1080", GenModelInfo.Kind.video))
        assertEquals(6, frames(GenModelInfo.Kind.image).size)
        assertEquals(5, frames(GenModelInfo.Kind.video).size)
    }

    // ÷2 and ×2 keep the aspect and land on the grid the models truncate to, so what comes back is
    // still a size they can draw rather than merely a smaller number.
    @Test
    fun `the satellites scale both sides onto the grid`() {
        assertEquals("672x384", scale("1344x768", 0.5))
        assertEquals("2688x1536", scale("1344x768", 2.0))
        // A side off the grid is snapped rather than carried: 1000 is not on it.
        assertEquals("992x576", scale("1000x576", 1.0))
        // The store reads a star and stray spacing the same as an x, and prices either.
        assertEquals("672x384", scale(" 1344 * 768 ", 0.5))
    }

    @Test
    fun `a satellite that would leave the gate is dead rather than wrong`() {
        // Not a WxH yet.
        assertNull(scale("", 2.0))
        assertNull(scale("fit", 2.0))
        assertNull(scale("1344", 2.0))
        // Under one grid step already, so halving either side floors it to nothing.
        assertNull(scale("16x16", 0.5))
        assertNull(scale("32x16", 0.5))
        // Past four digits, which is the store's own side limit.
        assertNull(scale("9984x768", 2.0))
        // The floor of the gate is one grid step, and halving down to it still stands.
        assertEquals("32x32", scale("64x64", 0.5))
    }

    // The gate is the whole of create's shape check — two to four digits a side — and a size outside
    // it is refused before the routing check is ever reached.
    @Test
    fun `the gate is two to four digits a side`() {
        assertTrue(typed("1344x768"))
        assertTrue(typed("32x32"))
        assertFalse(typed("8x768"))
        assertFalse(typed("13440x768"))
        assertFalse(typed("1344 * 768"))
        assertFalse(typed(""))
    }

    // A size the gate refuses goes out as typed and comes back as the server's own refusal, which
    // names what it wanted better than anything the phone could say.
    @Test
    fun `a size outside the gate still rides, and the phone says why`() {
        val body = bodyFor(view, Draft(prompt = "p", size = "13440x768"))

        assertEquals(JsonPrimitive("13440x768"), body?.params?.get("size"))
        // Pricing still reads it, so the rows are right even where the door is not — latent rows
        // plus the prompt's.
        assertEquals(
            13440 / 16 * (768 / 16) + 256,
            requireNotNull(verdict(view, "NoctQ-V4", "13440x768")).rows,
        )
    }

    @Test
    fun `a blank size leaves the model to draw its own`() {
        assertNull(bodyFor(view, Draft(prompt = "p", size = "  "))?.params?.get("size"))
    }

    @Test
    fun `a frame is priced in rows on the server's own row model`() {
        assertEquals(4032, latentRows(GenRowModel(16, 4600, 256), "1344x768"))
        assertNull(latentRows(GenRowModel(16, 4600, 256), "fit"))
        assertNull(latentRows(GenRowModel(0, 4600, 256), "1344x768"))
    }

    @Test
    fun `a frame the fleet can draw names the seats that would take it`() {
        // Krea2's cheapest seat bounds 8192 rows, past every frame the ladder offers, so a ladder
        // frame is ordinary here rather than a concession to the long-pass slot.
        val drawn = requireNotNull(verdict(view, "Krea2", "1344x768"))

        assertEquals(4288, drawn.rows)
        assertFalse(drawn.over)
        assertFalse(drawn.only)
        // Cheapest pass first, and the slot that lists Krea2 without a bound is the dearest seat,
        // not the free one.
        assertEquals(listOf("Gen TP1-A", "Gen TP1-B", "Gen TP2"), drawn.seats)
    }

    // The numbers ride the size's rule: what parses goes out as a number, and what does not goes
    // out as typed for the door's own refusal to name.
    @Test
    fun `a seed and a length ride as typed when the door will not take them`() {
        assertEquals(JsonPrimitive(42L), bodyFor(view, Draft(prompt = "p", seed = "42"))?.params?.get("seed"))
        assertEquals(JsonPrimitive("abc"), bodyFor(view, Draft(prompt = "p", seed = "abc"))?.params?.get("seed"))
        assertEquals(JsonPrimitive("1.5"), bodyFor(view, Draft(prompt = "p", seed = "1.5"))?.params?.get("seed"))
        assertNull(bodyFor(view, Draft(prompt = "p", seed = "  "))?.params?.get("seed"))

        val clip = Draft(model = "Minimax-H3-T2V", prompt = "p", seconds = "abc")
        assertEquals(JsonPrimitive("abc"), bodyFor(view, clip)?.params?.get("seconds"))
        assertNull(bodyFor(view, clip.copy(seconds = ""))?.params?.get("seconds"))
    }

    @Test
    fun `the seed and the length are gated the way create gates them`() {
        assertTrue(seedTyped("-1"))
        assertTrue(seedTyped("42"))
        assertFalse(seedTyped("-2"))
        assertFalse(seedTyped("1.5"))
        assertFalse(seedTyped("abc"))
        assertTrue(secondsTyped("7.5"))
        assertTrue(secondsTyped("0.5"))
        assertFalse(secondsTyped("0"))
        assertFalse(secondsTyped("-2"))
        assertFalse(secondsTyped("abc"))
    }

    // Past the shortest bound a pass is only for the long-pass slot, which parks what is on the
    // cheaper cards; past every bound create refuses the job outright.
    @Test
    fun `a pass only the long seat takes is marked, and one no seat takes is refused`() {
        // NoctQ-V4 is bounded at 9500 on the tp1 slots and 30000 on the tp2 slot, so a pass past
        // the cheap bound belongs to the long seat alone.
        val long = requireNotNull(verdict(view, "NoctQ-V4", "2048x1536"))

        assertEquals(12544, long.rows)
        assertFalse(long.over)
        assertTrue(long.only)
        assertEquals(listOf("Gen TP2"), long.seats)

        val tight = view.copy(
            slots = view.slots.filter { it.name != "gentp2" }
                .map { it.copy(models = mapOf("Krea2" to GenSlot.Models.image), mlens = mapOf("Krea2" to 2048)) },
        )
        val refused = requireNotNull(verdict(tight, "Krea2", "1536x1152"))

        assertTrue(refused.over)
        assertTrue(refused.seats.isEmpty())
    }

    // The store prices a pass of an image alone, so a video job is never refused on rows here.
    @Test
    fun `a video job is not priced`() {
        assertNull(verdict(view, "Minimax-H3-T2V", "1344x768"))
    }

    private fun wire(body: GenJobBody?): String = apiJson.encodeToString(GenJobBody.serializer(), requireNotNull(body))

    private fun wire(body: GenSweepBody?): String =
        apiJson.encodeToString(GenSweepBody.serializer(), requireNotNull(body))

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/panel/$name")).readBytes().decodeToString()
}
