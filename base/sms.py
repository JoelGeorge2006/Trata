"""SMS path: mobile network but no internet (app/API.md "SMS fallback").

Phone -> base:   TRATA SOS 6f1c2a CRIT collapse P3 I1 F3 DIAB 14:03 maps.google.com/?q=12.97160,77.59460
Base  -> phone:  TRATA RCVD 6f1c2a                       (automatic, on first receipt)
                 TRATA ACK 6f1c2a ETA15 I1 <english text>  (operator's rescue ACK; ETA? = not given)
                 TRATA CLOSED 6f1c2a resolved

The phone speaks every reply (voice first). Replies are ASCII and at most 160 characters.

How SMS reaches the laptop (any of these, all offline):
- a USB GSM modem / SIM800 on a serial port (``--sms-port``), driven with AT commands (``SmsModem``)
- an Android "SMS forwarder" phone on the same LAN posting to ``POST /api/sms/inbound``
- the operator typing or pasting an SMS into the dashboard
"""
from __future__ import annotations

import logging
import re
import threading
import time
from dataclasses import dataclass
from typing import Callable, Dict, List, Optional, Tuple

import serial

log = logging.getLogger("trata.sms")

MAX_SMS = 160

CRISIS = {  # API.md crisis strings -> packet crisis codes (same labels as radio cards)
    "collapse": 1, "building_collapse": 1, "flood": 2, "fire": 3, "earthquake": 4, "landslide": 5,
    "trapped": 6, "medical": 7, "cyclone": 8, "stampede": 9, "gas_leak": 10, "gas": 10, "other": 15,
}
URGENCY = {"LOW": 1, "HIGH": 2, "CRIT": 3, "CRITICAL": 3}
INSTR_SHORT = {
    1: "Help is coming. Stay where you are.", 2: "Tap pipes or walls when you hear us.",
    3: "Cover nose and mouth with cloth.", 4: "Move higher or to the roof if safe.",
    5: "Stay away from windows and glass.", 6: "Do not use the lift.",
    7: "Save battery. Keep screen off.", 8: "Shout or make noise when you hear us.",
}

_SOS_RE = re.compile(r"\bTRATA\s+SOS\s+([0-9a-fA-F]{6})\b(.*)$", re.S)
_LOC_RE = re.compile(r"q=(-?\d{1,2}(?:\.\d+)?),\s*(-?\d{1,3}(?:\.\d+)?)")


@dataclass
class SmsSos:
    sid: str                       # first 6 hex chars of the SOS UUID (lowercase)
    urgency: int = 1               # 1 low, 2 high, 3 critical (API.md: LOW is the default)
    crisis: int = 0                # 0 = unknown ("?")
    headcount: Optional[int] = None
    injured: Optional[int] = None
    floor: Optional[int] = None
    med_insulin: bool = False
    med_cannot_walk: bool = False
    med_allergy: bool = False
    phone_time: Optional[str] = None
    lat: Optional[float] = None
    lon: Optional[float] = None
    manual: bool = False

    @property
    def med_bits(self) -> int:
        return (int(self.med_insulin) << 2) | (int(self.med_cannot_walk) << 1) | int(self.med_allergy)


def _count(tok: str) -> Optional[int]:
    v = tok[1:]
    return int(v) if v.isdigit() else None


