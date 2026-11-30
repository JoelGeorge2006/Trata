#!/usr/bin/env python3
"""
Trata 3-Tap LoRa Emergency Case — Companion Gateway Receiver & Decoder.

Reads incoming <=85-byte LoRa packets from the ESP32 Gateway over USB Serial
(RX_CASE <hex> rssi=... snr=... ch=... freq=...), stdin, or --hex, verifies
CRC-16/CCITT-FALSE, decodes telemetry + compressed message, and outputs a
clean, punctuated English emergency alert for the responder.
"""

from __future__ import annotations

import argparse
import dataclasses
import datetime
import re
import struct
import sys
from typing import Optional

PKT_SOS_ALERT = 0x21
PKT_GPS_BEACON = 0x22
PKT_CASE_ACK = 0x23

MAX_LORA_BYTES = 85
MAX_SUMMARY_BYTES = 68

INTENT_LABELS = {
    0: "General Emergency",
    1: "Stalking / Pursuit Threat",
    2: "Medical Emergency",
    3: "Accident / Impact",
}

URGENCY_LABELS = {
    0: "MEDIUM",
    1: "HIGH",
    2: "CRITICAL",
}

TOKEN_EXPANSIONS = {
    "CRIT": "Critical",
    "HIGH": "High-priority",
    "SOS": "SOS alert",
    "3-TAP": "triggered by 3-tap gesture",
    "SILENT": "silent mode",
    "NO_VOICE_DETECTED": "with no audible voice detected",
    "DISTRESS_VOICE": "distressed voice detected",
    "RAPID_SPEECH": "with rapid speech cadence",
    "POSSIBLE_THREAT": "indicating a possible threat or pursuit",
    "LOUD_DISTRESS": "loud distress audio detected",
    "IMPACT_NOISE": "with possible impact noise",
    "NEED_ASSISTANCE": "requiring immediate assistance",
    "LOW_VOICE": "low-volume voice detected",
    "MEDICAL_OR_INJURY_SUSPECTED": "indicating possible medical emergency or injury",
    "VOICE_CAPTURED": "10-second voice audio captured",
    "OFFGRID_EDGE_ALERT": "via standalone off-grid Edge AI",
    "GPS BEACON": "Periodic GPS location beacon.",
}


@dataclasses.dataclass
class DecodedCasePacket:
    pkt_type: int
    ble_assisted: bool
    gps_live: bool
    has_fix: bool
    urgency: int
    intent: int
    device_id: int
    seq: int
    lat_e7: int
    lon_e7: int
    battery_pct: int
    text: str
    raw_len: int

    @property
    def lat(self) -> Optional[float]:
        return self.lat_e7 / 1e7 if self.has_fix else None

    @property
    def lon(self) -> Optional[float]:
        return self.lon_e7 / 1e7 if self.has_fix else None


def crc16_ccitt(data: bytes) -> int:
    crc = 0xFFFF
    for byte in data:
        crc ^= byte << 8
        for _ in range(8):
            if crc & 0x8000:
                crc = ((crc << 1) ^ 0x1021) & 0xFFFF
            else:
                crc = (crc << 1) & 0xFFFF
    return crc


def decode_case_packet(raw: bytes) -> DecodedCasePacket:
    if len(raw) < 17 or len(raw) > MAX_LORA_BYTES:
        raise ValueError(f"Invalid packet length {len(raw)} (must be 17..{MAX_LORA_BYTES} bytes)")
    pkt_type = raw[0]
    if pkt_type not in (PKT_SOS_ALERT, PKT_GPS_BEACON):
        raise ValueError(f"Unknown packet type 0x{pkt_type:02X}")

    tlen = raw[14]
    if tlen > MAX_SUMMARY_BYTES or len(raw) != 17 + tlen:
        raise ValueError(f"Malformed text_len={tlen} for packet len={len(raw)}")

    rx_crc = struct.unpack(">H", raw[15 + tlen : 17 + tlen])[0]
    calc_crc = crc16_ccitt(raw[: 15 + tlen])
    if rx_crc != calc_crc:
        raise ValueError(f"CRC mismatch: rx=0x{rx_crc:04X} calc=0x{calc_crc:04X}")

    flags = raw[1]
    device_id, seq, lat_e7, lon_e7, batt = struct.unpack(">HBiiB", raw[2:14])
    text = raw[15 : 15 + tlen].decode("utf-8", errors="replace")

    return DecodedCasePacket(
        pkt_type=pkt_type,
        ble_assisted=bool(flags & 0x01),
        gps_live=bool(flags & 0x02),
        has_fix=bool(flags & 0x40),
        urgency=(flags >> 2) & 0x03,
        intent=(flags >> 4) & 0x03,
        device_id=device_id,
        seq=seq,
        lat_e7=lat_e7,
        lon_e7=lon_e7,
        battery_pct=batt,
        text=text,
        raw_len=len(raw),
    )


