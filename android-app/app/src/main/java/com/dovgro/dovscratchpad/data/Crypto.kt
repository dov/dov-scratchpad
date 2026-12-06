package com.dovgro.dovscratchpad.data

import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Message encryption, compatible with the web app (see docs/architecture.md, "Encrypted messages").
 *
 *     sp-enc1:<base64( salt[16] | iv[12] | AES-256-GCM ciphertext + 16-byte tag )>
 *
 * The key is PBKDF2-HMAC-SHA256(NFC(password) as UTF-8, salt, 200000 iterations, 32 bytes).
 * The server and the local database only ever see this text. Each device reuses one random [salt] (so a key is
 * derived once, not per message); the salt travels inside every message, so each one stands alone.
 */
class Crypto(private val salt: ByteArray = ByteArray(SALT).also { SecureRandom().nextBytes(it) }) {
    private val random = SecureRandom()
    private var password = ""
    private val keys = HashMap<String, SecretKeySpec>()        // salt (base64) -> derived key, for the current password
    private val plain = HashMap<String, String?>()             // ciphertext -> plaintext (null: could not be decrypted)
    private var mine: SecretKeySpec? = null                    // the key this device encrypts with (its own salt)

    val hasPassword get() = password.isNotEmpty()

    /** Sets the password; forgets everything derived from the old one. */
    @Synchronized fun setPassword(p: String) {
        val n = Normalizer.normalize(p, Normalizer.Form.NFC)
        if (n == password) return
        password = n; keys.clear(); plain.clear(); mine = null
    }

    private fun seal(data: ByteArray): ByteArray {
        check(hasPassword) { "no password" }
        val key = mine ?: key(salt).also { mine = it }
        val iv = ByteArray(IV).also(random::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)) }
        return salt + iv + c.doFinal(data)
    }

    private fun open(raw: ByteArray): ByteArray {
        val s = raw.copyOfRange(0, SALT)
        val key = keys.getOrPut(Base64.getEncoder().encodeToString(s)) { key(s) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, raw, SALT, IV)) }
        return c.doFinal(raw, SALT + IV, raw.size - SALT - IV)
    }

    /** A file's contents: `SPF1` + salt + iv + ciphertext + tag. */
    @Synchronized fun encryptBytes(data: ByteArray): ByteArray = BLOB_MAGIC.toByteArray() + seal(data)

    /** The file's contents, or null when there is no password, it is wrong, or the data is not an encrypted file. */
    @Synchronized fun decryptBytes(blob: ByteArray): ByteArray? {
        if (!hasPassword || blob.size < 4 + SALT + IV + 16 || !blob.copyOf(4).contentEquals(BLOB_MAGIC.toByteArray())) return null
        return try { open(blob.copyOfRange(4, blob.size)) } catch (e: Exception) { null }
    }

    /** [prefix] is [PREFIX] for a message's text or a file's note, [FILE_PREFIX] for the details of an encrypted file. */
    @Synchronized fun encrypt(text: String, prefix: String = PREFIX): String {
        val stored = prefix + Base64.getEncoder().encodeToString(seal(text.toByteArray(Charsets.UTF_8)))
        plain[stored] = text
        return stored
    }

    /** Derives the key now (it takes a moment), so that the first message is not slow. */
    fun warm() { if (hasPassword) encrypt("") }

    /** The plaintext, or null when there is no password, it is wrong, or the text is damaged. */
    @Synchronized fun decrypt(stored: String): String? {
        if (!hasPassword) return null
        return plain.getOrPut(stored) {
            try {
                String(open(Base64.getDecoder().decode(stored.substringAfter(':').trim())), Charsets.UTF_8)
            } catch (e: Exception) { null }
        }
    }

    private fun key(salt: ByteArray) = SecretKeySpec(pbkdf2(password.toByteArray(Charsets.UTF_8), salt, ITERATIONS), "AES")

    companion object {
        const val PREFIX = "sp-enc1:"
        const val FILE_PREFIX = "sp-encf1:"   // the text of an encrypted file: its name, type, size and note, as JSON
        const val BLOB_MAGIC = "SPF1"
        private const val SALT = 16
        private const val IV = 12
        private const val ITERATIONS = 200_000

        fun isEncrypted(text: String?) = text != null && text.startsWith(PREFIX)
        fun isEncryptedFile(text: String?) = text != null && text.startsWith(FILE_PREFIX)

        /** PBKDF2-HMAC-SHA256 over explicit bytes, so non-ASCII passwords cannot be encoded differently by a provider. */
        fun pbkdf2(password: ByteArray, salt: ByteArray, iterations: Int, length: Int = 32): ByteArray {
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(password, "HmacSHA256")) }
            val out = ByteArray(length)
            var block = 1
            var pos = 0
            while (pos < length) {
                mac.update(salt)
                mac.update(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
                var u = mac.doFinal()
                val t = u.copyOf()
                repeat(iterations - 1) {
                    u = mac.doFinal(u)
                    for (i in t.indices) t[i] = (t[i].toInt() xor u[i].toInt()).toByte()
                }
                val n = minOf(t.size, length - pos)
                System.arraycopy(t, 0, out, pos, n)
                pos += n; block++
            }
            return out
        }
    }
}
