package top.pietrasik.portcullis.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CoroutineScope

/**
 * Runs [block] while the activity holding it is started — the app in the foreground — and again each
 * time it comes back.
 *
 * Leaving a screen cancels [block] through composition; this is the other half, because one that is
 * backgrounded keeps its coroutines and its sockets until the system decides otherwise. Started
 * rather than resumed: the shade, a permission dialog and split-screen all pause a screen nobody
 * has hidden.
 */
@Composable
fun OnScreenEffect(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, *keys) { owner.repeatOnLifecycle(Lifecycle.State.STARTED, block) }
}
