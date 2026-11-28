package com.patronhubdevs.quicknotes.avernus

import com.patronhubdevs.quicknotes.crypto.Argon2Params
import com.patronhubdevs.quicknotes.crypto.BcArgon2Provider
import com.patronhubdevs.quicknotes.crypto.Crypto
import com.patronhubdevs.quicknotes.crypto.MiniJson
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Decrypts fixtures produced by the ORIGINAL Avernus Python implementation (tools/gen_avernus_fixtures.py). */
class AvernusFixtureTest {
    private val root = File(System.getProperty("fixtures.dir") ?: "../fixtures/avernus")
    private fun dir(n: String) = File(root, n).also { assertTrue("missing fixture $n", it.isDirectory) }
    private fun meta(n: String) = MiniJson.parse(File(dir(n), "meta.json").readText()) as Map<*, *>
    private fun expected(n: String): List<*> = MiniJson.parse(File(dir(n), "expected.json").readText(Charsets.UTF_8)) as List<*>
    private fun bytes(n: String, f: String) = File(dir(n), f).readBytes()

    private fun decrypt(n: String, password: String? = null): List<AvernusNote> {
        val m = meta(n)
        val kf = File(dir(n), "keyfile.bin").takeIf { it.exists() }?.readBytes()
        return AvernusReader.decrypt(bytes(n, "notes.enc"), bytes(n, "salt.bin"), (password ?: m["password"] as String).toCharArray(), kf)
    }

    private fun assertMatches(n: String) {
        val got = decrypt(n); val exp = expected(n)
        assertEquals("note count in $n", exp.size, got.size)
        exp.forEachIndexed { i, e ->
            e as Map<*, *>
            assertEquals("text[$i]", e["text"], got[i].text)
            assertEquals("title[$i]", e["title"], got[i].title)
            assertEquals("color[$i]", e["color"], got[i].color)
            assertEquals("pinned[$i]", e["pinned"], got[i].pinned)
            assertEquals("font[$i]", (e["font_size"] as Long).toInt(), got[i].fontSize)
        }
    }

    private fun assertFails(n: String, code: AvernusErrorCode, password: String? = null) {
        try { decrypt(n, password); fail("$n should fail with $code") }
        catch (e: AvernusException) { assertEquals("$n: ${e.message}", code, e.code) }
    }

    @Test fun kdfKnownAnswer() {
        val kat = MiniJson.parse(File(root, "kdf_kat.json").readText()) as Map<*, *>
        val salt = (kat["salt_hex"] as String).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val enc = BcArgon2Provider.argon2id((kat["password"] as String).toByteArray(), salt, AvernusFormat.ARGON2, 32)
        assertEquals(kat["enc_key_hex"], enc.toHex())
        val okm = Crypto.hkdf("HmacSHA384", enc, salt, AvernusFormat.HKDF_INFO, 80)
        assertEquals(kat["auth_key_hex"], okm.copyOfRange(32, 80).toHex())
    }

    @Test fun empty()    { assertMatches("empty"); assertEquals(0, decrypt("empty").size) }
    @Test fun single()   = assertMatches("single")
    @Test fun multiple() = assertMatches("multiple")
    @Test fun unicodeFilipinoEmojiMultiline() {
        assertMatches("unicode")
        val t = decrypt("unicode")[0].text
        assertTrue(t.contains("Ñandú") && t.contains("💙") && t.contains("🇵🇭") && t.contains("\n"))
    }
    @Test fun longNote()  { assertMatches("long"); assertTrue(decrypt("long")[0].text.length > 150_000) }
    @Test fun specialChars() = assertMatches("special")
    @Test fun chacha20Variant() = assertMatches("chacha20")
    @Test fun keyfileVariant()  = assertMatches("keyfile")

    @Test fun wrongPassword()      = assertFails("wrong_password", AvernusErrorCode.INTEGRITY_OR_WRONG_PASSWORD)
    @Test fun wrongPasswordOnGood() = assertFails("multiple", AvernusErrorCode.INTEGRITY_OR_WRONG_PASSWORD, "not-the-password")
    @Test fun missingKeyfileRejected() {
        try { AvernusReader.decrypt(bytes("keyfile", "notes.enc"), bytes("keyfile", "salt.bin"), "Mabuhay!Pass-2026".toCharArray(), null); fail() }
        catch (e: AvernusException) { assertEquals(AvernusErrorCode.INTEGRITY_OR_WRONG_PASSWORD, e.code) }
    }
    @Test fun corruptedCiphertext() = assertFails("corrupt_ciphertext", AvernusErrorCode.INTEGRITY_OR_WRONG_PASSWORD)
    @Test fun corruptedHmac()       = assertFails("corrupt_hmac", AvernusErrorCode.INTEGRITY_OR_WRONG_PASSWORD)
    @Test fun modifiedNonce()       = assertFails("modified_nonce", AvernusErrorCode.INTEGRITY_OR_WRONG_PASSWORD)
    @Test fun modifiedCipherId()    = assertFails("modified_cipher", AvernusErrorCode.INTEGRITY_OR_WRONG_PASSWORD)
    /** Avernus does not authenticate the profile byte; documented behaviour must match. */
    @Test fun modifiedProfileByteIgnoredLikeAvernus() = assertMatches("modified_profile")
    @Test fun unsupportedVersion()  = assertFails("unsupported_version", AvernusErrorCode.UNSUPPORTED_VERSION)
    @Test fun unsupportedCipher()   = assertFails("unsupported_cipher", AvernusErrorCode.UNSUPPORTED_CIPHER)
    @Test fun badMagic()            = assertFails("bad_magic", AvernusErrorCode.BAD_MAGIC)
    @Test fun truncated()           = assertFails("truncated", AvernusErrorCode.TOO_SHORT)

    @Test fun detection() {
        assertEquals(DetectedKind.CVBF_V4_ENCRYPTED, AvernusDetector.detect(bytes("multiple", "notes.enc")).kind)
        assertEquals(DetectedKind.CVBF_UNSUPPORTED_VERSION, AvernusDetector.detect(bytes("unsupported_version", "notes.enc")).kind)
        assertEquals(DetectedKind.UNKNOWN, AvernusDetector.detect("hello".toByteArray()).kind)
        assertEquals(DetectedKind.PLAINTEXT_NOTES_JSON, AvernusDetector.detect(File(dir("plaintext_json"), "notes.json").readBytes()).kind)
    }

    @Test fun plaintextNotesJson() {
        val got = AvernusReader.parsePlaintext(File(dir("plaintext_json"), "notes.json").readBytes())
        val exp = expected("plaintext_json")
        assertEquals(exp.size, got.size)
        assertEquals((exp[0] as Map<*, *>)["text"], got[0].text)
    }

    @Test fun neverModifiesSource() {
        val f = File(dir("multiple"), "notes.enc"); val before = f.readBytes(); val ts = f.lastModified()
        decrypt("multiple")
        assertArrayEquals(before, f.readBytes()); assertEquals(ts, f.lastModified())
    }

    @Test fun invalidSaltAndEmptyPassword() {
        try { AvernusReader.decrypt(bytes("single", "notes.enc"), ByteArray(4), "x".toCharArray()); fail() } catch (e: AvernusException) { assertEquals(AvernusErrorCode.INVALID_SALT, e.code) }
        try { AvernusReader.decrypt(bytes("single", "notes.enc"), bytes("single", "salt.bin"), CharArray(0)); fail() } catch (e: AvernusException) { assertEquals(AvernusErrorCode.EMPTY_PASSWORD, e.code) }
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
