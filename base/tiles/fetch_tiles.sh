#!/usr/bin/env bash
# Build base/tiles/bengaluru.mbtiles on the DEV machine (needs internet once).
# The base itself never downloads anything at runtime.
#
# Source: a Protomaps daily OpenStreetMap build (vector tiles, ODbL, attribution
# "© OpenStreetMap" is shown on the map). We extract only Bengaluru, data zoom 8-15
# (protomaps-leaflet draws display zoom z from data zoom z-1, so the dashboard's
# zoom 10-17 needs data 9-15; 8 is margin), then convert PMTiles -> MBTiles.
#
# Needs: the `pmtiles` CLI (brew install pmtiles, or github.com/protomaps/go-pmtiles
# releases) and the `pmtiles` Python package in .venv (pip install -r base/requirements-dev.txt).
#
#   base/tiles/fetch_tiles.sh            # pinned build, verifies the checksum
#   BUILD=20261201 base/tiles/fetch_tiles.sh   # other build; prints the new checksum
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
py="${PYTHON:-$root/.venv/bin/python}"
build="${BUILD:-20261128}"
bbox="77.40,12.80,77.82,13.16"   # min_lon,min_lat,max_lon,max_lat
out="$here/bengaluru.mbtiles"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

command -v pmtiles >/dev/null || { echo "need the pmtiles CLI (brew install pmtiles)" >&2; exit 1; }
"$py" -c "import pmtiles.convert" 2>/dev/null || { echo "need: $py -m pip install pmtiles" >&2; exit 1; }

echo "extracting Bengaluru from https://build.protomaps.com/$build.pmtiles ..."
pmtiles extract "https://build.protomaps.com/$build.pmtiles" "$tmp/blr.pmtiles" \
  --bbox="$bbox" --minzoom=8 --maxzoom=15
"$py" -I -c "import sys, pmtiles.convert as c; c.pmtiles_to_mbtiles(sys.argv[1], sys.argv[2])" \
  "$tmp/blr.pmtiles" "$tmp/blr.mbtiles"
mv "$tmp/blr.mbtiles" "$out"

# Checksum the tile content (zoom, x, y, data), not the SQLite file bytes,
# which can differ between sqlite versions.
sum="$("$py" -I - "$out" <<'PY'
import hashlib, sqlite3, sys
h = hashlib.sha256()
con = sqlite3.connect(sys.argv[1])
for z, x, y, d in con.execute("SELECT zoom_level, tile_column, tile_row, tile_data FROM tiles ORDER BY 1, 2, 3"):
    h.update(f"{z}/{x}/{y}:".encode()); h.update(d)
print(h.hexdigest())
PY
)"
echo "wrote $out ($(du -h "$out" | cut -f1)), tile sha256 $sum"
expected="$(grep -v '^#' "$here/bengaluru.sha256" | grep " $build\$" | cut -d' ' -f1 || true)"
if [ -z "$expected" ]; then
  echo "no pinned checksum for build $build; add this line to base/tiles/bengaluru.sha256:"
  echo "$sum $build"
elif [ "$expected" != "$sum" ]; then
  echo "CHECKSUM MISMATCH: expected $expected" >&2; exit 2
else
  echo "checksum OK"
fi
