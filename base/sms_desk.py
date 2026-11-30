"""SMS SOS desk: stores SMS SOS cards, speaks them, replies by SMS (see ``sms.py``)."""
from __future__ import annotations

import logging
import threading
import time
from typing import Any, Callable, Dict, List, Optional

from . import render
from .db import Database
from .sms import SmsSos, normalize_phone, parse_sos, reply_ack, reply_closed, reply_received

log = logging.getLogger("trata.smsdesk")

SCHEMA = """
CREATE TABLE IF NOT EXISTS sms_sos (
    sid             TEXT PRIMARY KEY,   -- first 6 hex chars of the SOS UUID
    phone           TEXT,
    first_seen      REAL NOT NULL,
    last_seen       REAL NOT NULL,
    copies          INTEGER NOT NULL DEFAULT 1,
    raw             TEXT,
    crisis          INTEGER, urgency INTEGER, headcount INTEGER, injured INTEGER, floor INTEGER,
    med_bits        INTEGER, lat REAL, lon REAL, manual INTEGER, phone_time TEXT,
    loc_first_seen_at REAL,
    operator_status TEXT,               -- NULL, 'ack_sent', 'closed'
    eta             INTEGER, instr INTEGER,
    reply_status    TEXT,               -- last reply: 'sent', 'failed', 'manual'
    reply_text      TEXT,
    closed          INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS sms_log (
    id     INTEGER PRIMARY KEY AUTOINCREMENT,
    at     REAL NOT NULL,
    dir    TEXT NOT NULL,                -- 'in' or 'out'
    phone  TEXT,
    text   TEXT,
    status TEXT                          -- in: 'sos', 'dup', 'other'; out: 'sent', 'failed', 'manual'
);
"""


