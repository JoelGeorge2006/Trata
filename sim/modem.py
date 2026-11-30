"""Fake GSM modem on a pty for the SMS path (mobile network, no internet).

    python -m sim.modem [sms_demo] [--speed X] [--foreground]

Speaks the AT subset ``base/sms.py`` uses (AT, ATE0, AT+CMGF=1, AT+CSCS, AT+CNMI, AT+CSQ,
AT+CMGL, AT+CMGD, AT+CMGS). After the base configures it (AT+CNMI) it delivers the scripted
SMS as ``+CMT`` lines. Every SMS the base sends is printed to stderr and kept in ``sent``.
"""
from __future__ import annotations

import argparse
import heapq
import itertools
import os
import select
import sys
import tempfile
import time
import tty
from typing import Callable, List, Tuple

VICTIM = "+919876543210"
DEMO_SMS = "TRATA SOS 6f1c2a CRIT collapse P3 I1 F3 DIAB 14:03 maps.google.com/?q=12.97160,77.59460"

SCENARIOS = {
    # (t seconds after the base configured the modem, sender, text)
    "sms_demo": [
        (3.0, VICTIM, DEMO_SMS),
        (9.0, VICTIM, DEMO_SMS),  # the phone's app retried: same SOS, no new card
        (14.0, "+919811122233", "TRATA SOS a1b2c3 HIGH flood P5 I? FG 14:05 LOC?"),
        (20.0, "+919800011111", "Help, water entering house near the lake"),
    ],
}


class FakeModem:
    def __init__(self, script: List[Tuple[float, str, str]], speed: float = 1.0,
                 log: Callable[[str], None] = lambda s: print(s, file=sys.stderr, flush=True)) -> None:
        self.script, self.speed, self.log = script, speed, log
        self.master, self.slave = os.openpty()
        tty.setraw(self.slave)
        self.path = os.ttyname(self.slave)
        self.sent: List[Tuple[str, str]] = []
        self.commands: List[str] = []
        self._buf = b""
        self._cmgs_to: str = ""
        self._timers: list = []
        self._n = itertools.count()
        self._started = False
        self._stop = False

    def _out(self, text: str) -> None:
        os.write(self.master, text.encode("ascii", "replace"))

    def _line(self, s: str) -> None:
        self._out(f"\r\n{s}\r\n")

    def _cmd(self, cmd: str) -> None:
        self.commands.append(cmd)
        up = cmd.upper()
        if up.startswith("AT+CMGS="):
            self._cmgs_to = cmd.split("=", 1)[1].strip('"')
            self._out("\r\n> ")
            return
        if up.startswith("AT+CSQ"):
            self._line("+CSQ: 21,0")
        elif up.startswith("AT+CMGL"):
            pass  # everything is delivered directly with +CMT
        elif up.startswith("AT+CNMI") and not self._started:
            self._started = True
            t0 = time.monotonic()
            for t, sender, text in self.script:
                heapq.heappush(self._timers, (t0 + t / self.speed, next(self._n), sender, text))
        elif not up.startswith("AT") and up:
            self._line("ERROR")
            return
        self._line("OK")

    def _on_bytes(self, data: bytes) -> None:
        self._buf += data
        while True:
            if self._cmgs_to:
                if b"\x1a" not in self._buf:
                    return
                body, self._buf = self._buf.split(b"\x1a", 1)
                text = body.decode("ascii", "replace")
                self.sent.append((self._cmgs_to, text))
                self.log(f"modem: SMS to {self._cmgs_to}: {text}")
                self._cmgs_to = ""
                self._line(f"+CMGS: {len(self.sent)}")
                self._line("OK")
                continue
            if b"\r" not in self._buf:
                return
            raw, self._buf = self._buf.split(b"\r", 1)
            cmd = raw.decode("ascii", "replace").strip()
            if cmd:
                self._cmd(cmd)

    def run(self) -> None:
        while not self._stop:
            timeout = 0.3
            if self._timers:
                timeout = max(0.0, min(timeout, self._timers[0][0] - time.monotonic()))
            r, _, _ = select.select([self.master], [], [], timeout)
            if r:
                try:
                    data = os.read(self.master, 4096)
                except OSError:
                    data = b""
                if data:
                    self._on_bytes(data)
            while self._timers and self._timers[0][0] <= time.monotonic():
                _, _, sender, text = heapq.heappop(self._timers)
                self.log(f"modem: SMS from {sender}: {text}")
                self._line(f'+CMT: "{sender}","","26/11/30,14:03:12+22"')
                self._out(f"{text}\r\n")

    def stop(self) -> None:
        self._stop = True

    def close(self) -> None:
        for fd in (self.master, self.slave):
            try:
                os.close(fd)
            except OSError:
                pass


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(prog="python -m sim.modem", description="Fake GSM modem (SMS path)")
    ap.add_argument("scenario", nargs="?", default="sms_demo", choices=sorted(SCENARIOS))
    ap.add_argument("--speed", type=float, default=1.0)
    ap.add_argument("--foreground", action="store_true")
    args = ap.parse_args(argv)
    m = FakeModem(SCENARIOS[args.scenario], speed=args.speed)
    if not args.foreground and not sys.stdout.isatty():
        if os.fork() > 0:
            print(m.path, flush=True)
            os._exit(0)
        os.setsid()
        fd = os.open(os.path.join(tempfile.gettempdir(), "trata-modem.log"), os.O_WRONLY | os.O_CREAT | os.O_APPEND)
        os.dup2(fd, 1)
        os.dup2(fd, 2)
        sys.stderr = os.fdopen(2, "w", buffering=1)
    else:
        print(m.path, flush=True)
    try:
        m.run()
    except KeyboardInterrupt:
        pass
    finally:
        m.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
