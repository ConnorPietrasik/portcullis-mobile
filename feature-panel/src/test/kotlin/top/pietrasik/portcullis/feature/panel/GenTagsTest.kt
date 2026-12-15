package top.pietrasik.portcullis.feature.panel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * What a tag is, read the way the store reads it — the rules the phone mirrors so a chip and the
 * record cannot disagree about a name.
 */
class GenTagsTest {

    @Test
    fun `a typed name is normalized the way the store normalizes it`() {
        assertEquals("golden-hour", normTag("Golden Hour"))
        assertEquals("golden-hour", normTag("  golden_hour "))
        assertEquals("fox", normTag("fox"))
    }

    // One field is how names arrive at create, and a comma is the only thing that separates them —
    // a space belongs to the name around it.
    @Test
    fun `a field's text is the names it holds`() {
        assertEquals(listOf("golden-hour", "portrait"), tagNames("Golden Hour, portrait"))
        assertEquals(listOf("fox-snow"), tagNames("fox snow"))
        // A repeat is one name, and a trailing separator is nothing.
        assertEquals(listOf("fox"), tagNames("fox, fox ,"))
        assertEquals(emptyList<String>(), tagNames("   "))
    }

    @Test
    fun `the gate is the whole list, not just its first name`() {
        assertTrue(tagsTyped(listOf("fox", "golden-hour")))
        assertFalse(tagsTyped(listOf("two words")))
    }

    // The gate is create's own, so a name it would refuse is said here rather than costing a request.
    @Test
    fun `the gate is letters, digits and hyphens, at most 32`() {
        assertTrue(tagTyped("golden-hour"))
        assertTrue(tagTyped("krea2"))
        assertTrue(tagTyped("a".repeat(32)))
        assertFalse(tagTyped("a".repeat(33)))
        assertFalse(tagTyped("two words"))
        assertFalse(tagTyped("-fox"))
        assertFalse(tagTyped("fox-"))
        assertFalse(tagTyped("fox--snow"))
        assertFalse(tagTyped("fox_snow"))
    }

    // The picker offers the store's own vocabulary — most used first, as the overview orders it — and
    // nothing the job already carries.
    @Test
    fun `the suggestions are the vocabulary's, less what the job carries`() {
        val vocab = linkedMapOf("fox" to 12, "snow" to 9, "portrait" to 2)

        assertEquals(listOf("fox", "snow", "portrait"), tagSuggestions(emptyList(), vocab, ""))
        assertEquals(listOf("fox", "portrait"), tagSuggestions(listOf("snow"), vocab, ""))
        // Typing narrows to the names it starts with, and the typed text is normalized first.
        assertEquals(listOf("fox"), tagSuggestions(emptyList(), vocab, "FO"))
        assertEquals(emptyList<String>(), tagSuggestions(emptyList(), vocab, "zebra"))
    }

    // The mark is provenance, not opinion: a name the pass contributed and no other.
    @Test
    fun `only the names a pass contributed are marked`() {
        val job = listOf("fox", "snow", "night")

        assertEquals(setOf("fox", "night"), autoTags(job, listOf("fox", "night")))
        // A record written before the feature, or one the pass added nothing to, marks no chip.
        assertEquals(emptySet<String>(), autoTags(job, null))
        assertEquals(emptySet<String>(), autoTags(job, emptyList()))
    }
}
