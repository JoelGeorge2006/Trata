#!/usr/bin/env python3
"""Generate packet/vectors/v1.json, the cross-language test vectors for Trata packet v1.

This file has its OWN minimal wire encoder. It deliberately shares no code
with packet/python/trata_packet, so all three libraries are tested against an
independent reference. The hex in spec section 2.8 is hard-asserted below.

Usage:
    python3 packet/tools/make_vectors.py           # rewrite vectors/v1.json
    python3 packet/tools/make_vectors.py --check   # fail if v1.json is stale

Once the packet is locked (CP0), v1.json is frozen. Change it only together
with the spec (see spec section 2.9).
"""
from __future__ import annotations

import argparse
import json
import struct
import sys
from pathlib import Path

OUT = Path(__file__).resolve().parent.parent / "vectors" / "v1.json"

SENTINEL = 0x7FFFFFFF
TYPE_CODES = {"SOS": 1, "BEACON": 2, "ACK": 3, "PROFILE": 4, "SOS_CONFIRMED": 5, "CANCEL": 6}
VICTIM_TYPES = {"SOS", "BEACON", "SOS_CONFIRMED", "CANCEL"}


# --- independent reference encoder (wire level) -----------------------------

def crc8(data: bytes) -> int:
    crc = 0
    for byte in data:
        crc ^= byte
        for _ in range(8):
            crc = ((crc << 1) ^ 0x07) & 0xFF if crc & 0x80 else (crc << 1) & 0xFF
    return crc


def seal(body15: bytes) -> bytes:
    assert len(body15) == 15
    return body15 + bytes([crc8(body15)])


def header(type_code: int, dev: int, seq: int, version: int = 1) -> bytes:
    return bytes([(version << 4) | type_code]) + struct.pack(">HB", dev, seq)


def wire_victim(p: dict) -> bytes:
    """p uses API-level values (None = unknown). Caller must pre-normalise."""
    lat = SENTINEL if p["lat_e7"] is None else p["lat_e7"]
    lon = SENTINEL if p["lon_e7"] is None else p["lon_e7"]
    hc = 0xF if p["headcount"] is None else p["headcount"]
    inj = 0xF if p["injured"] is None else p["injured"]
    floor = -16 if p["floor"] is None else p["floor"]
    b12 = (p["crisis"] << 4) | (p["urgency"] << 2) | (int(p["phone_alive"]) << 1) | int(p["signs_of_life"])
    b13 = (hc << 4) | inj
    b14 = ((floor & 0x1F) << 3) | (int(p["med_insulin"]) << 2) | (int(p["med_cannot_walk"]) << 1) | int(p["med_severe_allergy"])
    body = header(TYPE_CODES[p["type"]], p["device_id"], p["seq"]) + struct.pack(">ii", lat, lon) + bytes([b12, b13, b14])
    return seal(body)


def wire_profile(p: dict, reserved: bytes = bytes(7)) -> bytes:
    body = header(4, p["device_id"], p["seq"]) + bytes([(p["blood_group"] << 4) | p["age_band"]])
    body += struct.pack(">H", p["med_flags"]) + bytes([p["allergen"]]) + reserved
    return seal(body)


def wire_ack(p: dict, reserved: bytes = bytes(7)) -> bytes:
    eta = 0xFF if p["eta_min"] is None else p["eta_min"]
    body = header(3, p["device_id"], p["seq"]) + bytes([p["ack_level"], eta, p["instruction"], p["acked_type"]]) + reserved
    return seal(body)


def wire(p: dict) -> bytes:
    if p["type"] in VICTIM_TYPES:
        return wire_victim(p)
    if p["type"] == "PROFILE":
        return wire_profile(p)
    if p["type"] == "ACK":
        return wire_ack(p)
    raise ValueError(p["type"])


def resealed(raw: bytes, **patch: int) -> bytes:
    """Patch raw bytes (index -> value) and recompute CRC."""
    b = bytearray(raw[:15])
    for k, v in patch.items():
        b[int(k.lstrip("b"))] = v
    return seal(bytes(b))


