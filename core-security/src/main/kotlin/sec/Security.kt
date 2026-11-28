package com.patronhubdevs.quicknotes.security

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.view.WindowManager
import com.patronhubdevs.quicknotes.crypto.*
import com.patronhubdevs.quicknotes.database.QuickNotesDb
import com.patronhubdevs.quicknotes.database.RoomVaultStore
import com.patronhubdevs.quicknotes.domain.*
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

sealed interface SessionState {
    data object NoVault : SessionState
    data object Locked : SessionState
    data class Unlocked(val vault: UnlockedVault, val notes: NoteRepository, val import: ImportService, val access: VaultAccess) : SessionState
}

/**
 * Single owner of the unlocked vault. Everything decrypted lives only inside [SessionState.Unlocked];
 * [lock] wipes the DEK and drops every decrypted reference.
 *
 * THREADING (F-01): every vault/Room operation goes through [access] (one fair mutex + a dedicated background thread),
 * so nothing blocks the main thread and password rotation / restore / backup can never interleave with note writes.
 * Do not call [VaultAccess.run] from inside another run block (the mutex is not re-entrant).
 */
class Session(private val db: QuickNotesDb, private val argonParams: Argon2Params = VaultFormat.DEFAULT_PARAMS) {
    val store = RoomVaultStore(db)
    private val manager = VaultManager(store)
    val access: VaultAccess = VaultAccess.singleThread("qn-vault")
    val throttle = UnlockThrottle()
    private val _state = MutableStateFlow<SessionState>(SessionState.Locked)
    val state: StateFlow<SessionState> get() = _state

    /** Lock policy + coordinator live with the session (Application scope), NOT with the Activity: recreation cannot duplicate them. */
    val policy = AutoLockPolicy(60_000, true)
    val lockCoordinator = LockCoordinator(policy, { lock() }, { _state.value is SessionState.Unlocked })
    /** Bracket every system UI that backgrounds the app on purpose (SAF picker, BiometricPrompt). Bounded by [AutoLockPolicy.externalGraceMs]. */
    fun beginExternalActivity() = lockCoordinator.beginExternalActivity()
    fun endExternalActivity() = lockCoordinator.endExternalActivity()

    suspend fun refresh() { access.run { if (!manager.exists()) _state.value = SessionState.NoVault }; biometric.load() }

    /**
     * One-time backup codes waiting to be shown to the user (create vault, recovery, password rotation, restore, "generate new codes").
     * Held in memory only, never persisted; the UI must clear it via [acknowledgeRecoveryCodes] once the user confirms they saved them.
     */
    private val _pendingCodes = MutableStateFlow<List<String>?>(null)
    val pendingRecoveryCodes: StateFlow<List<String>?> get() = _pendingCodes
    fun acknowledgeRecoveryCodes() { _pendingCodes.value = null }

    /** New set of codes for the open vault; every previous code stops working. Caller must have re-authenticated the user. */
    suspend fun generateRecoveryCodes() {
        val u = _state.value as? SessionState.Unlocked ?: error("locked")
        _pendingCodes.value = access.run { u.vault.generateRecoveryCodes() }
    }

