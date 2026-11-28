package com.patronhubdevs.quicknotes.feature.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Info
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.patronhubdevs.quicknotes.domain.ReleaseIntegrity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.patronhubdevs.quicknotes.crypto.RuntimeInfo
import com.patronhubdevs.quicknotes.domain.Changelog
import com.patronhubdevs.quicknotes.domain.ProductSite
import com.patronhubdevs.quicknotes.domain.Publisher
import com.patronhubdevs.quicknotes.domain.SafeLinks
import com.patronhubdevs.quicknotes.ui.*

/** Every value is read at runtime from the installed package / system / bundled library; nothing here is typed in by hand. */
data class AboutInfo(
    val appName: String, val versionName: String, val buildNumber: Long, val packageName: String, val buildType: String,
    val androidRelease: String, val sdkInt: Int, val bouncyCastle: String, val releaseDate: String = "Not stamped (development build)",
) {
    companion object {
        /** @param buildType BuildConfig.BUILD_TYPE of the app module ("debug"/"release"). */
        fun from(ctx: Context, buildType: String, releaseDate: String = "Not stamped (development build)"): AboutInfo {
            val pm = ctx.packageManager
            val pi = pm.getPackageInfo(ctx.packageName, 0)
            val build = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
            return AboutInfo(
                appName = Publisher.PRODUCT_NAME, versionName = pi.versionName ?: "unknown", buildNumber = build, packageName = ctx.packageName,
                buildType = buildType.replaceFirstChar { it.uppercase() }, androidRelease = Build.VERSION.RELEASE ?: "unknown", sdkInt = Build.VERSION.SDK_INT,
                bouncyCastle = RuntimeInfo.bouncyCastleVersion(), releaseDate = releaseDate,
            )
        }
    }
}

private fun openHttps(ctx: Context, url: String) {
    if (!SafeLinks.isSafeHttps(url)) return
    val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try { ctx.startActivity(i) } catch (e: ActivityNotFoundException) { android.widget.Toast.makeText(ctx, "No browser app found", android.widget.Toast.LENGTH_SHORT).show() }
}

