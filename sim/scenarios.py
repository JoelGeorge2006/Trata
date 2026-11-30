"""Scripted radio scenarios for the Trata simulator (spec section 8).

A scenario is a list of ``Step`` objects, sorted by ``t`` (seconds from the
scenario start, before ``--speed`` scaling). Each step is one packet that the
simulated base board "receives" over LoRa and prints as an ``RX`` line.

Every packet is built from ``packet/vectors/v1.json`` or encoded with
``trata_packet``. Nothing here encodes bytes by hand, except for the corrupted
frames in ``badcrc``, which are corrupt on purpose.
"""
from __future__ import annotations

import json
import random
from dataclasses import dataclass, replace
from pathlib import Path
from typing import Callable, Dict, List, Optional

import trata_packet as tp

VECTORS_PATH = Path(__file__).resolve().parent.parent / "packet" / "vectors" / "v1.json"


@dataclass(frozen=True)
class Step:
    t: float              # seconds from scenario start (unscaled)
    hex: str              # payload as uppercase hex (any length; invalid frames allowed)
    rssi: int = -62
    snr: float = 9.5
    note: str = ""


def _load_vectors() -> Dict[str, str]:
    data = json.loads(VECTORS_PATH.read_text(encoding="utf-8"))
    out: Dict[str, str] = {}
    for section in ("valid", "decode_only", "decode_invalid"):
        for v in data[section]:
            out[v["name"]] = v["hex"]
    return out


VEC = _load_vectors()


def _hex(p: tp.Packet) -> str:
    return tp.encode(p).hex().upper()


def _victim(name: str) -> tp.VictimPacket:
    p = tp.decode(VEC[name])
    assert isinstance(p, tp.VictimPacket)
    return p


# --- demo30 -------------------------------------------------------------------
# Stage timing (spec sections 4, 5.2, 6.6 and 9):
#   ~0-5 s   presenter presses the case button and speaks the SOS
#    6 s     SOS arrives (demo_sos, seq 7)
#   ~7-11 s  phone reads back; victim says "haan"
#   12 s     SOS_CONFIRMED arrives (seq 8)
#   18-22 s  long-press (forced dead) + knock on the table
#   22 s     first beacon: phone_alive=0, signs_of_life=1 (seq 9)
#   22.6 s   cached PROFILE right after the first beacon (seq 10, spec 3.4)
#   27 s ... fast-tier beacons every 5 s for 60 s, then medium tier (30 s),
#            so an operator RESCUE_ACK always has a packet to ride on.
#   signs_of_life stays 1 for the next 2 beacons after the pattern (spec 6.6).

DEMO30_END = 600.0  # 10 minutes of beacons, then the scenario ends (or loops)


def demo30() -> List[Step]:
    steps = [
        Step(6.0, VEC["demo_sos"], -61, 9.8, "SOS"),
        Step(12.0, VEC["demo_sos_confirmed"], -61, 9.6, "SOS_CONFIRMED"),
        Step(22.0, VEC["demo_beacon_dead_life"], -63, 9.1, "BEACON forced dead + signs of life"),
        Step(22.6, VEC["demo_profile"], -63, 9.0, "PROFILE after first beacon"),
    ]
    base = _victim("demo_beacon_dead_life")
    seq = base.seq + 2  # 9 is the first beacon, 10 the profile
    t = 27.0
    life_left = 2
    while t <= DEMO30_END:
        b = replace(base, seq=seq & 0xFF, signs_of_life=life_left > 0)
        life_left -= 1
        steps.append(Step(t, _hex(b), -63 - (seq % 3), round(9.2 - (seq % 4) * 0.3, 1), "BEACON"))
        seq += 1
        t += 5.0 if t < 22.0 + 60.0 else 30.0
    return steps


# --- crowd20 ------------------------------------------------------------------

