package com.abhinavxt.newsforge.data

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Asks for a fingerprint, face or the phone's PIN before showing the app. Held for the process, so a rotation does not lock. */
class AppLock(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("app_lock", Context.MODE_PRIVATE)

    private val enabledState = MutableStateFlow(prefs.getBoolean(KEY_ON, false))
    val enabled: StateFlow<Boolean> = enabledState.asStateFlow()

    private val lockedState = MutableStateFlow(enabledState.value)
    val locked: StateFlow<Boolean> = lockedState.asStateFlow()

    private var leftAt: Long? = null

    /** False when the phone itself has no screen lock, so there is nothing to ask for. */
    fun available(): Boolean = app.getSystemService(KeyguardManager::class.java).isDeviceSecure

    fun left() {
        leftAt = SystemClock.elapsedRealtime()
    }

    /** Locks after more than [GRACE_MS] away: picking a file or reading a story in the browser should not. */
    fun returned() {
        val away = leftAt?.let { SystemClock.elapsedRealtime() - it } ?: return
        leftAt = null
        if (enabledState.value && away > GRACE_MS) lockedState.value = true
    }

    fun unlock(activity: Activity) {
        // The phone's own lock was removed since: insisting would shut the reader out of their data for good.
        if (!available()) lockedState.value = false
        else ask(activity, "Unlock NewsForge") { lockedState.value = false }
    }

    /** Turning it on or off both need the owner. */
    fun setEnabled(activity: Activity, on: Boolean) = ask(activity, if (on) "Turn on app lock" else "Turn off app lock") {
        prefs.edit().putBoolean(KEY_ON, on).apply()
        enabledState.value = on
    }

    private fun ask(activity: Activity, title: String, onSuccess: () -> Unit) {
        BiometricPrompt.Builder(activity).setTitle(title).setAllowedAuthenticators(ALLOWED).build().authenticate(
            CancellationSignal(), activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    // The PIN screen stops the activity; time spent on it is not time away.
                    leftAt = null
                    onSuccess()
                }
            },
        )
    }

    private companion object {
        const val KEY_ON = "on"
        const val GRACE_MS = 60_000L
        const val ALLOWED = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
    }
}
