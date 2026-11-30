#!/usr/bin/env bash
# Download the offline Piper voices into base/voices/ (dev machine, once).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
py="${PYTHON:-$here/../../.venv/bin/python}"
"$py" -m piper.download_voices --download-dir "$here" en_US-lessac-medium hi_IN-priyamvada-medium
ls -la "$here"/*.onnx