def flip(raw: bytes, index: int, mask: int = 0x01) -> bytes:
    b = bytearray(raw)
    b[index] ^= mask
    return bytes(b)


def h(b: bytes) -> str:
    return b.hex().upper()


# --- packet builders (API level) --------------------------------------------

def victim(type_: str = "SOS", **kw) -> dict:
    p = {
        "type": type_, "device_id": 0x4A2F, "seq": 7,
        "lat_e7": 129716000, "lon_e7": 775946000,  # Bengaluru 12.9716 N, 77.5946 E
        "crisis": 1, "urgency": 3, "phone_alive": True, "signs_of_life": False,
        "headcount": 3, "injured": 1, "floor": 3,
        "med_insulin": True, "med_cannot_walk": False, "med_severe_allergy": False,
    }
    p.update(kw)
    return p


def profile(**kw) -> dict:
    p = {"type": "PROFILE", "device_id": 0x4A2F, "seq": 10, "blood_group": 7, "age_band": 3,
         "med_flags": 0b11, "allergen": 0}
    p.update(kw)
    return p


def ack(**kw) -> dict:
    p = {"type": "ACK", "device_id": 0x4A2F, "seq": 8, "ack_level": 1, "eta_min": None,
         "instruction": 0, "acked_type": 5}
    p.update(kw)
    return p


# --- vectors ------------------------------------------------------------------