def crowd20() -> List[Step]:
    rng = random.Random(20)
    steps: List[Step] = []
    crises = [1, 1, 2, 2, 3, 4, 5, 6, 7, 8, 9, 10, 1, 2, 6, 1, 3, 2, 7, 15]
    for i in range(20):
        dev = 0x1001 + i
        lat = int((12.86 + rng.random() * 0.24) * 1e7)
        lon = int((77.48 + rng.random() * 0.26) * 1e7)
        if i == 13:
            lat = lon = None  # one victim with no fix
        hc = rng.choice([1, 1, 2, 3, 4, 5, None])
        inj = rng.choice([0, 0, 1, 2, None])
        if hc is not None and inj is not None and inj > hc:
            inj = hc
        crisis = crises[i]
        urgency = rng.choice([1, 2, 2, 3])
        insulin = rng.random() < 0.2
        cannot_walk = rng.random() < 0.15
        floor = rng.choice([0, 1, 2, 3, 4, -1, None])
        t0 = 2.0 + i * 1.5
        sos = tp.VictimPacket(type=tp.PacketType.SOS, device_id=dev, seq=1, lat_e7=lat, lon_e7=lon,
                              crisis=crisis, urgency=urgency, phone_alive=True, headcount=hc, injured=inj,
                              floor=floor, med_insulin=insulin, med_cannot_walk=cannot_walk)
        rssi, snr = -55 - rng.randint(0, 50), round(10.0 - rng.random() * 14, 1)
        steps.append(Step(t0, _hex(sos), rssi, snr, f"crowd SOS {dev:04X}"))
        if i % 3 == 0:
            steps.append(Step(t0 + 5.0, _hex(replace(sos, type=tp.PacketType.SOS_CONFIRMED, seq=2)),
                              rssi, snr, "confirmed"))
        if i % 4 == 1:
            prof = tp.ProfilePacket(device_id=dev, seq=3, blood_group=rng.randint(1, 8),
                                    age_band=rng.randint(1, 4),
                                    med_flags=(3 if insulin else 0) | (4 if cannot_walk else 0))
            steps.append(Step(t0 + 0.6, _hex(prof), rssi, snr, "profile"))
        if i % 5 == 2:
            # phone dies later: forced-dead beacons
            for k in range(3):
                b = replace(sos, type=tp.PacketType.BEACON, seq=4 + k, phone_alive=False,
                            signs_of_life=(k == 1))
                steps.append(Step(t0 + 20.0 + 5.0 * k, _hex(b), rssi - 2, snr, "beacon dead"))
    return sorted(steps, key=lambda s: s.t)


# --- retries --------------------------------------------------------------------
# The case never hears an ACK (we pretend the ACKs are lost on the way back), so it
# retries byte-identically at +2, +4, +8, +16 s (spec 3.2). The board still ACKs
# every copy; the base stores every copy and marks all but the first dup=1.

def retries() -> List[Step]:
    steps: List[Step] = []
    t = 1.0
    for k, gap in enumerate([0.0, 2.0, 4.0, 8.0, 16.0]):
        t += gap
        steps.append(Step(t, VEC["demo_sos"], -88, -4.5, f"SOS attempt {k + 1}"))
    sos2 = VEC["sos_southern_basement"]
    for k, dt in enumerate([3.0, 5.0, 9.0]):
        steps.append(Step(dt, sos2, -95, -8.0, f"device 0001 attempt {k + 1}"))
    steps.append(Step(33.0, VEC["demo_sos_confirmed"], -70, 4.0, "confirmed"))
    steps.append(Step(35.0, VEC["demo_sos_confirmed"], -70, 4.0, "confirmed retry"))
    steps.append(Step(36.0, VEC["demo_profile"], -70, 4.0, "profile"))
    steps.append(Step(38.0, VEC["demo_profile"], -70, 4.0, "profile retry"))
    return sorted(steps, key=lambda s: s.t)


# --- badcrc ---------------------------------------------------------------------

