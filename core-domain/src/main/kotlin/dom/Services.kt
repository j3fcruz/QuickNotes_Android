package com.patronhubdevs.quicknotes.domain

import com.patronhubdevs.quicknotes.avernus.*
import com.patronhubdevs.quicknotes.crypto.Crypto
import com.patronhubdevs.quicknotes.crypto.UnlockedVault

enum class DuplicatePolicy { SKIP, IMPORT_COPY }

data class PreviewItem(val title: String, val chars: Int, val duplicate: Boolean, val firstLine: String)
class ImportPreview internal constructor(
    val detection: Detection, val items: List<PreviewItem>, val warnings: List<String>, internal val candidates: List<Candidate>,
)
internal class Candidate(val note: Note, val duplicate: Boolean, val src: AvernusNote)
data class ImportReport(val imported: Int, val skippedDuplicates: Int, val verified: Int, val warnings: List<String>)

class ImportFailedException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Avernus -> QuickNotes migration. Source bytes are only ever read (never written). The destination write is one
 * vault transaction that includes a read-back verification; any failure rolls everything back.
 * No decrypted content is ever logged here.
 */
class ImportService(private val vault: UnlockedVault, private val repo: NoteRepository, private val clock: Clock = Clock.System) {

    fun detect(fileBytes: ByteArray): Detection = AvernusDetector.detect(fileBytes)

    /** Decrypt + validate. Throws [AvernusException] with a specific code on every failure (never returns partial data). */
    fun previewEncrypted(fileBytes: ByteArray, salt: ByteArray, password: CharArray, keyfile: ByteArray? = null): ImportPreview {
        val det = detect(fileBytes)
        if (det.kind != DetectedKind.CVBF_V4_ENCRYPTED)
            throw AvernusException(if (det.kind == DetectedKind.CVBF_UNSUPPORTED_VERSION) AvernusErrorCode.UNSUPPORTED_VERSION else AvernusErrorCode.NOT_AVERNUS, det.detail, det.version)
        return build(det, AvernusReader.decrypt(fileBytes, salt, password, keyfile), emptyList())
    }

    fun previewPlaintext(fileBytes: ByteArray): ImportPreview {
        val det = detect(fileBytes)
        if (det.kind != DetectedKind.PLAINTEXT_NOTES_JSON) throw AvernusException(AvernusErrorCode.NOT_AVERNUS, det.detail)
        return build(det, AvernusReader.parsePlaintext(fileBytes),
            listOf("This Avernus file is NOT encrypted. Delete or secure the original after migration; QuickNotes will encrypt the copy."))
    }

    private fun hash(n: AvernusNote) = Crypto.sha256((n.title + "\u0000" + n.text).toByteArray()).joinToString("") { "%02x".format(it) }

    private fun build(det: Detection, src: List<AvernusNote>, extraWarn: List<String>): ImportPreview {
        val existing = repo.notes.value.mapNotNull { it.sourceHash }.toMutableSet()
        val now = clock.nowMs()
        val cands = src.mapIndexed { i, a ->
            val h = hash(a); val dup = !existing.add(h)
            val meta = linkedMapOf<String, Any?>("geo" to a.geo, "font_size" to a.fontSize?.toLong(), "icon_file" to a.iconFile).apply { putAll(a.extra) }
            Candidate(Note(title = a.title, body = a.text, createdAt = now, updatedAt = now - i, pinned = a.pinned,
                color = NoteColor.fromHex(a.color) ?: NoteColor.YELLOW, colorHex = a.color?.takeIf { NoteColor.fromHex(it) == null },
                sourceHash = h, sourceMeta = meta), dup, a)
        }
        val warnings = extraWarn.toMutableList()
        warnings += "Avernus notes carry no timestamps; created/modified are set to the import time (original order kept)."
        if (src.any { it.extra.isNotEmpty() }) warnings += "Some notes had unrecognised fields; they were preserved in note metadata."
        return ImportPreview(det, cands.map { PreviewItem(it.note.title.ifBlank { "Untitled" }, it.note.body.length, it.duplicate, it.note.body.lineSequence().firstOrNull().orEmpty().take(80)) }, warnings, cands)
    }

    /**
     * Writes the previewed notes in ONE transaction, reads every note back and compares; any failure rolls everything
     * back (via [NoteRepository.saveAllVerified]) and is reported as [ImportFailedException]. Runs off the caller's thread.
     */
    suspend fun commit(preview: ImportPreview, policy: DuplicatePolicy = DuplicatePolicy.SKIP): ImportReport {
        val toWrite = preview.candidates.filter { !it.duplicate || policy == DuplicatePolicy.IMPORT_COPY }
            .map { it.note.copy(id = java.util.UUID.randomUUID().toString()) }
        val skipped = preview.candidates.size - toWrite.size
        try {
            repo.saveAllVerified(toWrite)
        } catch (t: kotlinx.coroutines.CancellationException) {
            throw t
        } catch (t: Throwable) {
            throw if (t is VerificationFailedException) ImportFailedException(t.message ?: "verification failed", t)
            else ImportFailedException("import rolled back: ${t.javaClass.simpleName}", t)
        }
        return ImportReport(toWrite.size, skipped, toWrite.size, preview.warnings)
    }
}

