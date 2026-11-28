package com.patronhubdevs.quicknotes.crypto

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.text.Normalizer

/**
 * QuickNotes native vault ("QNV1"). NOT the Avernus format - see CRYPTOGRAPHY.md.
 *
 *   password --NFC/UTF-8--> Argon2id(salt) --> KEK(32)
 *   DEK(32, random) --AES-256-GCM(KEK, wrapNonce, aad=headerPrefix)--> wrappedDek
 *   record  = 0x01 | nonce(12) | AES-256-GCM(DEK, nonce, json, aad = "QNREC1" | vaultId | kind | id)
 *
 * Header (stored as one opaque blob, also embedded in backups):
 *   magic "QNVLT1\0\0"(8) | fmt u16 | kdfId u8(1=Argon2id v1.3) | aeadId u8(1=AES-256-GCM)
 *   | t u32 | mKiB u32 | p u8 | vaultId(16) | salt(32) | wrapNonce(12) | wrappedDek(48)
 */
/**
 * [recordId] is non-null when the failure concerns ONE stored record (damaged/tampered/moved blob) rather than the
 * password or the vault header. Callers must never treat a record failure as a wrong password (F-03):
 * a wrong password is `kind == AUTH_FAILED && !isRecordFailure`.
 */
class VaultException(val kind: Kind, msg: String, val recordId: String? = null) : Exception(msg) {
    enum class Kind { NOT_INITIALIZED, ALREADY_EXISTS, AUTH_FAILED, CORRUPT, UNSUPPORTED, LOCKED, THROTTLED }
    val isRecordFailure: Boolean get() = recordId != null
}

data class StoredRecord(val id: String, val kind: Int, val blob: ByteArray) {
    override fun equals(other: Any?) = other is StoredRecord && id == other.id && kind == other.kind && blob.contentEquals(other.blob)
    override fun hashCode() = id.hashCode() * 31 + kind
}

/** Persistence port. The Room implementation stores only (id, kind, ciphertext blob) and the header blob. */
interface VaultStore {
    fun getHeader(): ByteArray?
    fun putHeader(header: ByteArray)
    fun getRecord(id: String): StoredRecord?
    fun putRecord(r: StoredRecord)
    fun deleteRecord(id: String)
    fun listRecords(): List<StoredRecord>
    fun clearAll()
    /** Device-local recovery slot file (see Recovery.kt). Never part of records or backups; [clearAll] removes it. */
    fun getRecovery(): ByteArray?
    fun putRecovery(blob: ByteArray?)
    /** All-or-nothing: if [block] throws, every change made inside is rolled back and the exception propagates. */
    fun <T> transaction(block: () -> T): T
}

/** Simple store used by tests and as the reference semantics for atomicity. */
class InMemoryVaultStore : VaultStore {
    private var header: ByteArray? = null
    private var recovery: ByteArray? = null
    private val records = LinkedHashMap<String, StoredRecord>()
    private var depth = 0
    override fun getHeader() = header?.copyOf()
    override fun putHeader(header: ByteArray) { this.header = header.copyOf() }
    override fun getRecord(id: String) = records[id]
    override fun putRecord(r: StoredRecord) { records[r.id] = r }
    override fun deleteRecord(id: String) { records.remove(id) }
    override fun listRecords() = records.values.toList()
    override fun clearAll() { header = null; recovery = null; records.clear() }
    override fun getRecovery() = recovery?.copyOf()
    override fun putRecovery(blob: ByteArray?) { recovery = blob?.copyOf() }
    override fun <T> transaction(block: () -> T): T {
        if (depth > 0) return block()
        val h = header?.copyOf(); val rc = recovery?.copyOf(); val snap = LinkedHashMap(records)
        depth++
        try { return block() } catch (t: Throwable) {
            header = h; recovery = rc; records.clear(); records.putAll(snap); throw t
        } finally { depth-- }
    }
    /** Test hook: everything at rest as raw bytes. */
    fun rawDump(): ByteArray = ByteArrayOutputStream().also { o ->
        header?.let { o.write(it) }; records.values.forEach { o.write(it.id.toByteArray()); o.write(it.blob) } }.toByteArray()
}

