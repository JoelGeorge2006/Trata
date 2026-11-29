"""Serial line -> decode -> SQLite -> victim state machine -> events.

``Engine.handle_line`` is the single entry point for board output (spec 6.2).
It has no I/O except the database, and takes an injectable clock, so the tests
can feed it simulator scenarios at any speed.
"""
from __future__ import annotations

import json
import logging
import re
import threading
import time
from dataclasses import dataclass, field
from typing import Any, Callable, Dict, List, Optional

import trata_packet as tp

from . import render
from .db import Database

log = logging.getLogger("trata.engine")

DEDUP_WINDOW_S = 600.0  # spec 2.7
STATUS_TYPES = (tp.PacketType.SOS, tp.PacketType.SOS_CONFIRMED, tp.PacketType.BEACON)
RESERVED_DEVICES = (0x0000, 0xFFFF)  # unassigned, base/broadcast (spec 2.2)

_TXOK_RE = re.compile(r"^TXOK ([0-9A-Fa-f]{4}) (\d{1,3}) ([12])$")


@dataclass
class RxResult:
    """What happened to one RX line. Used by tests and the dashboard log."""
    packet_id: int
    raw_hex: str
    valid: bool
    error: Optional[str] = None
    dup: bool = False
    shown: bool = False
    device_id: Optional[int] = None
    type: Optional[int] = None
    seq: Optional[int] = None
    announcement: Optional[render.Announcement] = None


@dataclass
class BoardState:
    hello: Optional[str] = None
    fw: Optional[str] = None
    sf: Optional[str] = None
    last_line_at: Optional[float] = None
    last_pong_at: Optional[float] = None
    connected: bool = False
    port: Optional[str] = None


