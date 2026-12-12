package top.pietrasik.portcullis.core.auth

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.biometric.AuthenticationRequest
import androidx.biometric.AuthenticationResult
import androidx.biometric.AuthenticationResultLauncher
import androidx.biometric.BiometricManager
import androidx.biometric.registerForAuthenticationResult

/** Whether the device can satisfy the gate the vault's key was made with. */
enum class UnlockAvailability {
    /** A biometric, with the device credential behind it. */
    Available,

    /** No biometric and no screen lock, so a gated key could never open. */
    Unavailable,
}

/**
 * Opens the authentication window that [KeystoreSessionStore]'s key waits on.
 *
 * The prompt grants nothing itself — success only makes the key usable for a while, so the caller
 * retries the vault operation afterwards. Check [availability] before offering this: a device that
 * cannot authenticate cannot open the window either.
 *
 * The launcher is built on the Activity Result API, so it is registered while the activity is being
 * created and launched later.
 */
class SessionUnlock private constructor(
    private val launcher: AuthenticationResultLauncher,
) {

    companion object {
        fun register(
            activity: ComponentActivity,
            onResult: (AuthenticationResult) -> Unit,
        ): SessionUnlock = SessionUnlock(
            activity.registerForAuthenticationResult { onResult(it) },
        )

        fun availability(context: Context): UnlockAvailability {
            val allowed = BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
            val status = BiometricManager.from(context).canAuthenticate(allowed)
            return if (status == BiometricManager.BIOMETRIC_SUCCESS) {
                UnlockAvailability.Available
            } else {
                UnlockAvailability.Unavailable
            }
        }
    }

    fun launch(title: String, subtitle: String) {
        launcher.launch(
            AuthenticationRequest.Biometric.Builder(
                title = title,
                authFallbacks = arrayOf(AuthenticationRequest.Biometric.Fallback.DeviceCredential),
            )
                .setSubtitle(subtitle)
                .build(),
        )
    }

    fun cancel() = launcher.cancel()
}
