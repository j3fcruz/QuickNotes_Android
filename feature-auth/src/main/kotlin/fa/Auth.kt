package com.patronhubdevs.quicknotes.feature.auth

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.patronhubdevs.quicknotes.crypto.RecoveryCodes
import com.patronhubdevs.quicknotes.domain.Failures
import com.patronhubdevs.quicknotes.domain.UnlockOutcome
import com.patronhubdevs.quicknotes.domain.UserMessages
import com.patronhubdevs.quicknotes.domain.VaultFailure
import com.patronhubdevs.quicknotes.security.Session
import com.patronhubdevs.quicknotes.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

const val MIN_PASSWORD_LENGTH = 10
private val AuthMaxWidth = 480.dp

/** Strength heuristic: length-first (NIST SP 800-63B); no composition rules. Returns 0..4. */
fun passwordScore(p: String): Int = when {
    p.length < MIN_PASSWORD_LENGTH -> 0
    p.length < 12 -> 1
    p.length < 16 -> 2
    p.toSet().size < 6 -> 1
    p.length < 20 -> 3
    else -> 4
}

@Composable
private fun StrengthHint(p: String) {
    val score = passwordScore(p)
    val word = when { p.isEmpty() -> ""; score == 0 -> "Too short"; score == 1 -> "Fair"; score == 2 -> "Good"; else -> "Strong" }
    LinearProgressIndicator(progress = { score / 4f }, Modifier.fillMaxWidth().padding(vertical = Space.x2))
    Text(if (p.length < MIN_PASSWORD_LENGTH) "At least $MIN_PASSWORD_LENGTH characters. A passphrase of several words works well." else "Strength: $word",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun BrandHeader(title: String, subtitle: String) {
    val shape = QnShapes.large
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Image(painterResource(R.drawable.qn_brand_icon), contentDescription = "QuickNotes",
            modifier = Modifier.size(88.dp).clip(shape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape))
        Spacer(Modifier.height(Space.x5))
        Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(Space.x2))
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun FootNote(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(Space.x2))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Shared frame of every auth screen: top bar, scrollable centred body that follows the keyboard, publisher footer above the nav bar. */
@Composable
private fun AuthScaffold(title: String, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null, footer: Boolean = true, body: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        QnTopBar(title, onBack = onBack)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = AuthMaxWidth).fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = Space.x6, vertical = Space.x6),
                verticalArrangement = Arrangement.spacedBy(Space.x3), content = body)
        }
        if (footer) FootNote(Icons.Default.VerifiedUser, "Secured by PatronHubDevs", Modifier.navigationBarsPadding().padding(bottom = Space.x4))
        else Spacer(Modifier.navigationBarsPadding())
    }
}

@Composable
fun CreateVaultScreen(session: Session, modifier: Modifier = Modifier) {
    var p1 by remember { mutableStateOf("") }; var p2 by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }; var ack by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val mismatch = p2.isNotEmpty() && p1 != p2
    AuthScaffold("QuickNotes", modifier) {
        BrandHeader("Create your vault", "Your master password encrypts everything on this device.")
        Spacer(Modifier.height(Space.x2))
        PasswordField("Master password", p1) { p1 = it }
        StrengthHint(p1)
        PasswordField("Confirm password", p2, error = if (mismatch) "Passwords do not match" else null) { p2 = it }
        Text("Next you will get 10 one-time backup codes. They are the ONLY way to reset a forgotten master password: without your password or a backup code your notes cannot be recovered.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        CheckRow("I understand I must keep my password or backup codes safe", ack, { ack = it })
        QnButton(if (busy) "Creating…" else "Create vault", loading = busy, enabled = ack && p1.length >= MIN_PASSWORD_LENGTH && p1 == p2, onClick = {
            busy = true; val pw = p1.toCharArray(); p1 = ""; p2 = ""
            scope.launch { try { session.createVault(pw) } finally { busy = false } }
        })
    }
}

/**
 * Unlock screen (PatronHubDevs design: brand tile, master-password field, primary + biometric buttons, offline footnote).
 * @param onBiometric invoked when the user taps "Unlock with Biometrics"; the host launches BiometricPrompt with
 *        session.biometric.decryptCipher() and completes via session.unlockWithDek(...).
 * @param onForgot opens [RecoveryScreen] (reset with a one-time backup code).
 */