@dataclass
class Engine:
    db: Database
    clock: Callable[[], float] = time.time
    announce: Callable[[render.Announcement], None] = lambda a: None
    on_change: Callable[[Dict[str, Any]], None] = lambda event: None
    board: BoardState = field(default_factory=BoardState)

    def __post_init__(self) -> None:
        self.lock = threading.RLock()
        self.log_lines: List[Dict[str, Any]] = []

    # -- entry point -----------------------------------------------------
    def handle_line(self, raw: str) -> Optional[RxResult]:
        line = raw.strip("\r\n").strip()
        if not line:
            return None
        now = self.clock()
        with self.lock:
            self.board.last_line_at = now
            word = line.split(" ", 1)[0]
            if word == "RX":
                res = self._handle_rx(line, now)
                self._log(now, "rx", line, res)
                self.on_change({"type": "rx", "result": _rx_summary(res)})
                return res
            if word == "TXOK":
                self._handle_txok(line, now)
            elif word == "HELLO":
                self.board.hello = line
                kv = dict(p.split("=", 1) for p in line.split()[2:] if "=" in p)
                self.board.fw, self.board.sf = kv.get("fw"), kv.get("sf")
                if self.board.sf != "9":
                    log.warning("board HELLO reports sf=%s, expected sf=9", self.board.sf)
            elif word == "PONG":
                self.board.last_pong_at = now
            elif word == "LOG":
                log.info("board: %s", line)
            elif word == "ERR":
                log.warning("board: %s", line)
            else:
                log.warning("unknown board line: %r", line)
            self._log(now, word.lower() if word in ("TXOK", "HELLO", "PONG", "LOG", "ERR") else "unknown", line)
            self.on_change({"type": "line", "kind": word})
            return None

    def _log(self, now: float, kind: str, line: str, res: Optional[RxResult] = None) -> None:
        entry: Dict[str, Any] = {"at": now, "kind": kind, "line": line}
        if res is not None:
            entry.update(valid=res.valid, error=res.error, dup=res.dup)
        self.log_lines.append(entry)
        del self.log_lines[:-200]

    # -- RX ----------------------------------------------------------------
    def _handle_rx(self, line: str, now: float) -> RxResult:
        tokens = line.split()
        raw_hex = tokens[1].upper() if len(tokens) > 1 else ""
        kv = dict(t.split("=", 1) for t in tokens[2:] if "=" in t)
        rssi = _to_int(kv.get("rssi"))
        snr = _to_float(kv.get("snr"))
        board_t = _to_int(kv.get("t"))

        row: Dict[str, Any] = {"rx_at": now, "raw_hex": raw_hex, "rssi": rssi, "snr": snr, "board_t": board_t,
                               "crc_ok": 0, "version": None, "type": None, "device_id": None, "seq": None, "dup": 0}
        try:
            buf = bytes.fromhex(raw_hex)
        except ValueError:
            buf = None
        if buf:
            row["version"], row["type"] = buf[0] >> 4, buf[0] & 0x0F
            if len(buf) >= 4:
                row["device_id"] = (buf[1] << 8) | buf[2]
                row["seq"] = buf[3]
            if len(buf) == tp.PACKET_LEN:
                row["crc_ok"] = int(tp.crc8(buf[:15]) == buf[15])

        if buf is None:
            pid = self.db.insert_packet(row)
            return RxResult(pid, raw_hex, valid=False, error="HEX")
        try:
            pkt = tp.decode(buf)
        except tp.PacketError as e:
            pid = self.db.insert_packet(row)
            return RxResult(pid, raw_hex, valid=False, error=e.kind.value,
                            device_id=row["device_id"], type=row["type"], seq=row["seq"])

        dup = self.db.is_duplicate(pkt.device_id, int(pkt.type), pkt.seq, now, DEDUP_WINDOW_S)
        row["dup"] = int(dup)
        pid = self.db.insert_packet(row)
        res = RxResult(pid, raw_hex, valid=True, dup=dup, device_id=pkt.device_id, type=int(pkt.type), seq=pkt.seq)
        if dup or pkt.device_id in RESERVED_DEVICES:
            return res
        if isinstance(pkt, tp.VictimPacket) and pkt.type in STATUS_TYPES:
            res.announcement = self._apply_victim(pkt, now, res)
            res.shown = True
        elif isinstance(pkt, tp.ProfilePacket):
            self._apply_profile(pkt, now)
            res.shown = True
        # ACK (another base?) and CANCEL (reserved in v1) are stored only.
        return res

    def _apply_victim(self, pkt: tp.VictimPacket, now: float, res: RxResult) -> Optional[render.Announcement]:
        prev = self.db.get_victim(pkt.device_id)
        v: Dict[str, Any] = dict(prev) if prev else {
            "device_id": pkt.device_id, "first_seen": now, "lat": None, "lon": None, "loc_first_seen_at": None,
            "crisis": 0, "urgency": 0, "headcount": None, "injured": None, "floor": None, "med_bits": 0,
            "phone_alive": 0, "signs_of_life": 0, "confirmed": 0, "last_type": None, "profile_json": None,
            "rescue_ack_level": 0, "eta": None, "instr": None, "operator_status": None,
        }
        is_new = prev is None or prev.get("last_type") is None
        med_bits = (int(pkt.med_insulin) << 2) | (int(pkt.med_cannot_walk) << 1) | int(pkt.med_severe_allergy)
        is_beacon = pkt.type == tp.PacketType.BEACON

        if is_beacon and not is_new:
            # A beacon repeats the case's cached SOS content. Never let an "unknown"
            # in a beacon erase something the victim already told us.
            if pkt.crisis:
                v["crisis"] = int(pkt.crisis)
            if pkt.urgency:
                v["urgency"] = int(pkt.urgency)
            for k in ("headcount", "injured", "floor"):
                if getattr(pkt, k) is not None:
                    v[k] = getattr(pkt, k)
            v["med_bits"] = int(v.get("med_bits") or 0) | med_bits
        else:
            v.update(crisis=int(pkt.crisis), urgency=int(pkt.urgency), headcount=pkt.headcount,
                     injured=pkt.injured, floor=pkt.floor, med_bits=med_bits)

        if pkt.location_valid:
            if (v.get("lat"), v.get("lon")) != (pkt.lat, pkt.lon):
                v["lat"], v["lon"], v["loc_first_seen_at"] = pkt.lat, pkt.lon, now
        # else: keep the last good coordinate if we have one; the card shows its age.

        v["phone_alive"] = int(pkt.phone_alive)
        if is_beacon:
            v["signs_of_life"] = int(pkt.signs_of_life)  # phone packets never carry it (spec 2.4)
        if pkt.type == tp.PacketType.SOS_CONFIRMED:
            v["confirmed"] = 1
        elif pkt.type == tp.PacketType.SOS:
            v["confirmed"] = 0  # a new (corrected) SOS has not been read back yet
        v["last_type"] = int(pkt.type)
        v["last_seen"] = now
        self.db.upsert_victim(v)

        triggers: List[str] = []
        if is_new:
            triggers.append("new_victim")
            if pkt.type == tp.PacketType.SOS_CONFIRMED:
                triggers.append("confirmed")
            if v["signs_of_life"]:
                triggers.append("signs_of_life")
        else:
            was_forced = prev.get("last_type") == tp.PacketType.BEACON and not prev.get("phone_alive")
            if is_beacon and not pkt.phone_alive and not was_forced:
                triggers.append("forced_beacon")
            if v["signs_of_life"] and not prev.get("signs_of_life"):
                triggers.append("signs_of_life")
            first_sos = (pkt.type in (tp.PacketType.SOS, tp.PacketType.SOS_CONFIRMED)
                         and not self.db.had_sos(pkt.device_id, res.packet_id))
            if first_sos:
                triggers.append("first_sos")  # known only from beacons so far: read the whole SOS out
            elif int(v["urgency"] or 0) > int(prev.get("urgency") or 0):
                triggers.append("urgency_up")
            if v["confirmed"] and not prev.get("confirmed"):
                triggers.append("confirmed")
        if not triggers:
            return None
        ann = render.build_announcement(v, triggers)
        self.announce(ann)
        return ann

    def _apply_profile(self, pkt: tp.ProfilePacket, now: float) -> None:
        prof = json.dumps({"blood_group": pkt.blood_group, "age_band": pkt.age_band,
                           "med_flags": pkt.med_flags, "allergen": pkt.allergen})
        prev = self.db.get_victim(pkt.device_id)
        if prev:
            self.db.update_victim(pkt.device_id, profile_json=prof, last_seen=now)
        else:
            self.db.upsert_victim({"device_id": pkt.device_id, "first_seen": now, "last_seen": now,
                                   "crisis": 0, "urgency": 0, "med_bits": 0, "phone_alive": 0,
                                   "signs_of_life": 0, "confirmed": 0, "last_type": None,
                                   "profile_json": prof, "rescue_ack_level": 0})

    # -- TXOK ---------------------------------------------------------------
    def _handle_txok(self, line: str, now: float) -> None:
        m = _TXOK_RE.match(line)
        if not m:
            log.warning("malformed TXOK line: %r", line)
            return
        dev, seq, level = int(m.group(1), 16), int(m.group(2)), int(m.group(3))
        self.db.insert_ack(now, dev, seq, level)
        v = self.db.get_victim(dev)
        if not v:
            return
        fields: Dict[str, Any] = {"rescue_ack_level": max(int(v.get("rescue_ack_level") or 0), level)}
        if level == 2 and v.get("operator_status") == "ack_sent":
            fields["operator_status"] = "delivered"
        self.db.update_victim(dev, **fields)

    # -- operator actions --------------------------------------------------
    def rescue_ack_line(self, device_id: int, eta: Optional[int], instr: int) -> str:
        if not 0 <= device_id <= 0xFFFF:
            raise ValueError("device_id out of range")
        if eta is not None and not 0 <= eta <= 254:
            raise ValueError("eta must be 0-254 minutes, or empty for unknown")
        if not 0 <= instr <= 15:
            raise ValueError("instruction must be 0-15")
        return f"ACK {device_id:04X} 2 {255 if eta is None else eta} {instr}"

    def mark_ack_sent(self, device_id: int, eta: Optional[int], instr: int) -> None:
        with self.lock:
            self.db.update_victim(device_id, operator_status="ack_sent", eta=255 if eta is None else eta,
                                  instr=instr)
            self.on_change({"type": "ack_sent", "device_id": device_id})

    def mark_ack_cleared(self, device_id: int) -> None:
        with self.lock:
            self.db.update_victim(device_id, operator_status="cleared")
            self.on_change({"type": "ack_cleared", "device_id": device_id})

    # -- views -------------------------------------------------------------
    def snapshot(self, base_lat: float, base_lon: float) -> List[Dict[str, Any]]:
        now = self.clock()
        with self.lock:
            views = []
            for v in self.db.victims():
                radio = self.db.last_radio(v["device_id"])
                views.append(render.victim_view(v, now, base_lat, base_lon, dict(radio) if radio else None))
        return render.sort_queue(views)


def _rx_summary(res: RxResult) -> Dict[str, Any]:
    return {"raw_hex": res.raw_hex, "valid": res.valid, "error": res.error, "dup": res.dup,
            "device_id": res.device_id, "type": res.type, "seq": res.seq}


def _to_int(s: Optional[str]) -> Optional[int]:
    try:
        return int(s) if s is not None else None
    except ValueError:
        return None


def _to_float(s: Optional[str]) -> Optional[float]:
    try:
        return float(s) if s is not None else None
    except ValueError:
        return None
