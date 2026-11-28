package com.patronhubdevs.quicknotes

import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import com.patronhubdevs.quicknotes.ui.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.patronhubdevs.quicknotes.domain.NotesController
import com.patronhubdevs.quicknotes.domain.OpenDecision
import com.patronhubdevs.quicknotes.crypto.Crypto
import com.patronhubdevs.quicknotes.feature.auth.*
import com.patronhubdevs.quicknotes.feature.backup.BackupScreen
import com.patronhubdevs.quicknotes.feature.importer.ImportAvernusScreen
import com.patronhubdevs.quicknotes.feature.notes.*
import com.patronhubdevs.quicknotes.feature.settings.AboutInfo
import com.patronhubdevs.quicknotes.feature.settings.AboutScreen
import com.patronhubdevs.quicknotes.feature.settings.AppSettings
import com.patronhubdevs.quicknotes.feature.settings.SettingsScreen
import com.patronhubdevs.quicknotes.security.ScreenProtection
import com.patronhubdevs.quicknotes.security.SessionState
import kotlinx.coroutines.launch

private sealed interface Route {
    data object Dashboard : Route; data class Editor(val id: String) : Route; data object Search : Route; data object Folders : Route
    data object Import : Route; data object Backup : Route; data object Settings : Route; data object ChangePassword : Route; data object About : Route
}

private fun Route.isTopLevel() = this == Route.Dashboard || this == Route.Import || this == Route.Backup || this == Route.Settings
private fun Route.parent(): Route = when (this) { Route.About, Route.ChangePassword -> Route.Settings; else -> Route.Dashboard }
private enum class TopTab(val label: String, val icon: ImageVector, val route: Route) {
    Notes("Notes", Icons.Default.StickyNote2, Route.Dashboard), Import("Import", Icons.Default.FileDownload, Route.Import),
    Backup("Backup", Icons.Default.Backup, Route.Backup), Settings("Settings", Icons.Default.Settings, Route.Settings),
}

/** Survives rotation/recreation (no Parcelable needed). Locked notes are still re-gated by the controller after any recreation. */
private val RouteSaver = Saver<Route, String>(
    save = { r -> when (r) { Route.Dashboard -> "d"; is Route.Editor -> "e:${r.id}"; Route.Search -> "s"; Route.Folders -> "f"; Route.Import -> "i"; Route.Backup -> "b"; Route.Settings -> "t"; Route.ChangePassword -> "c"; Route.About -> "a" } },
    restore = { v -> when { v.startsWith("e:") -> Route.Editor(v.substring(2)); v == "s" -> Route.Search; v == "f" -> Route.Folders; v == "i" -> Route.Import; v == "b" -> Route.Backup; v == "t" -> Route.Settings; v == "c" -> Route.ChangePassword; v == "a" -> Route.About; else -> Route.Dashboard } },
)

class MainActivity : FragmentActivity() {
    private val app get() = application as QuickNotesApp
    private val coordinator get() = app.session.lockCoordinator

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()   // transparent system bars; screens handle insets (QnTopBar, navigation bar, ime) themselves
        // Secure by default until settings are loaded (prevents a first-frame leak).
        ScreenProtection.apply(this, true)
        // Lifecycle locking + inactivity ticker are owned by AppLockController (installed once in Application): nothing is registered here,
        // so Activity recreation can never duplicate observers.
        lifecycleScope.launch { app.session.refresh() }

