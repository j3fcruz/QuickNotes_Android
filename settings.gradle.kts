pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "PatronHubDevsQuickNotes"
include(
    ":app",
    ":core-crypto",      // pure JVM: Argon2id/HKDF/AEAD, native vault format, MiniJson
    ":core-domain",      // pure JVM: notes, search, autolock policy, import/backup services
    ":avernus-compat",   // pure JVM: Avernus CVBFv4 reader (read-only)
    ":core-security",    // Android: Keystore/biometric DEK wrap, clipboard, screen protection
    ":core-ui",          // Android: design system (tokens, theme, typography, reusable components)
    ":core-database",    // Android: Room-backed VaultStore (ciphertext-only columns)
    ":feature-auth", ":feature-notes", ":feature-import", ":feature-backup", ":feature-settings",
)
