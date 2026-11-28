# Phase 2 Report - note-creation crash and Android runtime reliability

## Root causes (from the Phase 1 audit, confirmed in source)
| ID | Root cause | Fix |
|---|---|---|
| F-01 | `NoteRepository.create/update/...` called `vault.put` -> `RoomVaultStore` -> Room on the main thread from Composable click handlers, `remember` and `LaunchedEffect` (Room throws `IllegalStateException` on main) | All DB-touching repository methods are `suspend` and run in `VaultAccess`; UI state via `NotesViewModel`/`NotesController` StateFlow |
| P2 | Editor committed in `onDispose` and on back (double commit), wrote in composition-adjacent effects, used stale `copy()` snapshots, no duplicate-tap guard | `EditorController` (idempotent commit, latest-note transform, debounced draft), single-flight `createNote` |
| P3 | Activity-level `ProcessLifecycleOwner` observers (duplicated per recreation) and picker/biometric backgrounding locked the vault | `AppLockController` once in Application; bounded external-activity grace |
| F-03 | One corrupt record made unlock/load fail and was indistinguishable from a wrong password; rotation aborted midway with live DEK material | per-record quarantine, `VaultException.isRecordFailure`, wipe on failure, rotation refuses atomically |
| F-04 | rotation/restore/export could interleave with note writes | all run in `VaultAccess` |
| F-05 | search matched locked-note bodies; search results opened locked notes without the gate | `revealedIds` filter; single `openNote` gate |

## Files modified / added
core-crypto/.../Vault.kt; core-domain/.../{VaultAccess,NotesController(new),NoteRepository,Models,Services}.kt; core-domain tests (DomainTest.kt); core-security/.../Security.kt; feature-auth/.../ExternalActivity.kt (new); feature-notes/.../Notes.kt; feature-import/.../Import.kt; feature-backup/.../Backup.kt; app/.../{MainActivity,QuickNotesApp}.kt; tools/static_checks.sh (new); docs. No Gradle, version-catalog, SDK-level or storage-format changes.

## Test results (executed)
* core-crypto 20/20, avernus-compat 25/25, core-domain 47/47 = **92/92, 0 failures** (incl. 6 About tests) (`fixtures/JVM_TEST_RESULTS.txt`). The original 63 pass unchanged.
* `tools/static_checks.sh`: 6/6.
* NOT RUN (blocked: Maven Central / Google Maven unreachable from the sandbox): `gradlew test` for Android modules, `lint`, `assembleDebug`, instrumented tests, any device/UI test. The Android layer is therefore **uncompiled**; expect small compile fixes.

## Remaining limitations
* Android modules unverified; run `gradlew.bat test`, `gradlew.bat lint`, `gradlew.bat assembleDebug` and send me the first errors.
* Lock during an open editor can lose the last ~600 ms of typing (draft debounce).
* Per-note lock is still a UI gate, not per-note cryptography. Locked-note titles/tags remain searchable.
* Quarantined records are listed and can be removed; there is no repair tool.
