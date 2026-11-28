package com.patronhubdevs.quicknotes.feature.backup

import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.patronhubdevs.quicknotes.crypto.VaultException
import com.patronhubdevs.quicknotes.domain.PlaintextExporter
import com.patronhubdevs.quicknotes.feature.auth.rememberGuardedLauncher
import com.patronhubdevs.quicknotes.domain.Failures
import com.patronhubdevs.quicknotes.domain.UserMessages
import com.patronhubdevs.quicknotes.security.SafReader
import com.patronhubdevs.quicknotes.ui.*
import com.patronhubdevs.quicknotes.security.Session
import com.patronhubdevs.quicknotes.security.SessionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Encrypted backups ("QNBK1") are opened by the master password in force when the backup was made; they do not
 * depend on Android Keystore, so they restore on any device. Plaintext export is gated by confirmation + password.
 */
@Composable
fun BackupScreen(session: Session, modifier: Modifier = Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current; val scope = rememberCoroutineScope()
    val u = session.state.collectAsState().value as? SessionState.Unlocked ?: return
    var status by remember { mutableStateOf<Pair<StatusKind, String>?>(null) }; var pw by remember { mutableStateOf("") }; var restoreUri by rememberSaveable { mutableStateOf<android.net.Uri?>(null) }
    var plainPw by remember { mutableStateOf("") }; var plainOk by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }; var confirmRestore by remember { mutableStateOf(false) }

    val create = rememberGuardedLauncher(session, ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) scope.launch { busy = true; status = try {
            // NonCancellable: leaving this screen mid-write must not leave a truncated backup file behind.
            val b = u.access.run { u.vault.exportBackup() }; withContext(Dispatchers.IO + NonCancellable) { ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(b) } }
            StatusKind.Success to "Encrypted backup saved. Keep the master password you use now: it is required to restore this file." } catch (e: Exception) { StatusKind.Error to "Backup failed: ${e.javaClass.simpleName}" }
            busy = false } }
    val restore = rememberGuardedLauncher(session, ActivityResultContracts.OpenDocument()) { restoreUri = it }
    val exportPlain = rememberGuardedLauncher(session, ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) scope.launch { busy = true; status = try {
            val chars = plainPw.toCharArray(); plainPw = ""
            val text = u.access.run { PlaintextExporter(u.vault, u.notes).exportMarkdown(chars, plainOk) }
            withContext(Dispatchers.IO + NonCancellable) { ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) } }
            StatusKind.Warning to "Plaintext export written. This file is NOT encrypted \u2014 protect or delete it." }
            catch (e: SecurityException) { StatusKind.Error to "Export refused: ${e.message}" } catch (e: Exception) { StatusKind.Error to "Export failed." }
            busy = false } }

    fun doRestore() {
        val chars = pw.toCharArray(); pw = ""; busy = true
        scope.launch {
            status = try {
                val bytes = withContext(Dispatchers.IO) { SafReader.read(ctx.contentResolver, restoreUri!!) }   // bounded, incremental, stream always closed
                session.restoreBackup(bytes, chars); StatusKind.Success to "Backup restored."
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { StatusKind.Error to UserMessages.restore(Failures.classify(e)) }
            finally { busy = false }
        }
    }

    if (confirmRestore) ConfirmDialog("Replace current vault?", "Restoring replaces every note in this vault with the contents of the backup. This cannot be undone.",
        "Restore", onConfirm = { confirmRestore = false; doRestore() }, onDismiss = { confirmRestore = false }, destructive = true)

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        QnTopBar("Backup")
        ContentColumn(Modifier.weight(1f)) {
            status?.let { (k, t) -> StatusBanner(k, t) }
            QnSection("Encrypted backup") {
                Column(Modifier.padding(Space.x4), verticalArrangement = Arrangement.spacedBy(Space.x3)) {
                    Text("Saves all notes in one file that opens only with your master password, on any device.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    QnButton("Create encrypted backup", icon = Icons.Default.Backup, enabled = !busy, onClick = { create("quicknotes-${java.time.LocalDate.now()}.qnbackup") })
                }
            }
            QnSection("Restore") {
                Column(Modifier.padding(Space.x4), verticalArrangement = Arrangement.spacedBy(Space.x3)) {
                    Text("Replaces the current vault with a backup file.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    QnButton(restoreUri?.lastPathSegment ?: "Choose backup file", style = QnButtonStyle.Secondary, icon = Icons.Default.FolderOpen, onClick = { restore(arrayOf("*/*")) })
                    PasswordField("Backup's master password", pw) { pw = it }
                    QnButton("Restore", style = QnButtonStyle.Danger, loading = busy, enabled = restoreUri != null && pw.isNotEmpty(), onClick = { confirmRestore = true })
                }
            }
            QnSection("Plaintext export") {
                Column(Modifier.padding(Space.x4), verticalArrangement = Arrangement.spacedBy(Space.x3)) {
                    StatusBanner(StatusKind.Warning, "The exported Markdown file is not encrypted. Anyone with the file can read your notes.")
                    CheckRow("I understand the file will not be encrypted", plainOk, { plainOk = it })
                    PasswordField("Master password", plainPw) { plainPw = it }
                    QnButton("Export as Markdown", style = QnButtonStyle.Secondary, icon = Icons.Default.Description, enabled = plainOk && plainPw.isNotEmpty() && !busy, onClick = { exportPlain("quicknotes-export.md") })
                }
            }
        }
    }
}
