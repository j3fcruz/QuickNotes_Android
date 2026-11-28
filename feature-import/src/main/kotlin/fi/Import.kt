package com.patronhubdevs.quicknotes.feature.importer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.patronhubdevs.quicknotes.avernus.*
import com.patronhubdevs.quicknotes.domain.*
import com.patronhubdevs.quicknotes.ui.*
import com.patronhubdevs.quicknotes.feature.auth.rememberGuardedLauncher
import com.patronhubdevs.quicknotes.security.SafReader
import com.patronhubdevs.quicknotes.security.Session
import com.patronhubdevs.quicknotes.crypto.Crypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Reads a SAF Uri with the shared 64 MiB bound. Read-only: only ContentResolver.openInputStream is used (no write grant requested). */
private suspend fun read(ctx: Context, uri: Uri): ByteArray = withContext(Dispatchers.IO) { SafReader.read(ctx.contentResolver, uri) }
private fun name(ctx: Context, uri: Uri) = ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
    if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null } ?: uri.lastPathSegment ?: "file"

private fun explain(e: AvernusException) = when (e.code) {
    AvernusErrorCode.INTEGRITY_OR_WRONG_PASSWORD -> "Could not authenticate. The password (or keyfile / salt file) is wrong, or the file was modified or corrupted. Avernus cannot distinguish these cases."
    AvernusErrorCode.UNSUPPORTED_VERSION -> "Unsupported Avernus container version (${e.detail}). Only CVBFv4 is supported."
    AvernusErrorCode.UNSUPPORTED_CIPHER -> "Unsupported cipher id ${e.detail}."
    AvernusErrorCode.NOT_AVERNUS, AvernusErrorCode.BAD_MAGIC -> "This is not an Avernus encrypted notes file."
    AvernusErrorCode.TOO_SHORT -> "The file is truncated or corrupted."
    AvernusErrorCode.INVALID_SALT -> "The salt file is invalid (needs at least 8 bytes; Avernus writes 32)."
    AvernusErrorCode.INVALID_PAYLOAD -> "Decryption succeeded but the note data is malformed: ${e.message}"
    else -> e.message ?: e.code.name
}

private sealed interface Step {
    data object Pick : Step
    data class Preview(val p: ImportPreview) : Step
    data class Done(val r: ImportReport) : Step
}