class SmsDesk:
    def __init__(self, db: Database, clock: Callable[[], float] = time.time,
                 announce: Callable[[render.Announcement], None] = lambda a: None,
                 send: Optional[Callable[[str, str], bool]] = None,
                 on_change: Callable[[], None] = lambda: None) -> None:
        self.db, self.clock, self.announce, self.send, self.on_change = db, clock, announce, send, on_change
        self.lock = threading.RLock()
        with db.lock:
            db.conn.executescript(SCHEMA)

    # -- inbound -------------------------------------------------------------
    def inbound(self, sender: str, text: str) -> Dict[str, Any]:
        now = self.clock()
        phone = normalize_phone(sender)
        sos = parse_sos(text or "")
        with self.lock:
            if sos is None:
                self._log(now, "in", phone, text, "other")
                self.announce(render.Announcement(0, ["sms_other"], "New text message. Not in Trata format.",
                                                  "नया SMS आया है। यह त्राता फ़ॉर्मैट में नहीं है।"))
                self.on_change()
                return {"kind": "other"}
            prev = self._get(sos.sid)
            if prev is None:
                self._insert(sos, phone, text, now)
                self._log(now, "in", phone, text, "sos")
                self.announce(self._announcement(sos))
                self._reply(sos.sid, phone, reply_received(sos.sid))
                self.on_change()
                return {"kind": "sos", "sid": sos.sid, "new": True}
            changed = self._update(prev, sos, phone, text, now)
            self._log(now, "in", phone, text, "sos" if changed else "dup")
            if changed and sos.urgency > int(prev["urgency"] or 0):
                label = render.URGENCY_SPOKEN.get(sos.urgency, ("Unknown", "अज्ञात"))
                self.announce(render.Announcement(0, ["urgency_up"],
                                                  f"SMS SOS {self._spoken_sid(sos.sid)}: urgency now {label[0].lower()}.",
                                                  f"SMS एस ओ एस {self._spoken_sid(sos.sid, 'hi')}: अब {label[1]}।"))
            self.on_change()
            return {"kind": "sos", "sid": sos.sid, "new": False, "changed": changed}

    def _announcement(self, s: SmsSos) -> render.Announcement:
        v = {"device_id": 0, "last_type": 1, "crisis": s.crisis, "urgency": s.urgency, "headcount": s.headcount,
             "injured": s.injured, "floor": s.floor, "med_bits": s.med_bits}
        a = render.build_announcement(v, ["new_victim"])
        loc_en = "" if s.lat is not None else " Location unknown."
        loc_hi = "" if s.lat is not None else " स्थान अज्ञात।"
        return render.Announcement(0, ["new_victim", "sms"],
                                   a.en.replace("New SOS.", "New SOS by SMS.", 1) + loc_en,
                                   a.hi.replace("नया एस ओ एस।", "SMS से नया एस ओ एस।", 1) + loc_hi)

    @staticmethod
    def _spoken_sid(sid: str, lang: str = "en") -> str:
        table = render.HI_DIGIT if lang == "hi" else render.EN_DIGIT
        return "-".join(table.get(c.upper(), c) for c in sid)

    # -- operator -------------------------------------------------------------
    def ack(self, sid: str, eta: Optional[int], instr: int) -> Dict[str, Any]:
        if eta is not None and not 0 <= eta <= 254:
            raise ValueError("eta must be 0-254 minutes, or empty for unknown")
        if not 0 <= instr <= 8:
            raise ValueError("instruction must be 0-8")
        with self.lock:
            row = self._get(sid)
            if row is None:
                raise KeyError(sid)
            text = reply_ack(sid, eta, instr)
            status = self._reply(sid, row["phone"], text)
            self._set(sid, operator_status="ack_sent", eta=255 if eta is None else eta, instr=instr)
            self.on_change()
            return {"text": text, "reply_status": status}

    def close(self, sid: str, reason: str = "resolved") -> Dict[str, Any]:
        with self.lock:
            row = self._get(sid)
            if row is None:
                raise KeyError(sid)
            text = reply_closed(sid, reason)
            status = self._reply(sid, row["phone"], text)
            self._set(sid, operator_status="closed", closed=1)
            self.on_change()
            return {"text": text, "reply_status": status}

    def _reply(self, sid: str, phone: Optional[str], text: str) -> str:
        now = self.clock()
        if not phone:
            status = "manual"
        elif self.send is None:
            status = "manual"
        else:
            try:
                status = "sent" if self.send(phone, text) else "failed"
            except Exception:
                log.exception("SMS send failed")
                status = "failed"
        self._log(now, "out", phone, text, status)
        self._set(sid, reply_status=status, reply_text=text)
        return status

    # -- storage --------------------------------------------------------------
    def _get(self, sid: str) -> Optional[Dict[str, Any]]:
        with self.db.lock:
            r = self.db.conn.execute("SELECT * FROM sms_sos WHERE sid=?", (sid,)).fetchone()
            return dict(r) if r else None

    def _set(self, sid: str, **fields: Any) -> None:
        sets = ", ".join(f"{k}=?" for k in fields)
        with self.db.lock:
            self.db.conn.execute(f"UPDATE sms_sos SET {sets} WHERE sid=?", [*fields.values(), sid])

    def _insert(self, s: SmsSos, phone: str, raw: str, now: float) -> None:
        with self.db.lock:
            self.db.conn.execute(
                "INSERT INTO sms_sos (sid, phone, first_seen, last_seen, raw, crisis, urgency, headcount, injured, "
                "floor, med_bits, lat, lon, manual, phone_time, loc_first_seen_at) "
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                (s.sid, phone, now, now, raw, s.crisis, s.urgency, s.headcount, s.injured, s.floor, s.med_bits,
                 s.lat, s.lon, int(s.manual), s.phone_time, now if s.lat is not None else None))

    def _update(self, prev: Dict[str, Any], s: SmsSos, phone: str, raw: str, now: float) -> bool:
        fields: Dict[str, Any] = {"last_seen": now, "copies": int(prev["copies"]) + 1}
        changed = raw.strip() != (prev["raw"] or "").strip()
        if changed:
            fields.update(raw=raw, crisis=s.crisis, urgency=s.urgency, headcount=s.headcount, injured=s.injured,
                          floor=s.floor, med_bits=s.med_bits, phone_time=s.phone_time)
            if s.lat is not None and (s.lat, s.lon) != (prev["lat"], prev["lon"]):
                fields.update(lat=s.lat, lon=s.lon, manual=int(s.manual), loc_first_seen_at=now)
        if phone and not prev["phone"]:
            fields["phone"] = phone
        self._set(prev["sid"], **fields)
        return changed

    def _log(self, now: float, direction: str, phone: Optional[str], text: str, status: str) -> None:
        with self.db.lock:
            self.db.conn.execute("INSERT INTO sms_log (at, dir, phone, text, status) VALUES (?, ?, ?, ?, ?)",
                                 (now, direction, phone, text, status))

    def rows(self) -> List[Dict[str, Any]]:
        with self.db.lock:
            return [dict(r) for r in self.db.conn.execute("SELECT * FROM sms_sos").fetchall()]

    def log_rows(self, limit: int = 30) -> List[Dict[str, Any]]:
        with self.db.lock:
            return [dict(r) for r in self.db.conn.execute(
                "SELECT * FROM sms_log ORDER BY id DESC LIMIT ?", (limit,)).fetchall()]

    # -- views ---------------------------------------------------------------
    def views(self, base_lat: float, base_lon: float) -> List[Dict[str, Any]]:
        now = self.clock()
        out = []
        for r in self.rows():
            row = {"device_id": 0, "first_seen": r["first_seen"], "last_seen": r["last_seen"], "lat": r["lat"],
                   "lon": r["lon"], "loc_first_seen_at": r["loc_first_seen_at"], "crisis": r["crisis"],
                   "urgency": r["urgency"], "headcount": r["headcount"], "injured": r["injured"],
                   "floor": r["floor"], "med_bits": r["med_bits"], "last_type": 1, "phone_alive": 1,
                   "signs_of_life": 0, "confirmed": 0, "profile_json": None}
            v = render.victim_view(row, now, base_lat, base_lon)
            v["key"] = f"s:{r['sid']}"
            v["source"] = "sms"
            v["sid"] = r["sid"]
            v["dev_hex"] = r["sid"]
            v["phone"] = r["phone"]
            v["copies"] = r["copies"]
            v["raw"] = r["raw"]
            v["phone_time"] = r["phone_time"]
            v["closed"] = bool(r["closed"])
            idle = now - r["last_seen"]
            if r["closed"]:
                v["status"] = {"code": "closed", "en": "Closed", "hi": "बंद"}
            else:
                v["status"] = {"code": "sms", "en": "Mobile network, no internet · via SMS",
                               "hi": "मोबाइल नेटवर्क, इंटरनेट नहीं · SMS से"}
            v["last_heard_s"] = idle
            if v["location"]["known"] and r["manual"]:
                v["location"]["badge"] = {"en": "Manual location", "hi": "हाथ से डाला स्थान"}
            eta = r["eta"]
            v["ack"] = {"state": {"ack_sent": "sms_sent", "closed": "closed"}.get(r["operator_status"] or "", "none"),
                        "eta": None if eta in (None, 255) else eta, "instr": r["instr"],
                        "received": r["reply_status"] == "sent", "rescue_delivered": False,
                        "reply_status": r["reply_status"], "reply_text": r["reply_text"]}
            out.append(v)
        return out
