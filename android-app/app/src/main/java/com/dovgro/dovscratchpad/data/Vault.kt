package com.dovgro.dovscratchpad.data

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keeps the encryption password under a hardware-backed key that needs a fingerprint (or, from Android 11, the
 * screen lock) for every use. The fingerprint only releases the password on this phone; messages are still
 * encrypted with a key derived from the password, so the web app and other phones are unaffected.
 */
object Vault {
    private const val ALIAS = "scratchpad_vault"
    private val AUTH = if (Build.VERSION.SDK_INT >= 30) BIOMETRIC_STRONG or DEVICE_CREDENTIAL else BIOMETRIC_STRONG

    fun available(activity: FragmentActivity) =
        BiometricManager.from(activity).canAuthenticate(AUTH) == BiometricManager.BIOMETRIC_SUCCESS

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun newKey(): SecretKey {
        store().deleteEntry(ALIAS)
        val b = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= 30) b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(b.build()) }.generateKey()
    }

    private fun prompt(activity: FragmentActivity, title: String, cipher: Cipher, onOk: (Cipher) -> Unit, onFail: (String) -> Unit) {
        val info = BiometricPrompt.PromptInfo.Builder().setTitle(title).setAllowedAuthenticators(AUTH)
            .apply { if (AUTH and DEVICE_CREDENTIAL == 0) setNegativeButtonText("Cancel") }.build()
        BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                try { onOk(result.cryptoObject!!.cipher!!) } catch (e: Exception) { onFail(e.message ?: "failed") }
            }
            override fun onAuthenticationError(code: Int, msg: CharSequence) {
                // Cancelling is not an error worth a message.
                if (code != BiometricPrompt.ERROR_USER_CANCELED && code != BiometricPrompt.ERROR_NEGATIVE_BUTTON && code != BiometricPrompt.ERROR_CANCELED) onFail(msg.toString())
            }
        }).authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    /** Makes a new key and, after a fingerprint check, encrypts [password] with it: (iv, ciphertext). */
    fun enroll(activity: FragmentActivity, password: String, onDone: (Pair<ByteArray, ByteArray>) -> Unit, onFail: (String) -> Unit) {
        val cipher = try { Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, newKey()) } }
        catch (e: Exception) { return onFail(e.message ?: "failed") }
        prompt(activity, "Protect the encryption password", cipher, { c ->
            onDone(c.iv to c.doFinal(password.toByteArray(Charsets.UTF_8)))
        }, onFail)
    }

    /** After a fingerprint check, the password stored by [enroll]. [onInvalid] when the key is gone (fingerprints changed). */
    fun unlock(activity: FragmentActivity, blob: Pair<ByteArray, ByteArray>, onDone: (String) -> Unit, onInvalid: () -> Unit, onFail: (String) -> Unit) {
        val cipher = try {
            val key = store().getKey(ALIAS, null) as? SecretKey ?: return onInvalid()
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob.first)) }
        } catch (e: KeyPermanentlyInvalidatedException) { return onInvalid() }
        catch (e: Exception) { return onFail(e.message ?: "failed") }
        prompt(activity, "Unlock encrypted messages", cipher, { c -> onDone(String(c.doFinal(blob.second), Charsets.UTF_8)) }, onFail)
    }
}