object VaultFormat {
    val MAGIC = byteArrayOf('Q'.code.toByte(), 'N'.code.toByte(), 'V'.code.toByte(), 'L'.code.toByte(), 'T'.code.toByte(), '1'.code.toByte(), 0, 0)
    const val FORMAT_VERSION = 1
    const val HEADER_LEN = 8 + 2 + 1 + 1 + 4 + 4 + 1 + 16 + 32 + 12 + 48
    const val PREFIX_LEN = 8 + 2 + 1 + 1 + 4 + 4 + 1 + 16 + 32
    /** Mobile-oriented defaults (RFC 9106 "memory-constrained" class, OWASP-minimum-plus): 64 MiB, t=3, p=2. */
    val DEFAULT_PARAMS = Argon2Params(iterations = 3, memoryKiB = 65_536, lanes = 2)
    /** Upper bounds accepted from untrusted headers (DoS guard when restoring foreign backups). */
    const val MAX_MEMORY_KIB = 1_048_576
    const val MAX_ITERATIONS = 20

    fun passwordBytes(pw: CharArray): ByteArray {
        val n = Normalizer.normalize(String(pw), Normalizer.Form.NFC)
        return n.toByteArray(StandardCharsets.UTF_8)
    }
}

internal class Header(
    val params: Argon2Params, val vaultId: ByteArray, val salt: ByteArray,
    val wrapNonce: ByteArray, val wrappedDek: ByteArray,
) {
    fun prefix(): ByteArray = ByteArrayOutputStream().also {
        it.write(VaultFormat.MAGIC); it.write(u16b(VaultFormat.FORMAT_VERSION)); it.write(1); it.write(1)
        it.write(u32b(params.iterations.toLong())); it.write(u32b(params.memoryKiB.toLong())); it.write(params.lanes)
        it.write(vaultId); it.write(salt)
    }.toByteArray()

    fun encode(): ByteArray = prefix() + wrapNonce + wrappedDek

    companion object {
        fun decode(b: ByteArray): Header {
            if (b.size != VaultFormat.HEADER_LEN) throw VaultException(VaultException.Kind.CORRUPT, "bad header length")
            if (!b.copyOfRange(0, 8).contentEquals(VaultFormat.MAGIC)) throw VaultException(VaultException.Kind.CORRUPT, "bad magic")
            val ver = b.u16(8)
            if (ver != VaultFormat.FORMAT_VERSION) throw VaultException(VaultException.Kind.UNSUPPORTED, "vault format $ver")
            if (b[10].toInt() != 1 || b[11].toInt() != 1) throw VaultException(VaultException.Kind.UNSUPPORTED, "kdf/aead id")
            val t = b.u32(12); val m = b.u32(16); val p = b[20].toInt() and 0xff
            if (t !in 1..VaultFormat.MAX_ITERATIONS || m !in (8L * p)..VaultFormat.MAX_MEMORY_KIB.toLong() || p !in 1..16)
                throw VaultException(VaultException.Kind.UNSUPPORTED, "KDF parameters out of range")
            var o = 21
            val vid = b.copyOfRange(o, o + 16); o += 16
            val salt = b.copyOfRange(o, o + 32); o += 32
            val wn = b.copyOfRange(o, o + 12); o += 12
            val wd = b.copyOfRange(o, o + 48)
            return Header(Argon2Params(t.toInt(), m.toInt(), p), vid, salt, wn, wd)
        }
    }
}

/** Entry point: create / unlock / restore. */
class VaultManager(private val store: VaultStore, private val argon2: Argon2Provider = BcArgon2Provider) {

    fun exists(): Boolean = store.getHeader() != null

