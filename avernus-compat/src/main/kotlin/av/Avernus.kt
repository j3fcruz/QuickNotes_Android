package com.patronhubdevs.quicknotes.avernus

import com.patronhubdevs.quicknotes.crypto.*
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * Read-only reader for the Avernus Notes "CVBFv4" container. Source of truth:
 *   config/crypto_constants.py, security/crypto_engine.py, security/crypto_ops.py, rust_core/src/{container,keymix}.rs
 * (see AVERNUS_COMPATIBILITY.md). Nothing here writes to, or modifies, Avernus data.
 */
object AvernusFormat {
    val MAGIC = byteArrayOf('C'.code.toByte(), 'V'.code.toByte(), 'B'.code.toByte(), 'F'.code.toByte(), 'v'.code.toByte(), '4'.code.toByte(), 0, 0)
    const val VERSION = 4
    const val NONCE_OFFSET = 12
    const val NONCE_SIZE = 12
    const val HEADER_SIZE = NONCE_OFFSET + NONCE_SIZE   // 24
    const val HMAC_LEN = 48                             // HMAC-SHA384, not truncated (48 = full length)
    const val MIN_PAYLOAD = 16 + HMAC_LEN               // CryptoEnginePro.decrypt_data min_len
    const val ENC_KEY_SIZE = 32
    const val AUTH_KEY_SIZE = 48
    const val MIN_SALT = 8                              // derive_key: len(salt) >= 8 (Avernus writes 32)
    val ARGON2 = Argon2Params(iterations = 5, memoryKiB = 262_144, lanes = 4)
    val HKDF_INFO = "CryptVault-Pro-v4-Maximum-Security".toByteArray(StandardCharsets.UTF_8)
    const val CIPHER_AES_256_GCM = 1
    const val CIPHER_CHACHA20_POLY1305 = 2
}

enum class AvernusErrorCode { NOT_AVERNUS, TOO_SHORT, BAD_MAGIC, UNSUPPORTED_VERSION, UNSUPPORTED_CIPHER, INVALID_SALT,
    INTEGRITY_OR_WRONG_PASSWORD, INVALID_PAYLOAD, KEYFILE_TOO_LARGE, EMPTY_PASSWORD }

/** Never silently swallowed: every failure surfaces as this exception, with a user-presentable code. */
class AvernusException(val code: AvernusErrorCode, message: String, val detail: Int? = null) : Exception(message)

data class AvernusNote(
    val text: String, val title: String, val color: String?, val pinned: Boolean, val fontSize: Int?,
    val geo: List<Long>?, val iconFile: String?, /** untouched original fields we do not model */ val extra: Map<String, Any?>,
)

enum class DetectedKind { CVBF_V4_ENCRYPTED, CVBF_UNSUPPORTED_VERSION, PLAINTEXT_NOTES_JSON, UNKNOWN }
data class Detection(val kind: DetectedKind, val version: Int? = null, val cipherId: Int? = null, val detail: String) {
    /** Human-readable compatibility status for the import screen. */
    val compatible: Boolean get() = kind == DetectedKind.CVBF_V4_ENCRYPTED || kind == DetectedKind.PLAINTEXT_NOTES_JSON
}

object AvernusDetector {
    /** Accepts the on-disk form (base64 text, as written by crypto_ops.encrypt_data) or a raw binary container. */
    fun toContainer(fileBytes: ByteArray): ByteArray? {
        if (fileBytes.size >= 8 && fileBytes.copyOfRange(0, 8).contentEquals(AvernusFormat.MAGIC)) return fileBytes
        val text = try { decodeUtf8(fileBytes).trim() } catch (e: CharacterCodingException) { return null }
        if (text.isEmpty() || text.startsWith("[") || text.startsWith("{")) return null
        return try { Base64.getMimeDecoder().decode(text) } catch (e: IllegalArgumentException) { null }
    }

