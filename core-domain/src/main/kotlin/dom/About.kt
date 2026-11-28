package com.patronhubdevs.quicknotes.domain

import java.net.URI

/** PatronHubDevs Official Android About Signature v1.1 - identity constants and pure logic (JVM-testable, no Android types). */
object Publisher {
    const val NAME = "PatronHubDevs IT Services"
    const val WEBSITE_LABEL = "Official Website"
    const val WEBSITE_URL = "https://patronhubdevs.com"
    const val PRODUCT_NAME = "PatronHubDevs QuickNotes"
    fun copyright(year: Int) = "© $year $NAME. All rights reserved."
}

/**
 * QuickNotes' own product website. NULL = none assigned/verified yet, so the About screen omits the entry.
 * Set it only to a URL the owner has assigned (never guess one, never reuse another product's).
 */
object ProductSite {
    const val LABEL = "Official Product Website"
    val url: String? = null
}

data class ChangelogEntry(
    val versionName: String, val date: String? = null,
    val new: List<String> = emptyList(), val improvements: List<String> = emptyList(), val fixes: List<String> = emptyList(),
    val performance: List<String> = emptyList(), val security: List<String> = emptyList(),
) {
    val sections: List<Pair<String, List<String>>> get() = listOf("New features" to new, "Improvements" to improvements, "Bug fixes" to fixes,
        "Performance" to performance, "Security" to security).filter { it.second.isNotEmpty() }
}

/** Version-specific release notes. [forVersion] is an EXACT match: a newer or unrelated release is never shown. Add an entry on every version bump. */
object Changelog {
    val entries: List<ChangelogEntry> = listOf(
        ChangelogEntry("1.0.10",
            new = listOf("About > PatronHubDevs Release Integrity: the SHA-256 of this installed APK and of its signing certificate, with copy buttons, release information and verification steps.",
                "Paste a SHA-256 from the official release page to compare it with this installation."),
            security = listOf("The app never labels itself \"verified\": the values are an identity to compare with the independently published release manifest.")),
        ChangelogEntry("1.0.9",
            fixes = listOf("Restoring a backup with a wrong password or a damaged file no longer drops you to the lock screen; you stay in the app and see the error.",
                "A restore or backup in progress is no longer cut short when the screen closes; backup files are never left half-written.")),
        ChangelogEntry("1.0.8",
            improvements = listOf("Redesigned interface: one consistent design system across every screen, in light, dark and system themes.",
                "Bottom navigation with icons for Notes, Import, Backup and Settings; smoother screen transitions that respect the system's reduced-motion setting.",
                "Better screen-reader labels, larger touch targets, edge-to-edge layout, keyboard-aware screens and a centred layout on tablets.")),
        ChangelogEntry("1.0.7",
            new = listOf("Forgot your master password? Use one of 10 one-time backup codes (shown right after you create the vault) to set a new one. Your notes are not touched.",
                "Settings > Generate new backup codes issues a fresh set and cancels the old one."),
            improvements = listOf("New unlock screen with the QuickNotes icon, light and dark themes, show/hide password and a keyboard Done action.",
                "Backup codes are shown with screenshots blocked, and a backup file never contains them."),
            security = listOf("Changing the master password with a new data key cancels the old backup codes and issues new ones.")),
        ChangelogEntry("1.0.6", improvements = listOf("New app icon: a secured document on a deep-blue background, with adaptive shapes and a themed (monochrome) version for Android 13+.")),
        ChangelogEntry("1.0.5", fixes = listOf("Fixed the search screen so release checks (lint) pass; search behaves the same.")),
        ChangelogEntry("1.0.4",
            fixes = listOf("Unlock, restore and password change now show a clear message instead of closing the app when a storage or unexpected error occurs.",
                "Storage errors are no longer mistaken for a wrong password and no longer count toward the unlock delay.",
                "Restoring a backup or importing a file larger than 64 MiB is refused with a clear message instead of running out of memory."),
            improvements = listOf("Files are read in small pieces and the size limit is checked before the backup is processed.",
                "Messages never show technical details.")),
        ChangelogEntry("1.0.3", fixes = listOf("Fixed a lint error in the search screen so release checks pass.")),
        ChangelogEntry("1.0.2",
            fixes = listOf("Fixed the + button: the new note now opens in the editor instead of returning to the list.",
                "Fixed the Android lint task failing to resolve the test-runner dependency."),
            improvements = listOf("Back and open-link icons now mirror correctly in right-to-left languages.")),
        ChangelogEntry("1.0.1",
            improvements = listOf("Notes, drafts and folders are saved in the background, so the app stays responsive while editing.",
                "Opening a file picker or the biometric prompt no longer locks the app immediately (limited to 2 minutes)."),
            fixes = listOf("Fixed the crash when creating a note.", "Fixed duplicate notes from repeated taps on New note.",
                "Fixed edits being overwritten by an older copy of the note.", "Unsaved edits are recovered after the app is interrupted."),
            performance = listOf("All database work runs off the main thread."),
            security = listOf("Search no longer reveals the text of locked notes.", "A damaged note is isolated instead of blocking unlock.",
                "Changing the master password can no longer run in the middle of other writes.")),
        ChangelogEntry("1.0.0",
            new = listOf("Encrypted notes vault (Argon2id + AES-256-GCM) with master-password rotation and portable encrypted backups.",
                "Import from Avernus Notes.", "Folders, tags, search, trash, pin, favorites, colors, Markdown, drafts and note locking.",
                "Auto-lock, screenshot protection, clipboard auto-clear and optional biometric unlock.")),
    )
    fun forVersion(versionName: String): ChangelogEntry? = entries.firstOrNull { it.versionName == versionName }
}

