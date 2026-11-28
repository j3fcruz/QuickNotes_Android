package com.patronhubdevs.quicknotes.feature.settings

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.security.MessageDigest

/**
 * What THIS installation can observe about itself: the SHA-256 of the installed base APK and the SHA-256 of the certificate(s) that signed it
 * (both measured at runtime, nothing typed in). Because an app can only report about itself, this is an identity to COMPARE with the official
 * release manifest, never proof of authenticity by itself.
 */
data class ReleaseIdentity(
    val apkSha256: String?, val apkSizeBytes: Long?, val apkFileName: String?, val certSha256: List<String>,
    val isSplitInstall: Boolean, val error: String?,
) {
    companion object {
        /** Blocking (hashes the APK, tens of MB): call from Dispatchers.IO. */
        fun load(ctx: Context): ReleaseIdentity {
            val ai = ctx.applicationInfo
            val file = File(ai.sourceDir)
            val split = !ai.splitSourceDirs.isNullOrEmpty()
            var err: String? = null
            val hash = try { sha256(file) } catch (e: Exception) { err = "Could not read the installed APK"; null }
            val certs = try { signingCerts(ctx) } catch (e: Exception) { err = (err ?: "Could not read the signing certificate"); emptyList() }
            return ReleaseIdentity(hash, if (hash != null) file.length() else null, file.name, certs, split, err)
        }

        private fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(64 * 1024)
            f.inputStream().use { s -> while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        @Suppress("DEPRECATION")
        private fun signingCerts(ctx: Context): List<String> {
            val pm = ctx.packageManager
            val sigs = if (Build.VERSION.SDK_INT >= 28) {
                val si = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
                si?.apkContentsSigners
            } else pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES).signatures
            return sigs.orEmpty().map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }
        }
    }
}