@Composable
fun LockScreen(session: Session, biometricAvailable: Boolean, onBiometric: () -> Unit, onThrottleChanged: (Int, Long) -> Unit,
               onForgot: () -> Unit, modifier: Modifier = Modifier) {
    var pw by remember { mutableStateOf("") }; var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }; var wait by remember { mutableStateOf(session.throttle.remainingMs()) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(wait) { if (wait > 0) { delay(250); wait = session.throttle.remainingMs() } }
    fun submit() {
        if (busy || wait > 0 || pw.isEmpty()) return
        busy = true; val chars = pw.toCharArray(); pw = ""
        scope.launch {
            try {
                when (val r = session.unlock(chars)) {
                    UnlockOutcome.Success -> Unit
                    is UnlockOutcome.Failure -> error = UserMessages.unlock(r.kind)
                }
            } finally { busy = false; wait = session.throttle.remainingMs(); val (f, u) = session.throttle.snapshot(); onThrottleChanged(f, u) }
        }
    }
    AuthScaffold("QuickNotes", modifier) {
        Spacer(Modifier.height(Space.x3))
        BrandHeader("Unlock Vault", "Enter your master password to open your local vault.")
        Spacer(Modifier.height(Space.x6))
        PasswordField("Master Password", pw, onDone = ::submit, error = error) { pw = it; error = null }
        if (wait > 0) StatusBanner(StatusKind.Warning, "Too many attempts. Try again in ${(wait + 999) / 1000} s")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onForgot, modifier = Modifier.heightIn(min = Space.touch)) { Text("Forgot Master Password?", fontWeight = FontWeight.SemiBold) }
        }
        QnButton(if (busy) "Unlocking…" else "Unlock Vault", onClick = ::submit, icon = Icons.Default.Lock, loading = busy, enabled = wait == 0L && pw.isNotEmpty())
        if (biometricAvailable) QnButton("Unlock with Biometrics", onClick = onBiometric, style = QnButtonStyle.Secondary, icon = Icons.Default.Fingerprint)
        Spacer(Modifier.height(Space.x2))
        FootNote(Icons.Default.VpnKey, "Offline Vault • Keys and data never leave this device")
    }
}

/**
 * Forgot master password: one of the 10 backup codes + a new password. The data key is unchanged (nothing is re-encrypted),
 * every old code stops working and a fresh set is shown next ([Session.pendingRecoveryCodes]).
 */