/** Settings -> About. Fully offline; the only network use is the user tapping a link (handed to the default browser). */
@Composable
fun AboutScreen(info: AboutInfo, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val year = remember { java.time.Year.now().value }
    val entry = remember(info.versionName) { Changelog.forVersion(info.versionName) }
    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        QnTopBar("About", onBack = onBack)
        ContentColumn(Modifier.weight(1f)) {
            QnSection("Application") {
                InfoRow("Application", info.appName); RowDivider(); InfoRow("Version", info.versionName); RowDivider(); InfoRow("Build number", info.buildNumber.toString()); RowDivider()
                InfoRow("Publisher", Publisher.NAME); RowDivider(); InfoRow("Package name", info.packageName); RowDivider(); InfoRow("Build type", info.buildType)
            }
            ReleaseIntegritySection(info)
            QnSection("Device") { InfoRow("Android version", "${info.androidRelease} (API ${info.sdkInt})") }
            QnSection("Technology") { InfoRow("BouncyCastle (Argon2id)", info.bouncyCastle) }
            QnSection("What's new in ${info.versionName}") {
                Column(Modifier.padding(Space.x4), verticalArrangement = Arrangement.spacedBy(Space.x1)) {
                    if (entry == null) Text("No release notes are available for this version.", style = MaterialTheme.typography.bodyMedium)
                    else entry.sections.forEach { (title, items) ->
                        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = Space.x2).semantics { heading() })
                        items.forEach { Text("\u2022  $it", style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
            ProductSite.url?.takeIf { SafeLinks.isSafeHttps(it) }?.let { url -> QnSection(ProductSite.LABEL) { LinkRow(url) { openHttps(ctx, url) } } }
            QnSection("Official publisher website") {
                Column(Modifier.padding(horizontal = Space.x4, vertical = Space.x2)) {
                    Text(Publisher.WEBSITE_LABEL, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LinkRow(Publisher.WEBSITE_URL) { openHttps(ctx, Publisher.WEBSITE_URL) }
                }
            }
            Text(Publisher.copyright(year), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = Space.x1))
        }
    }
}

@Composable private fun LinkRow(url: String, onClick: () -> Unit) = TextButton(onClick = onClick, modifier = Modifier.heightIn(min = Space.touch)) {
    Text(url, color = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(Space.x2)); Icon(Icons.AutoMirrored.Filled.OpenInNew, "Opens in your browser", Modifier.size(16.dp))
}

/** "PatronHubDevs Release Integrity": values measured on this device + a paste-and-compare check against the independently published manifest. */
@Composable
private fun ReleaseIntegritySection(info: AboutInfo) {
    val ctx = LocalContext.current; val clip = LocalClipboardManager.current
    val id by produceState<ReleaseIdentity?>(null) { value = withContext(Dispatchers.IO) { ReleaseIdentity.load(ctx) } }
    var details by remember { mutableStateOf(false) }; var pasted by remember { mutableStateOf("") }
    fun copy(label: String, v: String) {
        clip.setText(AnnotatedString(v))
        if (Build.VERSION.SDK_INT < 33) android.widget.Toast.makeText(ctx, "$label copied", android.widget.Toast.LENGTH_SHORT).show()   // Android 13+ shows its own confirmation
    }
    val official = !info.buildType.equals("Debug", ignoreCase = true)
    val cert = id?.certSha256?.firstOrNull()
    QnSection("PatronHubDevs Release Integrity") {
        InfoRow("Publisher", Publisher.NAME); RowDivider(); InfoRow("Application", info.appName); RowDivider()
        InfoRow("Version", info.versionName); RowDivider(); InfoRow("Build number", info.buildNumber.toString()); RowDivider(); InfoRow("Release date", info.releaseDate); RowDivider()
        HashRow("APK SHA-256", id?.apkSha256, loading = id == null, copyLabel = "Copy SHA-256") { copy("SHA-256", it) }; RowDivider()
        HashRow(if ((id?.certSha256?.size ?: 0) > 1) "Signing certificate SHA-256 (first of ${id?.certSha256?.size})" else "Signing certificate SHA-256", cert, loading = id == null, copyLabel = "Copy signing fingerprint") { copy("Signing fingerprint", it) }
        Column(Modifier.padding(Space.x4), verticalArrangement = Arrangement.spacedBy(Space.x3)) {
            StatusBanner(if (official) StatusKind.Info else StatusKind.Warning,
                if (official) "Not verified by the app. An app cannot vouch for itself: compare the two values above with the official release manifest, or paste a published value below."
                else "Debug build: not an official release.")
            id?.error?.let { StatusBanner(StatusKind.Error, it) }
            if (id?.isSplitInstall == true) StatusBanner(StatusKind.Info, "Installed as split APKs (for example from an app store). The value shown is for the base APK only and will not equal a universal release APK.")
            QnTextField(pasted, { pasted = it }, "Published SHA-256 (APK or certificate)", helper = "Paste the value from the official release page.")
            when (ReleaseIntegrity.compare(pasted, id?.apkSha256)) {
                ReleaseIntegrity.Comparison.EMPTY -> Unit
                ReleaseIntegrity.Comparison.INVALID_FORMAT -> StatusBanner(StatusKind.Error, "That is not a SHA-256 value (64 hexadecimal characters).")
                ReleaseIntegrity.Comparison.MATCH -> StatusBanner(StatusKind.Success, "Matches this installation's APK SHA-256.")
                ReleaseIntegrity.Comparison.MISMATCH ->
                    if (ReleaseIntegrity.compare(pasted, cert) == ReleaseIntegrity.Comparison.MATCH) StatusBanner(StatusKind.Success, "Matches this installation's signing certificate fingerprint. (It says nothing about the APK file itself.)")
                    else StatusBanner(StatusKind.Error, "Does not match this installation's APK or signing certificate. Do not trust this build until you have checked the official release page.")
            }
            QnButton("View release information", style = QnButtonStyle.Secondary, icon = Icons.Default.Info, onClick = { details = true })
        }
    }
    if (details) AlertDialog(onDismissRequest = { details = false }, shape = QnShapes.large, title = { Text("Release information") },
        text = { SelectionContainer { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.x2)) {
            Text("Package: ${info.packageName}\nVersion: ${info.versionName} (build ${info.buildNumber})\nBuild type: ${info.buildType}\nRelease date: ${info.releaseDate}" +
                "\nAPK file: ${id?.apkFileName ?: "unknown"}${id?.apkSizeBytes?.let { " ($it bytes)" } ?: ""}", style = MaterialTheme.typography.bodyMedium)
            Text("Certificate (keytool format):\n" + (id?.certSha256?.joinToString("\n") { ReleaseIntegrity.colonUpper(it) } ?: "unavailable"), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            Text("How to verify", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            Text("1. Open the official PatronHubDevs release page on another device and download the release manifest for this version.\n" +
                "2. Compare its apkSha256 and signingCertSha256 with the values on this screen (or paste them into the check field).\n" +
                "3. For a downloaded APK file, run  python3 tools/apk_integrity.py verify --manifest <manifest.json> --apk <file.apk>  before installing it.\n" +
                "A checksum shown only inside the app, or taken from the same download as the APK, proves nothing.", style = MaterialTheme.typography.bodyMedium)
        } } },
        confirmButton = { TextButton(onClick = { details = false }) { Text("Close") } })
}

@Composable
private fun HashRow(label: String, value: String?, loading: Boolean, copyLabel: String, onCopy: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.x4, vertical = Space.x2)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(when { loading -> "Calculating…"; value == null -> "Unavailable"; else -> ReleaseIntegrity.grouped(value) }, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
        if (value != null) TextButton(onClick = { onCopy(value) }, modifier = Modifier.heightIn(min = Space.touch)) {
            Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp)); Spacer(Modifier.width(Space.x2)); Text(copyLabel)
        }
    }
}
