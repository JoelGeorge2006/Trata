#!/usr/bin/env bash
# Download the offline models into app/models/ (git-ignored), pinned by revision and verified by SHA-256.
# Needs internet on the LAPTOP only, once. The phone never downloads anything.
#
#   app/tools/fetch_models.sh            # hi + ta + VAD
#   app/tools/fetch_models.sh hi         # one language + VAD
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=models
LANGS=${*:-hi ta}

HF=https://huggingface.co
HI_REPO=daxpatel235/sherpa-onnx-indicconformer-hi-ctc-int8
HI_REV=a8ffc1367991f55519533c4f83f5bc383a7a35a4
TA_REPO=csndhanasekar/sherpa-onnx-indicconformer-ta-int8
TA_REV=a41ba03ed8e489eda5e108cb49099b7c9cf83e8b

sha() { shasum -a 256 "$1" | cut -d' ' -f1; }

fetch() { # url dest sha256
  local url=$1 dest=$2 want=$3
  mkdir -p "$(dirname "$dest")"
  if [[ -f "$dest" && "$(sha "$dest")" == "$want" ]]; then echo "ok    $dest"; return; fi
  echo "fetch $dest"
  curl -fsSL --retry 3 --connect-timeout 20 -o "$dest.part" "$url"
  local got; got=$(sha "$dest.part")
  if [[ "$got" != "$want" ]]; then echo "CHECKSUM MISMATCH for $dest: $got" >&2; rm -f "$dest.part"; exit 1; fi
  mv "$dest.part" "$dest"
}

fetch https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad_v5.onnx \
  "$OUT/silero_vad.onnx" 6b99cbfd39246b6706f98ec13c7c50c6b299181f2474fa05cbc8046acc274396

for l in $LANGS; do
  case $l in
    hi)
      fetch "$HF/$HI_REPO/resolve/$HI_REV/model.int8.onnx" "$OUT/hi/model.int8.onnx" 00da0b531b40ca5e85047d228be4737d3d2b2a7c3b02cb47b43c74a512a7db3e
      fetch "$HF/$HI_REPO/resolve/$HI_REV/tokens.txt" "$OUT/hi/tokens.txt" 152e58dc9469feb8f74fb006245616ad7cd91b3f7a5ace72ec53f970db10c981 ;;
    ta)
      fetch "$HF/$TA_REPO/resolve/$TA_REV/model.int8.onnx" "$OUT/ta/model.int8.onnx" dfedd42ca1a143fa0f08808b6b5d8f03d1a86e904d68375b335e39417128c0de
      fetch "$HF/$TA_REPO/resolve/$TA_REV/tokens.txt" "$OUT/ta/tokens.txt" 61c6ad5e1d4b28ebbd38853209cf169bdc4dcd62cc32d9ec5185f3530371636d ;;
    *) echo "unknown language $l (use hi, ta)" >&2; exit 2 ;;
  esac
done
echo "Models ready in app/$OUT/. Next: app/tools/push_models.sh"
