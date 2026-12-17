package top.pietrasik.portcullis.feature.panel

/** A typed name in the stored form: trimmed, lowercased, and whitespace runs and underscores folded. */
internal fun normTag(value: String): String = value.trim().lowercase().replace(Spacing, "-")

/** Whether create would take [name] as it stands. */
internal fun tagTyped(name: String): Boolean = name.length <= TagMax && Slug.matches(name)

/**
 * The names one field's text holds, de-duplicated in the order they were typed.
 *
 * A comma separates and a space does not: [normTag] folds a space into a hyphen, so `Golden Hour` is
 * one name and splitting on whitespace first would shred it into two.
 */
internal fun tagNames(typed: String): List<String> =
    typed.split(Separator).map(::normTag).filter(String::isNotEmpty).distinct()

/** Whether create would take [names]: every one of them a tag. */
internal fun tagsTyped(names: List<String>): Boolean = names.all(::tagTyped)

/**
 * The names the picker can offer: the store's vocabulary, which already arrives most-used first, less
 * the ones [carried] has and — while something is typed — anything it does not start with.
 */
internal fun tagSuggestions(carried: List<String>, vocab: Map<String, Int>, typed: String): List<String> {
    val prefix = normTag(typed)
    return vocab.keys.filter { it !in carried && it.startsWith(prefix) }
}

/** The names [job] carries that this pass contributed — the chips that wear the auto mark. */
internal fun autoTags(job: List<String>, added: List<String>?): Set<String> =
    job.filter { it in added.orEmpty() }.toSet()

/** Tags to a row, so a chip list wraps rather than running off the edge. */
internal const val TagsPerRow = 3

/** What marks a name a pass selected rather than someone typed. */
internal const val AUTO_MARK = "✦"

private val Spacing = Regex("""[\s_]+""")
private val Slug = Regex("""[a-z0-9]+(?:-[a-z0-9]+)*""")

/** The one separator a field's names are split on. */
private const val Separator = ","
private const val TagMax = 32