    /** Best effort after an operation that already succeeded: a failure here must not undo it (Settings can issue codes later). */
    private suspend fun issueCodesQuietly() {
        try { generateRecoveryCodes() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { /* no codes yet */ }
    }

    /** Same, for a vault that is not yet the session's open vault: codes are queued BEFORE [open] so the UI never flashes the notes first. */
    private suspend fun queueCodesQuietly(v: UnlockedVault) {
        try { _pendingCodes.value = access.run { v.generateRecoveryCodes() } }
        catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { /* no codes yet */ }
    }

    suspend fun createVault(password: CharArray) {
        try { val v = access.run { manager.create(password, argonParams) }; queueCodesQuietly(v); open(v) } finally { Crypto.wipe(password) }
    }

    /**
     * Forgot-password path. Goes through the same [throttle] as a password attempt: only a code that opens no slot counts as a failure.
     * On success the vault is open under [newPassword] and a fresh set of codes is pending display.
     */
    suspend fun recoverWithCode(code: String, newPassword: CharArray): UnlockOutcome = try {
        guardedUnlock(throttle) {
            val r = access.run { manager.recoverWithCode(code, newPassword, argonParams) }
            _pendingCodes.value = r.newCodes
            open(r.vault)
        }
    } finally { Crypto.wipe(newPassword) }

    /**
     * @throws VaultException(AUTH_FAILED) only for a wrong password; [throttle] is updated and must be consulted by the caller first.
     * Corrupt individual records never fail the unlock: they are quarantined by [NoteRepository.load] (F-03).
     */
    suspend fun unlock(password: CharArray): UnlockOutcome = try {
        guardedUnlock(throttle) { open(access.run { manager.unlock(password) }) }
    } finally { Crypto.wipe(password) }

    suspend fun unlockWithDek(dek: ByteArray) {
        try { open(access.run { manager.unlockWithDek(dek) }) } finally { Crypto.wipe(dek) }
    }

    /** Build the repository (load + quarantine + draft recovery all go through [access]); on any failure wipe the DEK. */
    private suspend fun open(v: UnlockedVault) {
        val repo = openRepository(v, access)     // wipes the DEK if loading fails for any reason
        lockCoordinator.onUserActivity()
        _state.value = SessionState.Unlocked(v, repo, ImportService(v, repo), access)
    }

    fun lock() {
        val cur = _state.value
        if (cur is SessionState.Unlocked) { _state.value = SessionState.Locked; cur.notes.close(); cur.vault.close() }
    }

    /** Serialised against every other vault operation; the old vault is replaced only when the backup authenticates. */
    suspend fun restoreBackup(bytes: ByteArray, password: CharArray) {
        // NonCancellable: lock() flips the state to Locked, which disposes the Backup screen and cancels ITS coroutine scope. Without this the
        // restore was cut off after the swap but before open(), dropping the user on the lock screen with the work half done.
        withContext(NonCancellable) {
            try {
                val v = access.run { manager.restoreBackup(bytes, password, beforeCommit = ::lock) }   // a wrong password/corrupt file leaves the session untouched
                queueCodesQuietly(v); open(v)     // restore clears the device-local slots: issue a new set
                withContext(Dispatchers.IO) { biometric.clearBlocking() }   // old DEK wrap is invalid for the restored vault
            } finally { Crypto.wipe(password) }
        }
    }

    /**
     * Rotation runs inside [access], so no note write can land between the re-encryption snapshot and the commit (lost-update safe).
     * @throws VaultException(CORRUPT) with nothing modified when a record is unreadable and [allowUnreadable] is false.
     */
    suspend fun changePassword(old: CharArray, new: CharArray, rotateDataKey: Boolean = true) {
        val u = _state.value as? SessionState.Unlocked ?: error("locked")
        try {
            access.run { u.vault.changePassword(old, new, rotateDataKey) }
            if (rotateDataKey) { withContext(Dispatchers.IO) { biometric.clearBlocking() }; issueCodesQuietly() }   // rotation invalidated the old slots
        } finally { Crypto.wipe(old); Crypto.wipe(new) }
    }

    val biometric = BiometricStore(store)
    fun biometricEnrolled() = biometric.isEnrolled()
}

/**
 * Device-specific biometric convenience unlock. The DEK is wrapped by a hardware-backed Keystore AES-GCM key that
 * requires per-use biometric authentication and is invalidated on biometric enrolment change. This wrap is
 * device-local, is NOT included in backups, and never replaces the master password (backups open with the password only).
 */
class BiometricStore(private val store: RoomVaultStore) {
    private val alias = "qn_bio_dek_v1"
    private val ks get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    /** In-memory copy of the wrapped-DEK blob so main-thread callers never touch Room (Room forbids main-thread access). */
    @Volatile private var blob: ByteArray? = null

    /** Load the persisted blob. Call once at startup (Session.refresh does). */
    suspend fun load() = withContext(Dispatchers.IO) { blob = store.getBiometricBlob() }

    fun isEnrolled(): Boolean = blob != null && runCatching { ks.containsAlias(alias) }.getOrDefault(false)

    private fun deleteKey() { runCatching { ks.deleteEntry(alias) } }

