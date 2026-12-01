#!/usr/bin/env bash
# Crea il modulo Magisk dalla APK di release.
#   ./scripts/build-magisk.sh [percorso/app-release.apk]
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APK="${1:-$ROOT/android/app/build/outputs/apk/release/app-release.apk}"
[ -f "$APK" ] || { echo "APK non trovata: $APK (esegui prima ./gradlew assembleRelease)"; exit 1; }
STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT
cp -r "$ROOT/magisk/." "$STAGE/"
mkdir -p "$STAGE/system/priv-app/PrivateDialer"
cp "$APK" "$STAGE/system/priv-app/PrivateDialer/PrivateDialer.apk"
OUT="$ROOT/dist/PrivateDialer-magisk.zip"
mkdir -p "$ROOT/dist"
rm -f "$OUT"
(cd "$STAGE" && zip -qr9 "$OUT" .)
echo "Modulo creato: $OUT"