    fun detect(fileBytes: ByteArray): Detection {
        val blob = toContainer(fileBytes)
        if (blob != null && blob.size >= 8 && blob.copyOfRange(0, 8).contentEquals(AvernusFormat.MAGIC)) {
            if (blob.size < AvernusFormat.HEADER_SIZE + 1) return Detection(DetectedKind.UNKNOWN, detail = "Avernus container truncated")
            val v = blob.u16be(8)
            val c = blob[11].toInt() and 0xff
            return if (v != AvernusFormat.VERSION) Detection(DetectedKind.CVBF_UNSUPPORTED_VERSION, v, c, "Avernus container version $v is not supported (only v4)")
            else Detection(DetectedKind.CVBF_V4_ENCRYPTED, v, c,
                "Avernus CVBFv4 • " + when (c) { 1 -> "AES-256-GCM + HMAC-SHA384"; 2 -> "ChaCha20-Poly1305 + HMAC-SHA384"; else -> "unknown cipher $c" })
        }
        val text = try { decodeUtf8(fileBytes).trimStart('﻿').trim() } catch (e: CharacterCodingException) { null }
        if (text != null && text.startsWith("[")) {
            val ok = try { (MiniJson.parse(text) as? List<*>)?.all { it is Map<*, *> } == true } catch (e: MiniJson.JsonException) { false }
            if (ok) return Detection(DetectedKind.PLAINTEXT_NOTES_JSON, detail = "Avernus plaintext notes.json (NOT encrypted)")
        }
        return Detection(DetectedKind.UNKNOWN, detail = "Not a recognised Avernus file")
    }
}

object AvernusReader {
    /**
     * Decrypts an Avernus CVBFv4 notes file.
     * @param fileBytes content of the Avernus notes data file (base64 text) or the raw container
     * @param salt      the Avernus salt file contents (raw bytes; Avernus generates 32) - see AVERNUS_COMPATIBILITY.md A1
     * @param password  Avernus master password; used exactly as Python `str.encode("utf-8")` (no normalization, no trimming)
     * @param keyfile   optional keyfile bytes (≤ 4 MiB); SHA-256(keyfile) is appended to the password bytes
     */
    fun decrypt(fileBytes: ByteArray, salt: ByteArray, password: CharArray, keyfile: ByteArray? = null,
                argon2: Argon2Provider = BcArgon2Provider): List<AvernusNote> {
        val plaintext = decryptToJson(fileBytes, salt, password, keyfile, argon2)
        return parseNotes(plaintext)
    }