def parse_sos(text: str) -> Optional[SmsSos]:
    """Parse a Trata SOS SMS. Returns None if the text is not one. Tolerant of extra spaces and case."""
    m = _SOS_RE.search(text.strip())
    if not m:
        return None
    s = SmsSos(sid=m.group(1).lower())
    rest = m.group(2)
    loc = _LOC_RE.search(rest)
    if loc:
        lat, lon = float(loc.group(1)), float(loc.group(2))
        if -90 <= lat <= 90 and -180 <= lon <= 180:
            s.lat, s.lon = lat, lon
        s.manual = "(manual)" in rest[loc.end():].lower()
        rest = rest[:loc.start()]
    for tok in rest.split():
        up = tok.upper()
        if up in URGENCY:
            s.urgency = URGENCY[up]
        elif tok.lower() in CRISIS:
            s.crisis = CRISIS[tok.lower()]
        elif re.fullmatch(r"P(\d{1,2}|\?)", up):
            s.headcount = _count(up)
        elif re.fullmatch(r"I(\d{1,2}|\?)", up):
            s.injured = _count(up)
        elif re.fullmatch(r"F(G|\?|B\d{1,2}|-?\d{1,2})", up):
            v = up[1:]
            s.floor = 0 if v == "G" else None if v == "?" else -int(v[1:]) if v.startswith("B") else int(v)
        elif up == "DIAB":
            s.med_insulin = True
        elif up == "NOWALK":
            s.med_cannot_walk = True
        elif up == "ALRG":
            s.med_allergy = True
        elif re.fullmatch(r"\d{1,2}:\d{2}", tok):
            s.phone_time = tok
    if s.headcount is not None:
        s.headcount = min(s.headcount, 14)
    if s.injured is not None:
        s.injured = min(s.injured, 14)
    return s


def _ascii(text: str) -> str:
    t = "".join(c for c in text if 0x20 <= ord(c) <= 0x7E)
    return t[:MAX_SMS]


def reply_received(sid: str) -> str:
    return _ascii(f"TRATA RCVD {sid} Rescue team got your SOS. Stay where you are.")


def reply_ack(sid: str, eta: Optional[int], instr: int) -> str:
    head = f"TRATA ACK {sid} ETA{'?' if eta is None else eta} I{instr}"
    human = INSTR_SHORT.get(instr, "")
    eta_txt = f" ETA {eta} min." if eta is not None else ""
    return _ascii(f"{head} Rescue team acknowledged.{eta_txt} {human}".strip())


def reply_closed(sid: str, reason: str = "resolved") -> str:
    return _ascii(f"TRATA CLOSED {sid} {reason}")


def normalize_phone(p: str) -> str:
    p = re.sub(r"[^\d+]", "", p or "")
    if p and not p.startswith("+") and len(p) == 10:
        p = "+91" + p  # Indian 10-digit mobile
    return p


# --- GSM modem (AT commands) ----------------------------------------------------

