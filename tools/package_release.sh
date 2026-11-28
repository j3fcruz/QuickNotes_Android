#!/usr/bin/env bash
# Versioned source release: QuickNotes-v<versionName>-build<versionCode>.zip, version read from app/build.gradle.kts (single source of truth).
# Usage: tools/package_release.sh [output_dir]   (default: parent of the project)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"; OUT="${1:-$(dirname "$ROOT")}"
G="$ROOT/app/build.gradle.kts"
VN=$(sed -n 's/.*versionName *= *"\([^"]*\)".*/\1/p' "$G" | head -1); VC=$(sed -n 's/.*versionCode *= *\([0-9]*\).*/\1/p' "$G" | head -1)
[ -n "$VN" ] && [ -n "$VC" ] || { echo "cannot read version from $G" >&2; exit 1; }
grep -q "^## $VN\b" "$ROOT/CHANGELOG.md" || { echo "CHANGELOG.md has no '## $VN' section - add release notes before packaging" >&2; exit 1; }
NAME="QuickNotes-v${VN}-build${VC}"; ZIP="$OUT/$NAME.zip"; rm -f "$ZIP"
cd "$(dirname "$ROOT")" && zip -qr "$ZIP" "$(basename "$ROOT")" -x '*/build/*' '*/.gradle/*' '*/.kotlin/*' '*/local.properties'
echo "$ZIP"
