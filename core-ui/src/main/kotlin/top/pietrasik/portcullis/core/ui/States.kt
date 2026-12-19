package top.pietrasik.portcullis.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * What a section shows when it has no content: nothing has arrived yet, something arrived and it
 * was empty, or the last attempt failed.
 *
 * The treatment is here so the polled endpoints do not each invent one. The wording is the
 * caller's, because the caller is the only thing that knows which endpoint went quiet.
 */

@Composable
fun LoadingState(message: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun EmptyState(message: String) {
    Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun ErrorState(message: String) {
    Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
}

/** Which of the three one endpoint is showing: its body, its refusal, or the wait for it. */
@Composable
fun <T> ReadingState(body: T?, refusal: String?, waiting: String, content: @Composable (T) -> Unit) {
    when {
        body != null -> content(body)
        refusal != null -> ErrorState(refusal)
        else -> LoadingState(waiting)
    }
}