    fun create(password: CharArray, params: Argon2Params = VaultFormat.DEFAULT_PARAMS): UnlockedVault {
        if (store.getHeader() != null) throw VaultException(VaultException.Kind.ALREADY_EXISTS, "vault exists")
        require(password.isNotEmpty()) { "empty password" }
        val dek = Crypto.randomBytes(32)
        val h = wrap(password, params, Crypto.randomBytes(16), dek)
        val v = UnlockedVault(store, argon2, h, dek)
        try {
            store.transaction { store.putHeader(h.encode()); v.put(UnlockedVault.CANARY_ID, 0, "qn".toByteArray()) }
        } catch (t: Throwable) { v.close(); throw t }   // never leave a DEK behind on failure
        return v
    }

    fun unlock(password: CharArray): UnlockedVault {
        val raw = store.getHeader() ?: throw VaultException(VaultException.Kind.NOT_INITIALIZED, "no vault")
        return unlockWith(raw, password)
    }

    internal fun unlockWith(rawHeader: ByteArray, password: CharArray): UnlockedVault {
        val h = Header.decode(rawHeader)
        val kek = deriveKek(argon2, password, h.salt, h.params)
        try {
            val dek = try { Crypto.aesGcmDecrypt(kek, h.wrapNonce, h.wrappedDek, h.prefix()) }
            catch (e: AeadAuthException) { throw VaultException(VaultException.Kind.AUTH_FAILED, "wrong password or tampered header") }
            return UnlockedVault(store, argon2, h, dek)
        } finally { Crypto.wipe(kek) }
    }

    class Recovered(val vault: UnlockedVault, val newCodes: List<String>)

    /**
     * Forgot-password path: a one-time backup code opens its slot, the SAME data key is re-wrapped under [newPassword]
     * (O(1), no record is touched) and a fresh set of codes replaces the old set, all in ONE transaction. Every old code
     * (including the one used) stops working. Throws AUTH_FAILED for any code that opens no slot.
     */
    fun recoverWithCode(code: String, newPassword: CharArray, params: Argon2Params? = null): Recovered {
        require(newPassword.isNotEmpty()) { "empty password" }
        val raw = store.getHeader() ?: throw VaultException(VaultException.Kind.NOT_INITIALIZED, "no vault")
        val h = Header.decode(raw)
        val norm = RecoveryCodes.normalize(code) ?: throw VaultException(VaultException.Kind.AUTH_FAILED, "not a recovery code")
        val slots = store.getRecovery() ?: throw VaultException(VaultException.Kind.AUTH_FAILED, "no recovery codes")
        val dek = RecoverySlots.open(slots, h.vaultId, norm) ?: throw VaultException(VaultException.Kind.AUTH_FAILED, "recovery code rejected")
        try {
            val nh = wrap(newPassword, params ?: h.params, h.vaultId, dek, argon2)
            val fresh = RecoverySlots.build(h.vaultId, dek)
            store.transaction { store.putHeader(nh.encode()); store.putRecovery(fresh.blob) }
            return Recovered(UnlockedVault(store, argon2, nh, dek), fresh.codes)
        } catch (t: Throwable) { Crypto.wipe(dek); throw t }
    }

    /** Unlock with a DEK obtained elsewhere (biometric path). The DEK is verified by unwrapping nothing - we test a record or header MAC. */
    fun unlockWithDek(dek: ByteArray): UnlockedVault {
        val raw = store.getHeader() ?: throw VaultException(VaultException.Kind.NOT_INITIALIZED, "no vault")
        val v = UnlockedVault(store, argon2, Header.decode(raw), dek.copyOf())
        try { v.verifyDek() }
        catch (e: VaultException) {
            v.close()   // wipe the temporary DEK copy
            // a key that cannot open the canary is "not this vault's key", not a damaged record
            throw if (e.isRecordFailure) VaultException(VaultException.Kind.AUTH_FAILED, "device key does not match this vault") else e
        } catch (t: Throwable) { v.close(); throw t }
        return v
    }

