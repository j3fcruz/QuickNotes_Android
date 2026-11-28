# QuickNotes v1.0.5 (build 6) - build verification report
Baseline: v1.0.3 build 4 (not modified). Contains all v1.0.4 work plus the lint fix. Windows run of v1.0.4: tests all passed; lint failed on SearchScreen (fixed here, NOT re-verified).

| Check | Result | Where run |
|---|---|---|
| JVM tests: core-crypto | **20/20 pass** | my sandbox (Linux, JDK 21, Kotlin 2.0.21, coroutines 1.6.4) |
| JVM tests: avernus-compat | **25/25 pass** | my sandbox |
| JVM tests: core-domain | **71/71 pass** (incl. 23 new in `ReliabilityTest`) | my sandbox |
| Mutation check on the new tests | 2 deliberate bugs injected -> 5 tests failed; code restored and suite re-run green | my sandbox |
| `tools/static_checks.sh` | **8/8 pass** (grep-level only) | my sandbox |
| `gradlew.bat clean` / `test` / `lint` / `assembleDebug` | **NOT RUN** - Maven Central and Google Maven are unreachable from my sandbox, so Android modules cannot be compiled here. The new Android code (Session, LockScreen, ChangePasswordScreen, SafReader, Backup/Import screens) is **uncompiled**. | run on your Windows machine |
| `assembleRelease`, R8 smoke test, APK install and runtime test | **NOT RUN / NOT DONE** (no release signing config exists) | - |
| Release readiness | **NOT claimed** | - |

Please run: `./gradlew.bat --stop`, `./gradlew.bat clean test lint assembleDebug` and send me the first error, if any.
Instrumented/UI tests (SAF picker with a real >64 MiB file, rotation, lock screen with a failing store) are NOT TESTED.
