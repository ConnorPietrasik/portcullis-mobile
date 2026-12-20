package top.pietrasik.portcullis.feature.servitor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.pietrasik.portcullis.core.ui.Slab
import top.pietrasik.portcullis.feature.servitor.models.DialogAnswerBody
import top.pietrasik.portcullis.feature.servitor.models.ExtensionDialog

/** The pending set, as last read. */
internal class PendingDialogs {

    private val _pending = mutableStateOf<List<ExtensionDialog>>(emptyList())

    val visible: List<ExtensionDialog>
        get() = _pending.value

    fun refresh(dialogs: List<ExtensionDialog>) {
        _pending.value = dialogs
    }

    fun answered(id: String) {
        _pending.value = _pending.value.filterNot { it.id == id }
    }

    /** A fork swaps the branch: its pending set belongs to the old one. */
    fun reset() {
        _pending.value = emptyList()
    }
}

/** Every pending dialog in one card, above the composer. */
@Composable
internal fun DialogCard(
    dialogs: PendingDialogs,
    answering: Set<String>,
    busy: Boolean,
    onAnswer: (ExtensionDialog, DialogAnswerBody) -> Unit,
) {
    val visible = dialogs.visible
    if (visible.isEmpty()) return
    Slab(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.servitor_dialogs), style = MaterialTheme.typography.titleSmall)
            visible.forEach { dialog ->
                key(dialog.id) {
                    DialogEntry(dialog, dialog.id in answering || busy, onAnswer)
                }
            }
        }
    }
}

@Composable
private fun DialogEntry(
    dialog: ExtensionDialog,
    answering: Boolean,
    onAnswer: (ExtensionDialog, DialogAnswerBody) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            dialog.title?.takeIf(String::isNotBlank) ?: dialog.method.value,
            style = MaterialTheme.typography.titleSmall,
        )
        dialog.message?.takeIf(String::isNotBlank)?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium)
        }
        when (dialog.method) {
            ExtensionDialog.Method.select -> dialog.options.orEmpty().forEach { option ->
                TextButton(enabled = !answering, onClick = { onAnswer(dialog, dialog.answer(value = option)) }) {
                    Text(option)
                }
            }

            ExtensionDialog.Method.confirm -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !answering, onClick = { onAnswer(dialog, dialog.answer(confirmed = true)) }) {
                    Text(stringResource(R.string.servitor_yes))
                }
                TextButton(enabled = !answering, onClick = { onAnswer(dialog, dialog.answer(confirmed = false)) }) {
                    Text(stringResource(R.string.servitor_no))
                }
            }

            ExtensionDialog.Method.input -> DialogText(
                dialog = dialog,
                answering = answering,
                singleLine = true,
                onAnswer = onAnswer,
            )

            ExtensionDialog.Method.editor -> DialogText(
                dialog = dialog,
                answering = answering,
                singleLine = false,
                onAnswer = onAnswer,
            )
        }
        TextButton(enabled = !answering, onClick = { onAnswer(dialog, dialog.answer(cancelled = true)) }) {
            Text(stringResource(R.string.servitor_cancel))
        }
    }
}

@Composable
private fun DialogText(
    dialog: ExtensionDialog,
    answering: Boolean,
    singleLine: Boolean,
    onAnswer: (ExtensionDialog, DialogAnswerBody) -> Unit,
) {
    var text by remember(dialog.id) { mutableStateOf(dialog.prefill.orEmpty()) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth(),
            enabled = !answering,
            singleLine = singleLine,
            minLines = if (singleLine) 1 else 4,
            placeholder = dialog.placeholder?.takeIf(String::isNotBlank)?.let { { Text(it) } },
        )
        Button(enabled = !answering, onClick = { onAnswer(dialog, dialog.answer(value = text)) }) {
            Text(stringResource(R.string.servitor_submit))
        }
    }
}

/** An answer is `value` for select/input/editor, `confirmed` for confirm, `cancelled` for Cancel. */
internal fun ExtensionDialog.answer(
    value: String? = null,
    confirmed: Boolean? = null,
    cancelled: Boolean = false,
): DialogAnswerBody = DialogAnswerBody(value = value, confirmed = confirmed, cancelled = cancelled)