def build() -> dict:
    demo_sos = victim()
    demo_conf = victim("SOS_CONFIRMED", seq=8)
    demo_profile = profile()
    demo_beacon = victim("BEACON", seq=9, phone_alive=False, signs_of_life=True)
    beacon_nofix = victim("BEACON", seq=0, lat_e7=None, lon_e7=None, crisis=0, urgency=0, phone_alive=False,
                          headcount=None, injured=None, floor=None, med_insulin=False)
    southern = victim(device_id=0x0001, seq=255, lat_e7=-339249000, lon_e7=184241000, crisis=2, urgency=2,
                      headcount=14, injured=0, floor=-2, med_insulin=False, med_cannot_walk=True,
                      med_severe_allergy=True)
    ack_received = ack()
    ack_rescue = ack(seq=9, ack_level=2, eta_min=15, instruction=1, acked_type=2)

    valid = [
        ("demo_sos", demo_sos, "114A2F0707BB4F202E3FFF101E311C6E"),
        ("demo_sos_confirmed", demo_conf, "154A2F0807BB4F202E3FFF101E311CC6"),
        ("demo_profile", demo_profile, "144A2F0A73000300000000000000003E"),
        ("demo_beacon_dead_life", demo_beacon, "124A2F0907BB4F202E3FFF101D311C24"),
        ("beacon_no_fix_no_sos", beacon_nofix, "124A2F007FFFFFFF7FFFFFFF00FF80F4"),
        ("sos_southern_basement", southern, "110001FFEBC778980AFB4B682AE0F343"),
        ("ack_received", ack_received, "134A2F0801FF0005000000000000008A"),
        ("ack_rescue", ack_rescue, "134A2F09020F0102000000000000008D"),
        ("cancel_type6", victim("CANCEL", seq=11), None),
        ("sos_crisis_reserved_12", victim(seq=12, crisis=12), None),
        ("sos_max_values", victim(device_id=0xFFFE, seq=255, lat_e7=-900000000, lon_e7=1800000000, crisis=15,
                                  urgency=3, signs_of_life=True, headcount=14, injured=14, floor=15,
                                  med_cannot_walk=True, med_severe_allergy=True), None),
        ("sos_zero_counts_floor_min", victim(seq=1, urgency=1, headcount=0, injured=0, floor=-15,
                                             med_insulin=False), None),
        ("sos_ground_floor", victim(seq=2, floor=0), None),
        ("sos_unstamped_from_phone", victim(device_id=0, seq=0), None),
        ("sos_lat_lon_zero", victim(seq=3, lat_e7=0, lon_e7=0), None),
        ("profile_all_flags", profile(seq=0, blood_group=8, age_band=4, med_flags=0x0FFF, allergen=255), None),
        ("profile_unknown", profile(seq=1, blood_group=0, age_band=0, med_flags=0, allergen=0), None),
        ("ack_rescue_eta_zero", ack(seq=200, ack_level=2, eta_min=0, instruction=8, acked_type=1), None),
        ("ack_eta_254", ack(seq=1, ack_level=2, eta_min=254, instruction=0, acked_type=4), None),
    ]
    valid_out = []
    for name, pkt, expected in valid:
        got = h(wire(pkt))
        if expected is not None and got != expected:
            raise SystemExit(f"reference encoder disagrees with spec 2.8 for {name}: {got} != {expected}")
        valid_out.append({"name": name, "hex": got, "packet": pkt})

    sos_raw = wire(demo_sos)
    profile_raw = wire(demo_profile)
    ack_raw = wire(ack_rescue)

    decode_only = [
        {"name": "profile_reserved_bytes_ignored",
         "note": "reserved bytes 8-14 are non-zero; receivers must ignore them",
         "hex": h(wire_profile(demo_profile, reserved=bytes([0xAA] * 7))),
         "packet": demo_profile, "location_valid": None},
        {"name": "ack_reserved_bytes_ignored",
         "hex": h(wire_ack(ack_rescue, reserved=bytes([1, 2, 3, 4, 5, 6, 7]))),
         "packet": ack_rescue, "location_valid": None},
        {"name": "victim_lat_out_of_range_kept",
         "note": "out-of-range non-sentinel coordinate: packet accepted, location_valid=false, raw value kept",
         "hex": h(wire(victim(lat_e7=950000000))),
         "packet": victim(lat_e7=950000000), "location_valid": False},
        {"name": "victim_lon_out_of_range_kept",
         "hex": h(wire(victim(lon_e7=-1800000001))),
         "packet": victim(lon_e7=-1800000001), "location_valid": False},
        {"name": "victim_half_sentinel_is_no_fix",
         "note": "if either coordinate is 0x7FFFFFFF both are treated as no fix",
         "hex": h(wire(victim(lat_e7=SENTINEL))),
         "packet": victim(lat_e7=None, lon_e7=None), "location_valid": False},
        {"name": "victim_demo_location_valid",
         "hex": h(sos_raw), "packet": demo_sos, "location_valid": True},
        {"name": "victim_no_fix_location_invalid",
         "hex": h(wire(beacon_nofix)), "packet": beacon_nofix, "location_valid": False},
    ]
    # sanity: the raw coordinates on the wire are the values claimed
    assert struct.unpack(">i", bytes.fromhex(decode_only[2]["hex"])[4:8])[0] == 950000000
    assert struct.unpack(">i", bytes.fromhex(decode_only[3]["hex"])[8:12])[0] == -1800000001
    assert bytes.fromhex(decode_only[4]["hex"])[4:12] == bytes.fromhex("7FFFFFFF") + sos_raw[8:12]

    decode_invalid = [
        {"name": "length_0", "hex": "", "error": "LENGTH"},
        {"name": "length_15", "hex": h(sos_raw[:15]), "error": "LENGTH"},
        {"name": "length_17", "hex": h(sos_raw + b"\x00"), "error": "LENGTH"},
        {"name": "crc_bit_flip_byte13", "hex": h(flip(sos_raw, 13)), "error": "CRC"},
        {"name": "crc_bit_flip_byte15", "hex": h(flip(sos_raw, 15, 0x80)), "error": "CRC"},
        {"name": "crc_checked_before_version",
         "note": "bad CRC AND bad version must report CRC",
         "hex": h(flip(resealed(sos_raw, b0=0x21), 15)), "error": "CRC"},
        {"name": "version_2", "hex": h(resealed(sos_raw, b0=0x21)), "error": "VERSION"},
        {"name": "version_0", "hex": h(resealed(sos_raw, b0=0x01)), "error": "VERSION"},
        {"name": "version_checked_before_type", "hex": h(resealed(sos_raw, b0=0x20)), "error": "VERSION"},
        {"name": "type_0", "hex": h(resealed(sos_raw, b0=0x10)), "error": "TYPE"},
        {"name": "type_7", "hex": h(resealed(sos_raw, b0=0x17)), "error": "TYPE"},
        {"name": "type_15", "hex": h(resealed(sos_raw, b0=0x1F)), "error": "TYPE"},
        {"name": "ack_level_0", "hex": h(resealed(ack_raw, b4=0)), "error": "FIELD"},
        {"name": "ack_level_3", "hex": h(resealed(ack_raw, b4=3)), "error": "FIELD"},
        {"name": "profile_body_as_ack_level_115",
         "note": "a PROFILE body relabelled as ACK has byte4=0x73 which is not a valid ack level",
         "hex": h(resealed(profile_raw, b0=0x13)), "error": "FIELD"},
    ]

    def norm_case(name: str, given: dict, expected_pkt: dict, note: str) -> dict:
        return {"name": name, "note": note, "packet": given, "hex": h(wire(expected_pkt)), "normalized": expected_pkt}

    encode_normalize = [
        norm_case("headcount_20_clamps_to_14", victim(headcount=20), victim(headcount=14), "counts above 14 clamp to 14"),
        norm_case("injured_99_clamps_to_14", victim(headcount=14, injured=99), victim(headcount=14, injured=14),
                  "counts above 14 clamp to 14"),
        norm_case("headcount_15_clamps_to_14", victim(headcount=15), victim(headcount=14),
                  "15 is a number at the API, never 'unknown'; it clamps to 14"),
        norm_case("injured_exceeds_headcount_raises_headcount", victim(headcount=3, injured=5),
                  victim(headcount=5, injured=5), "if both known and injured > headcount, headcount = injured"),
        norm_case("injured_known_headcount_unknown_unchanged", victim(headcount=None, injured=2),
                  victim(headcount=None, injured=2), "the raise rule needs both values known"),
        norm_case("clamp_then_raise", victim(headcount=3, injured=40), victim(headcount=14, injured=14),
                  "clamp first, then raise"),
        norm_case("floor_30_clamps_to_15", victim(floor=30), victim(floor=15), "floor clamps to [-15, 15]"),
        norm_case("floor_minus_30_clamps_to_minus_15", victim(floor=-30), victim(floor=-15), "floor clamps to [-15, 15]"),
        norm_case("floor_minus_16_clamps_to_minus_15", victim(floor=-16), victim(floor=-15),
                  "-16 is a number at the API, never 'unknown'; it clamps to -15"),
        norm_case("lat_none_lon_given_both_sentinel", victim(lat_e7=None), victim(lat_e7=None, lon_e7=None),
                  "if either coordinate is missing both are sent as the sentinel"),
        norm_case("lon_none_lat_given_both_sentinel", victim(lon_e7=None), victim(lat_e7=None, lon_e7=None),
                  "if either coordinate is missing both are sent as the sentinel"),
    ]

    encode_invalid = [
        {"name": "crisis_16", "packet": victim(crisis=16), "error": "FIELD"},
        {"name": "urgency_4", "packet": victim(urgency=4), "error": "FIELD"},
        {"name": "lat_out_of_range", "packet": victim(lat_e7=900000001), "error": "FIELD"},
        {"name": "lon_out_of_range", "packet": victim(lon_e7=-1800000001), "error": "FIELD"},
        {"name": "ack_level_0", "packet": ack(ack_level=0), "error": "FIELD"},
        {"name": "ack_level_3", "packet": ack(ack_level=3), "error": "FIELD"},
        {"name": "blood_group_16", "packet": profile(blood_group=16), "error": "FIELD"},
        {"name": "age_band_16", "packet": profile(age_band=16), "error": "FIELD"},
    ]

    stamp = [
        {"name": "stamp_phone_sos", "input_hex": h(wire(victim(device_id=0, seq=0))), "device_id": 0x4A2F, "seq": 7,
         "hex": h(sos_raw), "error": None},
        {"name": "stamp_phone_profile", "input_hex": h(wire(profile(device_id=0, seq=0))), "device_id": 0x4A2F,
         "seq": 10, "hex": h(profile_raw), "error": None},
        {"name": "stamp_restamp_overwrites", "input_hex": h(sos_raw), "device_id": 0x0102, "seq": 3,
         "hex": h(wire(victim(device_id=0x0102, seq=3))), "error": None},
        {"name": "stamp_rejects_bad_crc", "input_hex": h(flip(wire(victim(device_id=0, seq=0)), 13)),
         "device_id": 0x4A2F, "seq": 7, "hex": None, "error": "CRC"},
        {"name": "stamp_rejects_bad_version", "input_hex": h(resealed(sos_raw, b0=0x21)),
         "device_id": 0x4A2F, "seq": 7, "hex": None, "error": "VERSION"},
        {"name": "stamp_rejects_bad_type", "input_hex": h(resealed(sos_raw, b0=0x17)),
         "device_id": 0x4A2F, "seq": 7, "hex": None, "error": "TYPE"},
        {"name": "stamp_rejects_length", "input_hex": h(sos_raw[:15]),
         "device_id": 0x4A2F, "seq": 7, "hex": None, "error": "LENGTH"},
    ]

    seq_is_newer = [  # [candidate, reference, expected]: is candidate newer than reference?
        [8, 7, True], [7, 8, False], [0, 255, True], [255, 0, False], [5, 5, False],
        [127, 0, True], [128, 0, False], [200, 100, True], [100, 200, False], [71, 200, True], [72, 200, False],
    ]

    med_bits_from_profile = [  # [med_flags, insulin, cannot_walk, severe_allergy]
        [0x0000, False, False, False],
        [0x0001, True, False, False],   # diabetic
        [0x0002, True, False, False],   # insulin-dependent
        [0x0003, True, False, False],
        [0x0004, False, True, False],   # cannot walk
        [0x0008, False, False, True],   # severe allergy
        [0x0FF0, False, False, False],  # other flags do not map
        [0xFFFF, True, True, True],
    ]

    return {
        "spec": "Trata packet v1 (.plans/trata-v1-spec.md section 2)",
        "generated_by": "packet/tools/make_vectors.py",
        "conventions": {
            "hex": "uppercase, 32 chars for a valid packet",
            "type": "name string; codes: " + ", ".join(f"{k}={v}" for k, v in TYPE_CODES.items()),
            "null": "lat_e7/lon_e7 null = no fix; headcount/injured/floor null = unknown; eta_min null = unknown",
            "errors": "LENGTH, CRC, VERSION, TYPE, FIELD; checked in that order",
        },
        "crc_check": {"input_ascii": "123456789", "crc": "F4"},
        "valid": valid_out,
        "decode_only": decode_only,
        "decode_invalid": decode_invalid,
        "encode_normalize": encode_normalize,
        "encode_invalid": encode_invalid,
        "stamp": stamp,
        "seq_is_newer": seq_is_newer,
        "med_bits_from_profile": med_bits_from_profile,
    }


def render(data: dict) -> str:
    return json.dumps(data, indent=2, ensure_ascii=False) + "\n"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true", help="exit 1 if v1.json differs from what this script generates")
    args = ap.parse_args()
    assert crc8(b"123456789") == 0xF4
    text = render(build())
    if args.check:
        current = OUT.read_text(encoding="utf-8") if OUT.exists() else ""
        if current != text:
            print(f"{OUT} is stale; run packet/tools/make_vectors.py", file=sys.stderr)
            return 1
        print("vectors up to date")
        return 0
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(text, encoding="utf-8")
    print(f"wrote {OUT}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
