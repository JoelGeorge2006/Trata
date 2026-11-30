"""SQLite storage for the base station (spec section 7 schema)."""
from __future__ import annotations

import os
import sqlite3
import threading
from pathlib import Path
from typing import Any, Dict, List, Optional

DEFAULT_DB = Path(os.environ.get("TRATA_DB", Path(__file__).resolve().parent / "trata.db"))

SCHEMA = """
CREATE TABLE IF NOT EXISTS packets (
    id        INTEGER PRIMARY KEY AUTOINCREMENT,
    rx_at     REAL    NOT NULL,      -- laptop receive time, unix seconds
    raw_hex   TEXT    NOT NULL,      -- exactly as printed by the board
    rssi      INTEGER,
    snr       REAL,
    board_t   INTEGER,               -- board millis from the RX line
    crc_ok    INTEGER NOT NULL,      -- 1 if 16 bytes and the CRC-8 matches
    version   INTEGER,
    type      INTEGER,
    device_id INTEGER,
    seq       INTEGER,
    dup       INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS packets_key ON packets(device_id, type, seq, rx_at);

CREATE TABLE IF NOT EXISTS victims (
    device_id         INTEGER PRIMARY KEY,
    first_seen        REAL NOT NULL,
    last_seen         REAL NOT NULL,
    lat               REAL,
    lon               REAL,
    loc_first_seen_at REAL,
    crisis            INTEGER,
    urgency           INTEGER,
    headcount         INTEGER,      -- NULL = unknown
    injured           INTEGER,      -- NULL = unknown
    floor             INTEGER,      -- NULL = unknown
    med_bits          INTEGER,      -- b2 insulin, b1 cannot walk, b0 severe allergy
    phone_alive       INTEGER,
    signs_of_life     INTEGER,
    confirmed         INTEGER NOT NULL DEFAULT 0,
    last_type         INTEGER,      -- last victim-body type (SOS, BEACON, SOS_CONFIRMED); NULL = profile only
    profile_json      TEXT,
    rescue_ack_level  INTEGER NOT NULL DEFAULT 0,  -- highest level confirmed by TXOK
    eta               INTEGER,      -- operator's last RESCUE_ACK ETA (255 = not given)
    instr             INTEGER,
    operator_status   TEXT          -- NULL, 'ack_sent', 'delivered', 'cleared'
);

CREATE TABLE IF NOT EXISTS acks (
    id        INTEGER PRIMARY KEY AUTOINCREMENT,
    at        REAL    NOT NULL,
    device_id INTEGER NOT NULL,
    seq       INTEGER NOT NULL,
    level     INTEGER NOT NULL
);
"""

VICTIM_COLUMNS = (
    "device_id", "first_seen", "last_seen", "lat", "lon", "loc_first_seen_at", "crisis", "urgency",
    "headcount", "injured", "floor", "med_bits", "phone_alive", "signs_of_life", "confirmed", "last_type",
    "profile_json", "rescue_ack_level", "eta", "instr", "operator_status",
)


