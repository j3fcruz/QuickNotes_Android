package com.patronhubdevs.quicknotes.crypto

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Argon2id parameters. [memoryKiB] is in KiB (same unit as Avernus' ARGON_MEM). */
data class Argon2Params(val iterations: Int, val memoryKiB: Int, val lanes: Int) {
    init { require(iterations >= 1 && memoryKiB >= 8 * lanes && lanes >= 1) { "invalid Argon2 params" } }
}

/** Replaceable so an Android build can swap in a native implementation (heap pressure, see SECURITY.md R-1). */
interface Argon2Provider {
    fun argon2id(password: ByteArray, salt: ByteArray, params: Argon2Params, outLen: Int): ByteArray
}

/** Reference provider: BouncyCastle lightweight API (Argon2 v1.3 / 0x13, same as OpenSSL/cryptography). */
object BcArgon2Provider : Argon2Provider {
    override fun argon2id(password: ByteArray, salt: ByteArray, params: Argon2Params, outLen: Int): ByteArray {
        val p = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withIterations(params.iterations)
            .withMemoryAsKB(params.memoryKiB)
            .withParallelism(params.lanes)
            .withSalt(salt)
            .build()
        val gen = Argon2BytesGenerator().apply { init(p) }
        return ByteArray(outLen).also { gen.generateBytes(password, it) }
    }
}

object Crypto {
    val secureRandom: SecureRandom by lazy { SecureRandom() }

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { secureRandom.nextBytes(it) }

    fun wipe(b: ByteArray?) { b?.fill(0) }
    fun wipe(c: CharArray?) { c?.fill('\u0000') }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun hmac(alg: String, key: ByteArray, vararg parts: ByteArray): ByteArray {
        val mac = Mac.getInstance(alg)
        mac.init(SecretKeySpec(key, alg))
        parts.forEach { mac.update(it) }
        return mac.doFinal()
    }

    /** RFC 5869 HKDF with HMAC-[hashAlg] (e.g. "HmacSHA384"). */
    fun hkdf(hashAlg: String, ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val hashLen = Mac.getInstance(hashAlg).macLength
        require(length in 1..255 * hashLen)
        val prk = hmac(hashAlg, if (salt.isEmpty()) ByteArray(hashLen) else salt, ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var pos = 0
        var counter = 1
        while (pos < length) {
            t = hmac(hashAlg, prk, t, info, byteArrayOf(counter.toByte()))
            val n = minOf(t.size, length - pos)
            System.arraycopy(t, 0, out, pos, n)
            pos += n; counter++
        }
        wipe(prk)
        return out
    }

    /** AES-256-GCM. Output = ciphertext || 16-byte tag. Throws [AeadAuthException] on tag failure. */
    fun aesGcmEncrypt(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray?): ByteArray {
        require(key.size == 32 && nonce.size == 12)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        if (aad != null) c.updateAAD(aad)
        return c.doFinal(plaintext)
    }

    fun aesGcmDecrypt(key: ByteArray, nonce: ByteArray, ciphertextAndTag: ByteArray, aad: ByteArray?): ByteArray {
        require(key.size == 32 && nonce.size == 12)
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            if (aad != null) c.updateAAD(aad)
            return c.doFinal(ciphertextAndTag)
        } catch (e: GeneralSecurityException) {
            throw AeadAuthException()
        }
    }

    /** ChaCha20-Poly1305 (RFC 8439) via BC lightweight API (JCA variant needs API 28+, minSdk is 26). */
    fun chaChaDecrypt(key: ByteArray, nonce: ByteArray, ciphertextAndTag: ByteArray, aad: ByteArray?): ByteArray {
        try {
            val c = ChaCha20Poly1305()
            c.init(false, AEADParameters(KeyParameter(key), 128, nonce, aad))
            val out = ByteArray(c.getOutputSize(ciphertextAndTag.size))
            var n = c.processBytes(ciphertextAndTag, 0, ciphertextAndTag.size, out, 0)
            n += c.doFinal(out, n)
            return out.copyOf(n)
        } catch (e: Exception) {
            throw AeadAuthException()
        }
    }

    fun chaChaEncrypt(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray?): ByteArray {
        val c = ChaCha20Poly1305()
        c.init(true, AEADParameters(KeyParameter(key), 128, nonce, aad))
        val out = ByteArray(c.getOutputSize(plaintext.size))
        var n = c.processBytes(plaintext, 0, plaintext.size, out, 0)
        n += c.doFinal(out, n)
        return out.copyOf(n)
    }
}

class AeadAuthException : Exception("AEAD authentication failed")

internal fun ByteArray.u16(off: Int) = ((this[off].toInt() and 0xff) shl 8) or (this[off + 1].toInt() and 0xff)
internal fun ByteArray.u32(off: Int): Long =
    ((this[off].toLong() and 0xff) shl 24) or ((this[off + 1].toLong() and 0xff) shl 16) or
        ((this[off + 2].toLong() and 0xff) shl 8) or (this[off + 3].toLong() and 0xff)
internal fun u16b(v: Int) = byteArrayOf((v ushr 8).toByte(), v.toByte())
internal fun u32b(v: Long) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
