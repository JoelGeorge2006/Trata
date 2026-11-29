"""The simulated base board: the board side of the spec section 6.2 line protocol.

``BoardLogic`` is pure (no I/O, no clock) so tests can drive it directly.
``PtyBoard`` wraps it in a pseudo-terminal that the base opens like a USB serial port.
"""
from __future__ import annotations

import heapq
import itertools
import os
import re
import select
import sys
import termios
import time
import tty
from dataclasses import dataclass
from typing import Callable, Dict, List, Optional, Tuple

import trata_packet as tp

from . import scenarios
from .scenarios import Step

FW_VERSION = "sim-1.0"
HELLO_LINE = f"HELLO trata-base fw={FW_VERSION} f=866000000 sf=9 bw=125"
ACK_DELAY_S = 0.21  # 40 ms settle + ~165 ms airtime (spec 3.1)

_ACK_RE = re.compile(r"^ACK ([0-9A-Fa-f]{4}) ([12]) (\d{1,3}) (\d{1,2})$")
_ACKCLR_RE = re.compile(r"^ACKCLR ([0-9A-Fa-f]{4})$")


@dataclass
class QueuedAck:
    level: int
    eta: int
    instr: int


class BoardLogic:
    """What the firmware's env:base does, minus the radio."""

    def __init__(self) -> None:
        self.queued: Dict[int, QueuedAck] = {}
        self.host_lines: List[str] = []   # every line the host sent, for tests and logs
        self.acks_sent: List[Tuple[int, int, int, str]] = []  # (dev, seq, level, ack hex)

    # host -> board ---------------------------------------------------------
    def handle_host_line(self, raw: str) -> List[str]:
        line = raw.strip("\r\n").strip()
        if not line:
            return []
        self.host_lines.append(line)
        if line == "PING":
            return ["PONG"]
        m = _ACK_RE.match(line)
        if m:
            dev, level, eta, instr = int(m.group(1), 16), int(m.group(2)), int(m.group(3)), int(m.group(4))
            if eta > 255 or instr > 15:
                return [f"ERR bad ACK arguments: {line}"]
            self.queued[dev] = QueuedAck(level, eta, instr)
            sticky = "sticky " if level == 2 else ""
            return [f"LOG {sticky}ack queued {dev:04X} level={level} eta={eta} instr={instr}"]
        m = _ACKCLR_RE.match(line)
        if m:
            dev = int(m.group(1), 16)
            self.queued.pop(dev, None)
            return [f"LOG ack cleared {dev:04X}"]
        return [f"ERR unknown command: {line}"]

    # radio -> board --------------------------------------------------------
    def receive(self, step: Step, board_ms: int) -> Tuple[str, Optional[str]]:
        """Return the RX line and, if the board would auto-ACK, the TXOK line."""
        rx = f"RX {step.hex.upper()} rssi={int(step.rssi)} snr={float(step.snr):.1f} t={board_ms}"
        try:
            pkt = tp.decode(step.hex)
        except (tp.PacketError, ValueError):
            return rx, None  # invalid: printed, never ACKed
        if pkt.type == tp.PacketType.ACK:
            return rx, None
        q = self.queued.get(pkt.device_id)
        if q is not None:
            level, eta, instr = q.level, q.eta, q.instr
            if q.level != 2:
                del self.queued[pkt.device_id]  # level 1 is one-shot; level 2 is sticky (spec 3.1)
        else:
            level, eta, instr = 1, 0xFF, 0
        ack = tp.AckPacket(device_id=pkt.device_id, seq=pkt.seq, ack_level=level,
                           eta_min=None if eta == 0xFF else eta, instruction=instr, acked_type=pkt.type)
        ack_hex = tp.encode(ack).hex().upper()
        self.acks_sent.append((pkt.device_id, pkt.seq, level, ack_hex))
        return rx, f"TXOK {pkt.device_id:04X} {pkt.seq} {level}"