@Composable
fun RecoveryScreen(session: Session, onBack: () -> Unit, onThrottleChanged: (Int, Long) -> Unit, modifier: Modifier = Modifier) {
    var code by remember { mutableStateOf("") }; var p1 by remember { mutableStateOf("") }; var p2 by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }
    var wait by remember { mutableStateOf(session.throttle.remainingMs()) }
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onBack)
    LaunchedEffect(wait) { if (wait > 0) { delay(250); wait = session.throttle.remainingMs() } }
    val ready = wait == 0L && RecoveryCodes.normalize(code) != null && p1.length >= MIN_PASSWORD_LENGTH && p1 == p2
    val mismatch = p2.isNotEmpty() && p1 != p2
    AuthScaffold("Reset master password", modifier, onBack = onBack, footer = false) {
        Text("Use a backup code", style = MaterialTheme.typography.headlineSmall)
        Text("Enter one of the 10 backup codes you saved when you created this vault, then choose a new master password. " +
            "Your notes stay as they are. The code you use and all other old codes stop working, and you will get 10 new ones.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        QnTextField(code, { code = it.take(40); error = null }, "Backup code", placeholder = "XXXX-XXXX-XXXX-XXXX-XXXX", leadingIcon = Icons.Default.VpnKey,
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Next))
        PasswordField("New master password", p1) { p1 = it; error = null }
        StrengthHint(p1)
        PasswordField("Confirm new password", p2, error = if (mismatch) "Passwords do not match" else null) { p2 = it; error = null }
        error?.let { StatusBanner(StatusKind.Error, it) }
        if (wait > 0) StatusBanner(StatusKind.Warning, "Too many attempts. Try again in ${(wait + 999) / 1000} s")
        QnButton(if (busy) "Resetting…" else "Reset password & unlock", loading = busy, enabled = ready, onClick = {
            busy = true; val c = code; val pw = p1.toCharArray(); p1 = ""; p2 = ""
            scope.launch {
                try {
                    when (val r = session.recoverWithCode(c, pw)) {
                        UnlockOutcome.Success -> code = ""
                        is UnlockOutcome.Failure -> error = if (r.kind == VaultFailure.WRONG_PASSWORD) "That backup code is not valid or was already used." else UserMessages.unlock(r.kind)
                    }
                } finally { busy = false; wait = session.throttle.remainingMs(); val (f, u) = session.throttle.snapshot(); onThrottleChanged(f, u) }
            }
        })
        Text("No backup code and no password? The vault cannot be opened by anyone, including PatronHubDevs — the keys exist only on this device.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Shown once after codes are issued. The host clears them from memory via [Session.acknowledgeRecoveryCodes] in [onDone]. */
@Composable
fun RecoveryCodesScreen(codes: List<String>, onCopy: (String) -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier) {
    var saved by remember { mutableStateOf(false) }
    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        QnTopBar("Backup codes")
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = AuthMaxWidth).fillMaxWidth().verticalScroll(rememberScrollState()).padding(Space.x6), verticalArrangement = Arrangement.spacedBy(Space.x3)) {
                Text("Save your 10 backup codes", style = MaterialTheme.typography.headlineSmall)
                Text("If you forget your master password, any ONE of these codes lets you set a new one. Using a code replaces the whole set. They are shown only now.",
                    style = MaterialTheme.typography.bodyMedium)
                StatusBanner(StatusKind.Warning, "Write them down or keep them somewhere safe away from this phone. Anyone who has a code can reset your master password.")
                Surface(shape = QnShapes.medium, color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(Space.x4), verticalArrangement = Arrangement.spacedBy(Space.x3)) {
                        codes.forEachIndexed { i, c ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("${i + 1}".padStart(2), color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = FontFamily.Monospace)
                                Spacer(Modifier.width(Space.x4))
                                Text(c, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
                QnButton("Copy all codes", onClick = { onCopy(codes.mapIndexed { i, c -> "${i + 1}. $c" }.joinToString("\n")) }, style = QnButtonStyle.Secondary, icon = Icons.Default.ContentCopy)
                CheckRow("I have saved these codes somewhere safe", saved, { saved = it })
            }
        }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            QnButton("Continue", onClick = onDone, enabled = saved, modifier = Modifier.widthIn(max = AuthMaxWidth).navigationBarsPadding().padding(Space.x6))
        }
    }
}

@Composable
fun ChangePasswordScreen(session: Session, onDone: () -> Unit, modifier: Modifier = Modifier) {
    var old by remember { mutableStateOf("") }; var n1 by remember { mutableStateOf("") }; var n2 by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val mismatch = n2.isNotEmpty() && n1 != n2
    AuthScaffold("Change master password", modifier, onBack = onDone, footer = false) {
        PasswordField("Current password", old) { old = it; msg = null }
        PasswordField("New password", n1) { n1 = it }
        StrengthHint(n1)
        PasswordField("Confirm new password", n2, error = if (mismatch) "Passwords do not match" else null) { n2 = it }
        Text("All notes are re-encrypted under a fresh data key in one atomic step. Biometric unlock must be re-enabled afterwards, and you will get a new set of 10 backup codes (the old ones stop working). Older backups still open with the password they were made with.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        msg?.let { StatusBanner(StatusKind.Error, it) }
        QnButton(if (busy) "Re-encrypting…" else "Change password", loading = busy, enabled = n1.length >= MIN_PASSWORD_LENGTH && n1 == n2 && old.isNotEmpty(), onClick = {
            busy = true; val o = old.toCharArray(); val n = n1.toCharArray(); old = ""; n1 = ""; n2 = ""
            scope.launch {
                try { session.changePassword(o, n, true); onDone() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { msg = UserMessages.changePassword(Failures.classify(e)) }   // fatal Errors are not Exceptions and still propagate
                finally { busy = false }
            }
        })
        QnButton("Cancel", onClick = onDone, style = QnButtonStyle.Secondary)
    }
}