object SafeLinks {
    /** Only absolute https URLs with a real host and no embedded credentials (blocks http:, javascript:, intent: and user@host spoofing). */
    fun isSafeHttps(url: String?): Boolean {
        if (url == null) return false
        return try {
            val u = URI(url)
            u.scheme == "https" && !u.host.isNullOrEmpty() && u.userInfo == null
        } catch (e: Exception) { false }
    }
}

/**
 * Formatting and comparison of SHA-256 identities shown on the About screen (pure; unit-tested).
 * A checksum displayed by an app proves nothing about that app: [compare] is for checking the displayed values against a value the user
 * obtained independently (the official release manifest). It never produces a "verified" result by itself.
 */
object ReleaseIntegrity {
    enum class Comparison { EMPTY, INVALID_FORMAT, MATCH, MISMATCH }

    private const val SEPARATORS = " :-\t\r\n"
    private fun body(s: String) = s.trim().lowercase().removePrefix("sha256:")

    /** Lower-case hex only: drops spaces, colons, dashes and an optional "sha256:" prefix. Other characters are kept (so [isSha256] can reject them). */
    fun normalize(s: String): String = body(s).filter { it !in SEPARATORS }
    fun isSha256(s: String): Boolean = normalize(s).let { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }

    /** 8 groups of 8 characters, e.g. for reading a checksum aloud; the copy buttons always copy the unbroken value. */
    fun grouped(hex: String): String = normalize(hex).chunked(8).joinToString(" ")
    /** AA:BB:... as printed by keytool / apksigner. */
    fun colonUpper(hex: String): String = normalize(hex).chunked(2).joinToString(":") { it.uppercase() }

    /** Compare what the user pasted against a value this installation computed. */
    fun compare(pasted: String, actual: String?): Comparison = when {
        pasted.isBlank() -> Comparison.EMPTY
        !isSha256(pasted) -> Comparison.INVALID_FORMAT
        actual != null && normalize(pasted) == normalize(actual) -> Comparison.MATCH
        else -> Comparison.MISMATCH
    }
}
