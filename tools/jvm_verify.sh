#!/usr/bin/env bash
# Compile & test the PURE-JVM modules (core-crypto, avernus-compat, core-domain) WITHOUT Maven/Gradle resolution,
# using only jars shipped inside a local Gradle distribution + BouncyCastle + JUnit4. Proves the Kotlin logic
# even where Maven Central / Google Maven are unreachable. Usage: tools/jvm_verify.sh [gradle_home] [bcprov.jar]
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GH="${1:-/opt/gradle-8.14.3}"; L="$GH/lib"
BC="${2:-$(ls $L/plugins/bcprov-jdk18on-*.jar | head -1)}"
OUT="${TMPDIR:-/tmp}/qn_jvm_build"; rm -rf "$OUT"; mkdir -p "$OUT"
KC="$L/kotlin-compiler-embeddable-2.0.21.jar:$L/kotlin-stdlib-2.0.21.jar:$L/kotlin-script-runtime-2.0.21.jar:$L/kotlin-reflect-2.0.21.jar:$L/kotlin-daemon-embeddable-2.0.21.jar:$L/trove4j-1.0.20200330.jar:$L/annotations-24.0.1.jar:$L/kotlinx-coroutines-core-jvm-1.6.4.jar"
STD="$L/kotlin-stdlib-2.0.21.jar"; COR="$L/kotlinx-coroutines-core-jvm-1.6.4.jar"
JU="$(ls $L/junit-4.13.2.jar $L/plugins/junit-4.13.2.jar 2>/dev/null | head -1 || true)"; HAM="$(ls /usr/share/java/hamcrest*.jar $L/*/hamcrest-core-*.jar $L/hamcrest-core-*.jar 2>/dev/null | head -1 || true)"
kc() { local o rc; rc=0; o=$(java -cp "$KC" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -nowarn "$@" 2>&1) || rc=$?; echo "$o" | grep -v '^Picked up' || true; return $rc; }
FAIL=0
mods=(${MODS:-core-crypto avernus-compat core-domain})
CP="$STD:$COR:$BC"
for m in "${mods[@]}"; do
  echo "== compile $m"; kc -cp "$CP" -d "$OUT/$m/main" $(find "$ROOT/$m/src/main/kotlin" -name '*.kt'); CP="$CP:$OUT/$m/main"
done
for m in "${mods[@]}"; do
  ts=$(find "$ROOT/$m/src/test/kotlin" -name '*.kt' 2>/dev/null || true); [ -z "$ts" ] && continue
  echo "== compile tests $m"; kc -cp "$CP:$JU" -Xfriend-paths="$OUT/$m/main" -d "$OUT/$m/test" $ts
  classes=$(cd "$OUT/$m/test" && find . -name '*Test.class' | sed 's|^\./||;s|\.class$||;s|/|.|g' | tr '\n' ' ')
  echo "== run tests $m"
  java -ea -Xmx1500m -Dfixtures.dir="$ROOT/fixtures/avernus" -Dproject.dir="$ROOT" -cp "$CP:$OUT/$m/test:$JU:${HAM:-}" org.junit.runner.JUnitCore $classes 2>&1 | grep -v "^Picked up\|^\s*at \(org.junit\|java.base\|jdk.internal\)" || FAIL=1
  [ "${PIPESTATUS[0]}" = 0 ] || FAIL=1
done

exit $FAIL
