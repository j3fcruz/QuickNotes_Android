package com.patronhubdevs.quicknotes.domain

import com.patronhubdevs.quicknotes.crypto.UnlockedVault
import com.patronhubdevs.quicknotes.crypto.VaultException
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.io.InputStream

/** Why an unlock / restore / password change failed, as far as the app can tell. Never derived from exception text. */
enum class VaultFailure { WRONG_PASSWORD, VAULT_CORRUPT, UNSUPPORTED, STORAGE, THROTTLED, FILE_TOO_LARGE, UNEXPECTED }

object Failures {
    /** JVM errors that must never be turned into a user message: the process is not in a trustworthy state. */
    fun isFatal(t: Throwable) = t is VirtualMachineError || t is LinkageError

    /**
     * Only [VaultException.Kind.AUTH_FAILED] means "wrong password". Storage exceptions (IO, SQLite) and anything unknown
     * are NEVER classified as a wrong password, so they can neither feed the throttle nor mislead the user.
     */
    fun classify(t: Throwable): VaultFailure = when {
        t is VaultException -> when (t.kind) {
            VaultException.Kind.AUTH_FAILED -> VaultFailure.WRONG_PASSWORD
            VaultException.Kind.CORRUPT -> VaultFailure.VAULT_CORRUPT
            VaultException.Kind.UNSUPPORTED -> VaultFailure.UNSUPPORTED
            VaultException.Kind.THROTTLED -> VaultFailure.THROTTLED
            else -> VaultFailure.UNEXPECTED
        }
        t is FileTooLargeException -> VaultFailure.FILE_TOO_LARGE
        t is IOException || t is java.sql.SQLException || t.javaClass.name.startsWith("android.database.") -> VaultFailure.STORAGE
        else -> VaultFailure.UNEXPECTED
    }
}

/** Fixed, user-safe wording. No exception text, class names or paths ever reach the screen. */
object UserMessages {
    fun unlock(f: VaultFailure) = when (f) {
        VaultFailure.WRONG_PASSWORD -> "Incorrect master password"
        VaultFailure.VAULT_CORRUPT -> "The vault data looks damaged. If you have a backup, restore it."
        VaultFailure.UNSUPPORTED -> "This vault was created by a newer version of QuickNotes."
        VaultFailure.STORAGE -> "Could not read the app's storage. Try again; if it keeps happening, free up space or restart the phone."
        VaultFailure.THROTTLED -> "Too many attempts. Please wait and try again."
        else -> "Something went wrong. Please try again."
    }
    fun restore(f: VaultFailure) = when (f) {
        VaultFailure.WRONG_PASSWORD -> "Wrong password, or the backup was modified. Nothing was changed."
        VaultFailure.VAULT_CORRUPT, VaultFailure.UNSUPPORTED -> "This is not a valid, supported QuickNotes backup. Nothing was changed."
        VaultFailure.FILE_TOO_LARGE -> "That file is larger than 64 MiB, so it cannot be a QuickNotes backup. Nothing was changed."
        VaultFailure.STORAGE -> "Could not read the file or the app's storage. Nothing was changed."
        else -> "Restore failed. Nothing was changed."
    }
    fun changePassword(f: VaultFailure) = when (f) {
        VaultFailure.WRONG_PASSWORD -> "Current password is incorrect"
        VaultFailure.VAULT_CORRUPT -> "Some notes cannot be read, so the password was not changed and nothing was modified."
        VaultFailure.STORAGE -> "Could not access the app's storage. Nothing was changed."
        else -> "The password could not be changed. Nothing was changed."
    }
}

sealed interface UnlockOutcome {
    data object Success : UnlockOutcome
    data class Failure(val kind: VaultFailure) : UnlockOutcome
}

/**
 * Runs [block] under the unlock throttle. The throttle counts ONLY genuine authentication failures; storage or unexpected
 * failures leave it untouched. Cancellation and fatal JVM errors are rethrown (never swallowed).
 */
suspend fun guardedUnlock(throttle: UnlockThrottle, block: suspend () -> Unit): UnlockOutcome {
    if (!throttle.allowed()) return UnlockOutcome.Failure(VaultFailure.THROTTLED)
    return try {
        block(); throttle.onSuccess(); UnlockOutcome.Success
    } catch (e: CancellationException) { throw e }
    catch (t: Throwable) {
        if (Failures.isFatal(t)) throw t
        val f = Failures.classify(t)
        if (f == VaultFailure.WRONG_PASSWORD) throttle.onFailure()
        UnlockOutcome.Failure(f)
    }
}

/**
 * Builds the repository for an already-unlocked [vault]. If loading fails for ANY reason (including fatal errors) the
 * repository is closed and the vault's key material is wiped before the error propagates, so a failed unlock never
 * leaves a live DEK behind.
 */
suspend fun openRepository(vault: UnlockedVault, access: VaultAccess, clock: Clock = Clock.System): NoteRepository {
    val repo = NoteRepository(vault, access, clock)
    try { repo.load(); repo.recoverDrafts() }
    catch (t: Throwable) { repo.close(); vault.close(); throw t }
    return repo
}

class FileTooLargeException(val limit: Long) : IOException("file exceeds $limit bytes")

/** Incremental, size-bounded reader shared by Avernus import and backup restore (no unbounded readBytes()). */
object BoundedRead {
    const val MAX_BYTES: Long = 64L * 1024 * 1024
    private const val CHUNK = 64 * 1024

    /**
     * @param declaredSize size reported by the provider (or -1/null if unknown); a declared size above [max] is rejected
     * before a single byte is read. The real byte count is always enforced too (providers can lie).
     * The stream is always closed. Peak memory is bounded by about 2 x [max].
     */
    fun read(input: InputStream, max: Long = MAX_BYTES, declaredSize: Long? = null): ByteArray = input.use { s ->
        require(max in 0..(Int.MAX_VALUE - 8).toLong()) { "bad limit" }
        if (declaredSize != null && declaredSize > max) throw FileTooLargeException(max)
        var buf = ByteArray(if (declaredSize != null && declaredSize in 0..max) declaredSize.toInt().coerceAtLeast(1) + 1 else CHUNK)
        var n = 0
        while (true) {
            if (n == buf.size) {                                   // grow, but never beyond max (+1 to detect overflow)
                if (n.toLong() > max) throw FileTooLargeException(max)
                buf = buf.copyOf(minOf(buf.size.toLong() * 2, max + 1).toInt().coerceAtLeast(n + 1))
            }
            val r = s.read(buf, n, minOf(buf.size - n, CHUNK))
            if (r < 0) break
            n += r
            if (n > max) throw FileTooLargeException(max)
        }
        if (n == buf.size) buf else buf.copyOf(n)
    }
}
