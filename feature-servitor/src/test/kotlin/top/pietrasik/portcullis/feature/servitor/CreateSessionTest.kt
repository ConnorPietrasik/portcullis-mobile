package top.pietrasik.portcullis.feature.servitor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.feature.servitor.models.Capabilities
import top.pietrasik.portcullis.feature.servitor.models.CapabilityAtom
import top.pietrasik.portcullis.feature.servitor.models.CapabilityGroup
import top.pietrasik.portcullis.feature.servitor.models.Preset

class CreateSessionTest {

    private fun atom(
        id: String,
        tools: List<String> = emptyList(),
        requires: List<String> = emptyList(),
        browser: Boolean = false,
    ) = CapabilityAtom(
        id = id,
        title = id,
        doc = "$id doc",
        tools = tools,
        requires = requires,
        skills = emptyList(),
        extensions = emptyList(),
        env = emptyList(),
        browser = browser,
        lib = false,
    )

    private val caps = Capabilities(
        configVersion = "v7",
        catalogueSha = "abc",
        defaultPreset = "read",
        prompts = listOf("REVIEW.md"),
        readOnlyTools = listOf("read", "grep"),
        groups = listOf(
            CapabilityGroup(
                "reach",
                listOf(
                    atom("read", tools = listOf("read", "grep")),
                    atom("shell", tools = listOf("bash")),
                    atom("web", requires = listOf("shell"), browser = true),
                    atom("deep", tools = listOf("write"), requires = listOf("web")),
                    atom("noop"),
                ),
            ),
        ),
        presets = listOf(
            Preset(
                id = "read",
                title = "Read only",
                doc = "Read only",
                tools = null,
                capabilities = listOf("read"),
                prompt = "REVIEW.md",
                origin = Preset.Origin.repo,
                sha = "x1",
            ),
        ),
    )

    private val byId = caps.atomsById()

    @Test
    fun `picking an atom picks its requires transitively`() {
        assertEquals(setOf("web", "shell"), pickAtom(byId, emptySet(), "web"))
        assertEquals(setOf("web", "shell"), pickAtom(byId, setOf("shell"), "web"))
        assertEquals(setOf("deep", "web", "shell"), pickAtom(byId, emptySet(), "deep"))
        // An already-picked intermediate still pulls in its own requires.
        assertEquals(setOf("deep", "web", "shell"), pickAtom(byId, setOf("web"), "deep"))
        assertEquals(setOf("deep", "web", "shell"), pickAtom(byId, setOf("deep", "web"), "deep"))
    }

    @Test
    fun `unpicking an atom drops every atom that requires it`() {
        assertEquals(emptySet<String>(), unpickAtom(byId, setOf("web", "shell"), "shell"))
        assertEquals(setOf("shell"), unpickAtom(byId, setOf("web", "shell"), "web"))
        assertEquals(emptySet<String>(), unpickAtom(byId, setOf("deep", "web", "shell"), "shell"))
        assertEquals(setOf("shell"), unpickAtom(byId, setOf("deep", "web", "shell"), "web"))
    }

    @Test
    fun `an empty selection, a tool-less set, and a read-only set without a prompt are refused`() {
        assertEquals(SurfaceProblem.Empty, surfaceProblem(caps, byId, emptySet(), null))
        assertEquals(SurfaceProblem.NoTools, surfaceProblem(caps, byId, setOf("noop"), null))
        assertEquals(SurfaceProblem.ReadOnlyNeedsPrompt, surfaceProblem(caps, byId, setOf("read"), null))
        assertNull(surfaceProblem(caps, byId, setOf("read"), "REVIEW.md"))
    }

    @Test
    fun `a browser atom needs a bash-declaring atom in the set`() {
        val browserOnly = mapOf("web" to atom("web", tools = listOf("write"), browser = true))
        assertEquals(SurfaceProblem.BrowserNeedsBash, surfaceProblem(caps, browserOnly, setOf("web"), null))
        assertNull(surfaceProblem(caps, byId, setOf("web", "shell"), null))
    }

