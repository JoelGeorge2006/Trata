"""Read-only MBTiles access (XYZ in, TMS rows inside the file)."""
from __future__ import annotations

import sqlite3
import threading
from pathlib import Path
from typing import Dict, Optional, Tuple

DEFAULT_MBTILES = Path(__file__).resolve().parent / "tiles" / "bengaluru.mbtiles"


class MBTiles:
    def __init__(self, path: Path) -> None:
        self.path = Path(path)
        self.available = self.path.exists()
        self.meta: Dict[str, str] = {}
        self._lock = threading.Lock()
        self._conn: Optional[sqlite3.Connection] = None
        if self.available:
            self._conn = sqlite3.connect(f"file:{self.path}?mode=ro", uri=True, check_same_thread=False)
            self.meta = dict(self._conn.execute("SELECT name, value FROM metadata").fetchall())

    @property
    def format(self) -> str:
        return self.meta.get("format", "png")

    def tile(self, z: int, x: int, y: int) -> Optional[Tuple[bytes, str, Optional[str]]]:
        """Return (data, content_type, content_encoding) or None."""
        if not self._conn:
            return None
        tms_y = (1 << z) - 1 - y
        with self._lock:
            row = self._conn.execute(
                "SELECT tile_data FROM tiles WHERE zoom_level=? AND tile_column=? AND tile_row=?",
                (z, x, tms_y)).fetchone()
        if not row:
            return None
        data: bytes = row[0]
        fmt = self.format
        if fmt == "pbf":
            enc = "gzip" if data[:2] == b"\x1f\x8b" else None
            return data, "application/x-protobuf", enc
        return data, "image/png" if fmt == "png" else f"image/{fmt}", None