    fun decryptToJson(fileBytes: ByteArray, salt: ByteArray, password: CharArray, keyfile: ByteArray?,
                      argon2: Argon2Provider = BcArgon2Provider): String {
        if (password.isEmpty()) throw AvernusException(AvernusErrorCode.EMPTY_PASSWORD, "password must not be empty")
        val blob = AvernusDetector.toContainer(fileBytes) ?: throw AvernusException(AvernusErrorCode.NOT_AVERNUS, "not an Avernus container")
        // ---- container.rs::parse_container (order of checks preserved) ----
        if (blob.size < AvernusFormat.HEADER_SIZE + 1) throw AvernusException(AvernusErrorCode.TOO_SHORT, "container too short")
        if (!blob.copyOfRange(0, 8).contentEquals(AvernusFormat.MAGIC)) throw AvernusException(AvernusErrorCode.BAD_MAGIC, "invalid MAGIC")
        val version = blob.u16be(8)
        if (version != AvernusFormat.VERSION) throw AvernusException(AvernusErrorCode.UNSUPPORTED_VERSION, "unsupported version $version", version)
        // blob[10] = security profile: NOT validated and NOT authenticated by Avernus; ignored here as well.
        val cipherId = blob[11].toInt() and 0xff
        if (cipherId != 1 && cipherId != 2) throw AvernusException(AvernusErrorCode.UNSUPPORTED_CIPHER, "unsupported cipher $cipherId", cipherId)
        val nonce = blob.copyOfRange(AvernusFormat.NONCE_OFFSET, AvernusFormat.NONCE_OFFSET + AvernusFormat.NONCE_SIZE)
        val payload = blob.copyOfRange(AvernusFormat.HEADER_SIZE, blob.size)
        // ---- CryptoEnginePro.decrypt_data length checks ----
        if (payload.size < AvernusFormat.MIN_PAYLOAD) throw AvernusException(AvernusErrorCode.TOO_SHORT, "encrypted data too short")
        if (salt.size < AvernusFormat.MIN_SALT) throw AvernusException(AvernusErrorCode.INVALID_SALT, "salt must be >= 8 bytes")
        if (keyfile != null && keyfile.size > 4 * 1024 * 1024) throw AvernusException(AvernusErrorCode.KEYFILE_TOO_LARGE, "keyfile exceeds 4 MiB")

        val ct = payload.copyOfRange(0, payload.size - AvernusFormat.HMAC_LEN)
        val storedMac = payload.copyOfRange(payload.size - AvernusFormat.HMAC_LEN, payload.size)

        // ---- keymix.rs::prepare_password_material + CryptoEnginePro.derive_key ----
        val pwUtf8 = String(password).toByteArray(StandardCharsets.UTF_8)
        val material = if (keyfile != null) pwUtf8 + Crypto.sha256(keyfile) else pwUtf8.copyOf()
        Crypto.wipe(pwUtf8)
        var encKey: ByteArray? = null; var okm: ByteArray? = null; var authKey: ByteArray? = null
        try {
            encKey = argon2.argon2id(material, salt, AvernusFormat.ARGON2, AvernusFormat.ENC_KEY_SIZE)
            okm = Crypto.hkdf("HmacSHA384", encKey, salt, AvernusFormat.HKDF_INFO, AvernusFormat.ENC_KEY_SIZE + AvernusFormat.AUTH_KEY_SIZE)
            authKey = okm.copyOfRange(AvernusFormat.ENC_KEY_SIZE, okm.size)   // enc part of OKM is discarded by Avernus
            // ---- HMAC-SHA384(auth_key, nonce || ciphertext_with_gcm_tag) verified BEFORE AEAD ----
            val expected = Crypto.hmac("HmacSHA384", authKey, nonce, ct)
            if (!Crypto.constantTimeEquals(storedMac, expected))
                throw AvernusException(AvernusErrorCode.INTEGRITY_OR_WRONG_PASSWORD, "HMAC mismatch: wrong password/keyfile/salt or corrupted/modified data")
            val pt = try {
                if (cipherId == AvernusFormat.CIPHER_AES_256_GCM) Crypto.aesGcmDecrypt(encKey, nonce, ct, null)
                else Crypto.chaChaDecrypt(encKey, nonce, ct, null)
            } catch (e: AeadAuthException) {
                throw AvernusException(AvernusErrorCode.INTEGRITY_OR_WRONG_PASSWORD, "AEAD tag invalid")
            }
            return try { decodeUtf8(pt) } catch (e: CharacterCodingException) {
                throw AvernusException(AvernusErrorCode.INVALID_PAYLOAD, "decrypted payload is not valid UTF-8")
            } finally { Crypto.wipe(pt) }
        } finally {
            Crypto.wipe(material); Crypto.wipe(encKey); Crypto.wipe(okm); Crypto.wipe(authKey)
        }
    }

    /** Plaintext notes.json (current desktop build) or decrypted payload: JSON array of note dicts. */
    fun parseNotes(json: String): List<AvernusNote> {
        val root = try { MiniJson.parse(json.trimStart('﻿')) } catch (e: MiniJson.JsonException) {
            throw AvernusException(AvernusErrorCode.INVALID_PAYLOAD, "payload is not valid JSON: ${e.message}")
        }
        val list = root as? List<*> ?: throw AvernusException(AvernusErrorCode.INVALID_PAYLOAD, "payload is not a JSON array")
        val known = setOf("text", "title", "geo", "color", "icon_file", "pinned", "font_size")
        return list.mapIndexed { i, e ->
            val m = e as? Map<*, *> ?: throw AvernusException(AvernusErrorCode.INVALID_PAYLOAD, "note #$i is not an object", i)
            AvernusNote(
                text = (m["text"] as? String) ?: "", title = (m["title"] as? String) ?: "",
                color = m["color"] as? String, pinned = m["pinned"] as? Boolean ?: false,
                fontSize = (m["font_size"] as? Long)?.toInt(),
                geo = (m["geo"] as? List<*>)?.mapNotNull { it as? Long },
                iconFile = m["icon_file"] as? String,
                extra = m.entries.filter { it.key !in known }.associate { it.key as String to it.value },
            )
        }
    }

    fun parsePlaintext(fileBytes: ByteArray): List<AvernusNote> = parseNotes(decodeUtf8(fileBytes))
}

private fun decodeUtf8(b: ByteArray): String =
    StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(b)).toString()

private fun ByteArray.u16be(off: Int) = ((this[off].toInt() and 0xff) shl 8) or (this[off + 1].toInt() and 0xff)