class Database:
    """A single SQLite connection shared by the serial thread and the web handlers."""

    def __init__(self, path: Any = DEFAULT_DB) -> None:
        self.path = str(path)
        self.lock = threading.RLock()
        self.conn = sqlite3.connect(self.path, check_same_thread=False, isolation_level=None)
        self.conn.row_factory = sqlite3.Row
        if self.path != ":memory:":
            self.conn.execute("PRAGMA journal_mode=WAL")
        self.conn.execute("PRAGMA synchronous=NORMAL")
        self.conn.executescript(SCHEMA)

    def close(self) -> None:
        with self.lock:
            self.conn.close()

    # packets -------------------------------------------------------------
    def insert_packet(self, row: Dict[str, Any]) -> int:
        cols = ("rx_at", "raw_hex", "rssi", "snr", "board_t", "crc_ok", "version", "type", "device_id", "seq", "dup")
        with self.lock:
            cur = self.conn.execute(
                f"INSERT INTO packets ({', '.join(cols)}) VALUES ({', '.join('?' for _ in cols)})",
                [row.get(c) for c in cols])
            return int(cur.lastrowid)

    def is_duplicate(self, device_id: int, type_: int, seq: int, now: float, window_s: float) -> bool:
        """True if an accepted (dup=0) valid packet with the same key arrived within the window."""
        with self.lock:
            r = self.conn.execute(
                "SELECT 1 FROM packets WHERE device_id=? AND type=? AND seq=? AND crc_ok=1 AND version=1 "
                "AND dup=0 AND rx_at>=? LIMIT 1",
                (device_id, type_, seq, now - window_s)).fetchone()
            return r is not None

    def had_sos(self, device_id: int, before_id: int) -> bool:
        """True if an accepted SOS or SOS_CONFIRMED from this device was stored before ``before_id``."""
        with self.lock:
            r = self.conn.execute(
                "SELECT 1 FROM packets WHERE device_id=? AND type IN (1, 5) AND crc_ok=1 AND version=1 "
                "AND dup=0 AND id<? LIMIT 1", (device_id, before_id)).fetchone()
            return r is not None

    def packets(self, limit: int = 1000) -> List[sqlite3.Row]:
        with self.lock:
            return self.conn.execute("SELECT * FROM packets ORDER BY id LIMIT ?", (limit,)).fetchall()

    def last_radio(self, device_id: int) -> Optional[sqlite3.Row]:
        with self.lock:
            return self.conn.execute(
                "SELECT rssi, snr, rx_at FROM packets WHERE device_id=? AND crc_ok=1 AND version=1 "
                "ORDER BY id DESC LIMIT 1", (device_id,)).fetchone()

    # victims -------------------------------------------------------------
    def get_victim(self, device_id: int) -> Optional[Dict[str, Any]]:
        with self.lock:
            r = self.conn.execute("SELECT * FROM victims WHERE device_id=?", (device_id,)).fetchone()
            return dict(r) if r else None

    def upsert_victim(self, v: Dict[str, Any]) -> None:
        cols = [c for c in VICTIM_COLUMNS if c in v]
        updates = ", ".join(f"{c}=excluded.{c}" for c in cols if c != "device_id")
        with self.lock:
            self.conn.execute(
                f"INSERT INTO victims ({', '.join(cols)}) VALUES ({', '.join('?' for _ in cols)}) "
                f"ON CONFLICT(device_id) DO UPDATE SET {updates}",
                [v[c] for c in cols])

    def update_victim(self, device_id: int, **fields: Any) -> None:
        if not fields:
            return
        sets = ", ".join(f"{k}=?" for k in fields)
        with self.lock:
            self.conn.execute(f"UPDATE victims SET {sets} WHERE device_id=?", [*fields.values(), device_id])

    def victims(self) -> List[Dict[str, Any]]:
        with self.lock:
            return [dict(r) for r in self.conn.execute("SELECT * FROM victims").fetchall()]

    # acks ----------------------------------------------------------------
    def insert_ack(self, at: float, device_id: int, seq: int, level: int) -> None:
        with self.lock:
            self.conn.execute("INSERT INTO acks (at, device_id, seq, level) VALUES (?, ?, ?, ?)",
                              (at, device_id, seq, level))

    def acks(self) -> List[sqlite3.Row]:
        with self.lock:
            return self.conn.execute("SELECT * FROM acks ORDER BY id").fetchall()

    # maintenance ---------------------------------------------------------
    def reset(self) -> None:
        with self.lock:
            self.conn.executescript("DELETE FROM packets; DELETE FROM victims; DELETE FROM acks; "
                                    "DELETE FROM sqlite_sequence;")
            for t in ("sms_sos", "sms_log"):  # created by the SMS desk; may not exist yet
                if self.conn.execute("SELECT 1 FROM sqlite_master WHERE name=?", (t,)).fetchone():
                    self.conn.execute(f"DELETE FROM {t}")
