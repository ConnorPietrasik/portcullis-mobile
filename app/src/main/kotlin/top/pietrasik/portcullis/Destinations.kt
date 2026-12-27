package top.pietrasik.portcullis

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/**
 * Destinations inside a signed-in session.
 *
 * Signing in is not one of them: the gate is app state, and nothing below is reachable without a
 * session, so a back stack that could hold [Login] would only describe a state that cannot exist.
 *
 * Keys are `@Serializable` because `rememberNavBackStack` saves the stack through a
 * `PolymorphicSerializer`, and an unserializable key throws on the first rotation.
 */
@Serializable data object Home : NavKey

/** The home screen's own poll intervals; reached by the gear in its title. */
@Serializable data object HomeSettings : NavKey

@Serializable data object Panel : NavKey

/** The panel's poll intervals; reached by the gear in its title. */
@Serializable data object PanelSettings : NavKey

@Serializable data object Gen : NavKey

/**
 * Reached from the gen screen, so these are entries of their own rather than popups over [Gen]: the
 * composer is a form and settings a page, and neither has room in a fold.
 */
@Serializable data object GenCompose : NavKey

@Serializable data object GenSettings : NavKey

@Serializable data object Servitor : NavKey

@Serializable data object ServitorCreate : NavKey

/** One session's transcript; [name] as of the tap, for the title before the snapshot lands. */
@Serializable data class ServitorSession(val sid: String, val name: String) : NavKey

/** One session's files; [name] as of the tap, for the title before the listing lands. */
@Serializable data class ServitorFiles(val sid: String, val name: String) : NavKey

/** One session's browser, reached from the globe in its title. */
@Serializable data class ServitorBrowser(val sid: String) : NavKey

/** One session's settings, reached by tapping its title. */
@Serializable data class ServitorSessionSettings(val sid: String) : NavKey

/** The keep and library shelves, across sessions. */
@Serializable data object ServitorShelves : NavKey

/** The learnings queue, across sessions. */
@Serializable data object ServitorLearnings : NavKey

/** The picture tool: local work, but it rides the same stack as everything else. */
@Serializable data object Shrink : NavKey

/**
 * The session a key belongs to, or null for the keys that belong to none. A release is reported by
 * session id, so the stack has to be asked whether its top is that same session rather than merely
 * one of them.
 */
internal fun NavKey?.sidOf(): String? =
    when (this) {
        is ServitorSession -> sid
        is ServitorFiles -> sid
        is ServitorBrowser -> sid
        is ServitorSessionSettings -> sid
        else -> null
    }
