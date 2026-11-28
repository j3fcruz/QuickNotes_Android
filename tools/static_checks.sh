#!/usr/bin/env bash
# Source-level guards for the Phase 2 threading/lifecycle rules. Runs anywhere (no Android SDK needed). NOT a substitute for lint/instrumented tests.
set -u
cd "$(dirname "$0")/.."
SRC="app core-security core-database feature-auth feature-notes feature-import feature-backup feature-settings"
fail=0
chk() { # description, pattern, expected-count, [dirs]
  local dirs="${4:-$SRC}"; local n; n=$(grep -rIn --include=*.kt --include=*.kts -E "$2" $dirs 2>/dev/null | grep -v "^\S*:[0-9]*:\s*//" | grep -v "androidTest" | wc -l)
  if [ "$n" -ne "$3" ]; then echo "FAIL  $1 (found $n, expected $3)"; grep -rIn --include=*.kt --include=*.kts -E "$2" $dirs | grep -v androidTest | sed 's/^/        /'; fail=1; else echo "ok    $1"; fi
}
chk "no allowMainThreadQueries anywhere"                    'allowMainThreadQueries\(\)'            0
chk "no runBlocking in Android modules"                     'runBlocking'                            0
chk "no fallbackToDestructiveMigration"                     'fallbackToDestructiveMigration'         0
chk "exactly one process lifecycle observer (AppLockController)" 'ProcessLifecycleOwner\.get\(\)\.lifecycle\.addObserver' 1
chk "MainActivity registers no lifecycle observers"         'addObserver' 0 app
chk "every composable observer is removed on dispose"       'addObserver\(o\); onDispose \{ owner\.lifecycle\.removeObserver\(o\) \}' 1 feature-notes
chk "no unbounded readBytes() in Android modules (use SafReader)" 'readBytes\(\)' 0
chk "unlock goes through guardedUnlock (no direct throttle use in UI)" 'throttle\.onFailure' 0 feature-auth app
[ $fail -eq 0 ] && echo "static checks passed" || { echo "static checks FAILED"; exit 1; }
