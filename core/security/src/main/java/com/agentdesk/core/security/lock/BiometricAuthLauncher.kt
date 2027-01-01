package com.agentdesk.core.security.lock

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.agentdesk.core.security.keystore.KeyStoreManager

/**
 * Isolates AndroidX [BiometricPrompt] orchestration and hardware-backed
 * [BiometricPrompt.CryptoObject] challenge verification from [AppLockManager]'s
 * DataStore state and lockout tracking.
 */
internal object BiometricAuthLauncher {

    private val BIOMETRIC_CHALLENGE = "AGENTDESK_BIOMETRIC_UNLOCK_V1".toByteArray(Charsets.UTF_8)

    fun isBiometricAvailable(context: Context?): Boolean {
        val ctx = context ?: return false
        val manager = BiometricManager.from(ctx)
        return manager.canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG
                or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        ) == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun createBiometricCryptoObject(
        context: Context?,
        keyStoreManager: KeyStoreManager?
    ): BiometricPrompt.CryptoObject? {
        val ksm = keyStoreManager ?: (context?.let { KeyStoreManager(it) }) ?: KeyStoreManager(null)
        return try {
            val cipher = ksm.getBiometricCipher() ?: return null
            BiometricPrompt.CryptoObject(cipher)
        } catch (_: Throwable) {
            null
        }
    }

    fun authenticate(
        activity: FragmentActivity,
        cryptoObject: BiometricPrompt.CryptoObject?,
        onAuthSucceeded: () -> Unit,
        onAuthFailed: () -> Unit,
        onError: (String) -> Unit
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (cryptoObject != null) {
                        val cipher = result.cryptoObject?.cipher
                        val cryptoVerified = try {
                            cipher != null && cipher.doFinal(BIOMETRIC_CHALLENGE).isNotEmpty()
                        } catch (_: Throwable) {
                            false
                        }
                        if (!cryptoVerified) {
                            onAuthFailed()
                            return
                        }
                    }
                    onAuthSucceeded()
                }

                override fun onAuthenticationFailed() {
                    onAuthFailed()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onError(errString.toString())
                }
            }
        )

        val builder = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock AgentDesk")
            .setSubtitle("Confirm your identity to continue")

        if (cryptoObject != null) {
            builder.setNegativeButtonText("Use PIN")
            builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            prompt.authenticate(builder.build(), cryptoObject)
        } else {
            builder.setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG
                    or BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            prompt.authenticate(builder.build())
        }
    }
}
