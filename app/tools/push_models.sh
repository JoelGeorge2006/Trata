#!/usr/bin/env bash
# Copy models (and optional golden clips / recorded clips) to the phone over adb.
# The app reads them from its external files dir; no storage permission is needed.
set -euo pipefail
cd "$(dirname "$0")/.."
PKG=app.trata
DEST=/sdcard/Android/data/$PKG/files
adb shell mkdir -p "$DEST/models"
for f in models/silero_vad.onnx models/hi models/ta; do
  [[ -e "$f" ]] && { echo "push $f"; adb push "$f" "$DEST/models/"; }
done
# Optional: golden clips for the volume-down x3 fallback (16 kHz mono WAV).
[[ -d testdata/golden ]] && adb push testdata/golden "$DEST/"
# Optional: recorded read-back clips (spec 5.4): clips/hi/*.wav, clips/ta/*.wav
[[ -d clips ]] && adb push clips "$DEST/"
adb shell ls -R "$DEST" | head -40
