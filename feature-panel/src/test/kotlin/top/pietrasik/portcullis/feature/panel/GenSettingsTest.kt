package top.pietrasik.portcullis.feature.panel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.apiJson
import top.pietrasik.portcullis.feature.panel.models.GenOverview
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * What the settings page would patch, against the overview the route answers with.
 *
 * A PATCH merges into the stored document, so what is pinned here is as much what a control leaves
 * out as what it sends.
 */
class GenSettingsTest {

    private val view: GenOverview = fixture("gen.json").let { apiJson.decodeFromString(GenOverview.serializer(), it) }

    @Test
    fun `an untouched page patches nothing`() {
        assertEquals(emptyMap<String, JsonElement>(), patchFor(view, Edits()))
        assertFalse(Edits().touched)
    }

    // A purpose set to none deletes the key: leaving it out would leave the stored one standing.
    @Test
    fun `a purpose patch names only itself, and none is a null`() {
        assertEquals("""{"purposes":{"edit":"Moss"}}""", wire(patchFor(view, Edits(purposes = mapOf("edit" to "Moss")))))
        assertEquals("""{"purposes":{"video":null}}""", wire(patchFor(view, Edits(purposes = mapOf("video" to "")))))
    }

    @Test
    fun `a negative patch sends the flag, and back to the default is a null`() {
        assertEquals(
            """{"negative":{"Minimax-H3-T2V":true}}""",
            wire(patchFor(view, Edits(negative = mapOf("Minimax-H3-T2V" to true)))),
        )
        // An image model is offered one unless false, so switching it back on deletes the override.
        assertEquals("""{"negative":{"NoctQ-V4":null}}""", wire(patchFor(view, Edits(negative = mapOf("NoctQ-V4" to true)))))
    }

    @Test
    fun `the enhance step patches the keys it changed`() {
        assertEquals("""{"enhance":{"enabled":false}}""", wire(patchFor(view, Edits(enhanceEnabled = false))))
        // An instance and its model are one target, so both go whichever one moved.
        assertEquals(
            """{"enhance":{"instance":"gpu-gentp1","model":"Writer"}}""",
            wire(patchFor(view, Edits(enhanceInstance = "gpu-gentp1"))),
        )
    }

    // The post-pass is the enhancer's shape exactly: a toggle, and a target that goes whole.
    @Test
    fun `the auto-tag step patches the keys it changed`() {
        assertEquals("""{"autotag":{"enabled":true}}""", wire(patchFor(view, Edits(autotagEnabled = true))))
        // Whichever half moved carries the pair, the other half filled from what the server holds.
        assertEquals(
            """{"autotag":{"instance":"gpu-gentp1","model":"Writer"}}""",
            wire(patchFor(view, Edits(autotagInstance = "gpu-gentp1"))),
        )
    }

    // Neither is settable here, and a merge leaves a key the body never sends alone.
    @Test
    fun `the prompts and the artifact age are never sent`() {
        val patch = patchFor(view, Edits(purposes = mapOf("edit" to "Moss")))

        assertNull(patch["enhance"])
        assertNull(patch["gc_days"])
    }

    @Test
    fun `the edit purpose is offered only models radiance has not refused pictures`() {
        assertEquals(listOf("Moss", "NoctQ-V4"), GenPurpose.Edit.offered(view.models))
        assertEquals(listOf("Krea2", "Moss", "NoctQ-V4"), GenPurpose.Image.offered(view.models))
        assertEquals(listOf("Minimax-H3-T2V"), GenPurpose.Video.offered(view.models))
    }

    // The route validates the merged document, so a key the server holds for a model that has left
    // the fleet would refuse a patch that never mentioned it.
    @Test
    fun `what no slot hosts is deleted, and named before it is`() {
        val stale = view.copy(
            negative = view.negative + ("Krea-Old" to true),
            enhance = view.enhance.copy(prompts = view.enhance.prompts + ("Moss-Old" to emptyMap())),
        )

        assertEquals(emptyList<String>(), droppedOnSave(view, Edits()))
        assertEquals(emptyMap<String, JsonElement>(), patchFor(view, Edits()))
        assertEquals(listOf("Krea-Old", "Moss-Old"), droppedOnSave(stale, Edits()))
        assertEquals(
            """{"negative":{"Krea-Old":null},"enhance":{"prompts":{"Moss-Old":null}}}""",
            wire(patchFor(stale, Edits())),
        )
        // A purpose the save is setting is the user's, not a stale one to delete.
        val wrong = view.copy(purposes = view.purposes + ("image" to "Minimax-H3-T2V"))
        assertEquals(listOf("Minimax-H3-T2V"), droppedOnSave(wrong, Edits()))
        assertEquals("""{"purposes":{"image":null}}""", wire(patchFor(wrong, Edits())))
        assertEquals(
            """{"purposes":{"image":"Krea2"}}""",
            wire(patchFor(wrong, Edits(purposes = mapOf("image" to "Krea2")))),
        )
    }

    // A poll can drop a model out from under an edit, and a stranded edit would refuse
    // every save with no control left to clear it.
    @Test
    fun `an edit for a model the fleet dropped is pruned, not stranded`() {
        val gone = view.copy(models = view.models - "NoctQ-V4")
        val stranded = Edits(purposes = mapOf("image" to "NoctQ-V4"), negative = mapOf("NoctQ-V4" to true))

        val pruned = stranded.pruned(gone)

        assertEquals(emptyMap<String, String>(), pruned.purposes)
        assertEquals(emptyMap<String, Boolean>(), pruned.negative)
        assertEquals(
            """{"purposes":{"image":null,"edit":null},"negative":{"NoctQ-V4":null},"enhance":{"prompts":{"NoctQ-V4":null}}}""",
            wire(patchFor(gone, pruned)),
        )
    }

    // An instance and its model are one target, so the pair is pruned or kept whole.
    @Test
    fun `an enhance target the fleet dropped is pruned with its pair`() {
        val edit = Edits(enhanceInstance = "gpu-writer", enhanceModel = "Writer")
        val gone = view.copy(instances = view.instances.filterNot { it.name == "gpu-writer" })

        val pruned = edit.pruned(gone)

        assertNull(pruned.enhanceInstance)
        assertNull(pruned.enhanceModel)
        assertEquals(edit, edit.pruned(view))

        // The post-pass's target is the same pair under the same rule, and pruning one leaves the
        // other's edit standing.
        val marking = Edits(autotagInstance = "gpu-writer", autotagModel = "Writer")
        val prunedMark = marking.pruned(gone)
        assertNull(prunedMark.autotagInstance)
        assertNull(prunedMark.autotagModel)
        assertEquals(marking, marking.pruned(view))
    }

    @Test
    fun `a purpose pick that returns to the stored model drops the edit`() {
        val picked = Edits().withPurpose("image", "Krea2", "NoctQ-V4")
        assertTrue(picked.touched)
        assertEquals("""{"purposes":{"image":"Krea2"}}""", wire(patchFor(view, picked)))

        val back = picked.withPurpose("image", "NoctQ-V4", "NoctQ-V4")
        assertEquals(emptyMap<String, String>(), back.purposes)
        assertFalse(back.touched)
    }

    private fun wire(patch: JsonObject): String = apiJson.encodeToString(JsonObject.serializer(), patch)

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/panel/$name")).readBytes().decodeToString()
}