def format_english_message(pkt: DecodedCasePacket) -> str:
    """Expand compressed Edge-AI tokens or BLE summary into clean, punctuated English."""
    raw_text = pkt.text.strip()
    if not raw_text:
        return "Emergency SOS triggered with no additional audio summary."

    if raw_text in TOKEN_EXPANSIONS:
        return TOKEN_EXPANSIONS[raw_text]

    if not pkt.ble_assisted:
        parts = [TOKEN_EXPANSIONS.get(tok, tok.replace("_", " ").lower()) for tok in raw_text.split()]
        sentence = " ".join(parts).strip()
        if sentence:
            sentence = sentence[0].upper() + sentence[1:]
        if not sentence.endswith((".", "!", "?")):
            sentence += "."
        return sentence

    # Phone-assisted compressed English summary: capitalize and ensure punctuation
    cleaned = re.sub(r"\s+", " ", raw_text).strip()
    cleaned = cleaned[0].upper() + cleaned[1:]
    if not cleaned.endswith((".", "!", "?")):
        cleaned += "."
    return cleaned


def render_responder_alert(
    pkt: DecodedCasePacket,
    rssi: Optional[int] = None,
    snr: Optional[float] = None,
    ch: Optional[int] = None,
    freq: Optional[float] = None,
) -> str:
    ts = datetime.datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    kind = "GPS BEACON" if pkt.pkt_type == PKT_GPS_BEACON else "3-TAP SOS ALERT"
    urgency = URGENCY_LABELS.get(pkt.urgency, "HIGH")
    intent = INTENT_LABELS.get(pkt.intent, "General Emergency")
    mode = "Phone-Assisted (BLE)" if pkt.ble_assisted else "Standalone Off-Grid (Edge AI)"

    if pkt.has_fix and pkt.lat is not None and pkt.lon is not None:
        gps_src = "LIVE GPS" if pkt.gps_live else "CACHED GPS (Indoor Fallback)"
        gps_str = f"{pkt.lat:.6f}, {pkt.lon:.6f} [{gps_src}] (https://maps.google.com/?q={pkt.lat:.6f},{pkt.lon:.6f})"
    else:
        gps_str = "Unavailable (No GPS fix cached)"

    rf_parts = [f"Size: {pkt.raw_len}/85 bytes"]
    if freq is not None:
        rf_parts.append(f"Freq: {freq:.4f} MHz (CH {ch})")
    if rssi is not None:
        rf_parts.append(f"RSSI: {rssi} dBm")
    if snr is not None:
        rf_parts.append(f"SNR: {snr:.1f} dB")

    english_msg = format_english_message(pkt)
    lines = [
        "=" * 72,
        f"[{ts}] TRATA {kind} | URGENCY: {urgency} | {intent}",
        f"  Device ID : 0x{pkt.device_id:04X} (seq={pkt.seq}) | Battery: {pkt.battery_pct}%",
        f"  Mode      : {mode}",
        f"  Location  : {gps_str}",
        f"  Message   : \"{english_msg}\"",
        f"  Radio     : {' | '.join(rf_parts)}",
        "=" * 72,
    ]
    return "\n".join(lines)


RX_CASE_RE = re.compile(
    r"^RX_CASE\s+([0-9A-Fa-f]+)(?:\s+rssi=(-?\d+))?(?:\s+snr=(-?\d+(?:\.\d+)?))?"
    r"(?:\s+ch=(\d+))?(?:\s+freq=(\d+(?:\.\d+)?))?"
)


def process_line(line: str) -> Optional[str]:
    line = line.strip()
    if not line:
        return None
    m = RX_CASE_RE.match(line)
    if not m:
        return None
    raw = bytes.fromhex(m.group(1))
    pkt = decode_case_packet(raw)
    rssi = int(m.group(2)) if m.group(2) is not None else None
    snr = float(m.group(3)) if m.group(3) is not None else None
    ch = int(m.group(4)) if m.group(4) is not None else None
    freq = float(m.group(5)) if m.group(5) is not None else None
    return render_responder_alert(pkt, rssi=rssi, snr=snr, ch=ch, freq=freq)


def main() -> int:
    parser = argparse.ArgumentParser(description="Trata 3-Tap LoRa Gateway Receiver & Decoder")
    parser.add_argument("--port", help="USB Serial port of ESP32 Gateway (e.g. /dev/ttyUSB0)")
    parser.add_argument("--baud", type=int, default=115200, help="Serial baud rate")
    parser.add_argument("--hex", help="Decode a single hex-encoded <=85-byte LoRa packet")
    parser.add_argument("--stdin", action="store_true", help="Read RX_CASE lines from stdin")
    args = parser.parse_args()

    if args.hex:
        pkt = decode_case_packet(bytes.fromhex(args.hex.strip()))
        print(render_responder_alert(pkt))
        return 0

    if args.port:
        try:
            import serial  # type: ignore
        except ImportError:
            print("Error: pyserial not installed. Run `pip install pyserial` or use --stdin/--hex.", file=sys.stderr)
            return 1
        with serial.Serial(args.port, args.baud, timeout=1) as ser:
            print(f"Listening on {args.port} @ {args.baud} baud...", flush=True)
            while True:
                raw_line = ser.readline().decode("utf-8", errors="replace")
                if raw_line:
                    alert = process_line(raw_line)
                    if alert:
                        print(alert, flush=True)
                    else:
                        print(f"[GW] {raw_line.strip()}", flush=True)
        return 0

    # Default: read from stdin
    for line in sys.stdin:
        alert = process_line(line)
        if alert:
            print(alert, flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
