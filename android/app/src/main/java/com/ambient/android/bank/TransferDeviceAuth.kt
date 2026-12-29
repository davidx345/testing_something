package com.ambient.android.bank

import android.app.Activity
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.atomic.AtomicBoolean

/** Ambient never receives the phone's unlock PIN, password or pattern. Android checks it. */
class TransferDeviceAuth {
    @Volatile private var cancellation: CancellationSignal? = null
    fun cancel() { cancellation?.cancel(); cancellation = null }
    fun authenticate(activity: Activity, request: TransferRequest, result: MethodChannel.Result, approve: () -> String) {
        cancel()
        check(activity.hasWindowFocus()) { "Open Ambient to authorize the transfer" }
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        check(activity.getSystemService(BiometricManager::class.java).canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS) {
            "Set a phone screen lock or supported biometric before authorizing payments"
        }
        val signal = CancellationSignal()
        cancellation = signal
        val completed = AtomicBoolean()
        val prompt = BiometricPrompt.Builder(activity).setTitle("Authorize this bank transfer")
            .setSubtitle("NGN " + request.amount + " to " + request.name)
            .setDescription(request.bank + " · " + request.account)
            .setAllowedAuthenticators(authenticators).setConfirmationRequired(true).build()
        prompt.authenticate(signal, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(authentication: BiometricPrompt.AuthenticationResult?) {
                if (!completed.compareAndSet(false, true)) return
                cancellation = null
                try {
                    check(authentication != null && authentication.authenticationType in setOf(
                        BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC,
                        BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL)) { "Android authentication was not verified" }
                    result.success(mapOf("token" to approve()))
                }
                catch (error: Exception) { result.error("TRANSFER_AUTH_EXPIRED", error.javaClass.simpleName, null) }
            }
            override fun onAuthenticationError(code: Int, message: CharSequence?) {
                if (!completed.compareAndSet(false, true)) return
                cancellation = null
                result.error("DEVICE_AUTH_" + code, message?.toString(), null)
            }
        })
    }
}
