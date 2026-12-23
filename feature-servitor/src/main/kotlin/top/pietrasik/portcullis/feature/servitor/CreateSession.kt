package top.pietrasik.portcullis.feature.servitor

import top.pietrasik.portcullis.feature.servitor.models.Capabilities
import top.pietrasik.portcullis.feature.servitor.models.CapabilityAtom
import top.pietrasik.portcullis.feature.servitor.models.PresetBody
import top.pietrasik.portcullis.feature.servitor.models.StartBody

enum class CreateMode { Preset, Atoms }

enum class SurfaceProblem { Empty, NoTools, ReadOnlyNeedsPrompt, BrowserNeedsBash }

fun Capabilities.atomsById(): Map<String, CapabilityAtom> =
    groups.flatMap { it.capabilities }.associateBy { it.id }

fun Capabilities.catalogueOrder(): List<String> =
    groups.flatMap { it.capabilities }.map { it.id }

fun pickAtom(byId: Map<String, CapabilityAtom>, selected: Set<String>, id: String): Set<String> {
    if (id !in byId) return selected
    val out = selected.toMutableSet()
    val seen = mutableSetOf<String>()
    fun add(atom: String) {
        if (!seen.add(atom)) return
        // Keep traversing: [selected] may not be closed yet.
        out.add(atom)
        byId[atom]?.requires?.forEach(::add)
    }
    add(id)
    return out
}

fun unpickAtom(byId: Map<String, CapabilityAtom>, selected: Set<String>, id: String): Set<String> {
    if (id !in selected) return selected
    val dropped = mutableSetOf(id)
    var changed = true
    while (changed) {
        changed = false
        for (atom in selected) {
            if (atom !in dropped && byId[atom]?.requires?.any { it in dropped } == true) {
                dropped += atom
                changed = true
            }
        }
    }
    return selected - dropped
}

fun derivedTools(byId: Map<String, CapabilityAtom>, selected: Collection<String>): Set<String> =
    selected.flatMap { byId[it]?.tools.orEmpty() }.toSet()

/** The surface rules a `capabilities` create and a preset save share. A preset choice is exempt. */
fun surfaceProblem(
    caps: Capabilities,
    byId: Map<String, CapabilityAtom>,
    selected: Collection<String>,
    prompt: String?,
): SurfaceProblem? {
    if (selected.isEmpty()) return SurfaceProblem.Empty
    val tools = derivedTools(byId, selected)
    if (tools.isEmpty()) return SurfaceProblem.NoTools
    if (tools.all { it in caps.readOnlyTools } && prompt.isNullOrBlank()) return SurfaceProblem.ReadOnlyNeedsPrompt
    if (selected.any { byId[it]?.browser == true } && "bash" !in tools) return SurfaceProblem.BrowserNeedsBash
    return null
}

private fun Capabilities.validPrompt(prompt: String?): String? {
    val name = prompt?.takeIf(String::isNotBlank) ?: return null
    require(name in prompts) { "prompt $name is not a prompt this config version carries" }
    return name
}

private fun Capabilities.orderedValidated(selected: Collection<String>, prompt: String?): List<String> {
    val byId = atomsById()
    val unknown = selected.filter { it !in byId }
    require(unknown.isEmpty()) { "unknown capabilities: ${unknown.joinToString()}" }
    require(selected.isNotEmpty()) { "a capability set needs at least one atom" }
    for (id in selected) {
        val missing = byId[id]?.requires.orEmpty().filter { it !in selected }
        require(missing.isEmpty()) { "capability $id requires ${missing.joinToString()}" }
    }
    val ordered = catalogueOrder().filter { it in selected }
    val problem = surfaceProblem(this, byId, ordered, prompt)
    require(problem == null) { "capability set is not sendable: $problem" }
    return ordered
}

fun buildStartBody(
    caps: Capabilities,
    displayName: String?,
    mode: CreateMode,
    presetId: String?,
    selected: Collection<String>,
    prompt: String?,
): StartBody {
    val name = displayName?.trim()?.takeIf(String::isNotEmpty)
    val validPrompt = caps.validPrompt(prompt)
    return when (mode) {
        CreateMode.Preset -> {
            val id = requireNotNull(presetId) { "preset mode requires a preset" }
            require(caps.presets.any { it.id == id }) { "unknown preset $id" }
            StartBody(displayName = name, preset = id, capabilities = null, prompt = validPrompt)
        }
        CreateMode.Atoms -> StartBody(
            displayName = name,
            preset = null,
            capabilities = caps.orderedValidated(selected, validPrompt),
            prompt = validPrompt,
        )
    }
}

fun buildPresetBody(
    caps: Capabilities,
    id: String,
    title: String,
    selected: Collection<String>,
    prompt: String?,
): PresetBody {
    val cleanId = id.trim()
    require(presetIdIsValid(cleanId)) { "preset id must start with a letter and use only lowercase letters, digits, _ and -" }
    val cleanTitle = title.trim()
    require(cleanTitle.isNotEmpty()) { "preset title must not be blank" }
    val validPrompt = caps.validPrompt(prompt)
    return PresetBody(
        id = cleanId,
        title = cleanTitle,
        capabilities = caps.orderedValidated(selected, validPrompt),
        doc = null,
        tools = null,
        prompt = validPrompt,
    )
}

private val PresetIdPattern = Regex("^[a-z][a-z0-9_-]*$")

fun presetIdIsValid(id: String): Boolean = PresetIdPattern.matches(id)