@Composable
fun ImportAvernusScreen(session: Session, service: ImportService, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current; val scope = rememberCoroutineScope()
    var fileUri by remember { mutableStateOf<Uri?>(null) }; var saltUri by remember { mutableStateOf<Uri?>(null) }; var keyUri by remember { mutableStateOf<Uri?>(null) }
    var fileBytes by remember { mutableStateOf<ByteArray?>(null) }; var det by remember { mutableStateOf<Detection?>(null) }
    var pw by remember { mutableStateOf("") }; var err by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }
    var step by remember { mutableStateOf<Step>(Step.Pick) }; var policy by remember { mutableStateOf(DuplicatePolicy.SKIP) }

    val pickFile = rememberGuardedLauncher(session, ActivityResultContracts.OpenDocument()) { u -> u?.let {
        fileUri = it; err = null; scope.launch { try { val b = read(ctx, it); fileBytes = b; det = service.detect(b) } catch (e: com.patronhubdevs.quicknotes.domain.FileTooLargeException) { err = "That file is larger than 64 MiB, so it is not an Avernus vault." } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: java.io.IOException) { err = "Cannot read the selected file." } } } }
    val pickSalt = rememberGuardedLauncher(session, ActivityResultContracts.OpenDocument()) { saltUri = it }
    val pickKey = rememberGuardedLauncher(session, ActivityResultContracts.OpenDocument()) { keyUri = it }

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        QnTopBar("Import")
        when (val s = step) {
            Step.Pick -> ContentColumn(Modifier.weight(1f)) {
                Text("Import notes from Avernus", style = MaterialTheme.typography.titleLarge)
                StatusBanner(StatusKind.Info, "Your original Avernus files are only read, never modified or uploaded. Nothing leaves this device.")
                QnSection("1. Notes file") {
                    Column(Modifier.padding(Space.x4), verticalArrangement = Arrangement.spacedBy(Space.x3)) {
                        QnButton(fileUri?.let { name(ctx, it) } ?: "Choose Avernus notes file", style = QnButtonStyle.Secondary, icon = Icons.Default.FolderOpen, onClick = { pickFile(arrayOf("*/*")) })
                        det?.let { d ->
                            StatusBanner(if (d.compatible) StatusKind.Success else StatusKind.Error, (if (d.compatible) "Supported: " else "Not supported: ") + d.detail)
                        }
                    }
                }
                if (det?.kind == DetectedKind.CVBF_V4_ENCRYPTED) QnSection("2. Unlock the Avernus file") {
                    Column(Modifier.padding(Space.x4), verticalArrangement = Arrangement.spacedBy(Space.x3)) {
                        QnButton(saltUri?.let { name(ctx, it) } ?: "Choose Avernus salt file", style = QnButtonStyle.Secondary, icon = Icons.Default.VpnKey, onClick = { pickSalt(arrayOf("*/*")) })
                        QnButton(keyUri?.let { name(ctx, it) } ?: "Choose keyfile (optional)", style = QnButtonStyle.Secondary, icon = Icons.Default.VpnKey, onClick = { pickKey(arrayOf("*/*")) })
                        PasswordField("Avernus master password", pw) { pw = it; err = null }
                    }
                }
                err?.let { StatusBanner(StatusKind.Error, it) }
                val canGo = !busy && fileBytes != null && when (det?.kind) { DetectedKind.CVBF_V4_ENCRYPTED -> saltUri != null && pw.isNotEmpty(); DetectedKind.PLAINTEXT_NOTES_JSON -> true; else -> false }
                QnButton(if (busy) "Decrypting (this takes a few seconds)\u2026" else "Decrypt & preview", loading = busy, enabled = canGo, onClick = {
                    busy = true; err = null; val chars = pw.toCharArray(); pw = ""
                    scope.launch {
                        try {
                            val prev = withContext(Dispatchers.Default) {
                                if (det!!.kind == DetectedKind.PLAINTEXT_NOTES_JSON) service.previewPlaintext(fileBytes!!)
                                else service.previewEncrypted(fileBytes!!, read(ctx, saltUri!!), chars, keyUri?.let { read(ctx, it) })
                            }
                            step = Step.Preview(prev)
                        } catch (e: AvernusException) { err = explain(e) } catch (e: Exception) { err = "Failed: ${e.javaClass.simpleName}" }
                        finally { Crypto.wipe(chars); busy = false }
                    }
                })
            }
            is Step.Preview -> ContentColumn(Modifier.weight(1f), scroll = false, verticalArrangement = Arrangement.spacedBy(Space.x3)) {
                Text("Preview: ${s.p.items.size} notes", style = MaterialTheme.typography.titleLarge)
                s.p.warnings.forEach { StatusBanner(StatusKind.Warning, it) }
                LazyColumn(Modifier.weight(1f)) { items(s.p.items) { i -> ListItem(headlineContent = { Text(i.title) }, supportingContent = { Text(i.firstLine, maxLines = 1) },
                    trailingContent = { Text(if (i.duplicate) "Duplicate" else "${i.chars} chars", style = MaterialTheme.typography.labelMedium) }) } }
                SwitchRow("Import duplicates as copies", policy == DuplicatePolicy.IMPORT_COPY, { policy = if (it) DuplicatePolicy.IMPORT_COPY else DuplicatePolicy.SKIP })
                err?.let { StatusBanner(StatusKind.Error, it) }
                QnButton(if (busy) "Encrypting\u2026" else "Confirm migration", loading = busy, onClick = { busy = true; scope.launch {
                    try { step = Step.Done(withContext(Dispatchers.Default) { service.commit(s.p, policy) }) }
                    catch (e: ImportFailedException) { err = "Import failed and was rolled back; nothing was changed. (${e.message})" }
                    finally { busy = false } } })
                QnButton("Cancel", style = QnButtonStyle.Secondary, enabled = !busy, onClick = { step = Step.Pick })
            }
            is Step.Done -> ContentColumn(Modifier.weight(1f)) {
                StatusBanner(StatusKind.Success, "Import complete")
                QnSection("Result") {
                    InfoRow("Imported", s.r.imported.toString()); RowDivider()
                    InfoRow("Skipped duplicates", s.r.skippedDuplicates.toString()); RowDivider()
                    InfoRow("Verified from new vault", s.r.verified.toString())
                }
                s.r.warnings.forEach { StatusBanner(StatusKind.Warning, it) }
                Text("Your original Avernus files were not changed. Keep them until you are satisfied.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                QnButton("Done", onClick = onBack)
            }
        }
    }
}
