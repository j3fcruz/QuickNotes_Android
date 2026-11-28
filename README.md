# PatronHubDevs QuickNotes
Offline-first, ad-free, account-free Android sticky-notes app by PatronHubDevs IT Services (`com.patronhubdevs.quicknotes`), with an importer for **Avernus Notes** desktop data.

* Native vault: Argon2id + AES-256-GCM, portable encrypted backups, password rotation, optional biometric convenience unlock.
* Notes: folders, tags, pin, favorites, colours, trash, search, sort, Markdown, encrypted draft autosave.
* Avernus import: SAF pick → format detection → decrypt → preview → atomic, verified migration. Source files are never modified. Supports Avernus CVBFv4 encrypted files and plaintext `notes.json`.
* No `INTERNET` permission.

**Status: see BUILD_STATUS.md** – crypto/import/domain logic is tested (63 tests); Android UI is written but not yet built.

## Build
```
gradle wrapper                  # once
./gradlew test                  # JVM tests (needs fixtures/ present)
./gradlew :app:assembleDebug    # APK
tools/jvm_verify.sh [gradle_home]   # offline check of pure-JVM modules using jars in a Gradle distribution
python3 -I tools/gen_avernus_fixtures.py <avernus_src> fixtures/avernus   # regenerate fixtures with the ORIGINAL Avernus crypto
```
Docs: ARCHITECTURE · AVERNUS_COMPATIBILITY · CRYPTOGRAPHY · SECURITY · BUILD_STATUS · CHANGELOG.

## Importing from Avernus
Choose the notes file, the Avernus **salt file**, (optional keyfile) and enter the Avernus master password. Forgotten Avernus passwords cannot be recovered (QuickNotes' own backup codes do not apply to Avernus files).