    /** Blocking DB work: call only from a background thread. */
    fun clearBlocking() { blob = null; store.clearBiometricBlob(); deleteKey() }
    suspend fun clear() = withContext(Dispatchers.IO) { clearBlocking() }

    private fun newKey(): SecretKey {
        val b = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= 30) b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        else @Suppress("DEPRECATION") b.setUserAuthenticationValidityDurationSeconds(-1)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(b.build()) }.generateKey()
    }

    /** Cipher for BiometricPrompt.CryptoObject at enrolment. Touches only the Keystore (no database). Returns null if the key cannot be created. */
    fun encryptCipher(): Cipher? = try {
        deleteKey()
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, newKey()) }
    } catch (e: Exception) { deleteKey(); null }

    /** Call after the prompt succeeds. Persists on IO. Returns false if wrapping failed. */
    suspend fun finishEnrol(authed: Cipher, dek: ByteArray): Boolean = try {
        val ct = authed.doFinal(dek)
        val out = byteArrayOf(authed.iv.size.toByte()) + authed.iv + ct
        withContext(Dispatchers.IO) { store.putBiometricBlob(out); blob = out }
        true
    } catch (e: Exception) { false }

    /** Cipher for unlock; null if not enrolled or the key was invalidated (caller then calls [clear] and falls back to the password). */
    fun decryptCipher(): Cipher? {
        val b = blob ?: return null
        return try {
            val key = ks.getKey(alias, null) as SecretKey
            val ivLen = b[0].toInt(); val iv = b.copyOfRange(1, 1 + ivLen)
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv)) }
        } catch (e: Exception) { null }
    }
    fun finishUnlock(authed: Cipher): ByteArray? = try {
        val b = blob!!; val ivLen = b[0].toInt(); authed.doFinal(b, 1 + ivLen, b.size - 1 - ivLen)
    } catch (e: Exception) { null }
}

object ScreenProtection {
    /** FLAG_SECURE blocks screenshots, screen recording and the recents thumbnail. */
    fun apply(activity: Activity, enabled: Boolean) {
        if (enabled) activity.window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(!enabled)
    }
}

/** Copies as "sensitive" (hidden from clipboard previews on API 33+) and auto-clears if the clip is still ours. */
class ClipboardGuard(ctx: Context) {
    private val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val h = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null

    fun copy(label: String, text: String, clearAfterSec: Int) {
        val clip = ClipData.newPlainText(label, text)
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        cm.setPrimaryClip(clip)
        pending?.let(h::removeCallbacks)
        if (clearAfterSec <= 0) return
        val mine = text.hashCode()
        pending = Runnable { clearIfUnchanged(mine) }.also { h.postDelayed(it, clearAfterSec * 1000L) }
    }
    fun clearNow() { pending?.let(h::removeCallbacks); runCatching { if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip() else cm.setPrimaryClip(ClipData.newPlainText("", "")) } }
    private fun clearIfUnchanged(h0: Int) {
        val cur = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        if (cur == null || cur.hashCode() == h0) clearNow()
    }
}


/**
 * Installs EXACTLY ONE process-level lifecycle observer + inactivity ticker for the whole app (call from Application.onCreate).
 * Activity recreation (rotation, theme change, process-preserving config change) neither touches nor duplicates it, and it does
 * not leak an Activity because it only references the Application-scoped [Session].
 *
 * ProcessLifecycleOwner stops only after every Activity has stopped (with a ~700 ms debounce), so rotation never locks the app.
 * Pickers/BiometricPrompt that deliberately background the app are bracketed by [Session.beginExternalActivity]/[Session.endExternalActivity].
 */
class AppLockController(private val session: Session) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var ticker: Job? = null
    private var installed = false

    @Synchronized fun install() {
        if (installed) return
        installed = true
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                session.lockCoordinator.onProcessStart()
                ticker?.cancel()
                ticker = scope.launch { while (true) { delay(1000); session.lockCoordinator.tick() } }
            }
            override fun onStop(owner: LifecycleOwner) {
                ticker?.cancel(); ticker = null
                session.lockCoordinator.onProcessStop()
            }
        })
    }
}
