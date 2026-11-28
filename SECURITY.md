# Security

Frameworks: OWASP MASVS (STORAGE, CRYPTO, AUTH, PLATFORM, PRIVACY), OWASP Mobile Top 10, NIST SP 800-63B (password length-first), NIST SP 800-132/RFC 9106 (KDF).

## Threat model
In scope: lost/stolen unlocked-off device, offline attacker with the app's database file, malicious or corrupted backup/import file, shoulder-surfing/screenshots/recents, clipboard sniffing. Out of scope: rooted device with live memory inspection while unlocked, malicious keyboard/accessibility service, a weak master password.

## Controls
| Area | Control | Verified by |
|---|---|---|
| At rest | Room columns hold only opaque UUID, kind int, AEAD blob; titles/bodies/tags/folders/timestamps/colours are inside the blob | `noPlaintextInStoreColumns`, `plaintextNeverAtRest` (JVM); `columnsContainNoPlaintext` (instrumented, not run) |
| Drafts | autosave = encrypted vault records, no temp files | `draftsAreEncryptedRecordsAndClearedOnSave` |
| Network | no `INTERNET` permission; no analytics/ads/accounts | manifest |
| Backups | `allowBackup=false`, data-extraction rules exclude everything | manifest |
| Import | source opened read-only via SAF (`openInputStream` only); atomic write + read-back verify + rollback; duplicates skipped by content hash; never overwrites | `import*` tests |
| Export | plaintext export needs checkbox + master-password re-entry | `plaintextExportRequiresConfirmationAndPassword` |
| Lock | inactivity timer, lock on background, manual lock, throttling with exponential back-off | `autoLockPolicy`, `unlockThrottleBacksOff` |
| UI leakage | `FLAG_SECURE` (default **on**), recents screenshot disabled (API 33+), clipboard flagged sensitive + auto-clear | not unit-testable; manual checklist below |
| Logs | no logging of passwords/notes; error messages are generic | code review (grep for `Log.`: none) |
| Hostile files | KDF params bounded, sizes bounded (64 MiB import cap), strict JSON parser with depth limit | `maliciousKdfParamsInHeaderRejected`, `MiniJson` test |

## Known limitations / risks
* **R-1 Argon2 memory on Android.** Avernus import needs 256 MiB for Argon2id; BouncyCastle's Java implementation allocates it on the Java heap (`largeHeap` is set). Low-RAM devices may OOM; the fix is a native Argon2 provider behind the `Argon2Provider` interface. Also check that bundled BC classes don't clash with the platform's stripped BC (not tested on device).
* **R-2 Note lock is a UI gate**, not a second cryptographic boundary: while the vault is unlocked, a locked note's text is in memory.
* **R-3 Master password recovery = one-time backup codes only.** Without the password AND without a backup code the vault cannot be opened by anyone. A backup code is a second credential that opens the vault (100 bits, shown once, 10 per set, single use because using one replaces the whole set): whoever holds one can reset the master password, so the UI tells users to keep them off the phone. Slots are device-local (not in backups) and wrap the data key; see CRYPTOGRAPHY.md "Recovery codes". A rooted/forensic attacker with the app database can attack slots offline but faces 2^100 guesses per slot (no stretching needed for random codes). Not independently reviewed.
* **R-4 `String(password)`** in the Avernus path creates an immutable copy that cannot be wiped.
* **R-5 Plaintext Avernus `notes.json`** stays plaintext on the source device until the user removes it.
* **R-6 No external crypto review**, no Android code run on a device/emulator yet.
* **R-7 Android UI/Keystore/Room/biometric code has not been compiled** (see BUILD_STATUS.md).

## Phase 2 notes
* External-activity grace: while a SAF picker or BiometricPrompt is open the app may background without locking, for at most 120 s (`AutoLockPolicy.externalGraceMs`); if the user returns after that the vault locks. Normal background/inactivity locking is unchanged.
* Locking while the editor is open is immediate. Edits typed in the last ~600 ms before the lock may exist only in the debounce window and can be lost; earlier edits are recovered from the encrypted draft.
* Per-note lock remains a UI re-authentication gate inside an unlocked vault (R-2). Search never matches locked-note bodies until the gate is passed, but titles and tags of locked notes remain searchable.
* A record that fails authentication is quarantined and listed, never silently dropped; removal is explicit and confirmed.

## Manual device checklist (not yet done)
FLAG_SECURE blocks screenshot & recents; biometric enrol/unlock/invalidate-after-new-fingerprint; clipboard cleared after N s; lock on home-button; rotate with 500+ notes; Avernus import on a 3 GB-RAM device.
* Add to the device checklist: create 20 notes by rapid tapping (expect 1 per tap-burst); rotate the screen in the editor; open a picker and cancel; leave a picker open >2 min then return (expect lock); background during an edit and unlock (expect recovered draft).