/** Plaintext export is blocked unless the caller explicitly confirms AND re-enters the master password. */
class PlaintextExporter(private val vault: UnlockedVault, private val repo: NoteRepository) {
    fun exportMarkdown(masterPassword: CharArray, userConfirmed: Boolean): String {
        if (!userConfirmed) throw SecurityException("plaintext export requires explicit confirmation")
        if (!vault.verifyPassword(masterPassword)) throw SecurityException("master password verification failed")
        return repo.notes.value.filter { !it.isTrashed }.joinToString("\n\n---\n\n") { "# ${it.title.ifBlank { "Untitled" }}\n\n${it.body}" }
    }
}

/**
 * Pure auto-lock state machine; the Android layer feeds it lifecycle/touch events and a timer tick.
 *
 * EXTERNAL-ACTIVITY GRACE (F-02): opening the system file picker or a BiometricPrompt pushes the app to the background
 * or leaves it without touch events. [beginExternalActivity] opens a bounded window ([externalGraceMs]) in which neither
 * "lock on background" nor the inactivity timer fires. If the user takes longer than the bound, the app locks as usual.
 * Outside the window every rule behaves exactly as before.
 */
class AutoLockPolicy(
    var timeoutMs: Long?, var lockOnBackground: Boolean = true, private val clock: Clock = Clock.System,
    val externalGraceMs: Long = 120_000,
) {
    private var lastActivity = clock.nowMs()
    private var backgroundedAt: Long? = null
    private var externalDeadline = 0L          // 0 = no external activity in progress
    private var graceBoundAtBackground = 0L    // deadline captured when the app was backgrounded inside a grace window

    fun onUserActivity() { lastActivity = clock.nowMs() }

    fun beginExternalActivity() { externalDeadline = clock.nowMs() + externalGraceMs }
    /** Returning from the picker/prompt counts as user activity. */
    fun endExternalActivity() { externalDeadline = 0; lastActivity = clock.nowMs() }
    val externalActive: Boolean get() = externalDeadline != 0L && clock.nowMs() < externalDeadline

    /** @return true if the app must lock right now */
    fun onBackgrounded(): Boolean {
        backgroundedAt = clock.nowMs()
        graceBoundAtBackground = if (externalActive) externalDeadline else 0L
        return lockOnBackground && graceBoundAtBackground == 0L
    }

    /** @return true if the app must lock now (timeout, or the grace bound, elapsed while in background) */
    fun onForegrounded(): Boolean {
        val b = backgroundedAt; backgroundedAt = null
        val t = timeoutMs
        val now = clock.nowMs()
        val expired = when {
            b == null -> false
            graceBoundAtBackground != 0L -> now >= graceBoundAtBackground       // away longer than the allowed window
            t != null -> now - b >= t
            else -> false
        }
        graceBoundAtBackground = 0L
        if (!expired) lastActivity = now
        return expired
    }

    fun shouldLockForInactivity(): Boolean {
        if (externalActive) return false
        val t = timeoutMs ?: return false
        return clock.nowMs() - lastActivity >= t
    }
    fun msRemaining(): Long? = timeoutMs?.let { maxOf(0, it - (clock.nowMs() - lastActivity)) }
}

/**
 * Platform-independent lock orchestration. The Android adapter (core-security AppLockController) forwards process
 * lifecycle events, a 1 s tick while the app is in the foreground, touch events and picker/prompt begin/end here, so the
 * real decision logic is unit-tested on the JVM.
 */
class LockCoordinator(val policy: AutoLockPolicy, private val lock: () -> Unit, private val isUnlocked: () -> Boolean) {
    fun onProcessStart() { if (policy.onForegrounded() && isUnlocked()) lock() }
    fun onProcessStop() { if (policy.onBackgrounded() && isUnlocked()) lock() }
    fun tick() { if (isUnlocked() && policy.shouldLockForInactivity()) lock() }
    fun onUserActivity() = policy.onUserActivity()
    fun beginExternalActivity() = policy.beginExternalActivity()
    fun endExternalActivity() = policy.endExternalActivity()
    fun configure(timeoutSeconds: Int, lockOnBackground: Boolean) {
        policy.timeoutMs = if (timeoutSeconds <= 0) null else timeoutSeconds * 1000L
        policy.lockOnBackground = lockOnBackground
    }
}

/** Failed-unlock throttle with exponential back-off (persisted counter lives in non-secret DataStore). */
class UnlockThrottle(private val clock: Clock = Clock.System, private val baseDelayMs: Long = 1_000, private val freeAttempts: Int = 3) {
    var failures = 0; private set
    private var lockedUntil = 0L
    fun remainingMs(): Long = maxOf(0, lockedUntil - clock.nowMs())
    fun allowed(): Boolean = remainingMs() == 0L
    fun onFailure() { failures++; if (failures > freeAttempts) lockedUntil = clock.nowMs() + minOf(baseDelayMs shl minOf(failures - freeAttempts - 1, 12), 15 * 60_000L) }
    fun onSuccess() { failures = 0; lockedUntil = 0 }
    fun restore(failures: Int, lockedUntil: Long) { this.failures = failures; this.lockedUntil = lockedUntil }
    fun snapshot() = failures to lockedUntil
}