    @Test
    fun `a preset choice sends the preset only, a blank name and prompt are omitted`() {
        val body = buildStartBody(caps, "  ", CreateMode.Preset, "read", setOf("shell"), " ")
        assertNull(body.displayName)
        assertEquals("read", body.preset)
        assertNull(body.capabilities)
        assertNull(body.prompt)
    }

    @Test
    fun `an atom set sends capabilities in catalogue order and no preset`() {
        val body = buildStartBody(caps, " tidy ", CreateMode.Atoms, null, setOf("shell", "read"), "REVIEW.md")
        assertEquals("tidy", body.displayName)
        assertNull(body.preset)
        assertEquals(listOf("read", "shell"), body.capabilities)
        assertEquals("REVIEW.md", body.prompt)
    }

    @Test
    fun `a preset save carries no doc or tools and drops a blank prompt`() {
        val body = buildPresetBody(caps, "mine", "Mine", setOf("shell", "read"), " ")
        assertEquals(listOf("read", "shell"), body.capabilities)
        assertNull(body.doc)
        assertNull(body.tools)
        assertNull(body.prompt)
    }

    @Test
    fun `preset ids are lowercase, starting with a letter`() {
        assertTrue(presetIdIsValid("read-only_2"))
        assertFalse(presetIdIsValid("Read"))
        assertFalse(presetIdIsValid("2read"))
        assertFalse(presetIdIsValid(""))
    }

    @Test
    fun `buildStartBody rejects a preset choice with no or an unknown preset`() {
        assertThrows(IllegalArgumentException::class.java) {
            buildStartBody(caps, null, CreateMode.Preset, null, emptySet(), null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            buildStartBody(caps, null, CreateMode.Preset, "nope", emptySet(), null)
        }
    }

    @Test
    fun `buildStartBody rejects unclosed sets, unknown atoms, and uncarried prompts`() {
        assertThrows(IllegalArgumentException::class.java) {
            buildStartBody(caps, null, CreateMode.Atoms, null, setOf("web"), null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            buildStartBody(caps, null, CreateMode.Atoms, null, setOf("ghost"), null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            buildStartBody(caps, null, CreateMode.Atoms, null, setOf("shell"), "NOPE.md")
        }
        assertThrows(IllegalArgumentException::class.java) {
            buildStartBody(caps, null, CreateMode.Preset, "read", emptySet(), "NOPE.md")
        }
    }

    @Test
    fun `buildStartBody rejects a read-only atom set without a prompt`() {
        assertThrows(IllegalArgumentException::class.java) {
            buildStartBody(caps, null, CreateMode.Atoms, null, setOf("read"), null)
        }
        assertEquals("REVIEW.md", buildStartBody(caps, null, CreateMode.Atoms, null, setOf("read"), "REVIEW.md").prompt)
    }

    @Test
    fun `buildPresetBody rejects bad ids, blank titles, unknown atoms, and uncarried prompts`() {
        assertThrows(IllegalArgumentException::class.java) {
            buildPresetBody(caps, "Mine", "Mine", setOf("shell"), null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            buildPresetBody(caps, "mine", "  ", setOf("shell"), null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            buildPresetBody(caps, "mine", "Mine", setOf("ghost"), null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            buildPresetBody(caps, "mine", "Mine", setOf("shell"), "NOPE.md")
        }
        assertThrows(IllegalArgumentException::class.java) {
            buildPresetBody(caps, "mine", "Mine", setOf("read"), null)
        }
    }

    @Test
    fun `buildPresetBody trims id and title`() {
        val body = buildPresetBody(caps, " mine ", " Mine ", setOf("shell"), null)
        assertEquals("mine", body.id)
        assertEquals("Mine", body.title)
    }
}
