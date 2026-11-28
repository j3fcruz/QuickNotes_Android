# Build Status (honest)

| Item | Status |
|---|---|
| Clean Gradle build (`./gradlew clean build`) | **NOT RUN.** The authoring sandbox cannot reach Maven Central / Google Maven (HTTP 403 via proxy), so AGP, Compose, Room, Biometric, DataStore cannot be resolved. |
| Debug APK | **NOT BUILT.** No APK exists. Run `./gradlew :app:assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`. |
| Pure-JVM modules (`core-crypto`, `avernus-compat`, `core-domain`) | **Compiled with Kotlin 2.0.21 and tested** via `tools/jvm_verify.sh` (uses Gradle-bundled Kotlin compiler + BouncyCastle 1.78.1 + JUnit 4.13.2). |
| Android modules (`core-database`, `core-security`, `feature-*`, `app`) | Written, **never compiled or run**. Expect a few compile fixes (API/version drift). Library versions in `gradle/libs.versions.toml` are unresolved guesses. |
| Gradle wrapper | Included (`gradlew`, `gradlew.bat`). |
| Phase 2 Android code (ViewModel, Compose screens, Session, AppLockController, guarded launchers) | Written; **NOT compiled, NOT linted, NOT run.** Only syntax-level parsing was checked (no syntax errors; unresolved-Android-symbol errors expected without the SDK). `gradle --offline :app:assembleDebug` in the sandbox fails at plugin resolution (`com.android.application:8.7.3` unreachable; Maven Central and Google Maven refused by the egress proxy). |
| `tools/static_checks.sh` | **6/6 pass**: no `allowMainThreadQueries`, no `runBlocking` in Android modules, no destructive migration, one process lifecycle observer, none in MainActivity, composable observers removed on dispose. Source greps only. |
| Android lint / instrumented tests / `assembleDebug` | **NOT RUN (blocked: dependency access).** Run `gradlew.bat test`, `gradlew.bat lint`, `gradlew.bat assembleDebug` on your machine. |

## Test results (this sandbox, all real runs)
* `tools/verify_spec.py` – 18/18 fixture sets match the documented CVBFv4 spec.
* `core-crypto` 20/20, `avernus-compat` 25/25, `core-domain` 71/71 (18 original + 24 Phase 2 + 6 About + 23 v1.0.4 reliability) → **116/116** (`fixtures/JVM_TEST_RESULTS.txt`). The original 63 all still pass.

## Requirement coverage
| Requirement | State |
|---|---|
| Avernus compatibility | Verified against fixtures from the **original Python crypto**; **not** against a real file from your Windows install (see AVERNUS_COMPATIBILITY.md A1–A3) |
| Native vault, wrong-password, tamper, unique nonce, rotation, rollback, backup restore, Unicode | Tested (JVM) |
| Import rollback / duplicates / preview / verify | Tested (JVM, in-memory store) |
| Auto-lock policy, throttle | Tested (JVM state machines); Android lifecycle wiring untested |
| Room schema no-plaintext, migrations | Instrumented tests written (`core-database/src/androidTest`), **not run** |
| Biometric unlock | Keystore wrap implemented, **untested on device**; DEK-unlock path tested in JVM |
| UI (Dashboard, Editor, Folders/Tags, Search, Import, Backup, Settings, Lock) | Implemented, **not rendered** |
| Screenshot protection, clipboard clear, recents hiding | Implemented, untested |
| Per-note lock | UI re-auth gate only (SECURITY.md R-2) |
| Avernus timestamps | Do not exist in source format; import time used |

## Next steps for you
1. `gradle wrapper && ./gradlew test :app:assembleDebug` and fix any resolution/compile errors.
2. Provide (a) a real encrypted Avernus data file + its salt file + password, and (b) the old `core/storage.py` with `ensure_salt_file` → add as fixtures, run `AvernusFixtureTest`.
3. Run the manual checklist in SECURITY.md on a real device; test Argon2 256 MiB on low-RAM phones (R-1).
| Settings → About screen | Implemented (AboutScreen, not rendered/compiled); logic tested on JVM (changelog↔versionName mapping read from app/build.gradle.kts, https-only links, publisher constants, library version). Product website omitted: none assigned. Offline/light/dark/browser-intent behaviour NOT tested on a device. |
