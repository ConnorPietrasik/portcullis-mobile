package top.pietrasik.portcullis.core.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * The palette is the launcher icon's, sampled from the art rather than chosen beside it: fire at
 * #3F0D77 over stone at #32313A, #0A0612 at the dark end. Both are lifted here to where they work
 * as a Material3 scheme, so the icon and the app are one identity.
 *
 * Fixed rather than taken from the wallpaper. Dynamic colour is off by decision, not by oversight.
 */

/** The fire, lifted until it is legible on a pale surface. */
private val FireLight = Color(0xFF4A1D8F)

/**
 * The fire lifted until it reads on near-black. Pastel is the wrong end of this: the icon's fire is
 * saturated against stone, and washed-out lavender is the wallpaper palette this app rejects.
 */
private val Ember = Color(0xFFA970FF)

/** Stone, lifted for the same reason. */
private val StoneLight = Color(0xFF4E4A5A)

/**
 * The wall the home screen is laid on: the launcher icon's masonry in the dark key, and the same
 * wall in limestone when the system is light. Mortar is a step darker than the blocks either way.
 */
internal data class Wall(val mortar: Color, val stoneLow: Color, val stoneHigh: Color)

private val WallDark = Wall(Color(0xFF222129), Color(0xFF2A2933), Color(0xFF3A3946))

private val WallLight = Wall(Color(0xFFA29BB0), Color(0xFFC6C1D0), Color(0xFFDAD6E1))

/** Which wall is behind the screen. [PortcullisTheme] provides it, so nothing else has to ask. */
internal val LocalWall = staticCompositionLocalOf { WallDark }

private val WarnDark = Color(0xFFE9A23B)
private val WarnLight = Color(0xFF8F5600)

internal val LocalWarn = staticCompositionLocalOf { WarnDark }

/**
 * The third colour a reading can be: not fine, and not broken either.
 *
 * Material has no slot for it — `tertiary` is a hue, not a warning — so amber is the palette's
 * rather than the scheme's, lifted off the stone the same way the fire is.
 */
@Composable
fun warnTone(): Color = LocalWarn.current

val PortcullisLight: ColorScheme = lightColorScheme(
    primary = FireLight,
    secondary = StoneLight,
)

val PortcullisDark: ColorScheme = darkColorScheme(
    primary = Ember,
    secondary = Color(0xFFCBC4D8),
)

@Composable
fun PortcullisTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalWall provides if (darkTheme) WallDark else WallLight,
        LocalWarn provides if (darkTheme) WarnDark else WarnLight,
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) PortcullisDark else PortcullisLight,
            content = content,
        )
    }
}