        setContent {
            val s by app.settings.flow.collectAsStateWithLifecycle(AppSettings())
            LaunchedEffect(s) {
                coordinator.configure(s.autoLockSeconds, s.lockOnBackground)
                ScreenProtection.apply(this@MainActivity, s.screenshotProtection); app.session.throttle.restore(s.failedAttempts, s.lockedUntilMs)
            }
            QuickNotesTheme(s.theme) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Root(s) } }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean { coordinator.onUserActivity(); return super.dispatchTouchEvent(ev) }

    @Composable private fun Root(s: AppSettings) {
        val st by app.session.state.collectAsStateWithLifecycle()
        val pendingCodes by app.session.pendingRecoveryCodes.collectAsStateWithLifecycle()
        var recovering by rememberSaveable { mutableStateOf(false) }
        // Dropping the ViewModelStore on lock discards every decrypted controller/editor reference.
        LaunchedEffect(st::class) { if (st !is SessionState.Unlocked) viewModelStore.clear(); if (st !is SessionState.Locked) recovering = false }
        val codes = pendingCodes
        if (codes != null) {
            // Backup codes are always shown with screenshots blocked, whatever the user's setting says; restored afterwards.
            DisposableEffect(Unit) { ScreenProtection.apply(this@MainActivity, true); onDispose { ScreenProtection.apply(this@MainActivity, s.screenshotProtection) } }
            RecoveryCodesScreen(codes, onCopy = { app.clipboard.copy("recovery codes", it, s.clipboardClearSeconds) }, onDone = { app.session.acknowledgeRecoveryCodes() })
        } else AnimatedContent(st, transitionSpec = { fadeIn() togetherWith fadeOut() }, contentKey = { it::class }, label = "session") { state ->
            when (state) {
                SessionState.NoVault -> CreateVaultScreen(app.session)
                SessionState.Locked -> {
                    val throttled: (Int, Long) -> Unit = { f, u -> lifecycleScope.launch { app.settings.setThrottle(f, u) } }
                    if (recovering) RecoveryScreen(app.session, onBack = { recovering = false }, onThrottleChanged = throttled)
                    else LockScreen(app.session, s.biometricEnabled && app.session.biometricEnrolled(), onBiometric = ::biometricUnlock,
                        onThrottleChanged = throttled, onForgot = { recovering = true })
                }
                is SessionState.Unlocked -> Unlocked(state, s)
            }
        }
    }

    @Composable private fun Unlocked(u: SessionState.Unlocked, s: AppSettings) {
        val vm: NotesViewModel = viewModel(key = "notes-${System.identityHashCode(u.vault)}", factory = NotesViewModel.factory(u.notes))
        val c = vm.controller
        var route by rememberSaveable(stateSaver = RouteSaver) { mutableStateOf<Route>(Route.Dashboard) }
        BackHandlerCompat(route != Route.Dashboard) { route = route.parent() }
        var pwGate by remember { mutableStateOf<(() -> Unit)?>(null) }
        pwGate?.let { action -> PasswordGate(u, onOk = { pwGate = null; action() }, onCancel = { pwGate = null }) }
        // The ONLY way into a note (dashboard, search, restored route): locked notes always pass the re-auth gate (F-05).
        fun openNote(id: String) {
            when (c.requestOpen(id)) {
                OpenDecision.ALLOWED -> route = Route.Editor(id)
                OpenDecision.NEEDS_AUTH -> reauthThen({ pwGate = it }) { c.markRevealed(id); route = Route.Editor(id) }
                OpenDecision.NOT_FOUND -> Unit
            }
        }
        // A restored Editor route (after recreation) for a locked note falls back to the dashboard until the gate is passed.
        LaunchedEffect(route) { (route as? Route.Editor)?.let { if (c.requestOpen(it.id) == OpenDecision.NEEDS_AUTH) route = Route.Dashboard } }
        val reduced = LocalReducedMotion.current
        val top = route.isTopLevel()
        val imeOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        Column(Modifier.fillMaxSize()) {
            // Sub-screens sit above the system navigation bar; top-level destinations leave it to the NavigationBar. Both follow the keyboard.
            Box(Modifier.weight(1f).then(if (top) Modifier else Modifier.navigationBarsPadding()).imePadding()) {
                AnimatedContent(route, label = "route", transitionSpec = {
                    val toTop = targetState.isTopLevel(); val fromTop = initialState.isTopLevel()
                    when {
                        reduced -> EnterTransition.None togetherWith ExitTransition.None
                        toTop && fromTop -> fadeIn(tween(160)) togetherWith fadeOut(tween(100))
                        !toTop -> (slideInHorizontally(tween(220)) { it / 10 } + fadeIn(tween(220))) togetherWith fadeOut(tween(120))   // going deeper
                        else -> fadeIn(tween(200)) togetherWith (slideOutHorizontally(tween(200)) { it / 10 } + fadeOut(tween(140)))   // coming back
                    }
                }) { r ->
                    when (r) {
                        Route.Dashboard -> NotesDashboard(c, onOpen = ::openNote, onCreated = { id -> route = Route.Editor(id) }, onSearch = { route = Route.Search }, onFolders = { route = Route.Folders })
                        is Route.Editor -> NoteEditor(c, r.id, onBack = { route = Route.Dashboard }, onCopy = { app.clipboard.copy("note", it, s.clipboardClearSeconds) })
                        Route.Search -> SearchScreen(c, onOpen = ::openNote, onBack = { route = Route.Dashboard })
                        Route.Folders -> FoldersAndTagsScreen(c, onBack = { route = Route.Dashboard })
                        Route.Import -> ImportAvernusScreen(app.session, u.import, onBack = { route = Route.Dashboard })
                        Route.Backup -> BackupScreen(app.session)
                        Route.Settings -> SettingsScreen(s, app.settings, app.session, onChangePassword = { route = Route.ChangePassword },
                            onEnableBiometric = { enrolBiometric(u) }, onLockNow = { app.session.lock() }, onAbout = { route = Route.About },
                            onRecoveryCodes = { pwGate = { lifecycleScope.launch { app.session.generateRecoveryCodes() } } })
                        Route.About -> { val ctx = androidx.compose.ui.platform.LocalContext.current
                            AboutScreen(remember { AboutInfo.from(ctx, BuildConfig.BUILD_TYPE, BuildConfig.RELEASE_DATE) }, onBack = { route = Route.Settings }) }
                        Route.ChangePassword -> ChangePasswordScreen(app.session, onDone = { route = Route.Settings })
                    }
                }
            }
            if (top && !imeOpen) NavigationBar {
                TopTab.entries.forEach { t ->
                    NavigationBarItem(selected = route == t.route, onClick = { route = t.route }, alwaysShowLabel = true,
                        icon = { Icon(t.icon, contentDescription = null) }, label = { Text(t.label) })
                }
            }
        }
    }

    @Composable private fun PasswordGate(u: SessionState.Unlocked, onOk: () -> Unit, onCancel: () -> Unit) {
        var pw by remember { mutableStateOf("") }; var bad by remember { mutableStateOf(false) }; val scope = rememberCoroutineScope()
        fun submit() { if (pw.isEmpty()) return; val c = pw.toCharArray(); pw = ""
            scope.launch { val ok = u.access.run { u.vault.verifyPassword(c) }; Crypto.wipe(c); if (ok) onOk() else bad = true } }
        AlertDialog(onDismissRequest = onCancel, shape = QnShapes.large, title = { Text("Confirm it\u2019s you") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(Space.x2)) {
                Text("Enter your master password to continue.", style = MaterialTheme.typography.bodyMedium)
                PasswordField("Master password", pw, onDone = ::submit, error = if (bad) "Incorrect password" else null) { pw = it; bad = false } } },
            confirmButton = { TextButton(onClick = ::submit, enabled = pw.isNotEmpty()) { Text("Continue") } },
            dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } })
    }

    @Composable private fun BackHandlerCompat(enabled: Boolean, onBack: () -> Unit) = androidx.activity.compose.BackHandler(enabled, onBack)

    // ---------- biometric ----------
    private fun canBiometric() = BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
    private fun info(title: String) = BiometricPrompt.PromptInfo.Builder().setTitle(title)
        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG).setNegativeButtonText("Use password").build()

    /** BiometricPrompt callbacks that always close the external-activity grace window (success, error and cancel). */
    private abstract inner class GuardedCallback : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { app.session.endExternalActivity() }
        override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) { app.session.endExternalActivity(); succeeded(r) }
        abstract fun succeeded(r: BiometricPrompt.AuthenticationResult)
    }
    private fun prompt(info: BiometricPrompt.PromptInfo, crypto: BiometricPrompt.CryptoObject?, onOk: (BiometricPrompt.AuthenticationResult) -> Unit) {
        val cb = object : GuardedCallback() { override fun succeeded(r: BiometricPrompt.AuthenticationResult) = onOk(r) }
        val bp = BiometricPrompt(this, ContextCompat.getMainExecutor(this), cb)
        app.session.beginExternalActivity()
        try { if (crypto != null) bp.authenticate(info, crypto) else bp.authenticate(info) } catch (e: Exception) { app.session.endExternalActivity(); throw e }
    }

    private fun enrolBiometric(u: SessionState.Unlocked) {
        if (!canBiometric()) { toast("Set up a fingerprint or face unlock in Android settings first."); return }
        val cipher = app.session.biometric.encryptCipher() ?: run { toast("Could not create a secure biometric key on this device."); return }
        prompt(info("Enable biometric unlock"), BiometricPrompt.CryptoObject(cipher)) { r ->
            val authed = r.cryptoObject?.cipher ?: return@prompt
            val dek = try { u.vault.copyDekForDeviceWrap() } catch (e: Exception) { return@prompt }   // vault locked meanwhile
            lifecycleScope.launch {
                try {
                    if (app.session.biometric.finishEnrol(authed, dek)) app.settings.setBiometric(true)
                    else toast("Biometric setup failed.")
                } finally { Crypto.wipe(dek) }
            }
        }
    }

    private fun biometricUnlock() {
        val cipher = app.session.biometric.decryptCipher() ?: run {
            // key invalidated (e.g. new fingerprint enrolled) or never set: drop it, require the password
            lifecycleScope.launch { app.session.biometric.clear(); app.settings.setBiometric(false) }
            toast("Biometric unlock is no longer valid. Use your master password and re-enable it in Settings.")
            return
        }
        prompt(info("Unlock QuickNotes"), BiometricPrompt.CryptoObject(cipher)) { r ->
            val authed = r.cryptoObject?.cipher ?: return@prompt
            val dek = app.session.biometric.finishUnlock(authed) ?: run { toast("Biometric unlock failed. Use your password."); return@prompt }
            lifecycleScope.launch { try { app.session.unlockWithDek(dek) } catch (e: Exception) { toast("Biometric unlock failed. Use your password.") } finally { Crypto.wipe(dek) } }
        }
    }

    private fun toast(m: String) = android.widget.Toast.makeText(this, m, android.widget.Toast.LENGTH_LONG).show()

    /** Per-note lock gate = UI re-authentication inside an already-unlocked vault (NOT a second cryptographic layer; see SECURITY.md). */
    private fun reauthThen(showPasswordGate: (() -> Unit) -> Unit, action: () -> Unit) {
        if (!canBiometric()) { showPasswordGate(action); return }
        prompt(info("Open locked note"), null) { action() }
    }
}
