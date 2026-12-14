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

@Serializable data object Panel : NavKey

@Serializable data object Gen : NavKey

/** Reached from the gen screen's gear, so it is an entry of its own rather than a popup over [Gen]. */
@Serializable data object GenSettings : NavKey

@Serializable data object Servitor : NavKey