class SmsModem:
    """Text-mode SMS over a serial GSM modem (SIM800/SIM7600/USB dongle). Reconnects forever.

    Receives with AT+CNMI direct delivery (+CMT) and also polls AT+CMGL every 10 s, deleting
    read messages so the SIM never fills up. Sends with AT+CMGS.
    """

    def __init__(self, port: str, on_sms: Callable[[str, str], None], baud: int = 115200) -> None:
        self.port, self.baud, self.on_sms = port, baud, on_sms
        self.connected = False
        self.signal: Optional[int] = None
        self._ser: Optional[serial.Serial] = None
        self._lock = threading.Lock()          # one AT transaction at a time
        self._stop = threading.Event()
        self._thread = threading.Thread(target=self._run, name="sms-modem", daemon=True)
        self._inbox: List[Tuple[str, str]] = []

    def start(self) -> "SmsModem":
        self._thread.start()
        return self

    def stop(self) -> None:
        self._stop.set()
        if self._ser:
            try:
                self._ser.close()
            except Exception:
                pass
        self._thread.join(timeout=2)

    # -- low level ---------------------------------------------------------
    def _readline(self, timeout: float) -> Optional[str]:
        assert self._ser is not None
        self._ser.timeout = timeout
        raw = self._ser.readline()
        if not raw:
            return None
        return raw.decode("ascii", "replace").strip()

    def _cmd(self, cmd: str, timeout: float = 3.0, expect: Tuple[str, ...] = ("OK",)) -> List[str]:
        """Send one AT command; return the lines before OK. Raises on ERROR/timeout."""
        assert self._ser is not None
        if cmd:
            self._ser.write((cmd + "\r").encode("ascii"))
        lines: List[str] = []
        end = time.time() + timeout
        while time.time() < end:
            ln = self._readline(0.3)
            if ln is None or ln == "" or ln == cmd:
                continue
            if ln in expect:
                return lines
            if ln == "ERROR" or ln.startswith("+CMS ERROR") or ln.startswith("+CME ERROR"):
                raise IOError(f"{cmd}: {ln}")
            if self._unsolicited(ln):
                continue
            lines.append(ln)
        raise TimeoutError(f"{cmd}: no OK")

    def _unsolicited(self, ln: str) -> bool:
        if ln.startswith("+CMT:"):
            m = re.match(r'\+CMT:\s*"([^"]*)"', ln)
            sender = m.group(1) if m else ""
            body = self._readline(2.0) or ""
            self._deliver(sender, body)
            return True
        if ln.startswith("+CMTI:"):
            self._poll_soon = True
            return True
        return False

    def _deliver(self, sender: str, body: str) -> None:
        # Called with the AT lock held: queue it, and run the handler (which may reply
        # with send(), taking the lock) only after the lock is released.
        log.info("SMS from %s: %s", sender, body)
        self._inbox.append((sender, body))

    def _drain(self) -> None:
        while self._inbox:
            sender, body = self._inbox.pop(0)
            try:
                self.on_sms(sender, body)
            except Exception:
                log.exception("SMS handler failed")

    def _poll(self) -> None:
        lines = self._cmd('AT+CMGL="REC UNREAD"', timeout=8)
        i = 0
        while i < len(lines):
            m = re.match(r'\+CMGL:\s*(\d+),"[^"]*","([^"]*)"', lines[i])
            if m and i + 1 < len(lines):
                idx, sender, body = m.group(1), m.group(2), lines[i + 1]
                self._deliver(sender, body)
                try:
                    self._cmd(f"AT+CMGD={idx}")
                except Exception as e:
                    log.warning("delete %s failed: %s", idx, e)
                i += 2
            else:
                i += 1

    # -- public --------------------------------------------------------------
    def send(self, to: str, text: str) -> bool:
        if not self.connected or self._ser is None:
            return False
        with self._lock:
            try:
                self._ser.write(f'AT+CMGS="{to}"\r'.encode("ascii"))
                end = time.time() + 5
                buf = b""
                while time.time() < end and b">" not in buf:
                    buf += self._ser.read(1) or b""
                if b">" not in buf:
                    raise TimeoutError("no > prompt")
                self._ser.write(_ascii(text).encode("ascii") + b"\x1a")
                self._cmd("", timeout=30)  # writes nothing; waits for +CMGS / OK
                log.info("SMS sent to %s: %s", to, text)
                return True
            except Exception as e:
                log.warning("SMS to %s failed: %s", to, e)
                return False

    def _run(self) -> None:
        while not self._stop.is_set():
            try:
                self._ser = serial.Serial(self.port, self.baud, timeout=0.5)
                with self._lock:
                    self._cmd("AT")
                    self._cmd("ATE0")
                    self._cmd("AT+CMGF=1")
                    try:
                        self._cmd('AT+CSCS="GSM"')
                        self._cmd("AT+CNMI=2,2,0,0,0")
                    except Exception as e:
                        log.warning("modem setup: %s", e)
                self.connected = True
                log.info("SMS modem ready on %s", self.port)
                last_poll = 0.0
                self._poll_soon = True
                while not self._stop.is_set():
                    with self._lock:
                        if self._poll_soon or time.time() - last_poll > 10:
                            self._poll_soon = False
                            last_poll = time.time()
                            self._poll()
                            try:
                                csq = self._cmd("AT+CSQ")
                                m = re.search(r"\+CSQ:\s*(\d+)", " ".join(csq))
                                self.signal = int(m.group(1)) if m else None
                            except Exception:
                                pass
                        ln = self._readline(0.2)
                        if ln:
                            self._unsolicited(ln)
                    self._drain()
                    time.sleep(0.05)
            except Exception as e:
                if not self._stop.is_set():
                    log.warning("SMS modem %s: %s (retrying)", self.port, e)
            finally:
                self.connected = False
                if self._ser:
                    try:
                        self._ser.close()
                    except Exception:
                        pass
                self._ser = None
            self._stop.wait(2.0)

    _poll_soon = False