    /**
     * Restore a backup file ("QNBK1") into this store, replacing it atomically. Backup authenticates with the
     * backup-time master password (portable: no dependency on Android Keystore).
     */
    fun restoreBackup(backup: ByteArray, password: CharArray, beforeCommit: () -> Unit = {}): UnlockedVault {
        val parsed = Backup.parse(backup)
        val tmp = InMemoryVaultStore().also { it.putHeader(parsed.header) }
        val opened = VaultManager(tmp, argon2).unlockWith(parsed.header, password)
        try {
            Backup.verifyMac(backup, opened.dekCopy())
            // decrypt-check every record before touching the live store
            parsed.records.forEach { opened.decryptRecord(it) }
            beforeCommit()   // runs only once the backup is fully authenticated: callers close the live vault HERE, never earlier
            store.transaction {
                store.clearAll()
                store.putHeader(parsed.header)
                parsed.records.forEach { store.putRecord(it) }
            }
        } catch (t: Throwable) { opened.close(); throw t }
        opened.close()
        return unlockWith(parsed.header, password)
    }

    internal companion object {
        fun deriveKek(argon2: Argon2Provider, password: CharArray, salt: ByteArray, p: Argon2Params): ByteArray {
            val pw = VaultFormat.passwordBytes(password)
            try { return argon2.argon2id(pw, salt, p, 32) } finally { Crypto.wipe(pw) }
        }

        fun wrap(password: CharArray, params: Argon2Params, vaultId: ByteArray, dek: ByteArray,
                 argon2: Argon2Provider = BcArgon2Provider, salt: ByteArray = Crypto.randomBytes(32)): Header {
            val kek = deriveKek(argon2, password, salt, params)
            try {
                val nonce = Crypto.randomBytes(12)
                val shell = Header(params, vaultId, salt, nonce, ByteArray(48))
                val wrapped = Crypto.aesGcmEncrypt(kek, nonce, dek, shell.prefix())
                return Header(params, vaultId, salt, nonce, wrapped)
            } finally { Crypto.wipe(kek) }
        }
    }
}

