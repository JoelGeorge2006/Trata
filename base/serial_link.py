"""Serial reader/writer thread for the base board (or a sim pty). Reconnects forever."""
from __future__ import annotations

import logging
import threading
import time
from typing import Callable, Optional

import serial

log = logging.getLogger("trata.serial")

BAUD = 115200
PING_EVERY_S = 10.0


class SerialLink:
    def __init__(self, port: str, on_line: Callable[[str], None],
                 on_status: Callable[[bool], None] = lambda connected: None) -> None:
        self.port = port
        self.on_line = on_line
        self.on_status = on_status
        self.connected = False
        self._ser: Optional[serial.Serial] = None
        self._wlock = threading.Lock()
        self._stop = threading.Event()
        self._thread = threading.Thread(target=self._run, name="serial", daemon=True)

    def start(self) -> "SerialLink":
        self._thread.start()
        return self

    def stop(self) -> None:
        self._stop.set()
        ser = self._ser
        if ser:
            try:
                ser.close()
            except Exception:
                pass
        self._thread.join(timeout=2)

    def send(self, line: str) -> None:
        """Write one host command (spec 6.2). Raises ConnectionError if the port is down."""
        ser = self._ser
        if not self.connected or ser is None:
            raise ConnectionError(f"serial port {self.port} is not connected")
        with self._wlock:
            ser.write((line + "\n").encode("ascii"))
            ser.flush()
        log.info("host > %s", line)

    def _set_connected(self, c: bool) -> None:
        if c != self.connected:
            self.connected = c
            self.on_status(c)

    def _run(self) -> None:
        while not self._stop.is_set():
            try:
                self._ser = serial.Serial(self.port, BAUD, timeout=0.5)
            except (serial.SerialException, OSError) as e:
                log.warning("cannot open %s: %s (retrying)", self.port, e)
                self._stop.wait(1.0)
                continue
            log.info("opened %s", self.port)
            self._set_connected(True)
            try:
                self.send("PING")  # the sim starts its scenario on the first host line
                self._read_loop()
            except (serial.SerialException, OSError, ConnectionError) as e:
                if not self._stop.is_set():
                    log.warning("serial error on %s: %s (reconnecting)", self.port, e)
            finally:
                self._set_connected(False)
                try:
                    self._ser.close()
                except Exception:
                    pass
                self._ser = None
            self._stop.wait(1.0)

    def _read_loop(self) -> None:
        buf = b""
        last_ping = time.monotonic()
        ser = self._ser
        assert ser is not None
        while not self._stop.is_set():
            chunk = ser.read(ser.in_waiting or 1)
            if chunk:
                buf += chunk
                while b"\n" in buf:
                    raw, buf = buf.split(b"\n", 1)
                    line = raw.decode("ascii", "replace").strip()
                    if line:
                        try:
                            self.on_line(line)
                        except Exception:
                            log.exception("error handling line %r", line)
                if len(buf) > 4096:
                    log.warning("dropping %d bytes with no newline", len(buf))
                    buf = b""
            if time.monotonic() - last_ping > PING_EVERY_S:
                self.send("PING")
                last_ping = time.monotonic()
