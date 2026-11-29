#!/usr/bin/env bash
# Copy the models to the phone into the app's PRIVATE storage (files/models) via run-as (debug build).
# Scoped storage can hide files that adb pushes into /sdcard/Android/data, so we don't rely on that.
set -euo pipefail
cd "$(dirname "$0")/.."
PKG=app.trata
TMP=/data/local/tmp/trata-models
adb shell rm -rf $TMP && adb shell mkdir -p $TMP
adb push models/silero_vad.onnx $TMP/
for l in hi ta; do [[ -d models/$l ]] && adb push models/$l $TMP/; done
adb shell chmod -R a+rX $TMP
adb shell run-as $PKG sh -c "'mkdir -p files/models && cp -r $TMP/* files/models/'"
adb shell rm -rf $TMP
adb shell run-as $PKG ls -R files/models
# Optional golden clip (16 kHz mono WAV) for the volume-down x3 demo fallback.
if [[ -f testdata/golden/hi.wav ]]; then
  adb push testdata/golden/hi.wav /data/local/tmp/hi.wav && adb shell chmod a+r /data/local/tmp/hi.wav
  adb shell run-as $PKG sh -c "'mkdir -p files/golden && cp /data/local/tmp/hi.wav files/golden/hi.wav'"
fi
