package top.pietrasik.portcullis

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.autofill.contentType
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.pietrasik.portcullis.core.auth.Authelia
import top.pietrasik.portcullis.core.auth.LoginStep
import top.pietrasik.portcullis.core.auth.Refusal
import top.pietrasik.portcullis.core.auth.SessionCookieJar
import top.pietrasik.portcullis.core.auth.SessionLockedException
import top.pietrasik.portcullis.core.ui.ScaffoldScreen

/**
 * Authelia's portal: a password, then a TOTP code when the account has a second factor.
 *
 * Every call blocks on the network, so they run off the main thread. The session key can refuse a
 * save while its authentication window is shut, which leaves the sign-in unfinished rather than
 * wrong — the fields still hold what was typed, so unlocking and signing in again is the whole
 * recovery.
 */
@Composable
internal fun LoginScreen(
    authelia: Authelia,
    cookies: SessionCookieJar,
    onSignedIn: () -> Unit,
    onUnlock: () -> Unit,
) {
    var username by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    val password = remember { TextFieldState() }
    var awaitingCode by rememberSaveable { mutableStateOf(false) }
    var failure by rememberSaveable { mutableStateOf<Int?>(null) }
    var vaultLocked by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // A refusal belongs to the attempt that produced it, not to what is being typed now.
    LaunchedEffect(username, password.text) { failure = null }

    fun signIn() {
        busy = true
        scope.launch {
            val attempt = withContext(Dispatchers.IO) {
                runCatching {
                    if (awaitingCode) authelia.secondFactorTotp(code)
                    else authelia.firstFactor(username, password.text.toString(), true)
                }
            }
            busy = false
            attempt.fold(
                onSuccess = { step ->
                    // The jar saves inside the call, so a window that shut mid-sign-in leaves the
                    // session valid here and missing at rest: unfinished, not wrong.
                    vaultLocked = step is LoginStep.Authenticated &&
                        cookies.persistFailure is SessionLockedException
                    failure = null
                    when (step) {
                        // A password alone leaves the session at level 1, which the edge rejects.
                        is LoginStep.NeedsSecondFactor -> awaitingCode = true
                        LoginStep.Authenticated -> if (!vaultLocked) onSignedIn()
                        is LoginStep.Failed -> failure = step.refusal.message()
                    }
                },
                // Authelia reports a refused sign-in and a dead portal as Failed steps, so anything
                // thrown here is unexpected rather than a state to report.
                onFailure = { failure = R.string.sign_in_failed },
            )
        }
    }

    ScaffoldScreen(title = stringResource(R.string.sign_in)) {
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text(stringResource(R.string.username)) },
            // Without a content type the field is not an autofill target at all, and the manager
            // puts the password wherever it can find a field.
            modifier = Modifier.contentType(ContentType.Username),
            enabled = !busy && !awaitingCode,
            singleLine = true,
        )
        OutlinedSecureTextField(
            state = password,
            label = { Text(stringResource(R.string.password)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.contentType(ContentType.Password),
            enabled = !busy && !awaitingCode,
        )
        if (awaitingCode) {
            OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                label = { Text(stringResource(R.string.totp)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                enabled = !busy,
                singleLine = true,
            )
        }

        failure?.let { Text(text = stringResource(it)) }

        Button(onClick = ::signIn, enabled = !busy) {
            Text(stringResource(if (busy) R.string.signing_in else R.string.sign_in))
        }
        if (vaultLocked) {
            Text(text = stringResource(R.string.vault_locked))
            TextButton(onClick = onUnlock) { Text(stringResource(R.string.unlock)) }
        }
    }
}

private fun Refusal.message(): Int = when (this) {
    Refusal.BadCredentials -> R.string.sign_in_bad_credentials
    Refusal.BadCode -> R.string.sign_in_bad_code
    Refusal.RateLimited -> R.string.sign_in_rate_limited
    Refusal.Server -> R.string.sign_in_server
    Refusal.Unreachable -> R.string.sign_in_unreachable
}
