package com.patronhubdevs.quicknotes.crypto

import java.io.ByteArrayOutputStream

/**
 * One-time backup (recovery) codes: 10 codes of 20 Crockford-base32 characters = 100 bits of CSPRNG entropy each.
 * Because every code is a high-entropy random secret, its key is derived with HKDF-SHA256 (no password stretching needed);
 * an attacker holding the slot file would still face 2^100 guesses per slot.
 */
object RecoveryCodes {
    const val COUNT = 10
    const val CHARS = 20
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"   // Crockford: no I, L, O, U

    fun generate(): List<String> {
        val seen = LinkedHashSet<String>()
        while (seen.size < COUNT) seen += CharArray(CHARS) { ALPHABET[Crypto.secureRandom.nextInt(32)] }.concatToString()
        return seen.toList()
    }

    /** Human format "XXXX-XXXX-XXXX-XXXX-XXXX". */
    fun format(raw: String): String = raw.chunked(4).joinToString("-")

    /**
     * Accepts any case, spaces and dashes; maps the Crockford look-alikes (I/L -> 1, O -> 0).
     * @return the canonical 20-character code, or null if it cannot be a code.
     */
    fun normalize(input: String): String? {
        val s = StringBuilder()
        for (c in input) {
            if (c == '-' || c.isWhitespace()) continue
            val u = when (val x = c.uppercaseChar()) { 'I', 'L' -> '1'; 'O' -> '0'; else -> x }
            if (u !in ALPHABET) return null
            s.append(u)
        }
        return if (s.length == CHARS) s.toString() else null
    }
}

/**
 * Device-local slot file ("QNRC1"): count u8 | { slotSalt(16) | nonce(12) | AES-256-GCM(DEK)(48) } * count.
 * KEK_i = HKDF-SHA256(code, slotSalt, "QNRC1-kek"); AAD binds the slot to this vault and its own salt.
 * Not part of the vault header, the records, or backups (QNBK1): a backup file never gains a second way in.
 */
internal object RecoverySlots {
    private val MAGIC = "QNRC1\u0000\u0000\u0000".toByteArray(Charsets.ISO_8859_1)
    private const val SLOT = 16 + 12 + 48

    private fun kek(code: String, salt: ByteArray) =
        Crypto.hkdf("HmacSHA256", code.toByteArray(Charsets.US_ASCII), salt, "QNRC1-kek".toByteArray(), 32)
    private fun aad(vaultId: ByteArray, salt: ByteArray) = "QNRC1".toByteArray() + vaultId + salt

    class Built(val blob: ByteArray, val codes: List<String>)

    fun build(vaultId: ByteArray, dek: ByteArray): Built {
        val codes = RecoveryCodes.generate()
        val o = ByteArrayOutputStream(); o.write(MAGIC); o.write(codes.size)
        for (c in codes) {
            val salt = Crypto.randomBytes(16); val nonce = Crypto.randomBytes(12); val k = kek(c, salt)
            try { o.write(salt); o.write(nonce); o.write(Crypto.aesGcmEncrypt(k, nonce, dek, aad(vaultId, salt))) } finally { Crypto.wipe(k) }
        }
        return Built(o.toByteArray(), codes.map(RecoveryCodes::format))
    }

    fun count(blob: ByteArray?): Int {
        if (blob == null || blob.size < 9 || !blob.copyOfRange(0, 8).contentEquals(MAGIC)) return 0
        val n = blob[8].toInt() and 0xff
        return if (blob.size == 9 + n * SLOT) n else 0
    }

    /** @return the DEK, or null if [code] opens no slot (wrong code, damaged or foreign slot file). Caller wipes the DEK. */
    fun open(blob: ByteArray, vaultId: ByteArray, code: String): ByteArray? {
        val n = count(blob); var o = 9
        repeat(n) {
            val salt = blob.copyOfRange(o, o + 16); val nonce = blob.copyOfRange(o + 16, o + 28); val ct = blob.copyOfRange(o + 28, o + SLOT); o += SLOT
            val k = kek(code, salt)
            try { return Crypto.aesGcmDecrypt(k, nonce, ct, aad(vaultId, salt)) } catch (e: AeadAuthException) { /* next slot */ } finally { Crypto.wipe(k) }
        }
        return null
    }
}