def badcrc() -> List[Step]:
    good = VEC["demo_sos"]
    return [
        Step(1.0, VEC["crc_bit_flip_byte13"], -97, -11.0, "bit flip in byte 13"),
        Step(2.0, VEC["crc_bit_flip_byte15"], -97, -11.5, "bit flip in the CRC byte"),
        Step(3.0, VEC["length_15"], -99, -12.0, "truncated (15 bytes)"),
        Step(4.0, VEC["length_17"], -99, -12.0, "17 bytes"),
        Step(5.0, VEC["crc_checked_before_version"], -98, -11.0, "bad CRC and bad version"),
        Step(6.0, good, -80, 2.0, "valid SOS gets through"),
        Step(7.0, VEC["type_7"], -80, 2.0, "reserved type 7 (valid CRC)"),
    ]


# --- version2 -------------------------------------------------------------------

def version2() -> List[Step]:
    return [
        Step(1.0, VEC["version_2"], -60, 9.0, "version 2 SOS"),
        Step(3.0, VEC["version_0"], -60, 9.0, "version 0 SOS"),
        Step(5.0, VEC["version_2"], -60, 9.0, "version 2 SOS again"),
    ]


# --- beacon_gap -----------------------------------------------------------------
# A case in beacon mode goes quiet for 10.5 minutes (more than the 10 min
# "signal lost" threshold of spec section 7), then is heard again.

def beacon_gap() -> List[Step]:
    base = _victim("demo_beacon_dead_life")
    base = replace(base, device_id=0x5B10, signs_of_life=False)
    steps: List[Step] = []
    for k in range(3):
        steps.append(Step(1.0 + 5.0 * k, _hex(replace(base, seq=20 + k)), -90, -6.0, "beacon"))
    steps.append(Step(11.0 + 630.0, _hex(replace(base, seq=23)), -96, -9.0, "beacon after the gap"))
    return steps


# --- no_fix ---------------------------------------------------------------------

def no_fix() -> List[Step]:
    sos = tp.VictimPacket(type=tp.PacketType.SOS, device_id=0x6C01, seq=1, lat_e7=None, lon_e7=None,
                          crisis=tp.Crisis.TRAPPED, urgency=tp.Urgency.HIGH, phone_alive=True,
                          headcount=2, injured=None, floor=None)
    return [
        Step(1.0, VEC["beacon_no_fix_no_sos"], -75, 3.0, "beacon, no fix, no SOS"),
        Step(3.0, _hex(sos), -70, 5.0, "SOS with no fix"),
        Step(5.0, VEC["victim_half_sentinel_is_no_fix"], -70, 5.0, "half sentinel (decodes as no fix)"),
    ]


SCENARIOS: Dict[str, Callable[[], List[Step]]] = {
    "demo30": demo30,
    "crowd20": crowd20,
    "retries": retries,
    "badcrc": badcrc,
    "version2": version2,
    "beacon_gap": beacon_gap,
    "no_fix": no_fix,
}


def get(name: str) -> List[Step]:
    try:
        return SCENARIOS[name]()
    except KeyError:
        raise SystemExit(f"unknown scenario {name!r}; choose one of: {', '.join(SCENARIOS)}") from None


def restamp_for_loop(step: Step, iteration: int) -> Step:
    """Shift the seq of valid packets on loop iteration ``iteration`` (0 = unchanged).

    Without this, every loop after the first would be dropped by the base as a
    duplicate (same device, type and seq within 10 minutes). Invalid frames are
    replayed as-is.
    """
    if iteration == 0:
        return step
    try:
        pkt = tp.decode(step.hex)
    except tp.PacketError:
        return step
    new_seq = (pkt.seq + 32 * iteration) & 0xFF
    return replace(step, hex=tp.stamp(bytes.fromhex(step.hex), pkt.device_id, new_seq).hex().upper())


def scenario_duration(steps: List[Step]) -> float:
    return max((s.t for s in steps), default=0.0)


def describe(name: Optional[str] = None) -> str:
    lines = []
    for n, fn in SCENARIOS.items():
        if name and n != name:
            continue
        steps = fn()
        lines.append(f"{n}: {len(steps)} packets over {scenario_duration(steps):.1f} s")
    return "\n".join(lines)