class PtyBoard:
    """Runs a scenario on a pty. The host opens ``self.path`` like a serial port."""

    def __init__(self, steps: List[Step], speed: float = 1.0, loop: bool = False, wait_for_host: bool = True,
                 log: Callable[[str], None] = lambda s: print(s, file=sys.stderr, flush=True)) -> None:
        if speed <= 0:
            raise ValueError("speed must be > 0")
        self.steps = steps
        self.speed = speed
        self.loop = loop
        self.wait_for_host = wait_for_host
        self.log = log
        self.logic = BoardLogic()
        self.master, self.slave = os.openpty()
        tty.setraw(self.slave)  # no echo, no CR/LF translation: a plain byte pipe
        attrs = termios.tcgetattr(self.slave)
        attrs[4] = attrs[5] = termios.B115200
        termios.tcsetattr(self.slave, termios.TCSANOW, attrs)
        self.path = os.ttyname(self.slave)
        self._t0 = time.monotonic()
        self._timers: list = []
        self._counter = itertools.count()
        self._rx_buf = b""
        self._started = False
        self._iteration = 0
        self._stop = False

    # -- output ------------------------------------------------------------
    def _board_ms(self) -> int:
        return int((time.monotonic() - self._t0) * 1000)

    def write_line(self, line: str) -> None:
        data = (line + "\n").encode("ascii")
        _, w, _ = select.select([], [self.master], [], 1.0)
        if not w:
            self.log(f"sim: host not reading, dropped: {line}")
            return
        os.write(self.master, data)
        self.log(f"sim > {line}")

    def _at(self, due: float, fn: Callable[[], None]) -> None:
        heapq.heappush(self._timers, (due, next(self._counter), fn))

    # -- scenario ----------------------------------------------------------
    def _start(self) -> None:
        self._started = True
        termios.tcflush(self.slave, termios.TCIFLUSH)
        self.write_line(HELLO_LINE)
        self._schedule_iteration(time.monotonic() + 0.3)

    def _schedule_iteration(self, start: float) -> None:
        it = self._iteration
        for step in self.steps:
            s = scenarios.restamp_for_loop(step, it)
            self._at(start + s.t / self.speed, lambda s=s: self._rx(s))
        end = start + scenarios.scenario_duration(self.steps) / self.speed + 1.0
        self._at(end, self._iteration_done)

    def _iteration_done(self) -> None:
        if self.loop:
            self._iteration += 1
            self.log(f"sim: looping (iteration {self._iteration})")
            self._schedule_iteration(time.monotonic() + 2.0)
        else:
            self.log("sim: scenario finished; still answering PING/ACK/ACKCLR")

    def _rx(self, step: Step) -> None:
        rx, txok = self.logic.receive(step, self._board_ms())
        self.write_line(rx)
        if txok:
            self._at(time.monotonic() + ACK_DELAY_S / self.speed, lambda: self.write_line(txok))

    # -- input -------------------------------------------------------------
    def _on_host_bytes(self, data: bytes) -> None:
        self._rx_buf += data
        while b"\n" in self._rx_buf:
            raw, self._rx_buf = self._rx_buf.split(b"\n", 1)
            line = raw.decode("ascii", "replace")
            self.log(f"sim < {line.strip()}")
            if not self._started:
                self._start()
            for out in self.logic.handle_host_line(line):
                self.write_line(out)

    def run(self) -> None:
        if not self.wait_for_host:
            self._start()
        while not self._stop:
            timeout = 0.5
            if self._timers:
                timeout = max(0.0, min(timeout, self._timers[0][0] - time.monotonic()))
            r, _, _ = select.select([self.master], [], [], timeout)
            if r:
                try:
                    data = os.read(self.master, 4096)
                except OSError:
                    data = b""
                if data:
                    self._on_host_bytes(data)
            now = time.monotonic()
            while self._timers and self._timers[0][0] <= now:
                _, _, fn = heapq.heappop(self._timers)
                fn()

    def stop(self) -> None:
        self._stop = True

    def close(self) -> None:
        for fd in (self.master, self.slave):
            try:
                os.close(fd)
            except OSError:
                pass
