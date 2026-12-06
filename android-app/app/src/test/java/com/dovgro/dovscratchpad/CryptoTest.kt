package com.dovgro.dovscratchpad

import com.dovgro.dovscratchpad.data.Crypto
import org.junit.Assert.*
import org.junit.Test

class CryptoTest {
    // Made by the web app (WebCrypto) with this password; the Python tool decrypts it too.
    private val password = "סיסמה-pässword"
    private val fromWeb = "sp-enc1:fmJ771KFdRT7XTuWObFe7y0v4Iccp7CX7bVsvQFycIizfaLLpiN68eR89/YWC7mEQlHZwP1eNtPro3V5ypEVfAs="
    private val text = "שלום world\n* item"

    private fun crypto(pw: String) = Crypto().apply { setPassword(pw) }

    @Test fun decryptsWhatTheWebAppWrote() {
        assertEquals(text, crypto(password).decrypt(fromWeb))
    }

    @Test fun roundTripsAndIsRandomised() {
        val c = crypto("secret")
        val a = c.encrypt(text); val b = c.encrypt(text)
        assertTrue(Crypto.isEncrypted(a))
        assertNotEquals(a, b)                                    // a fresh IV every time
        assertEquals(text, Crypto().apply { setPassword("secret") }.decrypt(a))   // another device, no shared state
        assertEquals(text, Crypto().apply { setPassword("secret") }.decrypt(b))
    }

    @Test fun wrongOrMissingPasswordGivesNull() {
        assertNull(crypto("nope").decrypt(fromWeb))
        assertNull(Crypto().decrypt(fromWeb))
        assertNull(crypto(password).decrypt("sp-enc1:AAAA"))     // damaged
    }

    @Test fun changingThePasswordLocksOldMessages() {
        val c = crypto("one")
        val m = c.encrypt("hi")
        assertEquals("hi", c.decrypt(m))
        c.setPassword("two")
        assertNull(c.decrypt(m))
        c.setPassword("one")
        assertEquals("hi", c.decrypt(m))
    }

    @Test fun passwordIsNormalised() {
        // "é" as one code point or as e + combining accent is the same password.
        val m = crypto("café").encrypt("x")
        assertEquals("x", crypto("café").decrypt(m))
    }

    @Test fun pbkdf2MatchesTheRfcVector() {
        // RFC 7914 section 11: PBKDF2-HMAC-SHA-256, "passwd" / "salt", c=1, dkLen=64 (first 32 bytes checked).
        val k = Crypto.pbkdf2("passwd".toByteArray(), "salt".toByteArray(), 1, 64)
        assertEquals("55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc", k.take(32).joinToString("") { "%02x".format(it) })
    }

    // An encrypted file made by the web app: contents ("SPF1" blob, 300 bytes: i % 251, first byte 0x89) and details.
    private val fileBlob = "U1BGMSzWNkZC8J+kgomYTRFXjeMEso77f20E0OHE9IT228aJBz9F1j6rbuMImDvC2gpCw2kGi66UORWDrhVTUNZ1z4ibirmJv/dAsvfUMI1LBfwktkyS11/bbt/spdlvRLS3ACoZ2n8+7z3dM30+3gyBUwLRkRZUTpw1+YwZ2dvzYATJmUO1CELDjYpqKwRlOwBAdIKDKDMElBNBEnkhL9DbvrCbnzirF5hEE/N+kBCZT1Z374gacYC9qvsT63Giyei6VbTBMVzEVFw2vZ19n5UlcJeG9xsRbv1e01W3T4U56BRYt3VNbIfatNW6Qi7DJOXSx49g5SsTKfTQmA+2GBb5MQcg7ilQStxLHAXwCmJim904xUt48XpxvodZJcU/fRbFAf2Dq1WZWlU3sN+Qqtzjf+m+8+wzCPRNAN6WOwnKjbT1OT0MihMBiSVUQBqlLzwizQ7ysBrIeXE9"
    private val fileDetails = "sp-encf1:LNY2RkLwn6SCiZhNEVeN40Z7g6Kkj6vWaXj5H+wD7ddxNlskSABTSZf4gpwRjdglDeaEgeexIrKNna89Jn1Sr7Kj/Xc+qAOaFKe2HPXhracGCi9MXqea0a6ztvXnAI+ZYrOMj5BhSSFJVznjKfBAmeoUimLaL0CZxZeP"

    @Test fun decryptsAnEncryptedFileFromTheWebApp() {
        val c = crypto(password)
        val data = c.decryptBytes(java.util.Base64.getDecoder().decode(fileBlob))!!
        assertEquals(300, data.size)
        assertEquals(0x89.toByte(), data[0])
        assertEquals((299 % 251).toByte(), data[299])
        assertTrue(Crypto.isEncryptedFile(fileDetails))
        val meta = org.json.JSONObject(c.decrypt(fileDetails)!!)
        assertEquals("שלום.bin", meta.getString("name"))
        assertEquals("n", meta.getString("note"))
    }

    @Test fun fileRoundTripAndRejections() {
        val c = crypto("secret")
        val blob = c.encryptBytes(ByteArray(1000) { it.toByte() })
        assertEquals("SPF1", String(blob, 0, 4))
        assertArrayEquals(ByteArray(1000) { it.toByte() }, crypto("secret").decryptBytes(blob))
        assertNull(crypto("other").decryptBytes(blob))
        assertNull(c.decryptBytes(ByteArray(100)))                         // not an encrypted file
        assertNull(c.decryptBytes(blob.copyOf(blob.size - 1)))             // truncated: the tag fails
        // a message's text and a file's details use different prefixes but the same scheme
        assertTrue(c.encrypt("{}", Crypto.FILE_PREFIX).startsWith("sp-encf1:"))
        assertFalse(Crypto.isEncrypted(c.encrypt("{}", Crypto.FILE_PREFIX)))
    }
}
