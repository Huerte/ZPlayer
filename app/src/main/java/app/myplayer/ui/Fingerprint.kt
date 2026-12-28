// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.ui

import android.app.Activity
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal

/** The system fingerprint dialog. Offered from Android 10, where the phone can say whether one is enrolled. */
class Fingerprint(private val activity: Activity) {
    val available: Boolean = Build.VERSION.SDK_INT >= 29 && activity.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT) &&
        @Suppress("DEPRECATION") (activity.getSystemService(BiometricManager::class.java).canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS)

    fun ask(onOk: () -> Unit) {
        if (!available || Build.VERSION.SDK_INT < 29) return
        BiometricPrompt.Builder(activity).setTitle("Open private folder")
            .setNegativeButton("Use PIN", activity.mainExecutor) { _, _ -> }.build()
            .authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onOk()
            })
    }
}