/** An open vault. Holds the DEK in memory until [close]. Not thread-safe; call from one coroutine/dispatcher. */
class UnlockedVault internal constructor(
    private val store: VaultStore, private val argon2: Argon2Provider,
    private var header: Header, private var dek: ByteArray?,
) {
    val isOpen: Boolean get() = dek != null
    val params: Argon2Params get() = header.params

    private fun key(): ByteArray = dek ?: throw VaultException(VaultException.Kind.LOCKED, "vault is locked")
    internal fun dekCopy(): ByteArray = key().copyOf()
    /** For wrapping under a hardware-backed device key (biometric unlock). Caller must wipe the copy. */
    fun copyDekForDeviceWrap(): ByteArray = key().copyOf()

    private fun aad(kind: Int, id: String): ByteArray =
        "QNREC1".toByteArray() + header.vaultId + byteArrayOf(kind.toByte()) + id.toByteArray(StandardCharsets.UTF_8)

    fun encryptRecord(id: String, kind: Int, plaintext: ByteArray): StoredRecord {
        val nonce = Crypto.randomBytes(12)
        val ct = Crypto.aesGcmEncrypt(key(), nonce, plaintext, aad(kind, id))
        return StoredRecord(id, kind, byteArrayOf(1) + nonce + ct)
    }

    fun decryptRecord(r: StoredRecord): ByteArray {
        val b = r.blob
        if (b.size < 1 + 12 + 16 || b[0].toInt() != 1) throw VaultException(VaultException.Kind.CORRUPT, "record ${r.id}", r.id)
        try { return Crypto.aesGcmDecrypt(key(), b.copyOfRange(1, 13), b.copyOfRange(13, b.size), aad(r.kind, r.id)) }
        catch (e: AeadAuthException) { throw VaultException(VaultException.Kind.AUTH_FAILED, "record ${r.id} failed authentication", r.id) }
    }

    fun put(id: String, kind: Int, plaintext: ByteArray) = store.putRecord(encryptRecord(id, kind, plaintext))
    fun get(id: String): ByteArray? = store.getRecord(id)?.let { decryptRecord(it) }
    fun delete(id: String) = store.deleteRecord(id)
    fun records(kind: Int? = null): List<StoredRecord> = store.listRecords().filter { if (kind == null) it.id != CANARY_ID else it.kind == kind }
    fun <T> transaction(block: () -> T): T = store.transaction(block)

    /** Throws AUTH_FAILED if [dek] is not this vault's key (checks one record, or the header wrap if empty). */
    internal fun verifyDek() {
        val probe = store.getRecord(CANARY_ID) ?: store.listRecords().firstOrNull()
            ?: throw VaultException(VaultException.Kind.CORRUPT, "no canary record")
        decryptRecord(probe)
    }

    companion object { const val CANARY_ID = "__canary__" }

    /**
     * Rotate the master password. Atomic: header (+ all records when [rotateDataKey]) change in one transaction.
     * With rotateDataKey=true the DEK is replaced and every record re-encrypted (recommended after suspected compromise);
     * otherwise only the key-wrap is replaced (O(1)). Any previous biometric DEK wrap must be discarded by the caller
     * when rotateDataKey=true.
     */
    fun changePassword(oldPassword: CharArray, newPassword: CharArray, rotateDataKey: Boolean = true,
                       newParams: Argon2Params = header.params, allowUnreadable: Boolean = false) {
        require(newPassword.isNotEmpty())
        // re-verify the old password (defends against an unattended unlocked session)
        VaultManager(store, argon2).unlockWith(header.encode(), oldPassword).close()
        val oldDek = key()
        val newDek = if (rotateDataKey) Crypto.randomBytes(32) else oldDek.copyOf()
        val newHeader = VaultManager.wrap(newPassword, newParams, header.vaultId, newDek, argon2)
        try {
            // F-04: the record snapshot is taken INSIDE the transaction, so nothing written between an earlier read and
            // the commit can be missed or left under the old DEK. (The app additionally serialises all vault access.)
            store.transaction {
                val reenc = ArrayList<StoredRecord>()
                if (rotateDataKey) {
                    val tmp = UnlockedVault(store, argon2, newHeader, newDek)
                    val unreadable = ArrayList<String>()
                    for (r in store.listRecords()) {
                        val pt = try { decryptRecord(r) } catch (e: VaultException) {
                            if (e.isRecordFailure) { unreadable += r.id; null } else throw e
                        }
                        // An unreadable blob cannot be re-keyed; with allowUnreadable it is kept byte-for-byte (never destroyed).
                        if (pt != null) reenc += tmp.encryptRecord(r.id, r.kind, pt)
                    }
                    if (unreadable.isNotEmpty() && !allowUnreadable)
                        throw VaultException(VaultException.Kind.CORRUPT,
                            "${unreadable.size} record(s) are unreadable; password NOT changed (nothing was modified)", unreadable.first())
                }
                store.putHeader(newHeader.encode())
                reenc.forEach { store.putRecord(it) }
                if (rotateDataKey) store.putRecovery(null)   // slots wrap the OLD data key; the caller issues a new set
            }
        } catch (t: Throwable) { Crypto.wipe(newDek); throw t }
        header = newHeader
        Crypto.wipe(oldDek); dek = newDek
    }

    /** Re-authenticate: true iff [password] unwraps this vault's DEK (used to authorise plaintext export, rotation, etc.). */
    fun verifyPassword(password: CharArray): Boolean = try {
        VaultManager(store, argon2).unlockWith(header.encode(), password).close(); true
    } catch (e: VaultException) { if (e.kind == VaultException.Kind.AUTH_FAILED) false else throw e }

    /** Replace the recovery codes with a new set of [RecoveryCodes.COUNT]. Returns them formatted; show once, never persist. */
    fun generateRecoveryCodes(): List<String> {
        val b = RecoverySlots.build(header.vaultId, key())
        store.putRecovery(b.blob)
        return b.codes
    }
    fun recoveryCodesRemaining(): Int = RecoverySlots.count(store.getRecovery())

    /** Serialize the whole vault into a portable password-protected backup ("QNBK1"). */
    fun exportBackup(): ByteArray = Backup.build(header.encode(), store.listRecords(), key())

    fun close() { Crypto.wipe(dek); dek = null }
}

