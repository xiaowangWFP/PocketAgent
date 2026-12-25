package com.pocketagent.ui.common

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat

/**
 * Zero-dependency device biometric / screen-lock credential verification helper
 * used when upgrading PocketAgent into Mode 4 (UNRESTRICTED).
 */
object DeviceAuthHelper {

    sealed interface AuthResult {
        data object Verified : AuthResult
        data object Cancelled : AuthResult
        data object FallbackDialogRequired : AuthResult
        data class Error(val message: String) : AuthResult
    }

    fun authenticateForUnrestricted(
        context: Context,
        title: String = "解锁「4 档 · 无限制执行」",
        subtitle: String = "请验证本人身份（隐私护盾仍默认屏蔽密码/验证码/密钥）",
        onResult: (AuthResult) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            onResult(AuthResult.FallbackDialogRequired)
            return
        }
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (km == null || !km.isDeviceSecure) {
            onResult(AuthResult.FallbackDialogRequired)
            return
        }
        runCatching {
            val builder = BiometricPrompt.Builder(context)
                .setTitle(title)
                .setSubtitle(subtitle)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val allowed = BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
                builder.setAllowedAuthenticators(allowed)
            } else {
                @Suppress("DEPRECATION")
                builder.setDeviceCredentialAllowed(true)
            }

            val prompt = builder.build()
            val executor = ContextCompat.getMainExecutor(context)
            val signal = CancellationSignal()
            prompt.authenticate(
                signal,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        onResult(AuthResult.Verified)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        when (errorCode) {
                            BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED,
                            BiometricPrompt.BIOMETRIC_ERROR_CANCELED -> onResult(AuthResult.Cancelled)
                            BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS,
                            BiometricPrompt.BIOMETRIC_ERROR_NO_DEVICE_CREDENTIAL,
                            BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT,
                            BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE -> onResult(AuthResult.FallbackDialogRequired)
                            else -> onResult(AuthResult.Error(errString?.toString().orEmpty().ifBlank { "身份验证失败" }))
                        }
                    }
                }
            )
        }.onFailure {
            onResult(AuthResult.FallbackDialogRequired)
        }
    }
}
