package top.pietrasik.portcullis

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.scene.Scene
import androidx.navigationevent.NavigationEvent

// A crossfade mixes two full screens, and both are text, so the halfway frame is two screens
// readable at once. Here one screen moves and the other does not.

/** The arriving screen slides in opaque from the right, over the one leaving. */
internal val forwardTransition: AnimatedContentTransitionScope<Scene<NavKey>>.() -> ContentTransform = {
    ContentTransform(
        targetContentEnter = slideInHorizontally(tween(FORWARD_MS, easing = LinearOutSlowInEasing)) { it },
        initialContentExit = ExitTransition.None,
    )
}

/** The screen leaving slides off to the right, and the one beneath it is revealed. */
internal val backTransition: AnimatedContentTransitionScope<Scene<NavKey>>.() -> ContentTransform = {
    revealAwayFrom(right = true)
}

/**
 * The same back for a gesture, told which edge it started from: the screen leaves away from that
 * edge, so it drags the way the finger goes. A back with no edge leaves as if from the left one.
 */
internal val predictiveBackTransition: AnimatedContentTransitionScope<Scene<NavKey>>.(Int) -> ContentTransform = { edge ->
    revealAwayFrom(right = edge != NavigationEvent.EDGE_RIGHT)
}

private fun AnimatedContentTransitionScope<Scene<NavKey>>.revealAwayFrom(right: Boolean): ContentTransform =
    ContentTransform(
        targetContentEnter = EnterTransition.None,
        initialContentExit = slideOutHorizontally(tween(BACK_MS, easing = Accelerate)) {
            if (right) it else -it
        },
        // The target is placed last and therefore on top; the screen leaving has to be the one above
        // it, or it slides away underneath the screen it is revealing.
        targetContentZIndex = BELOW_TARGET,
    )

private const val FORWARD_MS = 250
private const val BACK_MS = 200

/** Under the content AnimatedContent places last. */
private const val BELOW_TARGET = -1f

/** M3's standard accelerate, which Compose does not ship. */
private val Accelerate = CubicBezierEasing(0.3f, 0f, 1f, 1f)