/** QNBK1: "QNBK1\0\0\0" | headerLen u32 | header | count u32 | {idLen u16|id|kind u8|blobLen u32|blob}* | HMAC-SHA256(32) */
internal object Backup {
    private val MAGIC = "QNBK1\u0000\u0000\u0000".toByteArray(StandardCharsets.ISO_8859_1)
    class Parsed(val header: ByteArray, val records: List<StoredRecord>)

    private fun macKey(dek: ByteArray) = Crypto.hkdf("HmacSHA256", dek, ByteArray(0), "QNBK1-mac".toByteArray(), 32)

    fun build(header: ByteArray, recs: List<StoredRecord>, dek: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(MAGIC); o.write(u32b(header.size.toLong())); o.write(header); o.write(u32b(recs.size.toLong()))
        for (r in recs.sortedBy { it.id }) {
            val id = r.id.toByteArray(StandardCharsets.UTF_8)
            o.write(u16b(id.size)); o.write(id); o.write(r.kind); o.write(u32b(r.blob.size.toLong())); o.write(r.blob)
        }
        val body = o.toByteArray()
        return body + Crypto.hmac("HmacSHA256", macKey(dek), body)
    }

    fun parse(b: ByteArray): Parsed {
        fun bad(m: String): Nothing = throw VaultException(VaultException.Kind.CORRUPT, "backup: $m")
        if (b.size < 8 + 4 + VaultFormat.HEADER_LEN + 4 + 32 || !b.copyOfRange(0, 8).contentEquals(MAGIC)) bad("magic/size")
        var o = 8
        val hl = b.u32(o).toInt(); o += 4
        if (hl != VaultFormat.HEADER_LEN || o + hl > b.size) bad("header length")
        val header = b.copyOfRange(o, o + hl); o += hl
        val n = b.u32(o); o += 4
        val end = b.size - 32
        val recs = ArrayList<StoredRecord>()
        for (i in 0 until n) {
            if (o + 2 > end) bad("truncated")
            val il = b.u16(o); o += 2
            if (o + il + 1 + 4 > end) bad("truncated")
            val id = String(b, o, il, StandardCharsets.UTF_8); o += il
            val kind = b[o++].toInt() and 0xff
            val bl = b.u32(o); o += 4
            if (bl > end - o) bad("truncated")
            recs.add(StoredRecord(id, kind, b.copyOfRange(o, o + bl.toInt()))); o += bl.toInt()
        }
        if (o != end) bad("trailing data")
        return Parsed(header, recs)
    }

    fun verifyMac(b: ByteArray, dek: ByteArray) {
        val body = b.copyOfRange(0, b.size - 32); val mac = b.copyOfRange(b.size - 32, b.size)
        val k = macKey(dek)
        val ok = Crypto.constantTimeEquals(mac, Crypto.hmac("HmacSHA256", k, body))
        Crypto.wipe(k)
        if (!ok) throw VaultException(VaultException.Kind.AUTH_FAILED, "backup integrity check failed")
    }
}

/** Versions of bundled runtime libraries, read from the libraries themselves (never hard-coded). */
object RuntimeInfo {
    /** As reported by the bundled BouncyCastle provider (major.minor). */
    @Suppress("DEPRECATION")
    fun bouncyCastleVersion(): String = String.format(java.util.Locale.ROOT, "%.2f", org.bouncycastle.jce.provider.BouncyCastleProvider().version)
}
